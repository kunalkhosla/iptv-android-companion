package com.khouch.tv.playback

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StallWatchdogTest {
    @Test fun firesAfterLimitWhenNeverReady() {
        val w = StallWatchdog(20_000)
        assertFalse(w.sample(0, false, true, 0))
        assertFalse(w.sample(10_000, false, true, 0))
        assertTrue(w.sample(20_000, false, true, 0))
        assertFalse(w.sample(21_000, false, true, 0)) // reset after firing
    }
    @Test fun readyResets() {
        val w = StallWatchdog(20_000)
        w.sample(0, false, true, 0)
        assertFalse(w.sample(15_000, true, true, 100))
        assertFalse(w.sample(30_000, false, true, 100))
        assertFalse(w.sample(40_000, false, true, 100))
    }
    @Test fun advancingPositionResets() {
        val w = StallWatchdog(20_000)
        w.sample(0, false, true, 0)
        assertFalse(w.sample(19_000, false, true, 500))
        assertFalse(w.sample(30_000, false, true, 500))
    }
    @Test fun pausedNeverFires() {
        val w = StallWatchdog(1_000)
        w.sample(0, false, false, 0)
        assertFalse(w.sample(60_000, false, false, 0))
    }
}
