package com.khouch.tv.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

// Speed (frame-rate) presets: a cue at file time `sub` shows at picture time
// sub * scale + offset; the overlay looks up sub = (clock - offset) / scale.
class SubtitleSpeedTest {
    // Excerpt of the real Dil Se.. (movie 24805, en) file.
    private val cues = WebVtt.parse(
        """WEBVTT

1
00:01:05.703 --> 00:01:09.334
Halt... Open up.
Just a minute sir.

61
00:14:40.720 --> 00:14:42.653
What's your name?

1266
02:40:34.867 --> 02:40:38.564
Say it just once!
"""
    )
    private val pal = 23.976 / 25.0      // "23.976 -> 25"
    private val ntsc = 25.0 / 23.976     // "25 -> 23.976"

    @Test fun presetsAndFactors() {
        assertEquals(listOf(1.0, 0.95904, 1.04271, 0.96, 1.04167), SubtitleSpeed.PRESETS.map { Math.round(it.scale * 1e5) / 1e5 })
        assertEquals("0.95904", SubtitleSpeed.factor(pal))
        assertEquals("1.04271", SubtitleSpeed.factor(ntsc))
    }

    @Test fun lastCueMapsUnderEachPreset() {
        val last = cues.last().endMs // 2:40:38.564
        assertEquals(9_638_564L, last)
        assertEquals(9_243_768L, SubtitleTiming.toVideoMs(last, 0L, pal))       // 2:34:03.8
        assertEquals(10_050_221L, SubtitleTiming.toVideoMs(last, 0L, ntsc))     // 2:47:30.2
        assertEquals(9_253_021L, SubtitleTiming.toVideoMs(last, 0L, 0.96))      // 2:34:13.0
        assertEquals(10_040_171L, SubtitleTiming.toVideoMs(last, 0L, 25.0 / 24.0)) // 2:47:20.2
        assertEquals("2:34:03.7", SubtitleMenu.hms(9_243_768L))
    }

    @Test fun overlayUsesScaleThenOffset() {
        // 23.976 -> 25: the last line (file 2:40:34.9-2:40:38.6) shows at 2:34:00.3-2:34:03.8.
        assertEquals("Say it just once!", SubtitleCues.activeText(cues, 9_242_000L, 0L, pal))
        assertNull(SubtitleCues.activeText(cues, 9_638_000L, 0L, pal))
        // Plus +30 s offset: the same line 30 s later.
        assertNull(SubtitleCues.activeText(cues, 9_242_000L, 30_000L, pal))
        assertEquals("Say it just once!", SubtitleCues.activeText(cues, 9_272_000L, 30_000L, pal))
        // 25 -> 23.976 stretches: "What's your name?" (file 14:40.720) shows at 15:18.3.
        assertEquals(918_335L, SubtitleTiming.toVideoMs(880_720L, 0L, ntsc))
        assertNull(SubtitleCues.activeText(cues, 881_000L, 0L, ntsc))
        assertEquals("What's your name?", SubtitleCues.activeText(cues, 919_000L, 0L, ntsc))
        // Negative offset with a scale: -60 s.
        assertEquals("What's your name?", SubtitleCues.activeText(cues, 859_000L, -60_000L, ntsc))
        // Normal == the unscaled lookup.
        assertEquals(SubtitleCues.activeText(cues, 66_000L, 0L), SubtitleCues.activeText(cues, 66_000L, 0L, 1.0))
    }

    @Test fun roundTripAndNeighboursInPictureTime() {
        for (sc in SubtitleSpeed.PRESETS.map { it.scale }) for (off in listOf(-1_200_000L, 0L, 6_500L, 1_200_000L)) {
            val sub = 5_000_000L
            assertEquals(sub, SubtitleTiming.toSubMs(SubtitleTiming.toVideoMs(sub, off, sc), off, sc))
        }
        // Gap before "What's your name?" under 25 -> 23.976: next is 15:18.335 picture time.
        val n = SubtitleCues.neighbours(cues, 900_000L, 0L, ntsc)
        assertEquals("What's your name?", n.nextText)
        assertEquals(1, n.nextIndex)
        assertTrue(Math.abs(n.nextInMs!! - 18_335L) <= 5L)
    }

    @Test fun badScalesAndExtremesAreSafe() {
        assertEquals(1_000L, SubtitleTiming.toSubMs(1_000L, 0L, 0.0))
        assertEquals(1_000L, SubtitleTiming.toSubMs(1_000L, 0L, -2.0))
        assertEquals(1_000L, SubtitleTiming.toSubMs(1_000L, 0L, Double.NaN))
        // Clock before the offset: negative file time, nothing shown.
        assertNull(SubtitleCues.activeText(cues, 0L, SubtitleMenu.SYNC_MAX_MS, ntsc))
        // Huge values saturate instead of wrapping.
        assertTrue(SubtitleTiming.toVideoMs(Long.MAX_VALUE / 2, 0L, ntsc) > 0L)
        assertNull(SubtitleCues.activeText(cues, Long.MAX_VALUE / 4, 0L, pal))
    }

