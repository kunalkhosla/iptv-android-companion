package com.khouch.core.util

import org.junit.Assert.assertEquals
import org.junit.Test

class ChannelNameTest {
    @Test fun normalizes() {
        assertEquals("Willow", normalizeChannelName("CRIC || Willow HD"))
        assertEquals("ESPN", normalizeChannelName("US| ESPN fHD"))
        assertEquals("BBC One", normalizeChannelName("UK: BBC One 1080p"))
        assertEquals("Star Plus", normalizeChannelName("Star Plus ᶠᴴᴰ"))
        assertEquals("HD", normalizeChannelName("HD"))
    }
}
