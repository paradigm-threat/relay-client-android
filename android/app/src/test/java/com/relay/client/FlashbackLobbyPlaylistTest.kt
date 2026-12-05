package com.relay.client

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar

class FlashbackLobbyPlaylistTest {
    private val sample = """
        {
          "format": "flashback-logical-playlist/v1",
          "state": {
            "season": {
              "source": "calendar",
              "winter": { "start": "10-15", "end": "01-02" }
            },
            "theater": { "source": "host" },
            "enabled": { "source": "host" }
          },
          "defaultSong": "publicDomain",
          "when": [
            { "if": "!enabled || theater", "do": "fadeOut", "ms": 800 },
            {
              "if": "enabled && !theater && season == winter",
              "do": "play",
              "song": "winter"
            },
            { "if": "enabled && !theater", "do": "play", "song": "publicDomain" }
          ],
          "songs": {
            "publicDomain": {
              "loop": true,
              "shuffle": true,
              "tracks": [
                "https://example.com/a.mp3",
                "https://example.com/b.mp3"
              ]
            },
            "winter": {
              "loop": true,
              "shuffle": true,
              "tracks": ["https://example.com/winter.mp3"]
            }
          },
          "volume": 0.25,
          "fadeInMs": 1200,
          "fadeOutMs": 800
        }
    """.trimIndent()

    private fun ms(year: Int, month1: Int, day: Int): Long {
        val cal = Calendar.getInstance()
        cal.clear()
        cal.set(year, month1 - 1, day, 12, 0, 0)
        return cal.timeInMillis
    }

    @Test
    fun evaluate_fadeOutWhenOffOrTheater() {
        val off = FlashbackLobbyPlaylist.evaluate(
            sample,
            FlashbackLobbyPlaylist.HostState(
                mode = FlashbackLobbyPrefs.MODE_OFF,
                theater = false,
                nowMs = ms(2026, 6, 1),
            ),
        )
        assertEquals("fadeOut", off.action)
        assertEquals(800, off.fadeOutMs)

        val theater = FlashbackLobbyPlaylist.evaluate(
            sample,
            FlashbackLobbyPlaylist.HostState(
                mode = FlashbackLobbyPrefs.MODE_DEFAULT,
                theater = true,
                nowMs = ms(2026, 6, 1),
            ),
        )
        assertEquals("fadeOut", theater.action)
    }

    @Test
    fun evaluate_classicalIgnoresDecember() {
        val dec = FlashbackLobbyPlaylist.evaluate(
            sample,
            FlashbackLobbyPlaylist.HostState(
                mode = FlashbackLobbyPrefs.MODE_ALL_YEAR,
                theater = false,
                nowMs = ms(2026, 12, 20),
            ),
        )
        assertEquals("play", dec.action)
        assertEquals("publicDomain", dec.song)
        assertEquals(2, dec.tracks.size)
        assertTrue(dec.shuffle)
        assertEquals(0.25f, dec.volume, 0.001f)
    }

    @Test
    fun evaluate_allYearForcesPublicDomainInWinterWindow() {
        val dec = FlashbackLobbyPlaylist.evaluate(
            sample,
            FlashbackLobbyPlaylist.HostState(
                mode = FlashbackLobbyPrefs.MODE_ALL_YEAR,
                theater = false,
                nowMs = ms(2026, 12, 20),
            ),
        )
        assertEquals("play", dec.action)
        assertEquals("publicDomain", dec.song)
    }

    @Test
    fun evaluate_winterForcesWinterMidYear() {
        val dec = FlashbackLobbyPlaylist.evaluate(
            sample,
            FlashbackLobbyPlaylist.HostState(
                mode = FlashbackLobbyPrefs.MODE_WINTER,
                theater = false,
                nowMs = ms(2026, 6, 15),
            ),
        )
        assertEquals("play", dec.action)
        assertEquals("winter", dec.song)
    }

    @Test
    fun evaluate_legacyChristmasJsonStillWorks() {
        val legacy = """
            {
              "state": { "season": { "christmas": { "start": "11-15", "end": "01-02" } } },
              "when": [
                { "if": "!enabled || theater", "do": "fadeOut", "ms": 800 },
                {
                  "if": "enabled && !theater && season == christmas",
                  "do": "play",
                  "song": "christmas"
                },
                { "if": "enabled && !theater", "do": "play", "song": "publicDomain" }
              ],
              "songs": {
                "publicDomain": { "tracks": ["https://example.com/a.mp3"] },
                "christmas": { "tracks": ["https://example.com/xmas.mp3"] }
              }
            }
        """.trimIndent()
        val dec = FlashbackLobbyPlaylist.evaluate(
            legacy,
            FlashbackLobbyPlaylist.HostState(
                mode = FlashbackLobbyPrefs.MODE_WINTER,
                theater = false,
                nowMs = ms(2026, 6, 1),
            ),
        )
        assertEquals("play", dec.action)
        assertEquals("winter", dec.song)
        assertEquals(listOf("https://example.com/xmas.mp3"), dec.tracks)
    }

