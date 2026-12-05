package com.khouch.tv.playback

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SubtitleDebugGateTest {
    @Test fun debugSuffixEnables() = assertTrue(SubtitleMenu.debugReadoutEnabled("com.khouch.tv.debug", false))
    @Test fun buildDebugEnables() = assertTrue(SubtitleMenu.debugReadoutEnabled("com.khouch.tv", true))
    @Test fun releaseDisabled() = assertFalse(SubtitleMenu.debugReadoutEnabled("com.khouch.tv", false))
}
