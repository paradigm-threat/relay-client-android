package com.relay.client

import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * Flashback lobby music catalog.
 *
 * SoT is the shared clevos-music Bunny M3U tree (`playlists/lobby.m3u` with
 * nested Classical / Christmas / SomaFM lists). `#EXT-RANDOM` maps to
 * [Song.shuffle]. Local modes pick Classical (`publicDomain`) or Winter
 * (`winter`); SomaFM stays on [SomaFm] / [FlashbackLobbyPrefs.Kind.RADIO].
 *
 * Legacy `flashback-logical-playlist/v1` JSON is still accepted by
 * [catalogFromJson] for unit tests and old fixtures.
 */
object FlashbackLobbyPlaylist {
    const val FORMAT = "flashback-logical-playlist/v1"
    const val LOBBY_M3U_URL = "https://clevos-music.b-cdn.net/playlists/lobby.m3u"

    data class Song(
        val id: String,
        val tracks: List<String> = emptyList(),
        val loop: Boolean = true,
        val shuffle: Boolean = true,
    )

    data class Catalog(
        val songs: Map<String, Song> = emptyMap(),
        val volume: Float = 0.25f,
        val fadeInMs: Int = 1200,
        val fadeOutMs: Int = 800,
    )

    data class Decision(
        val action: String, // fadeOut | play | none
        val song: String? = null,
        val tracks: List<String> = emptyList(),
        val loop: Boolean = true,
        val shuffle: Boolean = false,
        val volume: Float = 0.25f,
        val fadeInMs: Int = 1200,
        val fadeOutMs: Int = 800,
        val season: String = "default",
    )

    data class HostState(
        /** Menu id from [FlashbackLobbyPrefs], including default. */
        val mode: String = FlashbackLobbyPrefs.MODE_DEFAULT,
        val theater: Boolean,
        val nowMs: Long = System.currentTimeMillis(),
    ) {
        val enabled: Boolean get() = FlashbackLobbyPrefs.isEnabled(mode)
    }

    data class M3uEntry(
        val title: String,
        val url: String,
        val isPlaylist: Boolean,
    )

    data class ParsedM3u(
        val random: Boolean,
        val entries: List<M3uEntry>,
    )

    fun evaluate(catalog: Catalog, host: HostState): Decision {
        val volume = catalog.volume
        val fadeInMs = catalog.fadeInMs
        val fadeOutMs = catalog.fadeOutMs
        if (!host.enabled || host.theater) {
            return Decision(
                action = "fadeOut",
                volume = volume,
                fadeInMs = fadeInMs,
                fadeOutMs = fadeOutMs,
            )
        }
        val songId = FlashbackLobbyPrefs.localSongId(host.mode, host.nowMs)
            ?: return Decision(
                action = "none",
                volume = volume,
                fadeInMs = fadeInMs,
                fadeOutMs = fadeOutMs,
            )
        val song =
            catalog.songs[songId]
                ?: if (songId == "winter") catalog.songs["christmas"] else null
        val tracks = song?.tracks.orEmpty().filter { it.startsWith("http") }
        return Decision(
            action = "play",
            song = songId,
            tracks = tracks,
            loop = song?.loop ?: true,
            shuffle = song?.shuffle ?: false,
            volume = volume,
            fadeInMs = fadeInMs,
            fadeOutMs = fadeOutMs,
        )
    }

    /** Legacy JSON fixture path used by unit tests. */
    fun evaluate(playlistJson: String, host: HostState): Decision =
        evaluate(catalogFromJson(playlistJson), host)

    fun catalogFromJson(playlistJson: String): Catalog {
        val pl = JSONObject(playlistJson)
        val volume = pl.optDouble("volume", 0.25).toFloat()
        val fadeInMs = pl.optInt("fadeInMs", 1200)
        val fadeOutMs = pl.optInt("fadeOutMs", 800)
        val songsObj = pl.optJSONObject("songs")
        val songs = mutableMapOf<String, Song>()
        if (songsObj != null) {
            val keys = songsObj.keys()
            while (keys.hasNext()) {
                val id = keys.next()
                val song = songsObj.optJSONObject(id) ?: continue
                val tracks = mutableListOf<String>()
                val arr = song.optJSONArray("tracks")
                if (arr != null) {
                    for (t in 0 until arr.length()) {
                        val u = arr.optString(t).trim()
                        if (u.startsWith("http")) tracks.add(u)
                    }
                }
                val normalizedId = if (id == "christmas") "winter" else id
                songs[normalizedId] = Song(
                    id = normalizedId,
                    tracks = tracks,
                    loop = song.optBoolean("loop", true),
                    shuffle = song.optBoolean("shuffle", false),
                )
            }
        }
        return Catalog(
            songs = songs,
            volume = volume,
            fadeInMs = fadeInMs,
            fadeOutMs = fadeOutMs,
        )
    }

