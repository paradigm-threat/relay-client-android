package com.relay.client

import android.content.Context
import android.os.Handler
import android.os.Looper
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets
import java.util.concurrent.Executors

/**
 * Android wiring for [TasteFeedbackQueue]: SharedPreferences state, an HTTP sender for the gateway's
 * `POST /api/mcp/clevos-music-taste` (`batch_feedback`), and a Handler that wakes at
 * [TasteFeedbackQueue.nextDueAt].
 *
 * Usage: create one per process, call [setFeedback] from the UI (it returns immediately; the UI keeps
 * showing the value via [TasteFeedbackQueue.pendingFor]), call [touch] on user activity, and call
 * [flushSoon] from onStop so a due batch is not left waiting for the next launch.
 *
 * [writeToken] is the gateway's `RELAY_MCP_WRITE_TOKEN`; [user] is sent as `X-Relay-User` (`house`
 * until accounts exist).
 */
class TasteFeedbackSync(
    context: Context,
    private val origin: String,
    private val writeToken: String,
    private val user: String = "house",
) {
    private val prefs = context.applicationContext.getSharedPreferences("taste-feedback-queue", Context.MODE_PRIVATE)
    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor()
    private val tick = Runnable { runFlush() }

    val queue = TasteFeedbackQueue(
        store = object : TasteFeedbackQueue.StateStore {
            override fun load(): String? = prefs.getString(KEY_STATE, null)
            override fun save(json: String) {
                prefs.edit().putString(KEY_STATE, json).apply()
            }
        },
        sender = { entries -> post(entries) },
    )

    fun setFeedback(
        ref: String,
        thumb: String? = null,
        stars: Int? = null,
        review: String? = null,
        clearThumb: Boolean = false,
        clearStars: Boolean = false,
        clearReview: Boolean = false,
    ) {
        queue.setFeedback(ref, thumb, stars, review, clearThumb, clearStars, clearReview)
        reschedule()
    }

    fun touch() {
        queue.touch()
        reschedule()
    }

    /** Arm the timer for the next allowed flush (also call once at startup to resume a persisted queue). */
    fun reschedule() {
        main.removeCallbacks(tick)
        val due = queue.nextDueAt() ?: return
        main.postDelayed(tick, (due - System.currentTimeMillis()).coerceAtLeast(1_000L))
    }

    fun flushSoon() {
        runFlush()
    }

    private fun runFlush() {
        io.execute {
            queue.flush()
            main.post { reschedule() }
        }
    }

    private fun post(entries: JSONArray): TasteFeedbackQueue.SendResult {
        val body = JSONObject()
            .put("jsonrpc", "2.0")
            .put("id", 1)
            .put("method", "tools/call")
            .put(
                "params",
                JSONObject()
                    .put("name", "batch_feedback")
                    .put("arguments", JSONObject().put("entries", entries)),
            )
            .toString()
        val conn = (URL(origin.trim().trimEnd('/') + "/api/mcp/clevos-music-taste").openConnection() as HttpURLConnection)
        return try {
            conn.requestMethod = "POST"
            conn.connectTimeout = 15_000
            conn.readTimeout = 30_000
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json")
            conn.setRequestProperty("Accept", "application/json")
            conn.setRequestProperty("Authorization", "Bearer $writeToken")
            conn.setRequestProperty("X-Relay-User", user)
            conn.outputStream.use { it.write(body.toByteArray(StandardCharsets.UTF_8)) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader(StandardCharsets.UTF_8)?.use { it.readText() }
            interpret(code, text, conn.getHeaderField("Retry-After"))
        } catch (e: Exception) {
            TasteFeedbackQueue.SendResult.Failed(e.message ?: e.javaClass.simpleName)
        } finally {
            conn.disconnect()
        }
    }

    companion object {
        private const val KEY_STATE = "state"

        /** Map an HTTP response to a queue result. Pure, so it is unit tested. */
        fun interpret(code: Int, body: String?, retryAfterHeader: String?): TasteFeedbackQueue.SendResult {
            if (code == 429) {
                val secs = TasteFeedbackQueue.retryAfterSecs(body, retryAfterHeader) ?: 3600L
                return TasteFeedbackQueue.SendResult.RateLimited(secs)
            }
            if (code !in 200..299) return TasteFeedbackQueue.SendResult.Failed("HTTP $code")
            return try {
                val result = JSONObject(body ?: "").optJSONObject("result")
                if (result == null || result.optBoolean("isError", false)) {
                    val sc = result?.optJSONObject("structuredContent")
                    if (sc?.optString("error") == "rate_limited") {
                        TasteFeedbackQueue.SendResult.RateLimited(sc.optLong("retry_after_secs", 3600L))
                    } else {
                        TasteFeedbackQueue.SendResult.Failed("tool error")
                    }
                } else {
                    // Tool data is JSON text in content[0].text.
                    val text = result.optJSONArray("content")?.optJSONObject(0)?.optString("text")
                    val commit = try {
                        text?.let { JSONObject(it) }?.optString("commit")?.ifEmpty { null }
                    } catch (_: Exception) {
                        null
                    }
                    TasteFeedbackQueue.SendResult.Ok(commit)
                }
            } catch (e: Exception) {
                TasteFeedbackQueue.SendResult.Failed("bad response: ${e.message}")
            }
        }
    }
}
