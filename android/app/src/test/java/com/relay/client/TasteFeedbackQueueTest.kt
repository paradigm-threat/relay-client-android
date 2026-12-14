package com.relay.client

import com.relay.client.TasteFeedbackQueue.Outcome
import com.relay.client.TasteFeedbackQueue.SendResult
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TasteFeedbackQueueTest {
    private val min = 60_000L
    private val hour = 60 * min

    private class MemStore : TasteFeedbackQueue.StateStore {
        var json: String? = null
        override fun load() = json
        override fun save(json: String) {
            this.json = json
        }
    }

    private class Harness(val store: MemStore = MemStore(), var now: Long = 1_000_000_000L) {
        val sent = mutableListOf<JSONArray>()
        var next: SendResult = SendResult.Ok("abc")
        var duringSend: (() -> Unit)? = null
        fun queue() = TasteFeedbackQueue(
            store = store,
            sender = { entries ->
                sent.add(entries)
                duringSend?.invoke()
                next
            },
            clock = { now },
        )
    }

    @Test
    fun waitsForTenMinutesOfIdleBeforeSending() {
        val h = Harness()
        val q = h.queue()
        assertEquals(Outcome.NOTHING_PENDING, q.flush())
        q.setFeedback("clevos-music:7", thumb = "up")
        h.now += 9 * min
        assertEquals(Outcome.WAITING_FOR_IDLE, q.flush())
        // More activity restarts the idle timer.
        q.setFeedback("clevos-music:8", stars = 5)
        h.now += 9 * min
        assertEquals(Outcome.WAITING_FOR_IDLE, q.flush())
        h.now += 1 * min
        assertEquals(Outcome.SENT, q.flush())
        assertEquals(1, h.sent.size)
        assertEquals(2, h.sent[0].length())
        assertEquals(0, q.pendingCount())
    }

    @Test
    fun sendsOneBatchAndNeverWithinAnHourOfTheLastCommit() {
        val h = Harness()
        val q = h.queue()
        q.setFeedback("clevos-music:1", thumb = "up")
        h.now += 10 * min
        assertEquals(Outcome.SENT, q.flush())
        val committedAt = h.now

        q.setFeedback("clevos-music:2", thumb = "down")
        h.now += 30 * min
        assertEquals(Outcome.WAITING_FOR_INTERVAL, q.flush())
        assertEquals(1, h.sent.size)
        assertEquals(committedAt + hour, q.nextDueAt())
        h.now = committedAt + hour
        assertEquals(Outcome.SENT, q.flush())
        assertEquals(2, h.sent.size)
    }

    @Test
    fun lastCommitSurvivesRestart() {
        val h = Harness()
        val q = h.queue()
        q.setFeedback("clevos-music:1", thumb = "up")
        h.now += 10 * min
        q.flush()
        val restarted = h.queue()
        assertEquals(h.now, restarted.lastCommitAt())
        restarted.setFeedback("clevos-music:2", thumb = "up")
        h.now += 20 * min
        assertEquals(Outcome.WAITING_FOR_INTERVAL, restarted.flush())
        assertEquals(1, h.sent.size)
    }

    @Test
    fun pendingEditsPersistAndMergeFieldByField() {
        val h = Harness()
        val q = h.queue()
        q.setFeedback("clevos-music:5", thumb = "up")
        q.setFeedback("clevos-music:5", stars = 4, review = "great bassline")
        q.setFeedback("clevos-music:5", clearThumb = true)
        val again = h.queue()
        assertEquals(1, again.pendingCount())
        val p = again.pendingFor("clevos-music:5")!!
        assertTrue(p.containsKey("thumb") && p["thumb"] == null)
        assertEquals(4, p["stars"])
        assertEquals("great bassline", p["review"])
        h.now += 10 * min
        assertEquals(Outcome.SENT, again.flush())
        val e = h.sent[0].getJSONObject(0)
        assertEquals("clevos-music:5", e.getString("ref"))
        assertTrue(e.isNull("thumb"))
        assertEquals(4, e.getInt("stars"))
        assertEquals("great bassline", e.getString("review"))
    }

    @Test
    fun rateLimitedKeepsTheQueueAndUsesRetryAfter() {
        val h = Harness()
        val q = h.queue()
        q.setFeedback("clevos-music:1", thumb = "up")
        h.now += 10 * min
        h.next = SendResult.RateLimited(1234)
        assertEquals(Outcome.RATE_LIMITED, q.flush())
        assertEquals(1, q.pendingCount())
        val limitedAt = h.now
        assertEquals(limitedAt + 1234_000L, q.nextDueAt())
        h.now = limitedAt + 1233_000L
        assertEquals(Outcome.WAITING_FOR_INTERVAL, q.flush())
        h.next = SendResult.Ok()
        h.now = limitedAt + 1234_000L
        assertEquals(Outcome.SENT, q.flush())
        assertEquals(0, q.pendingCount())
    }

    @Test
    fun failureBacksOffFiveMinutesAndKeepsEdits() {
        val h = Harness()
        val q = h.queue()
        q.setFeedback("clevos-music:1", thumb = "up")
        h.now += 10 * min
        h.next = SendResult.Failed("offline")
        assertEquals(Outcome.FAILED, q.flush())
        assertEquals(1, q.pendingCount())
        h.now += 4 * min
        assertEquals(Outcome.WAITING_FOR_INTERVAL, q.flush())
        h.now += 1 * min
        h.next = SendResult.Ok()
        assertEquals(Outcome.SENT, q.flush())
    }

    @Test
    fun editsMadeWhileSendingStayQueued() {
        val h = Harness()
        val q = h.queue()
        q.setFeedback("clevos-music:1", thumb = "up")
        h.now += 10 * min
        h.duringSend = {
            q.setFeedback("clevos-music:1", stars = 5)
            q.setFeedback("clevos-music:2", thumb = "down")
        }
        assertEquals(Outcome.SENT, q.flush())
        assertEquals(2, q.pendingCount())
        val left = q.pendingFor("clevos-music:1")!!
        assertFalse(left.containsKey("thumb"))
        assertEquals(5, left["stars"])
    }

    @Test
    fun capsBatchSizeAndKeepsTheRest() {
        val h = Harness()
        val q = TasteFeedbackQueue(store = h.store, sender = { e -> h.sent.add(e); h.next }, clock = { h.now }, maxBatch = 3)
        for (i in 1..5) q.setFeedback("clevos-music:$i", thumb = "up")
        h.now += 10 * min
        assertEquals(Outcome.SENT, q.flush())
        assertEquals(3, h.sent[0].length())
        assertEquals(2, q.pendingCount())
        assertNull(q.pendingFor("clevos-music:1"))
    }

    @Test
    fun rejectsBadInput() {
        val q = Harness().queue()
        for (bad in listOf("nope", "clevos-music:0", "Clevos:1", "clevos-music:01")) {
            try {
                q.setFeedback(bad, thumb = "up")
                throw AssertionError("accepted $bad")
            } catch (_: IllegalArgumentException) {
            }
        }
        try { q.setFeedback("clevos-music:1", thumb = "sideways"); throw AssertionError("thumb") } catch (_: IllegalArgumentException) {}
        try { q.setFeedback("clevos-music:1", stars = 6); throw AssertionError("stars") } catch (_: IllegalArgumentException) {}
        assertEquals(0, q.pendingCount())
    }

    @Test
    fun corruptStateStartsEmpty() {
        val h = Harness()
        h.store.json = "{not json"
        assertEquals(0, h.queue().pendingCount())
    }

    @Test
    fun interpretsGatewayResponses() {
        val ok = JSONObject().put("result", JSONObject().put("isError", false).put("content", JSONArray().put(JSONObject().put("type", "text").put("text", "{\"commit\":\"abc123\"}")))).toString()
        assertEquals(SendResult.Ok("abc123"), TasteFeedbackSync.interpret(200, ok, null))
        val limited = "{\"result\":{\"isError\":true,\"structuredContent\":{\"error\":\"rate_limited\",\"retry_after_secs\":99}}}"
        assertEquals(SendResult.RateLimited(99), TasteFeedbackSync.interpret(429, limited, "5"))
        assertEquals(SendResult.RateLimited(5), TasteFeedbackSync.interpret(429, "oops", "5"))
        assertEquals(SendResult.RateLimited(3600), TasteFeedbackSync.interpret(429, null, null))
        assertEquals(SendResult.RateLimited(99), TasteFeedbackSync.interpret(200, limited, null))
        assertTrue(TasteFeedbackSync.interpret(500, "x", null) is SendResult.Failed)
        assertTrue(TasteFeedbackSync.interpret(200, "{\"result\":{\"isError\":true}}", null) is SendResult.Failed)
        assertTrue(TasteFeedbackSync.interpret(200, "garbage", null) is SendResult.Failed)
    }
}
