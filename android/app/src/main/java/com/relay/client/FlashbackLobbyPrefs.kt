package com.relay.client

import android.content.Context
import java.util.Calendar

/**
 * Lobby music choice for the APK drawer.
 *
 * **default** hashes the local calendar date into a pool. The pool is Classical,
 * Deep Space One, Secret Agent, Illinois Street Lounge, and the three Groove
 * Salad stations all year. November through February also include Winter and
 * Christmas Lounge. An explicit menu choice ignores that roll until the user
 * selects Default again.
 *
 * Stored id `allYear` is the classical public-domain playlist (menu label
 * Classical). `winter` is the local carol playlist. SomaFM ids are the station.
 *
 * Volume is `fb-lobby-volume` (0–1). Default **0.25**.
 * Legacy `auto` / `somafm` and the boolean `fb-lobby-music-enabled` migrate to
 * default (on) or off.
 */
object FlashbackLobbyPrefs {
    private const val PREFS = "flashback-lobby"
    const val KEY_MODE = "fb-lobby-music-mode"
    const val KEY_VOLUME = "fb-lobby-volume"
    /** Legacy boolean; read only for migration. */
    const val KEY_ENABLED = "fb-lobby-music-enabled"

    const val MODE_OFF = "off"
    const val MODE_DEFAULT = "default"
    const val MODE_ALL_YEAR = "allYear"
    const val MODE_WINTER = "winter"
    const val MODE_DEEP_SPACE = "deepspaceone"
    const val MODE_SECRET_AGENT = "secretagent"
    const val MODE_CHRISTMAS_LOUNGE = "christmas"
    const val MODE_ILL_STREET = "illstreet"
    const val MODE_GROOVE_SALAD = "groovesalad"
    const val MODE_GROOVE_SALAD_2 = "groovesalad2"
    const val MODE_GROOVE_SALAD_CLASSIC = "gsclassic"

    enum class Kind { LOCAL, RADIO }

    data class Source(
        val id: String,
        val label: String,
        val kind: Kind,
        /** Song key in lobby.playlist.json when [kind] is [Kind.LOCAL]. */
        val songId: String? = null,
        /** In the Default pool only during November–February. */
        val christmas: Boolean = false,
    )

    val CLASSICAL = Source(MODE_ALL_YEAR, "Classical", Kind.LOCAL, songId = "publicDomain")
    val WINTER = Source(
        MODE_WINTER,
        "Winter",
        Kind.LOCAL,
        songId = "winter",
        christmas = true,
    )
    val DEEP_SPACE = Source(MODE_DEEP_SPACE, "Deep Space One", Kind.RADIO)
    val SECRET_AGENT = Source(MODE_SECRET_AGENT, "Secret Agent", Kind.RADIO)
    val CHRISTMAS_LOUNGE = Source(
        MODE_CHRISTMAS_LOUNGE,
        "Christmas Lounge",
        Kind.RADIO,
        christmas = true,
    )
    val ILLINOIS = Source(MODE_ILL_STREET, "Illinois Street Lounge", Kind.RADIO)
    val GROOVE_SALAD = Source(MODE_GROOVE_SALAD, "Groove Salad", Kind.RADIO)
    val GROOVE_SALAD_2 = Source(MODE_GROOVE_SALAD_2, "Groove Salad 2", Kind.RADIO)
    val GROOVE_SALAD_CLASSIC = Source(
        MODE_GROOVE_SALAD_CLASSIC,
        "Groove Salad Classic",
        Kind.RADIO,
    )

    private val SOURCES = listOf(
        CLASSICAL,
        WINTER,
        DEEP_SPACE,
        SECRET_AGENT,
        CHRISTMAS_LOUNGE,
        ILLINOIS,
        GROOVE_SALAD,
        GROOVE_SALAD_2,
        GROOVE_SALAD_CLASSIC,
    )

    /** Year-round Default pool, in hash order. */
    private val YEAR_ROUND = listOf(
        CLASSICAL,
        DEEP_SPACE,
        SECRET_AGENT,
        ILLINOIS,
        GROOVE_SALAD,
        GROOVE_SALAD_2,
        GROOVE_SALAD_CLASSIC,
    )

    /** Extra Default entries for November–February, after [YEAR_ROUND]. */
    private val CHRISTMAS_SOURCES = listOf(WINTER, CHRISTMAS_LOUNGE)

    private val CYCLE = listOf(
        MODE_OFF,
        MODE_DEFAULT,
        MODE_ALL_YEAR,
        MODE_WINTER,
        MODE_DEEP_SPACE,
        MODE_SECRET_AGENT,
        MODE_CHRISTMAS_LOUNGE,
        MODE_ILL_STREET,
        MODE_GROOVE_SALAD,
        MODE_GROOVE_SALAD_2,
        MODE_GROOVE_SALAD_CLASSIC,
    )

    /** APK default: day-seeded pool. */
    const val DEFAULT_MODE = MODE_DEFAULT

    /** Playback gain when the user has not chosen a volume. */
    const val DEFAULT_VOLUME = 0.25f

    val PLAYLISTS = CYCLE

    fun mode(context: Context): String {
        val p = prefs(context)
        val stored = p.getString(KEY_MODE, null)
        if (!stored.isNullOrBlank()) return normalize(stored)
        if (p.contains(KEY_ENABLED)) {
            val legacy = if (p.getBoolean(KEY_ENABLED, true)) MODE_DEFAULT else MODE_OFF
            setMode(context, legacy)
            return legacy
        }
        return DEFAULT_MODE
    }

