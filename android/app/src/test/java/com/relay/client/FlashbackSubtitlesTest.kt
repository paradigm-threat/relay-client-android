package com.relay.client

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FlashbackSubtitlesTest {
    @Test
    fun detectsEnhancedLabels() {
        assertTrue(FlashbackSubtitles.isEnhancedLabel("Enhanced / Citations"))
        assertTrue(FlashbackSubtitles.isEnhancedLabel("english citations"))
        assertFalse(FlashbackSubtitles.isEnhancedLabel("English (default)"))
    }

    @Test
    fun prefersFirstOrDefaultWhenNotEnhanced() {
        val labels = listOf("English (default)", "Enhanced / Citations")
        assertEquals(0, FlashbackSubtitles.preferredIndex(labels, preferEnhanced = false))
        assertEquals(
            0,
            FlashbackSubtitles.preferredIndex(listOf("English", "French"), preferEnhanced = false),
        )
    }

    @Test
    fun prefersEnhancedWhenRequested() {
        val labels = listOf("English (default)", "Enhanced / Citations")
        assertEquals(1, FlashbackSubtitles.preferredIndex(labels, preferEnhanced = true))
        assertEquals(
            0,
            FlashbackSubtitles.preferredIndex(
                listOf("English (default)"),
                preferEnhanced = true,
            ),
        )
    }

    @Test
    fun doesNotAutoPickEnhancedOnly() {
        assertEquals(
            -1,
            FlashbackSubtitles.preferredIndex(
                listOf("Enhanced / Citations"),
                preferEnhanced = false,
            ),
        )
        assertEquals(
            0,
            FlashbackSubtitles.preferredIndex(
                listOf("Enhanced / Citations"),
                preferEnhanced = true,
            ),
        )
    }

    @Test
    fun mkvKeepsOnlyEnhancedSidecars() {
        assertTrue(FlashbackSubtitles.looksLikeMatroska("https://cdn/x.mkv"))
        assertFalse(FlashbackSubtitles.looksLikeMatroska("https://cdn/x.mp4"))
        assertTrue(
            FlashbackSubtitles.keepSidecarForSrc(
                "master.mkv",
                "Enhanced / Citations",
                "subs/x.enhanced.vtt",
            ),
        )
        assertFalse(
            FlashbackSubtitles.keepSidecarForSrc(
                "master.mkv",
                "English (default)",
                "subs/x.vtt",
            ),
        )
        assertTrue(
            FlashbackSubtitles.keepSidecarForSrc(
                "ladder.mp4",
                "English (default)",
                "subs/x.vtt",
            ),
        )
        assertEquals(
            listOf("Enhanced / Citations"),
            FlashbackSubtitles.filterSidecarLabelsForSrc(
                "a.mkv",
                listOf("English (default)", "Enhanced / Citations"),
            ),
        )
    }
}
