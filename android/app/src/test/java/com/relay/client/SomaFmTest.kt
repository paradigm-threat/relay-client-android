package com.relay.client

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SomaFmTest {
    private val channelsJson = """
        {
          "channels": [
            {
              "id": "groovesalad",
              "title": "Groove Salad",
              "description": "A nicely chilled plate of ambient/downtempo beats and grooves.",
              "playlists": [
                {"url": "https://api.somafm.com/groovesalad.pls", "format": "mp3", "quality": "highest"},
                {"url": "https://api.somafm.com/groovesalad130.pls", "format": "aac", "quality": "highest"}
              ]
            },
            {
              "id": "deepspaceone",
              "title": "Deep Space One",
              "description": "Deep ambient electronic.",
              "playlists": [
                {"url": "http://api.somafm.com/insecure.pls", "format": "mp3", "quality": "highest"},
                {"url": "https://api.somafm.com/deepspaceone32.pls", "format": "mp3", "quality": "low"},
                {"url": "https://api.somafm.com/deepspaceone.pls", "format": "mp3", "quality": "highest"}
              ]
            },
            {
              "id": "aaconly",
              "title": "AAC Only",
              "description": "no mp3",
              "playlists": [
                {"url": "https://api.somafm.com/aaconly.pls", "format": "aac", "quality": "highest"}
              ]
            }
          ]
        }
    """.trimIndent()

    @Test
    fun parseChannels_prefersHttpsMp3AndSortsByTitle() {
        val stations = SomaFm.parseChannels(channelsJson)
        assertEquals(listOf("deepspaceone", "groovesalad"), stations.map { it.id })
        assertEquals("https://api.somafm.com/deepspaceone.pls", stations[0].plsUrl)
        assertEquals("Deep Space One", stations[0].title)
    }

    @Test
    fun pickMp3Playlist_ignoresAacAndCleartext() {
        val channel = JSONObject(channelsJson)
            .getJSONArray("channels")
            .getJSONObject(1)
        assertEquals(
            "https://api.somafm.com/deepspaceone.pls",
            SomaFm.pickMp3Playlist(channel),
        )
    }

    @Test
    fun parsePls_ordersFileEntriesAndDropsCleartext() {
        val pls = """
            [playlist]
            numberofentries=3
            File2=https://ice2.somafm.com/deepspaceone-128-mp3
            File1=https://ice6.somafm.com/deepspaceone-128-mp3
            File3=http://ice1.somafm.com/deepspaceone-128-mp3
            Title1=SomaFM
        """.trimIndent()
        assertEquals(
            listOf(
                "https://ice6.somafm.com/deepspaceone-128-mp3",
                "https://ice2.somafm.com/deepspaceone-128-mp3",
            ),
            SomaFm.parsePls(pls),
        )
    }

    @Test
    fun parseNowPlaying_joinsArtistAndTitle() {
        val json = """
            {"id":"deepspaceone","songs":[{"title":"Zero","artist":"Loscil"}]}
        """.trimIndent()
        assertEquals("Loscil — Zero", SomaFm.parseNowPlaying(json))
        assertNull(SomaFm.parseNowPlaying("""{"songs":[]}"""))
        assertEquals(
            "Untitled",
            SomaFm.parseNowPlaying("""{"songs":[{"title":"Untitled","artist":""}]}"""),
        )
    }

    @Test
    fun normalizeStation_defaultsBlankAndJunk() {
        assertEquals("deepspaceone", FlashbackLobbyPrefs.normalizeStation(null))
        assertEquals("deepspaceone", FlashbackLobbyPrefs.normalizeStation("  "))
        assertEquals("deepspaceone", FlashbackLobbyPrefs.normalizeStation("../etc"))
        assertEquals("dronezone", FlashbackLobbyPrefs.normalizeStation(" DroneZone "))
    }

    @Test
    fun playlistMode_mapsLegacySomaToDefault() {
        assertEquals(FlashbackLobbyPrefs.MODE_DEFAULT, FlashbackLobbyPrefs.normalize("somafm"))
        assertEquals(FlashbackLobbyPrefs.MODE_DEFAULT, FlashbackLobbyPrefs.normalize("radio"))
        assertEquals(FlashbackLobbyPrefs.MODE_DEFAULT, FlashbackLobbyPrefs.normalize("auto"))
        assertEquals("Default", FlashbackLobbyPrefs.playlistLabel("soma"))
        assertEquals("Classical", FlashbackLobbyPrefs.playlistLabel("allYear"))
        assertEquals("Deep Space One", FlashbackLobbyPrefs.playlistLabel("deepspaceone"))
        assertEquals("Christmas Lounge", FlashbackLobbyPrefs.playlistLabel("christmas"))
        assertEquals("Groove Salad", FlashbackLobbyPrefs.playlistLabel("groove salad"))
        assertEquals("Groove Salad 2", FlashbackLobbyPrefs.playlistLabel("groovesalad2"))
        assertEquals("Groove Salad Classic", FlashbackLobbyPrefs.playlistLabel("gsclassic"))
    }
}
