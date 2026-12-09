package com.relay.client

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Log
import kotlin.math.abs

/**
 * APK lobby music. [FlashbackLobbyPrefs] picks Classical, Winter, or a SomaFM
 * station. Default is a day-seeded roll. User volume defaults to 25%. Plays
 * when foreground, mode ≠ off, and not in theater.
 *
 * [onKeepAwakeChanged] fires when lobby music should hold the display awake (playing /
 * preparing a track) vs allow sleep (off / theater / background).
 */
class FlashbackLobbyAudio(
    private val context: Context,
    private val origin: String,
    private val onKeepAwakeChanged: ((Boolean) -> Unit)? = null,
) {
    companion object {
        private const val TAG = "FlashbackLobby"
    }
    private val main = Handler(Looper.getMainLooper())
    private var player: MediaPlayer? = null
    private var playlistCatalog: FlashbackLobbyPlaylist.Catalog? = null
    private var queue: List<String> = emptyList()
    private var queueIdx = 0
    private var activeSong = ""
    private var theater = false
    private var mode: String = FlashbackLobbyPrefs.mode(context)
    /** Updated via [onForeground]; start false until Activity resume syncs. */
    private var foreground = false
    private var targetVol = FlashbackLobbyPrefs.volume(context)
    private var fadeRunnable: Runnable? = null
    private var currentVol = 0f
    /** True while lobby intends to play audio (keeps TV from sleeping). */
    private var keepAwake = false
    /** SomaFM channel currently resolved (empty while idle). */
    private var radioStation = ""
    private var radioMirrors: List<String> = emptyList()
    private var radioMirrorIdx = 0
    private var radioFails = 0
    private var radioGen = 0
    private var radioResolving = false

    fun isEnabled(): Boolean = FlashbackLobbyPrefs.isEnabled(mode)

    fun mode(): String = mode

    /** Whether lobby music is holding the screen awake. */
    fun isKeepingAwake(): Boolean = keepAwake

    fun setTheater(on: Boolean) {
        theater = on
        apply()
    }

    fun setMode(next: String) {
        mode = FlashbackLobbyPrefs.normalize(next)
        FlashbackLobbyPrefs.setMode(context, mode)
        Log.i(TAG, "mode=$mode (persisted)")
        apply()
    }

    fun setVolume(volume: Float) {
        val v = FlashbackLobbyPrefs.clampVolume(volume)
        FlashbackLobbyPrefs.setVolume(context, v)
        targetVol = v
        if (player?.isPlaying == true) {
            fadeTo(v, 200)
        }
    }

    /** @deprecated Prefer [setMode]; maps true→default, false→off. */
    fun setEnabled(on: Boolean) {
        setMode(if (on) FlashbackLobbyPrefs.MODE_DEFAULT else FlashbackLobbyPrefs.MODE_OFF)
    }

    fun onForeground(on: Boolean) {
        foreground = on
        apply()
    }

    /** Re-read Default's day roll. No-op when the resolved source is unchanged. */
    fun refresh() {
        apply()
    }

    private fun setKeepAwake(on: Boolean) {
        if (keepAwake == on) return
        keepAwake = on
        Log.i(TAG, "keepAwake=$on")
        onKeepAwakeChanged?.invoke(on)
    }

    fun start() {
        // SomaFM does not wait on the OST playlist.
        main.post { apply() }
        Thread {
            val catalog = FlashbackLobbyPlaylist.fetchCatalog(origin)
            if (catalog == null) {
                Log.w(TAG, "playlist fetch failed url=${FlashbackLobbyPlaylist.LOBBY_M3U_URL}")
                return@Thread
            }
            Log.i(
                TAG,
                "playlist loaded songs=${catalog.songs.size} " +
                    "classical=${catalog.songs["publicDomain"]?.tracks?.size ?: 0} " +
                    "winter=${catalog.songs["winter"]?.tracks?.size ?: 0}",
            )
            main.post {
                playlistCatalog = catalog
                apply()
            }
        }.start()
    }

    fun release() {
        stopFade()
        player?.run {
            try {
                stop()
            } catch (_: Exception) {
            }
            release()
        }
        player = null
        setKeepAwake(false)
    }

    private fun activeRadioId(): String? {
        val source = FlashbackLobbyPrefs.resolve(mode) ?: return null
        return if (source.kind == FlashbackLobbyPrefs.Kind.RADIO) source.id else null
    }

    private fun apply() {
        val radioId = activeRadioId()
        if (radioId != null) {
            applyRadio(radioId)
            return
        }
        radioGen++
        radioResolving = false
        if (radioStation.isNotEmpty() || radioMirrors.isNotEmpty()) {
            radioStation = ""
            radioMirrors = emptyList()
            releasePlayerOnly()
        }
        val catalog = playlistCatalog ?: return
        val effectiveMode =
            if (foreground) mode else FlashbackLobbyPrefs.MODE_OFF
        val dec = FlashbackLobbyPlaylist.evaluate(
            catalog,
            FlashbackLobbyPlaylist.HostState(
                mode = effectiveMode,
                theater = theater,
            ),
        )
        targetVol = FlashbackLobbyPrefs.volume(context)
        when (dec.action) {
            "fadeOut" -> {
                Log.i(TAG, "fadeOut theater=$theater mode=$mode foreground=$foreground")
                setKeepAwake(false)
                fadeTo(0f, dec.fadeOutMs) {
                    pausePlayer()
                }
            }
            "play" -> {
                if (dec.tracks.isEmpty()) {
                    setKeepAwake(false)
                    fadeTo(0f, dec.fadeOutMs) { pausePlayer() }
                    return
                }
                setKeepAwake(true)
                val needRebuild =
                    dec.song != activeSong || queue.size != dec.tracks.size
                if (needRebuild) {
                    activeSong = dec.song.orEmpty()
                    queue = if (dec.shuffle) {
                        FlashbackLobbyPlaylist.shuffle(dec.tracks)
                    } else {
                        dec.tracks
                    }
                    queueIdx = 0
                    Log.i(TAG, "play song=$activeSong tracks=${queue.size} season=${dec.season}")
                    playIndex(0, fadeIn = true, fadeInMs = dec.fadeInMs)
                } else {
                    val p = player
                    if (p == null || !p.isPlaying) {
                        playIndex(queueIdx, fadeIn = true, fadeInMs = dec.fadeInMs)
                    } else if (abs(currentVol - targetVol) > 0.02f) {
                        fadeTo(targetVol, 200)
                    }
                }
            }
            else -> {
                setKeepAwake(false)
                fadeTo(0f, dec.fadeOutMs) { pausePlayer() }
            }
        }
    }

    private fun applyRadio(station: String) {
        val canPlay = foreground && !theater
        targetVol = FlashbackLobbyPrefs.volume(context)
        if (!canPlay) {
            setKeepAwake(false)
            fadeTo(0f, 800) { pausePlayer() }
            return
        }
        if (station == radioStation && radioMirrors.isNotEmpty()) {
            setKeepAwake(true)
            val p = player
            if (p != null && p.isPlaying) {
                if (abs(currentVol - targetVol) > 0.02f) fadeTo(targetVol, 200)
            } else {
                playRadio(radioMirrorIdx, fadeIn = true)
            }
            return
        }
        if (station == radioStation && radioResolving) return
        radioStation = station
        radioMirrors = emptyList()
        radioResolving = true
        val gen = ++radioGen
        setKeepAwake(true)
        Thread {
            val mirrors = SomaFm.resolveMirrors(station)
            main.post {
                if (gen != radioGen) return@post
                radioResolving = false
                if (mirrors.isNotEmpty()) {
                    radioMirrors = mirrors
                    radioMirrorIdx = 0
                    radioFails = 0
                }
                if (!foreground || theater || activeRadioId() != station) {
                    setKeepAwake(false)
                    return@post
                }
                if (mirrors.isEmpty()) {
                    Log.w(TAG, "somafm resolve failed station=$station")
                    radioStation = ""
                    setKeepAwake(false)
                    return@post
                }
                Log.i(TAG, "somafm $station mirrors=${mirrors.size}")
                playRadio(0, fadeIn = true)
            }
        }.start()
    }

    private fun playRadio(i: Int, fadeIn: Boolean) {
        if (radioMirrors.isEmpty()) return
        if (!foreground || theater || activeRadioId() != radioStation) return
        radioMirrorIdx = ((i % radioMirrors.size) + radioMirrors.size) % radioMirrors.size
        val url = radioMirrors[radioMirrorIdx]
        Log.i(TAG, "somafm mirror[$radioMirrorIdx] $url")
        releasePlayerOnly()
        try {
            val mp = MediaPlayer().apply {
                setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build(),
                )
                setDataSource(
                    context,
                    Uri.parse(url),
                    mapOf(
                        "Icy-MetaData" to "0",
                        "User-Agent" to "Flashback/1.0 (Android)",
                    ),
                )
                var playingSince = 0L
                setOnPreparedListener { prepared ->
                    playingSince = System.currentTimeMillis()
                    currentVol = if (fadeIn) 0f else targetVol
                    prepared.setVolume(currentVol, currentVol)
                    prepared.start()
                    radioFails = 0
                    if (fadeIn) fadeTo(targetVol, 1200)
                }
                setOnCompletionListener {
                    // A real Icecast drop after playback reconnects the same mirror.
                    // An instant end is a bad mirror — try the next one.
                    val short = playingSince == 0L ||
                        System.currentTimeMillis() - playingSince < 3_000
                    main.post {
                        if (short) {
                            radioFails++
                            if (radioFails > radioMirrors.size) setKeepAwake(false)
                            else playRadio(radioMirrorIdx + 1, fadeIn = false)
                        } else {
                            playRadio(radioMirrorIdx, fadeIn = false)
                        }
                    }
                }
                setOnErrorListener { _, what, extra ->
                    Log.w(TAG, "somafm error what=$what extra=$extra")
                    radioFails++
                    if (radioFails > radioMirrors.size) {
                        setKeepAwake(false)
                    } else {
                        main.post { playRadio(radioMirrorIdx + 1, fadeIn = false) }
                    }
                    true
                }
                prepareAsync()
            }
            player = mp
        } catch (e: Exception) {
            Log.w(TAG, "somafm open failed", e)
            radioFails++
            if (radioFails <= radioMirrors.size) {
                main.postDelayed({
                    playRadio(radioMirrorIdx + 1, fadeIn = false)
                }, 400)
            } else {
                setKeepAwake(false)
            }
        }
    }

    private fun playIndex(i: Int, fadeIn: Boolean, fadeInMs: Int) {
        if (queue.isEmpty()) return
        queueIdx = ((i % queue.size) + queue.size) % queue.size
        val url = queue[queueIdx]
        Log.i(TAG, "track[$queueIdx] $url")
        releasePlayerOnly()
        try {
            val mp = MediaPlayer().apply {
                setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build(),
                )
                setDataSource(url)
                setOnPreparedListener { prepared ->
                    currentVol = if (fadeIn) 0f else targetVol
                    prepared.setVolume(currentVol, currentVol)
                    prepared.start()
                    if (fadeIn) fadeTo(targetVol, fadeInMs)
                }
                setOnCompletionListener {
                    playIndex(queueIdx + 1, fadeIn = false, fadeInMs = fadeInMs)
                }
                setOnErrorListener { _, _, _ ->
                    playIndex(queueIdx + 1, fadeIn = false, fadeInMs = fadeInMs)
                    true
                }
                prepareAsync()
            }
            player = mp
        } catch (_: Exception) {
            main.postDelayed({
                playIndex(queueIdx + 1, fadeIn = false, fadeInMs = fadeInMs)
            }, 400)
        }
    }

    private fun pausePlayer() {
        try {
            player?.pause()
        } catch (_: Exception) {
        }
    }

    private fun releasePlayerOnly() {
        stopFade()
        player?.run {
            try {
                stop()
            } catch (_: Exception) {
            }
            release()
        }
        player = null
    }

    private fun stopFade() {
        fadeRunnable?.let { main.removeCallbacks(it) }
        fadeRunnable = null
    }

    private fun fadeTo(end: Float, ms: Int, onDone: (() -> Unit)? = null) {
        stopFade()
        val start = currentVol
        val dur = ms.coerceAtLeast(16).toLong()
        if (abs(start - end) < 0.01f) {
            currentVol = end
            player?.setVolume(end, end)
            onDone?.invoke()
            return
        }
        val t0 = System.currentTimeMillis()
        val step = object : Runnable {
            override fun run() {
                val u = ((System.currentTimeMillis() - t0).toFloat() / dur).coerceIn(0f, 1f)
                currentVol = start + (end - start) * u
                try {
                    player?.setVolume(currentVol, currentVol)
                } catch (_: Exception) {
                }
                if (u >= 1f) {
                    fadeRunnable = null
                    onDone?.invoke()
                } else {
                    main.postDelayed(this, 32)
                }
            }
        }
        fadeRunnable = step
        main.post(step)
    }
}
