package com.relay.client

import android.content.Context

/**
 * Global subtitle auto-select policy for Flashback theater / Lab.
 *
 * - [autoEnable]: turn captions on when a **default English** (or embedded) text track exists
 *   (default on). Enhanced / Citations alone do not force CC on.
 * - [preferEnhanced]: if a track label looks like Enhanced / Citations, pick that
 *   instead of the first / “default” English track.
 */
class FlashbackSubtitlePrefs(context: Context) {
    private val prefs = context.applicationContext
        .getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    var autoEnable: Boolean
        get() = prefs.getBoolean(KEY_AUTO, true)
        set(value) {
            prefs.edit().putBoolean(KEY_AUTO, value).apply()
        }

    var preferEnhanced: Boolean
        get() = prefs.getBoolean(KEY_ENHANCED, false)
        set(value) {
            prefs.edit().putBoolean(KEY_ENHANCED, value).apply()
        }

    companion object {
        private const val PREFS = "flashback-subtitles"
        private const val KEY_AUTO = "autoEnable"
        private const val KEY_ENHANCED = "preferEnhanced"
    }
}

/** Pure helpers for picking among catalog / Media3 text-track labels (unit-tested). */
object FlashbackSubtitles {
    fun isEnhancedLabel(label: String): Boolean {
        val n = label.lowercase()
        return n.contains("enhanced") || n.contains("citation")
    }

    fun looksLikeMatroska(url: String?): Boolean {
        if (url.isNullOrBlank()) return false
        return url.lowercase().contains(".mkv")
    }

    /**
     * When the stream is Matroska, masters already mux English ASS/SRT — keep only
     * Enhanced / Citations sidecars (optional). Leave non-MKV lists unchanged.
     */
    fun filterSidecarLabelsForSrc(src: String?, labels: List<String>): List<String> {
        if (!looksLikeMatroska(src)) return labels
        return labels.filter { isEnhancedLabel(it) }
    }

    /** True when a catalog sidecar should stay attached for [src]. */
    fun keepSidecarForSrc(src: String?, label: String, sidecarSrc: String = ""): Boolean {
        if (!looksLikeMatroska(src)) return true
        return isEnhancedLabel(label) || isEnhancedLabel(sidecarSrc)
    }

    /**
     * Index into [labels] to auto-select, or **-1** for Off.
     * Prefer Enhanced when requested and present; else a non-enhanced “default” /
     * first English; never auto-picks Enhanced-only when [preferEnhanced] is false.
     */
    fun preferredIndex(labels: List<String>, preferEnhanced: Boolean): Int {
        if (labels.isEmpty()) return -1
        if (preferEnhanced) {
            val enh = labels.indexOfFirst { isEnhancedLabel(it) }
            if (enh >= 0) return enh
        }
        val nonEnhanced = labels.mapIndexedNotNull { i, l ->
            if (!isEnhancedLabel(l)) i to l else null
        }
        if (nonEnhanced.isEmpty()) return -1
        val def = nonEnhanced.indexOfFirst { it.second.contains("default", ignoreCase = true) }
        if (def >= 0) return nonEnhanced[def].first
        return nonEnhanced.first().first
    }
}
