package com.khouch.core.data.api

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class UnlockTest {
    @Test fun readsOnlyUnlockLinks() {
        assertEquals("abcdefgh12345678_-AB", unlockLinkId("/open/unlock/abcdefgh12345678_-AB"))
        assertNull(unlockLinkId("/open/movie/123"))
        assertNull(unlockLinkId("/open/unlock/short"))
        assertNull(unlockLinkId("/open/unlock/abcdefgh12345678/extra"))
        assertNull(unlockLinkId(null))
    }

    @Test fun profileMessageMatchesTheServer() {
        assertEquals("khouch-profile-v1\nc\np1\nk", profileMessage("c", "p1", "k"))
    }

    @Test fun signedMessageMatchesTheServer() {
        assertEquals("khouch-unlock-v1\nreq\np1", unlockMessage("req", "p1"))
    }
}
