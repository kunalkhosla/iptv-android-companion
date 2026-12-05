package com.khouch.core.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SubtitleSyncTest {
    @Test fun nudgeRangeCoversADifferentCut() {
        assertEquals(500L, SubtitleSync.nudge(0, SubtitleSync.STEP_MS))
        assertEquals(365_000L, SubtitleSync.nudge(360_000, SubtitleSync.BIG_STEP_MS))
        assertEquals(SubtitleSync.MAX_MS, SubtitleSync.nudge(SubtitleSync.MAX_MS, 5_000))
        assertEquals(-SubtitleSync.MAX_MS, SubtitleSync.nudge(-SubtitleSync.MAX_MS + 100, -5_000))
    }

    @Test fun labels() {
        assertEquals("0.0 s", SubtitleSync.label(0))
        assertEquals("+1.5 s", SubtitleSync.label(1_500))
        assertEquals("-0.5 s", SubtitleSync.label(-500))
        assertEquals("+6:05.5", SubtitleSync.label(365_500))
        assertEquals("-1:00.0", SubtitleSync.label(-60_000))
    }

    @Test fun keyAndHint() {
        assertEquals("movie:24805:en", SubtitleSync.offsetKey("movie", 24805, "en"))
        val cues = listOf(SubtitleCue(65_703, 69_334, "a"), SubtitleCue(9_634_867, 9_638_564, "b"))
        assertNull(SubtitleSync.cutMismatchHint(cues, 0))
        assertNull(SubtitleSync.cutMismatchHint(cues, 9_780_000))
        assertEquals(SubtitleSync.CUT_MISMATCH_HINT, SubtitleSync.cutMismatchHint(cues, 7_200_000))
    }

    @Test fun anchoredClockAddsAnchorOnce() {
        // Phone overlay: raw exo position + vm anchor (AbsolutePlayer is not the overlay's source).
        val cues = listOf(SubtitleCue(604_000, 606_000, "line"))
        assertEquals("line", SubtitleCues.activeText(cues, PlaybackAnchor.absoluteMs(600_000, 5_000)))
        assertNull(SubtitleCues.activeText(cues, PlaybackAnchor.absoluteMs(600_000, 605_000)))
    }
}