    fun shuffle(tracks: List<String>, seed: Long = System.currentTimeMillis()): List<String> {
        val a = tracks.toMutableList()
        var s = seed
        for (i in a.lastIndex downTo 1) {
            s = (s * 1664525L + 1013904223L) and 0xffffffffL
            val j = (s % (i + 1)).toInt()
            val tmp = a[i]
            a[i] = a[j]
            a[j] = tmp
        }
        return a
    }

    /**
     * Load the shared clevos-music lobby M3U (and nested album lists).
     * [origin] is ignored for music SoT; kept for call-site compatibility.
     */
    @Suppress("UNUSED_PARAMETER")
    fun fetchPlaylist(origin: String): String? = fetchText(LOBBY_M3U_URL)

    @Suppress("UNUSED_PARAMETER")
    fun fetchCatalog(origin: String = ""): Catalog? {
        val lobbyText = fetchText(LOBBY_M3U_URL) ?: return null
        return catalogFromLobbyM3u(lobbyText) { url -> fetchText(url) }
    }

    fun catalogFromLobbyM3u(
        lobbyText: String,
        fetchChild: (String) -> String?,
    ): Catalog {
        val lobby = parseM3u(lobbyText)
        val songs = mutableMapOf<String, Song>()
        for (entry in lobby.entries) {
            val songId = songIdForLobbyTitle(entry.title) ?: continue
            if (!entry.isPlaylist && !entry.url.contains(".m3u", ignoreCase = true)) {
                // Flat track on master — unusual; skip SomaFM streams here.
                continue
            }
            val childText = fetchChild(entry.url) ?: continue
            val child = parseM3u(childText)
            val tracks = child.entries
                .filter { !it.isPlaylist && it.url.startsWith("http") }
                .filter { !it.url.contains("somafm.com", ignoreCase = true) }
                .map { it.url }
            if (tracks.isEmpty()) continue
            songs[songId] = Song(
                id = songId,
                tracks = tracks,
                loop = true,
                shuffle = child.random || lobby.random,
            )
        }
        return Catalog(songs = songs)
    }

    internal fun parseM3u(text: String): ParsedM3u {
        var random = false
        var pendingTitle = ""
        var pendingPlaylist = false
        val entries = mutableListOf<M3uEntry>()
        for (raw in text.lineSequence()) {
            val line = raw.trim()
            if (line.isEmpty()) continue
            when {
                line.equals("#EXTM3U", ignoreCase = true) -> Unit
                line.equals("#EXT-RANDOM", ignoreCase = true) -> random = true
                line.startsWith("#EXTINF:", ignoreCase = true) -> {
                    pendingTitle = extinfTitle(line)
                    pendingPlaylist =
                        line.contains("type=\"playlist\"", ignoreCase = true) ||
                            line.contains("type='playlist'", ignoreCase = true)
                }
                line.startsWith("#") -> Unit
                else -> {
                    val url = line
                    val isPl =
                        pendingPlaylist ||
                            url.contains(".m3u", ignoreCase = true) ||
                            url.contains(".m3u8", ignoreCase = true)
                    entries.add(M3uEntry(pendingTitle, url, isPl))
                    pendingTitle = ""
                    pendingPlaylist = false
                }
            }
        }
        return ParsedM3u(random = random, entries = entries)
    }

    private fun extinfTitle(line: String): String {
        val comma = line.indexOf(',')
        if (comma < 0) return ""
        return line.substring(comma + 1).trim()
    }

    private fun songIdForLobbyTitle(title: String): String? {
        val t = title.trim().lowercase()
        return when {
            t.contains("public domain") || t.contains("classical") -> "publicDomain"
            t.contains("christmas") || t.contains("winter") -> "winter"
            t.contains("somafm") -> null
            else -> null
        }
    }

    private fun fetchText(url: String): String? {
        return try {
            val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = 12_000
                readTimeout = 20_000
                requestMethod = "GET"
                setRequestProperty("Accept", "audio/x-mpegurl, application/vnd.apple.mpegurl, text/plain, */*")
            }
            conn.inputStream.bufferedReader().use { it.readText() }
        } catch (_: Exception) {
            null
        }
    }
}