    fun setMode(context: Context, mode: String) {
        prefs(context).edit()
            .putString(KEY_MODE, normalize(mode))
            .apply()
    }

    fun cycle(context: Context): String {
        val cur = mode(context)
        val idx = CYCLE.indexOf(cur).let { if (it < 0) 0 else it }
        val next = CYCLE[(idx + 1) % CYCLE.size]
        setMode(context, next)
        return next
    }

    fun isEnabled(mode: String = MODE_OFF): Boolean = normalize(mode) != MODE_OFF

    fun isEnabled(context: Context): Boolean = isEnabled(mode(context))

    fun volume(context: Context): Float {
        val p = prefs(context)
        if (!p.contains(KEY_VOLUME)) return DEFAULT_VOLUME
        return clampVolume(p.getFloat(KEY_VOLUME, DEFAULT_VOLUME))
    }

    fun setVolume(context: Context, volume: Float) {
        prefs(context).edit()
            .putFloat(KEY_VOLUME, clampVolume(volume))
            .apply()
    }

    fun clampVolume(volume: Float): Float = volume.coerceIn(0f, 1f)

    /** SomaFM channel id. Blank or junk falls back to Deep Space One. */
    fun normalizeStation(id: String?): String {
        val t = id?.trim()?.lowercase().orEmpty()
        if (t.isEmpty() || !t.matches(Regex("[a-z0-9]+"))) return SomaFm.DEFAULT_STATION
        return t
    }

    fun playlistLabel(mode: String): String =
        when (val m = normalize(mode)) {
            MODE_OFF -> "Off"
            MODE_DEFAULT -> "Default"
            else -> SOURCES.firstOrNull { it.id == m }?.label ?: "Default"
        }

    fun label(mode: String): String = "Music: ${playlistLabel(mode).lowercase()}"

    fun normalize(mode: String): String =
        when (mode.trim()) {
            MODE_OFF, "0", "false" -> MODE_OFF
            MODE_DEFAULT, "auto", "on", "true", "1", "somafm", "soma", "radio" -> MODE_DEFAULT
            MODE_ALL_YEAR, "all", "all-year", "year", "classical" -> MODE_ALL_YEAR
            MODE_WINTER, "holiday", "xmas" -> MODE_WINTER
            MODE_DEEP_SPACE, "deep space one" -> MODE_DEEP_SPACE
            MODE_SECRET_AGENT, "secret agent" -> MODE_SECRET_AGENT
            MODE_CHRISTMAS_LOUNGE, "christmas lounge", "christmaslounge" -> MODE_CHRISTMAS_LOUNGE
            MODE_ILL_STREET, "illinois", "illinois street lounge" -> MODE_ILL_STREET
            MODE_GROOVE_SALAD, "groove salad" -> MODE_GROOVE_SALAD
            MODE_GROOVE_SALAD_2, "groove salad 2" -> MODE_GROOVE_SALAD_2
            MODE_GROOVE_SALAD_CLASSIC, "groove salad classic" -> MODE_GROOVE_SALAD_CLASSIC
            else -> DEFAULT_MODE
        }

    /** November, December, January, February. */
    fun christmasWindow(nowMs: Long): Boolean {
        val cal = Calendar.getInstance()
        cal.timeInMillis = nowMs
        return when (cal.get(Calendar.MONTH)) {
            Calendar.NOVEMBER, Calendar.DECEMBER, Calendar.JANUARY, Calendar.FEBRUARY -> true
            else -> false
        }
    }

    /** Sources Default may land on for this local date. */
    fun defaultPool(nowMs: Long): List<Source> =
        if (christmasWindow(nowMs)) YEAR_ROUND + CHRISTMAS_SOURCES else YEAR_ROUND

    /**
     * Menu choice, or the day-seeded pool entry when [mode] is [MODE_DEFAULT].
     * Null when music is off. Explicit Winter / Christmas Lounge resolve in any month.
     */
    fun resolve(mode: String, nowMs: Long = System.currentTimeMillis()): Source? {
        return when (val m = normalize(mode)) {
            MODE_OFF -> null
            MODE_DEFAULT -> {
                val options = defaultPool(nowMs)
                options[dayIndex(nowMs, options.size)]
            }
            else -> SOURCES.firstOrNull { it.id == m }
        }
    }

    /** Local playlist song id, or null when the resolved source is off or SomaFM. */
    fun localSongId(mode: String, nowMs: Long = System.currentTimeMillis()): String? {
        val source = resolve(mode, nowMs) ?: return null
        return if (source.kind == Kind.LOCAL) source.songId else null
    }

    /**
     * Stable index in `0 until size` for the local calendar date.
     * Step 17 is coprime to both pool sizes (7 year-round, 9 in Nov–Feb), so
     * consecutive days walk every source instead of skipping slots.
     */
    fun dayIndex(nowMs: Long, size: Int): Int {
        if (size <= 1) return 0
        val key = dayKey(nowMs).toLong()
        val mixed = key * 17L + 3L
        return (mixed % size).toInt()
    }

    fun dayKey(nowMs: Long): Int {
        val cal = Calendar.getInstance()
        cal.timeInMillis = nowMs
        return cal.get(Calendar.YEAR) * 10000 +
            (cal.get(Calendar.MONTH) + 1) * 100 +
            cal.get(Calendar.DAY_OF_MONTH)
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
