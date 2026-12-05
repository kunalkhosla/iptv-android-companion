package com.khouch.core.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RewindTest {
    @Test fun speeds() {
        assertEquals(1.25f, PlaybackSpeeds.step(1f, 1))
        assertEquals(0.75f, PlaybackSpeeds.step(0.75f, -1))
        assertEquals(1.5f, PlaybackSpeeds.step(1.5f, 1))
        assertEquals(0.75f, PlaybackSpeeds.cycle(1.5f))
        assertEquals("1x", PlaybackSpeeds.label(1f))
        assertTrue(PlaybackSpeeds.needsPcm(1.5f, "audio/eac3"))
        assertFalse(PlaybackSpeeds.needsPcm(1f, "audio/eac3"))
        assertFalse(PlaybackSpeeds.needsPcm(1.5f, "audio/mp4a-latm"))
    }

    @Test fun speedCarriesOnlyToTheSameSeriesOnce() {
        SpeedCarry.put(7, 1.5f)
        assertEquals(1.5f, SpeedCarry.take(7))
        assertEquals(1f, SpeedCarry.take(7))
        SpeedCarry.put(7, 1.5f)
        assertEquals(1f, SpeedCarry.take(8))
        assertEquals(1f, SpeedCarry.take(7))
        SpeedCarry.put(0, 1.5f)
        assertEquals(1f, SpeedCarry.take(0))
    }

    @Test fun rewind() {
        val now = 1_000_000L
        assertEquals(0L, RewindRules.archiveSecs(0, 7))
        assertEquals(86_400L, RewindRules.archiveSecs(1, 0))
        assertEquals(now - 86_340, RewindRules.clamp(0, now, 86_400))
        assertEquals(now, RewindRules.clamp(now + 5, now, 86_400))
        assertTrue(RewindRules.isLive(now - 10, now))
        assertFalse(RewindRules.isLive(now - 60, now))
        assertEquals(60L, RewindRules.scrubStepSecs(0))
        assertEquals(1_800L, RewindRules.scrubStepSecs(40))
        assertTrue(RewindRules.endedGoesLive(now - 10, now, 600))
        assertTrue(RewindRules.endedGoesLive(now - 600, now, 5))
        assertFalse(RewindRules.endedGoesLive(now - 600, now, 600))
    }
}
