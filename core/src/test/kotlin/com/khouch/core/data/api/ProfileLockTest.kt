package com.khouch.core.data.api

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProfileLockTest {
    @Test fun lockedBodyIsToldApartFromASignOut() {
        assertTrue(ProfileLock.isLockedBody("""{"error":"profile required","locked":true}"""))
        assertFalse(ProfileLock.isLockedBody("""{"error":"profile required"}"""))
        assertFalse(ProfileLock.isLockedBody("""{"error":"auth required"}"""))
    }

    @Test fun refusalsReadAsPadMessages() {
        assertEquals("Wrong PIN", ProfileLock.pinMessage("""{"error":"wrong_pin"}"""))
        assertEquals("", ProfileLock.pinMessage("""{"error":"pin_required"}"""))
        assertEquals("Too many tries. Wait 60 seconds.", ProfileLock.pinMessage("""{"error":"pin_wait","retryAfter":60}"""))
        assertEquals("Too many tries. Wait 4 minutes.", ProfileLock.pinMessage("""{"error":"pin_wait","retryAfter":240}"""))
        assertNull(ProfileLock.pinMessage("""{"error":"unknown profile"}"""))
    }
}