    @Test fun cycleAndPersistence() {
        assertEquals(pal, SubtitleSpeed.cycle(1.0, 1), 0.0)
        assertEquals(1.0, SubtitleSpeed.cycle(1.0, -1), 0.0) // clamps, no wrap
        assertEquals(25.0 / 24.0, SubtitleSpeed.cycle(25.0 / 24.0, 1), 0.0)
        assertEquals(1.0, SubtitleSpeed.cycle(pal, -1), 0.0)
        assertEquals(959_040L, SubtitleSpeed.toPpm(pal))
        assertEquals(pal, SubtitleSpeed.fromPpm(959_040L), 0.0)
        assertEquals(ntsc, SubtitleSpeed.fromPpm(SubtitleSpeed.toPpm(ntsc)), 0.0)
        assertEquals(1.0, SubtitleSpeed.fromPpm(null), 0.0)
        assertEquals(1.0, SubtitleSpeed.fromPpm(0L), 0.0)
        assertEquals(1.0, SubtitleSpeed.fromPpm(1_500_000L), 0.0)
        assertTrue(SubtitleSpeed.isNormal(1.0))
        assertFalse(SubtitleSpeed.isNormal(pal))
        assertEquals("", SubtitleSpeed.shortLabel(1.0))
        assertEquals("Speed  ◂ Normal ▸", SubtitleSpeed.rowLabel(1.0))
        assertEquals("Speed  ◂ 23.976 → 25 fps  (×0.95904) ▸   OK resets", SubtitleSpeed.rowLabel(pal))
    }

    @Test fun menuHasSpeedAfterSyncOnlyWhenOn() {
        val en = SubtitleEntry("en", "English", "/x", cached = true)
        assertEquals(listOf(SubItem.Off, SubItem.Server(en), SubItem.Sync, SubItem.Speed), SubtitleMenu.items(listOf(en), 0, true))
        assertEquals(listOf(SubItem.Off, SubItem.Server(en)), SubtitleMenu.items(listOf(en), 0, false))
    }

    @Test fun cutMismatchHonoursSync() {
        // 2:43:00 runtime: unscaled the file fits; stretched 25 -> 23.976 it ends 2:47:30 (> +3 min).
        assertNull(SubtitleMenu.cutMismatchHint(cues, 9_780_000L))
        assertEquals(SubtitleMenu.CUT_MISMATCH_HINT, SubtitleMenu.cutMismatchHint(cues, 9_780_000L, 0L, ntsc))
    }

    @Test fun debugReadout() {
        val base = SubtitleDebugInput(
            selected = "en", loading = false, message = null, cues = cues,
            offsetMs = 0L, scale = 1.0, exoPosMs = 5_000L, anchorMs = 875_000L,
            isTranscode = true, overlayHidden = true,
            fetch = SubtitleFetchInfo("en", "OK 84516 chars, 3 cues", 1_000_000L), nowWallMs = 1_065_000L,
        )
        val l = SubtitleDebug.lines(base)
        assertEquals("lang=en  on=true  loading=false", l[0])
        assertEquals("cues=3  first=1:05.7  last=2:40:38.5", l[1])
        assertEquals("offset=0.0 s  speed=×1.00000 (Normal)", l[2])
        assertEquals("clock=movie 14:40.0 (exo 0:05.0 + anchor 14:35.0, transcode)  -> sub 14:40.0", l[3])
        assertEquals("in gap: next cue #2 in 0:00.7, prev ended 13:30.6 ago", l[4])
        assertEquals("fetch en: OK 84516 chars, 3 cues, 1:05 ago", l[5])
        val on = SubtitleDebug.lines(base.copy(exoPosMs = 6_000L))
        assertEquals("active #2 14:40.7-14:42.6  (overlay hidden while this sheet is open)", on[4])
        val off = SubtitleDebug.lines(base.copy(selected = null, cues = emptyList(), fetch = null))
        assertEquals("lang=-  on=false  loading=false", off[0])
        assertEquals("cues=0", off[1])
        assertEquals("fetch: none yet", off.last())
        val sped = SubtitleDebug.lines(base.copy(scale = ntsc, offsetMs = -6_500L))
        assertEquals("offset=-6.5 s  speed=×1.04271 (25 → 23.976 fps)", sped[2])
    }
}
