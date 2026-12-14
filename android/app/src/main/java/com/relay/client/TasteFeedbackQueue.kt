package com.relay.client

import org.json.JSONArray
import org.json.JSONObject

/**
 * Local-first queue for music feedback (thumb, stars, review) on `<repo>:<id>` song refs.
 *
 * Feedback is written to the queue immediately and flushed to the gateway taste tip
 * (`clevos-music-taste`) as one `batch_feedback` call. The gateway commits at most once per user per
 * hour, so the client mirrors that rule:
 *
 *  - Nothing is sent until the user has been idle for [idleMs] (default 10 minutes).
 *  - Nothing is sent less than [minCommitIntervalMs] (default 1 hour) after the last accepted batch.
 *    `lastCommitAt` is persisted, so the guard survives restarts.
 *  - On `429 rate_limited` the retry delay from the server (`retry_after_secs`, or the Retry-After
 *    header) replaces the local guess: the queue stays intact and `lastCommitAt` is moved so the next
 *    attempt is exactly `retry_after` seconds away.
 *  - Any other failure keeps the queue and backs off [failureBackoffMs].
 *
 * The class is plain Kotlin (no Android types) so it unit-tests on the JVM. [TasteFeedbackSync] wires
 * it to SharedPreferences, HTTP and a Handler.
 */
