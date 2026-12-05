package com.khouch.phone.ui.detail

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class InfoLoaderTest {
    @Test fun failedThenRetryLoads() = runBlocking {
        var n = 0
        val l = InfoLoader { if (n++ == 0) throw RuntimeException("HTTP 503") else "v1" }
        assertNull(l.load())
        assertEquals(InfoLoad.FAILED, l.state.value)
        assertTrue(l.canRetry())
        assertEquals("v1", l.load())
        assertEquals(InfoLoad.LOADED, l.state.value)
    }

    @Test fun failedRefetchKeepsLoadedList() = runBlocking {
        var n = 0
        val l = InfoLoader { if (n++ == 0) "v1" else throw RuntimeException("HTTP 500") }
        l.load()
        assertNull(l.load())
        assertEquals(InfoLoad.LOADED, l.state.value)
        assertEquals("v1", l.value.value)
        assertTrue(l.canRetry())
    }

    @Test fun emptyLoadedAnswerCanBeRetried() = runBlocking {
        var n = 0
        val l = InfoLoader { if (n++ == 0) "empty" else "full" }
        l.load()
        assertTrue(l.canRetry())
        assertEquals("full", l.load())
        assertFalse(l.inFlight)
    }
}
