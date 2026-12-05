package com.khouch.core.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BackgroundPlayPolicyTest {
    @Test fun pauseOnStopDefaultsOnWhenPrefOff() {
        assertTrue(BackgroundPlayPolicy.pauseOnStop(false))
        assertFalse(BackgroundPlayPolicy.pauseOnStop(true))
    }

    @Test fun serviceFollowsPref() {
        assertTrue(BackgroundPlayPolicy.serviceWanted(true))
        assertFalse(BackgroundPlayPolicy.serviceWanted(false))
    }

    @Test fun playAndSeekGating() {
        assertTrue(BackgroundPlayPolicy.playAllowed(false, false, true, false))
        assertFalse(BackgroundPlayPolicy.playAllowed(false, false, false, false))
        assertTrue(BackgroundPlayPolicy.playAllowed(true, false, false, false))
        assertTrue(BackgroundPlayPolicy.playAllowed(false, true, false, false))
        assertFalse(BackgroundPlayPolicy.playAllowed(true, true, true, true))
        assertFalse(BackgroundPlayPolicy.seekAllowed(true, true))
        assertTrue(BackgroundPlayPolicy.seekAllowed(true, false))
        assertFalse(BackgroundPlayPolicy.seekAllowed(false, false))
    }

    @Test fun autoStop() {
        assertFalse(BackgroundPlayPolicy.shouldAutoStop(29 * 60_000L))
        assertTrue(BackgroundPlayPolicy.shouldAutoStop(30 * 60_000L))
    }

    @Test fun permissionOnlyOnApi33PlusWhenEnabling() {
        assertFalse(BackgroundPlayPolicy.shouldRequestPermissionOnEnable(true, 32, false))
        assertTrue(BackgroundPlayPolicy.shouldRequestPermissionOnEnable(true, 33, false))
        assertFalse(BackgroundPlayPolicy.shouldRequestPermissionOnEnable(true, 34, true))
        assertFalse(BackgroundPlayPolicy.shouldRequestPermissionOnEnable(false, 34, false))
        assertEquals(10_000L, BackgroundPlayPolicy.SEEK_STEP_MS)
    }
}
