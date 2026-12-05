package com.khouch.core.playback

import com.khouch.core.playback.PlayerGestureMath.Zone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerGestureMathTest {
    @Test fun zones() {
        assertEquals(Zone.LEFT, PlayerGestureMath.zone(10f, 1000f))
        assertEquals(Zone.CENTER, PlayerGestureMath.zone(500f, 1000f))
        assertEquals(Zone.RIGHT, PlayerGestureMath.zone(900f, 1000f))
        assertEquals(Zone.CENTER, PlayerGestureMath.zone(10f, 0f))
        assertEquals(Zone.LEFT, PlayerGestureMath.half(499f, 1000f))
        assertEquals(Zone.RIGHT, PlayerGestureMath.half(500f, 1000f))
    }

    @Test fun excludedBands() {
        assertTrue(PlayerGestureMath.inExcludedBand(10f, 1000f, 100f, 300f))
        assertTrue(PlayerGestureMath.inExcludedBand(800f, 1000f, 100f, 300f))
        assertFalse(PlayerGestureMath.inExcludedBand(500f, 1000f, 100f, 300f))
    }

    @Test fun doubleTapDetection() {
        assertTrue(PlayerGestureMath.isDoubleTap(1000, 100f, 100f, 1200, 110f, 105f, 50f))
        assertFalse(PlayerGestureMath.isDoubleTap(1000, 100f, 100f, 1400, 100f, 100f, 50f))
        assertFalse(PlayerGestureMath.isDoubleTap(1000, 100f, 100f, 1200, 300f, 100f, 50f))
        assertFalse(PlayerGestureMath.isDoubleTap(0, 100f, 100f, 100, 100f, 100f, 50f))
    }

    @Test fun chainWindow() {
        assertTrue(PlayerGestureMath.isChainTap(1000, 1500))
        assertFalse(PlayerGestureMath.isChainTap(1000, 1800))
        assertFalse(PlayerGestureMath.isChainTap(0, 100))
    }

    @Test fun seekTargetClamps() {
        assertEquals(70_000L, PlayerGestureMath.seekTarget(60_000, +1, 600_000))
        assertEquals(50_000L, PlayerGestureMath.seekTarget(60_000, -1, 600_000))
        assertEquals(0L, PlayerGestureMath.seekTarget(4_000, -1, 600_000))
        assertEquals(599_000L, PlayerGestureMath.seekTarget(595_000, +1, 600_000))
        assertEquals(0L, PlayerGestureMath.seekTarget(0, +1, 500))
        // unknown duration: no upper clamp
        assertEquals(1_010_000L, PlayerGestureMath.seekTarget(1_000_000, +1, 0))
    }

    @Test fun verticalDragDetection() {
        assertFalse(PlayerGestureMath.isVerticalDrag(0f, 5f, 20f))
        assertTrue(PlayerGestureMath.isVerticalDrag(5f, -40f, 20f))
        assertFalse(PlayerGestureMath.isVerticalDrag(40f, 45f, 20f))
    }

    @Test fun adjustLevel() {
        // swipe up 80% of height from 0.2 -> +1.0 clamped to 1
        assertEquals(1f, PlayerGestureMath.adjustLevel(0.2f, -800f, 1000f), 0.001f)
        assertEquals(0f, PlayerGestureMath.adjustLevel(0.2f, 800f, 1000f), 0.001f)
        assertEquals(0.5f, PlayerGestureMath.adjustLevel(0.5f, 0f, 1000f), 0.001f)
        assertEquals(0.6f, PlayerGestureMath.adjustLevel(0.5f, -80f, 1000f), 0.001f)
        assertEquals(0.3f, PlayerGestureMath.adjustLevel(0.3f, 10f, 0f), 0.001f)
    }

    @Test fun volumeAndPercent() {
        assertEquals(8, PlayerGestureMath.volumeIndex(0.5f, 15))
        assertEquals(15, PlayerGestureMath.volumeIndex(2f, 15))
        assertEquals(0, PlayerGestureMath.volumeIndex(-1f, 15))
        assertEquals(50, PlayerGestureMath.percent(0.5f))
    }
}
