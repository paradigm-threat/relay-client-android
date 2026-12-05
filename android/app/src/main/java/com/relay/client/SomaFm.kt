package com.relay.client

import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * Public SomaFM directory. [channels.json](https://somafm.com/channels.json) lists
 * stations; each `mp3` playlist is a PLS of direct Icecast URLs (HTTPS).
 * Now-playing text is `https://somafm.com/songs/{id}.json`.
 */
object SomaFm {
    const val CHANNELS_URL = "https://somafm.com/channels.json"
    const val DEFAULT_STATION = "deepspaceone"
    private const val UA = "Flashback/1.0 (Android; lobby radio)"

    data class Station(
        val id: String,
        val title: String,
        val description: String,
        val plsUrl: String,
    )

    @Volatile
    private var cached: List<Station>? = null

    fun parseChannels(json: String): List<Station> {
        val arr = JSONObject(json).optJSONArray("channels") ?: return emptyList()
        val out = ArrayList<Station>(arr.length())
        for (i in 0 until arr.length()) {
            val c = arr.optJSONObject(i) ?: continue
            val id = c.optString("id").trim()
            val title = c.optString("title").trim()
            if (id.isEmpty() || title.isEmpty()) continue
            val pls = pickMp3Playlist(c) ?: continue
            out.add(
                Station(
                    id = id,
                    title = title,
                    description = c.optString("description").trim(),
                    plsUrl = pls,
                ),
            )
        }
        return out.sortedBy { it.title.lowercase() }
    }

    /** Highest-quality HTTPS MP3 playlist, if the channel publishes one. */
    fun pickMp3Playlist(channel: JSONObject): String? {
        val playlists = channel.optJSONArray("playlists") ?: return null
        var best: String? = null
        var bestRank = Int.MAX_VALUE
        for (i in 0 until playlists.length()) {
            val p = playlists.optJSONObject(i) ?: continue
            if (!p.optString("format").equals("mp3", ignoreCase = true)) continue
            val url = p.optString("url").trim()
            if (!url.startsWith("https://")) continue
            val rank = when (p.optString("quality").lowercase()) {
                "highest" -> 0
                "high" -> 1
                "low" -> 2
                else -> 3
            }
            if (rank < bestRank) {
                bestRank = rank
                best = url
            }
        }
        return best
    }

    /** PLS `FileN=` entries, ordered by N. HTTPS only (cleartext is blocked). */
    fun parsePls(text: String): List<String> {
        val found = mutableListOf<Pair<Int, String>>()
        for (raw in text.split('\n')) {
            val line = raw.trim().trimEnd('\r')
            val eq = line.indexOf('=')
            if (eq <= 0) continue
            val key = line.substring(0, eq).trim()
            val value = line.substring(eq + 1).trim()
            if (!key.startsWith("File", ignoreCase = true)) continue
            val n = key.drop(4).toIntOrNull() ?: continue
            if (value.startsWith("https://")) found.add(n to value)
        }
        return found.sortedBy { it.first }.map { it.second }
    }

    /** First song in the recent-songs JSON, as `Artist — Title`. */
    fun parseNowPlaying(json: String): String? {
        val songs = JSONObject(json).optJSONArray("songs") ?: return null
        if (songs.length() == 0) return null
        val song = songs.optJSONObject(0) ?: return null
        val title = song.optString("title").trim()
        if (title.isEmpty()) return null
        val artist = song.optString("artist").trim()
        return if (artist.isEmpty()) title else "$artist — $title"
    }

    fun fetchChannels(): List<Station>? {
        val body = httpGet(CHANNELS_URL) ?: return cached
        val parsed = parseChannels(body)
        if (parsed.isEmpty()) return cached
        cached = parsed
        return parsed
    }

    /**
     * Direct Icecast mirrors for [stationId]. Uses the directory playlist when
     * the channel is listed; otherwise `https://api.somafm.com/{id}.pls`.
     */
    fun resolveMirrors(stationId: String): List<String> {
        val id = FlashbackLobbyPrefs.normalizeStation(stationId)
        var channels = cached
        var pls = channels?.firstOrNull { it.id == id }?.plsUrl
        if (pls == null) {
            channels = fetchChannels()
            pls = channels?.firstOrNull { it.id == id }?.plsUrl
        }
        val plsUrl = pls ?: "https://api.somafm.com/$id.pls"
        val body = httpGet(plsUrl) ?: return emptyList()
        return parsePls(body)
    }

    fun fetchNowPlaying(stationId: String): String? {
        val id = FlashbackLobbyPrefs.normalizeStation(stationId)
        val body = httpGet("https://somafm.com/songs/$id.json") ?: return null
        return try {
            parseNowPlaying(body)
        } catch (_: Exception) {
            null
        }
    }

    private fun httpGet(url: String): String? {
        return try {
            val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = 12_000
                readTimeout = 20_000
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", UA)
                setRequestProperty("Accept", "*/*")
            }
            try {
                if (conn.responseCode !in 200..299) return null
                conn.inputStream.bufferedReader().use { it.readText() }
            } finally {
                conn.disconnect()
            }
        } catch (_: Exception) {
            null
        }
    }
}