class TasteFeedbackQueue(
    private val store: StateStore,
    private val sender: Sender,
    private val clock: () -> Long = System::currentTimeMillis,
    val idleMs: Long = 10 * 60_000L,
    val minCommitIntervalMs: Long = 60 * 60_000L,
    val failureBackoffMs: Long = 5 * 60_000L,
    val maxBatch: Int = MAX_BATCH,
) {
    /** Persists the queue state as one JSON string (SharedPreferences in the app). */
    interface StateStore {
        fun load(): String?
        fun save(json: String)
    }

    /** Sends one `batch_feedback` call. Must not throw; report failures as [SendResult.Failed]. */
    fun interface Sender {
        fun send(entries: JSONArray): SendResult
    }

    sealed class SendResult {
        data class Ok(val commit: String? = null) : SendResult()
        data class RateLimited(val retryAfterSecs: Long) : SendResult()
        data class Failed(val message: String) : SendResult()
    }

    enum class Outcome { NOTHING_PENDING, WAITING_FOR_IDLE, WAITING_FOR_INTERVAL, SENT, RATE_LIMITED, FAILED }

    /** One pending feedback edit. `null` clears a field on the server, a missing field keeps it. */
    data class Entry(val ref: String, val fields: Map<String, Any?>) {
        fun toJson(): JSONObject {
            val o = JSONObject().put("ref", ref)
            for ((k, v) in fields) o.put(k, v ?: JSONObject.NULL)
            return o
        }
    }

    private val pending = LinkedHashMap<String, MutableMap<String, Any?>>()
    private var lastActivityAt = 0L
    private var lastCommitAt = 0L
    private var notBefore = 0L

    init {
        restore()
    }

    // ---------------------------------------------------------------- edits

    /** Merge a feedback edit for [ref]. Pass [clearThumb] / [clearStars] / [clearReview] to clear a field. */
    @Synchronized
    fun setFeedback(
        ref: String,
        thumb: String? = null,
        stars: Int? = null,
        review: String? = null,
        clearThumb: Boolean = false,
        clearStars: Boolean = false,
        clearReview: Boolean = false,
    ) {
        require(REF.matches(ref)) { "bad ref $ref" }
        require(thumb == null || thumb == "up" || thumb == "down") { "thumb must be up or down" }
        require(stars == null || stars in 1..5) { "stars must be 1-5" }
        require(review == null || review.length <= MAX_REVIEW_CHARS) { "review is limited to $MAX_REVIEW_CHARS chars" }
        val f = pending.getOrPut(ref) { LinkedHashMap() }
        if (clearThumb) f["thumb"] = null else if (thumb != null) f["thumb"] = thumb
        if (clearStars) f["stars"] = null else if (stars != null) f["stars"] = stars
        if (clearReview) f["review"] = null else if (review != null) f["review"] = review
        lastActivityAt = clock()
        persist()
    }

    /** The unsent edit for [ref], so the UI can show it before it is committed. */
    @Synchronized
    fun pendingFor(ref: String): Map<String, Any?>? = pending[ref]?.toMap()

    @Synchronized
    fun pendingCount(): Int = pending.size

    @Synchronized
    fun lastCommitAt(): Long = lastCommitAt

    /** Call when the user is active in the app without editing feedback (resets the idle timer). */
    @Synchronized
    fun touch() {
        if (pending.isNotEmpty()) {
            lastActivityAt = clock()
            persist()
        }
    }

    // ---------------------------------------------------------------- scheduling

    /** Earliest time a flush may run, or null when nothing is pending. */
    @Synchronized
    fun nextDueAt(): Long? {
        if (pending.isEmpty()) return null
        return maxOf(lastActivityAt + idleMs, lastCommitAt + minCommitIntervalMs, notBefore)
    }

    /** Try to flush. Cheap to call often; sends at most one batch and only when allowed. */
    fun flush(): Outcome {
        val now = clock()
        val batch: List<Entry>
        synchronized(this) {
            if (pending.isEmpty()) return Outcome.NOTHING_PENDING
            if (now < lastActivityAt + idleMs) return Outcome.WAITING_FOR_IDLE
            if (now < maxOf(lastCommitAt + minCommitIntervalMs, notBefore)) return Outcome.WAITING_FOR_INTERVAL
            batch = pending.entries.take(maxBatch).map { Entry(it.key, it.value.toMap()) }
        }
        val json = JSONArray().also { arr -> batch.forEach { arr.put(it.toJson()) } }
        val result = try {
            sender.send(json)
        } catch (e: Exception) {
            SendResult.Failed(e.message ?: e.javaClass.simpleName)
        }
        synchronized(this) {
            val done = clock()
            return when (result) {
                is SendResult.Ok -> {
                    for (e in batch) {
                        // Keep fields edited while the request was in flight.
                        val cur = pending[e.ref]
                        if (cur == null || cur == e.fields) pending.remove(e.ref)
                        else {
                            val rest = LinkedHashMap(cur)
                            for ((k, v) in e.fields) if (rest.containsKey(k) && rest[k] == v) rest.remove(k)
                            if (rest.isEmpty()) pending.remove(e.ref) else pending[e.ref] = rest
                        }
                    }
                    lastCommitAt = done
                    notBefore = 0L
                    persist()
                    Outcome.SENT
                }
                is SendResult.RateLimited -> {
                    val wait = result.retryAfterSecs.coerceAtLeast(1L) * 1000L
                    // Make lastCommitAt + interval land exactly retry_after from now.
                    lastCommitAt = done + wait - minCommitIntervalMs
                    notBefore = done + wait
                    persist()
                    Outcome.RATE_LIMITED
                }
                is SendResult.Failed -> {
                    notBefore = done + failureBackoffMs
                    persist()
                    Outcome.FAILED
                }
            }
        }
    }

    // ---------------------------------------------------------------- persistence

    private fun persist() {
        val o = JSONObject()
            .put("lastActivityAt", lastActivityAt)
            .put("lastCommitAt", lastCommitAt)
            .put("notBefore", notBefore)
        val arr = JSONArray()
        for ((ref, fields) in pending) arr.put(Entry(ref, fields).toJson())
        o.put("pending", arr)
        store.save(o.toString())
    }

    private fun restore() {
        val raw = store.load() ?: return
        try {
            val o = JSONObject(raw)
            lastActivityAt = o.optLong("lastActivityAt", 0L)
            lastCommitAt = o.optLong("lastCommitAt", 0L)
            notBefore = o.optLong("notBefore", 0L)
            val arr = o.optJSONArray("pending") ?: return
            for (i in 0 until arr.length()) {
                val e = arr.getJSONObject(i)
                val ref = e.optString("ref")
                if (!REF.matches(ref)) continue
                val fields = LinkedHashMap<String, Any?>()
                for (k in listOf("thumb", "stars", "review")) {
                    if (!e.has(k)) continue
                    fields[k] = if (e.isNull(k)) null else e.get(k)
                }
                pending[ref] = fields
            }
        } catch (_: Exception) {
            // A corrupt state file must not block feedback; start empty but keep nothing stale.
        }
    }

    companion object {
        const val MAX_BATCH = 500
        const val MAX_REVIEW_CHARS = 4000
        private val REF = Regex("^[a-z0-9][a-z0-9_-]{0,39}:[1-9][0-9]{0,11}$")

        /** Seconds to wait from a 429 response: the JSON-RPC body wins, then the Retry-After header. */
        fun retryAfterSecs(body: String?, headerValue: String?): Long? {
            try {
                val sc = body?.let { JSONObject(it) }?.optJSONObject("result")?.optJSONObject("structuredContent")
                if (sc != null && sc.optString("error") == "rate_limited" && sc.has("retry_after_secs")) {
                    return sc.getLong("retry_after_secs")
                }
            } catch (_: Exception) {
            }
            return headerValue?.trim()?.toLongOrNull()
        }
    }
}
