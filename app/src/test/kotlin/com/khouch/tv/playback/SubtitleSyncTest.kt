package com.khouch.tv.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

// The overlay's clock is PlaybackAnchor.absoluteMs(transcodeAnchorMs, exo.currentPosition)
// (vm.absMs) fed to SubtitleCues.activeText with the manual sync offset.
// Cues below are an excerpt of the real file the owner hit (Dil Se.., movie
// 24805, en): numeric ids, multi-line cues, hh:mm:ss.mmm, and the ~7 min
// song gap with no cues between 00:07:18 and 00:14:40.
class SubtitleSyncTest {
    private val excerpt = """WEBVTT

1
00:01:05.703 --> 00:01:09.334
Halt... Open up.
Just a minute sir.

2
00:01:10.343 --> 00:01:13.141
This man's in a hurry.

60
00:07:14.607 --> 00:07:18.043
This must be the
shortest love story.

61
00:14:40.720 --> 00:14:42.653
What's your name?

1266
02:40:34.867 --> 02:40:38.564
Say it just once!
"""
    private val cues = WebVtt.parse(excerpt)

    private fun overlay(anchorMs: Long, exoPosMs: Long, offsetMs: Long = 0L) =
        SubtitleCues.activeText(cues, PlaybackAnchor.absoluteMs(anchorMs, exoPosMs), offsetMs)

    @Test fun parsesRealExcerpt() {
        assertEquals(5, cues.size)
        assertEquals(65_703L, cues[0].startMs)
        assertEquals("Halt... Open up.\nJust a minute sir.", cues[0].text)
        assertEquals(9_638_564L, cues.last().endMs)
    }

    @Test fun directPlayUsesPlayerPosition() {
        assertEquals("Halt... Open up.\nJust a minute sir.", overlay(0, 66_000))
        assertNull(overlay(0, 64_000))
    }

    @Test fun anchoredTranscodeAddsAnchorOnce() {
        // t=600 s, exo at 5 s: the clock is 605 s, not 1205 s.
        assertEquals(605_000L, PlaybackAnchor.absoluteMs(600_000, 5_000))
        // Anchor at 7:10, exo 6 s in -> 7:16 -> the love-story line.
        assertEquals("This must be the\nshortest love story.", overlay(430_000, 6_000))
        // Anchor 14:30 + 11 s -> 14:41.
        assertEquals("What's your name?", overlay(870_000, 11_000))
    }

    @Test fun reanchorAndAudioRestartFollowTheNewAnchor() {
        // Seek past the encoded edge / audio-track change: new transcode at t=880,
        // exo restarts at 0. The lookup is stateless, so jumping back works too.
        assertNull(overlay(880_000, 0))
        assertEquals("What's your name?", overlay(870_000, 11_000))
        assertEquals("Halt... Open up.\nJust a minute sir.", overlay(60_000, 6_000))
        assertEquals("This man's in a hurry.", overlay(0, 71_000))
    }

    @Test fun songGapShowsNothingAndOffsetFixesADifferentCut() {
        // The owner switched subtitles on ~12 min in: the cue timeline is in its
        // song gap there, so nothing showed even though the file loaded fine.
        assertNull(overlay(0, 12 * 60_000L))
        // Subtitles 6 min ahead of the picture (a different cut): +6:00 sync
        // makes the line at file time 14:41 appear at picture time 20:41.
        assertEquals("What's your name?", overlay(0, 14 * 60_000L + 41_000))
        assertNull(overlay(0, 14 * 60_000L + 41_000, 360_000))
        assertEquals("What's your name?", overlay(0, 20 * 60_000L + 41_000, 360_000))
    }

