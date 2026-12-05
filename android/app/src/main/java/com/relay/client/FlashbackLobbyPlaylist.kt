package com.relay.client

import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * flashback-logical-playlist/v1 track loader for the APK.
 *
 * The website still uses calendar season in LobbyPlaylist.js. The APK ignores
 * those `when` season rules and plays the song named by [FlashbackLobbyPrefs]
 * (Classical or Winter), or fades out when music is off or the theater is open.
 */
object FlashbackLobbyPlaylist {
    const val FORMAT = "flashback-logical-playlist/v1"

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

    fun evaluate(playlistJson: String, host: HostState): Decision {
        val pl = JSONObject(playlistJson)
        val volume = pl.optDouble("volume", 0.25).toFloat()
        val fadeInMs = pl.optInt("fadeInMs", 1200)
        val fadeOutMs = pl.optInt("fadeOutMs", 800)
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
        val songs = pl.optJSONObject("songs")
        val song =
            songs?.optJSONObject(songId)
                ?: if (songId == "winter") songs?.optJSONObject("christmas") else null
        val tracks = mutableListOf<String>()
        val arr = song?.optJSONArray("tracks")
        if (arr != null) {
            for (t in 0 until arr.length()) {
                val u = arr.optString(t).trim()
                if (u.startsWith("http")) tracks.add(u)
            }
        }
        return Decision(
            action = "play",
            song = songId,
            tracks = tracks,
            loop = song?.optBoolean("loop", true) ?: true,
            shuffle = song?.optBoolean("shuffle", false) ?: false,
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

    fun fetchPlaylist(origin: String): String? {
        val base = origin.trimEnd('/')
        return try {
            val url = URL("$base/hooks/client/lobby/lobby.playlist.json")
            val conn = (url.openConnection() as HttpURLConnection).apply {
                connectTimeout = 12_000
                readTimeout = 20_000
                requestMethod = "GET"
                setRequestProperty("Accept", "application/json")
            }
            conn.inputStream.bufferedReader().use { it.readText() }
        } catch (_: Exception) {
            null
        }
    }
}
