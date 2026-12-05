package com.khouch.tv.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SubtitleMenuTest {
    private val en = SubtitleEntry("en", "English", "/x/en.vtt", cached = true)
    private val hi = SubtitleEntry("hi", "Hindi", "/x/hi.vtt", cached = false)

    @Test fun itemsOrderAndSyncOnlyWhenActive() {
        val a = SubtitleMenu.items(listOf(en, hi), 2, false)
        assertEquals(listOf(SubItem.Off, SubItem.Server(en), SubItem.Server(hi), SubItem.Embedded(0), SubItem.Embedded(1)), a)
        val b = SubtitleMenu.items(listOf(en), 0, true)
        assertEquals(listOf(SubItem.Off, SubItem.Server(en), SubItem.Sync, SubItem.Speed), b)
    }

    @Test fun autoApplyNeedsCached() {
        assertEquals("en", SubtitleMenu.autoApplyLang(listOf(en, hi), "en"))
        assertNull(SubtitleMenu.autoApplyLang(listOf(en, hi), "hi"))
        assertNull(SubtitleMenu.autoApplyLang(listOf(en, hi), null))
    }

    @Test fun nudgeClampsAndLabels() {
        assertEquals(500L, SubtitleMenu.nudge(0, 500))
        // Range covers a different cut that is minutes off, clamped at 20 min.
        assertEquals(-420_000L, SubtitleMenu.nudge(-415_000, -5_000))
        assertEquals(SubtitleMenu.SYNC_MAX_MS, SubtitleMenu.nudge(SubtitleMenu.SYNC_MAX_MS - 100, 5_000))
        assertEquals(-SubtitleMenu.SYNC_MAX_MS, SubtitleMenu.nudge(-SubtitleMenu.SYNC_MAX_MS + 100, -30_000))
        assertEquals("", SubtitleMenu.offsetLabel(0))
        assertEquals("+1.0 s", SubtitleMenu.offsetLabel(1000))
        assertEquals("-0.5 s", SubtitleMenu.offsetLabel(-500))
        assertEquals("+6:05.5", SubtitleMenu.offsetLabel(365_500))
        assertEquals("-1:00.0", SubtitleMenu.offsetLabel(-60_000))
        assertEquals("Sync  ◂ 0.0 s ▸", SubtitleMenu.syncLabel(0))
        assertEquals("Sync  ◂ +1.5 s ▸   OK resets", SubtitleMenu.syncLabel(1_500))
    }

    @Test fun syncStepByHeldTime() {
        assertEquals(-500L, SubtitleMenu.syncStep(-1, 0))
        assertEquals(500L, SubtitleMenu.syncStep(1, 1_499))
        assertEquals(5_000L, SubtitleMenu.syncStep(1, 1_500))
        assertEquals(-5_000L, SubtitleMenu.syncStep(-1, 3_999))
        assertEquals(30_000L, SubtitleMenu.syncStep(1, 4_000))
    }

    @Test fun syncRepeatsThrottledToFourASecond() {
        assertTrue(SubtitleMenu.shouldApplySync(0, 1_000, 990)) // fresh press always
        assertFalse(SubtitleMenu.shouldApplySync(3, 1_200, 1_000))
        assertTrue(SubtitleMenu.shouldApplySync(3, 1_250, 1_000))
    }

    @Test fun holdingSixSecondsGetsSeveralMinutesNotHours() {
        // A remote repeating every 50 ms after a 400 ms delay, held 6 s.
        var offset = 0L
        var last = 0L
        val down = 10_000L
        val times = listOf(down) + generateSequence(down + 400) { it + 50 }.takeWhile { it <= down + 6_000 }
        times.forEachIndexed { n, t ->
            if (SubtitleMenu.shouldApplySync(n, t, last)) {
                last = t
                offset = SubtitleMenu.nudge(offset, SubtitleMenu.syncStep(1, t - down))
            }
        }
        // ~1.5 s of 0.5 s steps, ~2.5 s of 5 s steps, ~2 s of 30 s steps.
        assertTrue("offset=$offset", offset in 240_000L..360_000L)
    }

    @Test fun syncNoteShowsNowOrNextAndPrevious() {
        assertEquals(listOf("Now: a b"), SubtitleMenu.syncNote("a\nb", CueNeighbours(1, 2, "x")))
        assertEquals(
            listOf("Next line in 1:05: What's your name?", "Previous line 0:12 ago"),
            SubtitleMenu.syncNote(null, CueNeighbours(prevAgoMs = 12_000, nextInMs = 65_000, nextText = "What's your name?")),
        )
        assertEquals(listOf("No subtitle lines"), SubtitleMenu.syncNote(null, CueNeighbours()))
        assertEquals("12:00", SubtitleMenu.clock(720_000))
    }

    @Test fun offsetKeyPerTitleAndLanguage() {
        assertEquals("movie:24805:en", SubtitleMenu.offsetKey("movie", 24805, "en"))
        assert(SubtitleMenu.offsetKey("movie", 24805, "en") != SubtitleMenu.offsetKey("movie", 24805, "hi"))
        assert(SubtitleMenu.offsetKey("series", 11, "en") != SubtitleMenu.offsetKey("series", 12, "en"))
    }

    @Test fun cutMismatchHint() {
        val cues = listOf(SubtitleCue(0, 1000, "a"), SubtitleCue(9_638_000, 9_638_564, "b")) // ends 2:40:38
        assertNull(SubtitleMenu.cutMismatchHint(cues, 0))            // runtime unknown
        assertNull(SubtitleMenu.cutMismatchHint(cues, 9_780_000))    // 2:43:00 runtime: fits
        assertEquals(SubtitleMenu.CUT_MISMATCH_HINT, SubtitleMenu.cutMismatchHint(cues, 7_200_000)) // 2h file
        assertNull(SubtitleMenu.cutMismatchHint(emptyList(), 7_200_000))
    }

    @Test fun activeEmbeddedPrefersAutoSelectedOverOff() {
        assertEquals(1, SubtitleMenu.activeEmbedded(false, false, -1, 1))
        assertEquals(0, SubtitleMenu.activeEmbedded(false, false, 0, 1))
        assertNull(SubtitleMenu.activeEmbedded(true, false, 0, 1))
        assertNull(SubtitleMenu.activeEmbedded(false, true, -1, 1))
        assertNull(SubtitleMenu.activeEmbedded(false, false, -1, -1))
    }
}
