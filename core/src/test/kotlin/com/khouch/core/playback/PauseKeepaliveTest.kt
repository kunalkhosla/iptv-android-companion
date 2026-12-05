package com.khouch.core.playback

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PauseKeepaliveTest {
    private val min = 60_000L

    private class Rig(
        val scope: CoroutineScope,
        var reply: (Int) -> HeartbeatResult = { HeartbeatResult.Kept },
        maxMs: Long = PauseKeepalive.MAX_MS,
    ) {
        var now = 0L
        val posts = mutableListOf<Triple<Long, String, Long>>()
        var onSleep: (Int) -> Unit = {}
        val ka = PauseKeepalive(
            scope = scope,
            post = { m, i -> posts += Triple(now, m, i); reply(posts.size) },
            now = { now },
            maxMs = maxMs,
            sleep = { ms -> now += ms; onSleep(posts.size); yield() },
        )
    }

    private suspend fun settle() { repeat(500) { yield() } }

    @Test fun beatsEveryMinuteUntilTheCap() = runBlocking {
        val r = Rig(this)
        r.ka.paused("movie", 42L)
        settle()
        assertEquals(60, r.posts.size)
        assertEquals(Triple(0L, "movie", 42L), r.posts.first())
        assertTrue(r.posts.all { it.first < 60 * min })
        assertEquals(59 * min, r.posts.last().first)
        assertFalse(r.ka.active)
        assertEquals("cap", r.ka.stoppedBy)
    }

    @Test fun capOverrideForTests() = runBlocking {
        val r = Rig(this, maxMs = 3 * min)
        r.ka.paused("disk", 410824192356479L)
        settle()
        assertEquals(3, r.posts.size)
        assertEquals("cap", r.ka.stoppedBy)
    }

    @Test fun liveNeverBeats() = runBlocking {
        val r = Rig(this)
        r.ka.paused("live", 1L)
        settle()
        assertEquals(0, r.posts.size)
        assertFalse(r.ka.active)
    }

    @Test fun stopReasonsEndItWithNoFurtherPosts() = runBlocking {
        for (reason in listOf("play", "close", "background", "cast")) {
            val r = Rig(this)
            r.onSleep = { n -> if (n == 3) r.ka.stop(reason) }
            r.ka.paused("series", 7L)
            settle()
            assertEquals(reason, 3, r.posts.size)
            assertEquals(reason, r.ka.stoppedBy)
            assertFalse(r.ka.active)
        }
    }

    @Test fun serverRefusalsEndIt() = runBlocking {
        val cases = listOf(
            HeartbeatResult.NotKept("no-session") to "no-session",
            HeartbeatResult.NotKept("cap") to "cap",
            HeartbeatResult.Displaced to "displaced",
            HeartbeatResult.Rejected to "rejected",
        )
        for ((res, why) in cases) {
            val r = Rig(this, reply = { res })
            r.ka.paused("movie", 1L)
            settle()
            assertEquals(why, 1, r.posts.size)
            assertEquals(why, r.ka.stoppedBy)
        }
    }

    @Test fun networkFailuresKeepTrying() = runBlocking {
        val r = Rig(this, reply = { n -> if (n < 4) HeartbeatResult.Failed else HeartbeatResult.NotKept("cap") })
        r.ka.paused("movie", 1L)
        settle()
        assertEquals(4, r.posts.size)
        assertEquals("cap", r.ka.stoppedBy)
    }

    @Test fun samePauseDoesNotResetTheClock_backgroundKeepsTheBudget() = runBlocking {
        val r = Rig(this)
        var at: Long? = null
        r.onSleep = { n -> if (n == 30) { at = r.ka.pausedAt; r.ka.paused("movie", 1L); r.ka.stop("background") } }
        r.ka.paused("movie", 1L)
        settle()
        assertEquals(0L, at)
        assertEquals(30, r.posts.size)
        r.onSleep = {}
        r.now = 45 * min
        r.ka.resumeAfterBackground("movie", 1L, at)
        settle()
        assertEquals("cap", r.ka.stoppedBy)
        // Resumed at 45 min: beats at 45..59 only.
        assertEquals(30 + 15, r.posts.size)
        val r2 = Rig(this)
        r2.now = 61 * min
        r2.ka.resumeAfterBackground("movie", 1L, 0L)
        r2.ka.resumeAfterBackground("movie", 1L, null)
        settle()
        assertEquals(0, r2.posts.size)
    }

    @Test fun staleReplyCannotEndANewerPause() = runBlocking {
        val gate = CompletableDeferred<HeartbeatResult>()
        var first = true
        var staleReturned = false
        val ka = PauseKeepalive(
            scope = this,
            // NonCancellable: the old coroutine really returns its stale reply
            // after the newer pause started (exercises the generation guard).
            post = { _, _ -> if (first) { first = false; kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) { gate.await() }.also { staleReturned = true } } else HeartbeatResult.Kept },
            now = { 0L },
            sleep = { kotlinx.coroutines.awaitCancellation() },
        )
        ka.paused("movie", 1L)
        settle()
        ka.stop("play")
        ka.paused("movie", 2L)
        gate.complete(HeartbeatResult.NotKept("no-session"))
        settle()
        assertTrue(staleReturned)
        assertTrue(ka.active)
        assertNull(ka.stoppedBy)
        ka.stop("close")
    }

    @Test fun spentAfterSelfStopUntilAnExplicitStop() = runBlocking {
        val r = Rig(this, reply = { HeartbeatResult.NotKept("cap") })
        r.ka.paused("movie", 1L)
        settle()
        assertTrue(r.ka.spent)
        r.ka.stop("play")
        assertFalse(r.ka.spent)
        val r2 = Rig(this, maxMs = 2 * min)
        r2.ka.paused("movie", 1L)
        settle()
        assertEquals("cap", r2.ka.stoppedBy)
        assertTrue(r2.ka.spent)
        r2.ka.stop("background")
        assertFalse(r2.ka.spent)
    }

    @Test fun resultMapping() {
        assertEquals(HeartbeatResult.Kept, PauseKeepalive.resultOf(200, true, null))
        assertEquals(HeartbeatResult.NotKept("cap"), PauseKeepalive.resultOf(200, false, "cap"))
        assertEquals(HeartbeatResult.NotKept("not-kept"), PauseKeepalive.resultOf(200, false, null))
        assertEquals(HeartbeatResult.Displaced, PauseKeepalive.resultOf(410, null, null))
        assertEquals(HeartbeatResult.Rejected, PauseKeepalive.resultOf(400, null, null))
        assertEquals(HeartbeatResult.Failed, PauseKeepalive.resultOf(502, null, null))
        assertEquals(HeartbeatResult.Rejected, PauseKeepalive.resultOf(404, null, null))
        assertEquals(HeartbeatResult.Rejected, PauseKeepalive.resultOf(401, null, null))
        assertEquals(HeartbeatResult.Failed, PauseKeepalive.resultOf(200, null, null))
        assertTrue(PauseKeepalive.eligible("disk"))
        assertFalse(PauseKeepalive.eligible("live"))
    }
}