    @Test fun neighboursInTheSongGap() {
        // 12:00 picture time: last line ended 7:18.043, next starts 14:40.720.
        val n = SubtitleCues.neighbours(cues, 720_000)
        assertEquals(720_000L - 438_043L, n.prevAgoMs)
        assertEquals(880_720L - 720_000L, n.nextInMs)
        assertEquals("What's your name?", n.nextText)
        // Before the first cue: no previous; after the last: no next.
        assertNull(SubtitleCues.neighbours(cues, 0).prevAgoMs)
        assertEquals(65_703L, SubtitleCues.neighbours(cues, 0).nextInMs)
        assertNull(SubtitleCues.neighbours(cues, 9_700_000).nextInMs)
        // Offset shifts it like the overlay: +60 s makes the next line 60 s later.
        assertEquals(880_720L - 720_000L + 60_000L, SubtitleCues.neighbours(cues, 720_000, 60_000).nextInMs)
    }

    @Test fun realFileWhenAvailable() {
        val path = System.getenv("KHOUCH_TEST_VTT") ?: "/opt/docker/iptv-webui/data/subtitles/movie_24805_en.vtt"
        val f = java.io.File(path)
        assumeTrue(f.canRead())
        val all = WebVtt.parse(f.readText())
        val timingLines = f.readLines().count { it.contains("-->") }
        assertEquals(timingLines, all.size)
        assertEquals(65_703L, all.first().startMs)
        assertEquals(9_638_564L, all.last().endMs)
        assertTrue(all.zipWithNext().all { (a, b) -> a.startMs <= b.startMs })
        assertNull(SubtitleCues.activeText(all, 12 * 60_000L))
        assertEquals("What's your name?", SubtitleCues.activeText(all, PlaybackAnchor.absoluteMs(870_000, 11_000)))
        assertNull(SubtitleMenu.cutMismatchHint(all, 9_780_000))
    }

    // --- UI state reducer -------------------------------------------------
    private val en = SubtitleEntry("en", "English", "/x/en.vtt", cached = false)
    private val hi = SubtitleEntry("hi", "Hindi", "/x/hi.vtt", cached = false)

    @Test fun selectionSurvivesOptionRefreshAndKeepsCachedMark() {
        var s = SubtitleState.withOptions(SubtitleUi(), listOf(en, hi))
        s = SubtitleState.loading(s)
        assertTrue(s.loading)
        s = SubtitleState.loaded(s, "en", "English subtitles on")
        assertEquals("en", s.selected)
        assertFalse(s.loading)
        assertTrue(s.options.first { it.lang == "en" }.cached)
        // A later list refresh (server still says not cached) keeps both.
        s = SubtitleState.withOptions(s, listOf(en, hi))
        assertEquals("en", s.selected)
        assertTrue(s.options.first { it.lang == "en" }.cached)
    }

    @Test fun repickOfShowingLanguageIsNoop() {
        val s = SubtitleState.loaded(SubtitleState.withOptions(SubtitleUi(), listOf(en)), "en", null)
        assertTrue(SubtitleState.isNoop(s, "en", hasCues = true))
        assertFalse(SubtitleState.isNoop(s, "en", hasCues = false))
        assertFalse(SubtitleState.isNoop(s, "hi", hasCues = true))
        assertFalse(SubtitleState.isNoop(s, null, hasCues = true))
        assertFalse(SubtitleState.isNoop(SubtitleState.loading(s), "en", hasCues = true))
    }

    @Test fun failedFetchKeepsCurrentSelection() {
        val on = SubtitleState.loaded(SubtitleState.withOptions(SubtitleUi(), listOf(en, hi)), "en", null)
        val busy = SubtitleState.failed(SubtitleState.loading(on), "hi", SubtitleResult.Busy(10))
        assertEquals("en", busy.selected)
        assertEquals(2, busy.options.size)
        val gone = SubtitleState.failed(SubtitleState.loading(on), "hi", SubtitleResult.NotFound)
        assertEquals("en", gone.selected)
        assertEquals(listOf("en"), gone.options.map { it.lang })
        assertNull(SubtitleState.off(on).selected)
    }
}