    @Test
    fun defaultRoll_isStableAndSkipsChristmasOutsideNovThroughFeb() {
        val juneDay = ms(2026, 6, 15)
        val morning = Calendar.getInstance().apply {
            timeInMillis = juneDay
            set(Calendar.HOUR_OF_DAY, 1)
        }.timeInMillis
        val evening = Calendar.getInstance().apply {
            timeInMillis = juneDay
            set(Calendar.HOUR_OF_DAY, 22)
        }.timeInMillis
        assertEquals(
            FlashbackLobbyPrefs.resolve(FlashbackLobbyPrefs.MODE_DEFAULT, morning),
            FlashbackLobbyPrefs.resolve(FlashbackLobbyPrefs.MODE_DEFAULT, evening),
        )
        assertFalse(FlashbackLobbyPrefs.christmasWindow(ms(2026, 3, 1)))
        assertFalse(FlashbackLobbyPrefs.christmasWindow(ms(2026, 10, 31)))
        assertTrue(FlashbackLobbyPrefs.christmasWindow(ms(2026, 11, 1)))
        assertTrue(FlashbackLobbyPrefs.christmasWindow(ms(2026, 2, 28)))
        for (day in 1..30) {
            val picked = FlashbackLobbyPrefs.resolve(
                FlashbackLobbyPrefs.MODE_DEFAULT,
                ms(2026, 6, day),
            )!!
            assertFalse(picked.christmas)
            assertFalse(picked.id == FlashbackLobbyPrefs.MODE_WINTER)
            assertFalse(picked.id == FlashbackLobbyPrefs.MODE_CHRISTMAS_LOUNGE)
        }
        val junePool = FlashbackLobbyPrefs.defaultPool(juneDay).map { it.id }
        assertTrue(junePool.contains(FlashbackLobbyPrefs.MODE_GROOVE_SALAD))
        assertTrue(junePool.contains(FlashbackLobbyPrefs.MODE_GROOVE_SALAD_2))
        assertTrue(junePool.contains(FlashbackLobbyPrefs.MODE_GROOVE_SALAD_CLASSIC))
        val december = (1..31).map { day ->
            FlashbackLobbyPrefs.resolve(
                FlashbackLobbyPrefs.MODE_DEFAULT,
                ms(2026, 12, day),
            )!!.id
        }
        assertTrue(
            december.any {
                it == FlashbackLobbyPrefs.MODE_WINTER ||
                    it == FlashbackLobbyPrefs.MODE_CHRISTMAS_LOUNGE
            },
        )
        assertEquals(
            FlashbackLobbyPrefs.MODE_WINTER,
            FlashbackLobbyPrefs.resolve(FlashbackLobbyPrefs.MODE_WINTER, juneDay)?.id,
        )
        assertEquals(
            FlashbackLobbyPrefs.MODE_CHRISTMAS_LOUNGE,
            FlashbackLobbyPrefs.resolve(
                FlashbackLobbyPrefs.MODE_CHRISTMAS_LOUNGE,
                juneDay,
            )?.id,
        )
    }

    @Test
    fun evaluate_skipsNonHttpTracks() {
        val json = """
            {
              "when": [
                { "if": "enabled && !theater", "do": "play", "song": "publicDomain" }
              ],
              "songs": {
                "publicDomain": {
                  "tracks": ["not-a-url", "https://ok.example/a.mp3", "ftp://bad"]
                }
              }
            }
        """.trimIndent()
        val dec = FlashbackLobbyPlaylist.evaluate(
            json,
            FlashbackLobbyPlaylist.HostState(
                mode = FlashbackLobbyPrefs.MODE_ALL_YEAR,
                theater = false,
            ),
        )
        assertEquals(listOf("https://ok.example/a.mp3"), dec.tracks)
    }

    @Test
    fun shuffle_deterministicAndPreservesMembership() {
        val tracks = listOf("a", "b", "c", "d", "e")
        val a = FlashbackLobbyPlaylist.shuffle(tracks, seed = 42L)
        val b = FlashbackLobbyPlaylist.shuffle(tracks, seed = 42L)
        assertEquals(a, b)
        assertNotEquals(tracks, a)
        assertEquals(tracks.sorted(), a.sorted())
        assertFalse(a === tracks)
    }
}
