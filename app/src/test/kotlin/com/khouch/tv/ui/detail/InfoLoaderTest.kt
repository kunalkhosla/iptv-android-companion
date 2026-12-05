package com.khouch.tv.ui.detail

import com.khouch.tv.data.model.Episode
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class InfoLoaderTest {
    /** Fetcher scripted by a queue of results (value or exception). */
    private class Script(vararg results: Any) {
        val queue = ArrayDeque(results.toList())
        var calls = 0
        suspend fun next(): String {
            calls++
            return when (val r = queue.removeFirst()) {
                is Exception -> throw r
                else -> r as String
            }
        }
    }

    @Test fun firstLoadSuccess() = runBlocking {
        val s = Script("v1")
        val l = InfoLoader { s.next() }
        assertEquals(InfoLoad.LOADING, l.state.value)
        assertEquals("v1", l.load())
        assertEquals(InfoLoad.LOADED, l.state.value)
        assertEquals("v1", l.value.value)
    }

    @Test fun firstLoadFailureIsFailedThenRetryLoads() = runBlocking {
        val s = Script(RuntimeException("HTTP 503"), "v1")
        val l = InfoLoader { s.next() }
        assertNull(l.load())
        assertEquals(InfoLoad.FAILED, l.state.value)
        assertTrue(l.canRetry())
        assertEquals("v1", l.load())
        assertEquals(InfoLoad.LOADED, l.state.value)
        assertTrue(l.canRetry()) // idle: Retry allowed
    }

    @Test fun refetchWhileLoadedStaysLoadedAndKeepsValue() = runBlocking {
        val gate = CompletableDeferred<String>()
        var n = 0
        val l = InfoLoader { if (n++ == 0) "v1" else gate.await() }
        l.load()
        // Second load (return from player) in flight: no flip to LOADING.
        val job = async(start = CoroutineStart.UNDISPATCHED) { l.load() }
        assertEquals(InfoLoad.LOADED, l.state.value)
        assertTrue(l.inFlight)
        gate.complete("v2")
        job.await()
        assertEquals("v2", l.value.value)
        assertEquals(InfoLoad.LOADED, l.state.value)
    }

    @Test fun failedRefetchKeepsLoadedData() = runBlocking {
        val s = Script("v1", RuntimeException("HTTP 500"))
        val l = InfoLoader { s.next() }
        l.load()
        assertNull(l.load())
        assertEquals(InfoLoad.LOADED, l.state.value)
        assertEquals("v1", l.value.value)
        assertTrue(l.canRetry())
    }

    @Test fun noRetryWhileInFlight() = runBlocking {
        val gate = CompletableDeferred<String>()
        var n = 0
        val l = InfoLoader { if (n++ == 0) throw RuntimeException("x") else gate.await() }
        l.load()
        assertTrue(l.canRetry())
        val job = async(start = CoroutineStart.UNDISPATCHED) { l.load() }
        assertEquals(InfoLoad.LOADING, l.state.value)
        assertFalse(l.canRetry())
        gate.complete("v1")
        job.await()
        assertEquals(InfoLoad.LOADED, l.state.value)
    }

    @Test fun cancelledFirstLoadDoesNotStickInLoading() = runBlocking {
        val gate = CompletableDeferred<String>()
        val l = InfoLoader { gate.await() }
        val job = async(start = CoroutineStart.UNDISPATCHED) { l.load() }
        assertEquals(InfoLoad.LOADING, l.state.value)
        job.cancel()
        runCatching { job.await() }
        assertEquals(InfoLoad.FAILED, l.state.value)
        assertTrue(l.canRetry())
    }

    @Test fun emptyLoadedAnswerCanBeRetriedAndReplaced() = runBlocking {
        // Series info LOADED with zero episodes → screen shows Retry; it must work.
        val s = Script("empty", "full")
        val l = InfoLoader { s.next() }
        l.load()
        assertEquals(InfoLoad.LOADED, l.state.value)
        assertTrue(l.canRetry())
        assertEquals("full", l.load())
        assertEquals("full", l.value.value)
        assertEquals(2, s.calls)
    }

    @Test fun overlappingLoadsKeepInFlightUntilBothFinish() = runBlocking {
        val g1 = CompletableDeferred<String>()
        val g2 = CompletableDeferred<String>()
        var n = 0
        val l = InfoLoader { if (n++ == 0) g1.await() else g2.await() }
        val a = async(start = CoroutineStart.UNDISPATCHED) { l.load() }
        val b = async(start = CoroutineStart.UNDISPATCHED) { l.load() }
        g1.complete("v1"); a.await()
        assertTrue(l.inFlight)
        assertFalse(l.canRetry())
        g2.complete("v2"); b.await()
        assertFalse(l.inFlight)
        assertEquals("v2", l.value.value)
    }

    @Test fun cancelledFirstLoadDoesNotFailWhileAnotherRuns() = runBlocking {
        val g1 = CompletableDeferred<String>()
        val g2 = CompletableDeferred<String>()
        var n = 0
        val l = InfoLoader { if (n++ == 0) g1.await() else g2.await() }
        val a = async(start = CoroutineStart.UNDISPATCHED) { l.load() }
        val b = async(start = CoroutineStart.UNDISPATCHED) { l.load() }
        a.cancel(); runCatching { a.await() }
        assertEquals(InfoLoad.LOADING, l.state.value)
        g2.complete("v2"); b.await()
        assertEquals(InfoLoad.LOADED, l.state.value)
    }

    @Test fun ensureUserStateSkipsWhenLoaded() = runBlocking {
        var calls = 0
        assertTrue(ensureUserState({ true }, { calls++ }))
        assertEquals(0, calls)
    }

    @Test fun ensureUserStateRetriesOnceThenSucceeds() = runBlocking {
        var calls = 0
        assertTrue(ensureUserState({ false }, { if (calls++ == 0) throw RuntimeException("offline") }))
        assertEquals(2, calls)
    }

    @Test fun ensureUserStateGivesUpAfterTwoFailures() = runBlocking {
        var calls = 0
        assertFalse(ensureUserState({ false }, { calls++; throw RuntimeException("offline") }))
        assertEquals(2, calls)
    }

    private fun ep(id: String, num: Int = 1) = Episode(id = id, episodeNum = JsonPrimitive(num))

    @Test fun firstPlayableSkipsEmptyAndNonNumericSeasons() {
        val eps = mapOf(
            "0" to emptyList(),
            "x" to listOf(ep("5")),
            "2" to listOf(ep("21", 1)),
            "1" to listOf(ep("abc"), ep("12", 2)),
        )
        val f = orderedEpisodes(eps).first()
        assertEquals(1, f.season)
        assertEquals("12", f.id)
        assertEquals(2, f.num)
    }

    @Test fun firstPlayableNullWhenNothingPlayable() {
        assertNull(orderedEpisodes(emptyMap()).firstOrNull())
        assertNull(orderedEpisodes(mapOf("1" to emptyList(), "2" to listOf(ep("n/a")))).firstOrNull())
    }
}
