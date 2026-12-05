package com.khouch.tv.playback

import com.khouch.tv.playback.PreviewSource.BACKDROP
import com.khouch.tv.playback.PreviewSource.STREAM
import com.khouch.tv.playback.PreviewSource.TRAILER
import com.khouch.tv.playback.TilePreviewEffect.CancelDwell
import com.khouch.tv.playback.TilePreviewEffect.StartDwell
import com.khouch.tv.playback.TilePreviewEffect.StartSource
import com.khouch.tv.playback.TilePreviewEffect.StopPlayer
import com.khouch.tv.playback.TilePreviewEffect.StopServerStream
import com.khouch.tv.playback.TilePreviewEvent.Blur
import com.khouch.tv.playback.TilePreviewEvent.Cancel
import com.khouch.tv.playback.TilePreviewEvent.DwellElapsed
import com.khouch.tv.playback.TilePreviewEvent.Ended
import com.khouch.tv.playback.TilePreviewEvent.FirstFrame
import com.khouch.tv.playback.TilePreviewEvent.Focus
import com.khouch.tv.playback.TilePreviewEvent.SourceFailed
import com.khouch.tv.ui.common.TilePreviewMeta
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TilePreviewLogicTest {
    private val L = TilePreviewLogic

    private fun run(vararg events: TilePreviewEvent): Pair<TilePreviewState, List<TilePreviewEffect>> {
        var s: TilePreviewState = TilePreviewState.Idle
        val all = mutableListOf<TilePreviewEffect>()
        for (e in events) {
            val (n, fx) = L.reduce(s, e)
            s = n
            all += fx
        }
        return s to all
    }

    @Test fun plan_order_and_backdrop_always_last() {
        assertEquals(listOf(TRAILER, STREAM, BACKDROP), L.plan(trailerUsable = true, streamUsable = true))
        assertEquals(listOf(STREAM, BACKDROP), L.plan(trailerUsable = false, streamUsable = true))
        assertEquals(listOf(TRAILER, BACKDROP), L.plan(trailerUsable = true, streamUsable = false))
        assertEquals(listOf(BACKDROP), L.plan(trailerUsable = false, streamUsable = false))
    }

    @Test fun fast_scroll_only_restarts_timers_never_a_source() {
        val (s, fx) = run(Focus("a", true), Focus("b", true), Focus("c", true), Blur("a"), Blur("b"), Focus("d", true))
        assertEquals(TilePreviewState.Dwelling("d"), s)
        assertTrue(fx.none { it is StartSource || it is StopServerStream })
        assertEquals(listOf("a", "b", "c", "d"), fx.filterIsInstance<StartDwell>().map { it.key })
        // Each new focus cancels the previous dwell timer.
        assertEquals(3, fx.count { it == CancelDwell })
    }

    @Test fun dwell_for_a_tile_that_lost_focus_is_ignored() {
        val (s, fx) = run(Focus("a", true), Focus("b", true), DwellElapsed("a", listOf(TRAILER, BACKDROP)))
        assertEquals(TilePreviewState.Dwelling("b"), s)
        assertTrue(fx.none { it is StartSource })
    }

    @Test fun dwell_expands_and_starts_the_first_source() {
        val (s, fx) = run(Focus("a", true), DwellElapsed("a", listOf(TRAILER, STREAM, BACKDROP)))
        assertEquals(TilePreviewState.Expanded("a", listOf(TRAILER, STREAM, BACKDROP), 0, false), s)
        assertEquals(StartSource("a", TRAILER), fx.last())
    }

    @Test fun trailer_fails_then_stream_then_backdrop() {
        val plan = listOf(TRAILER, STREAM, BACKDROP)
        var (s, fx) = run(Focus("a", true), DwellElapsed("a", plan), SourceFailed("a", TRAILER))
        assertEquals(STREAM, (s as TilePreviewState.Expanded).source)
        assertEquals(listOf(StopPlayer, StartSource("a", STREAM)), fx.takeLast(2))
        val (s2, fx2) = L.reduce(s, SourceFailed("a", STREAM))
        assertEquals(BACKDROP, (s2 as TilePreviewState.Expanded).source)
        // A failed stream preview is stopped on the server too.
        assertEquals(listOf(StopPlayer, StopServerStream, StartSource("a", BACKDROP)), fx2)
        // The backdrop never fails onward.
        assertEquals(s2 to emptyList<TilePreviewEffect>(), L.reduce(s2, SourceFailed("a", BACKDROP)))
    }

    @Test fun stale_failure_or_frame_from_an_old_source_is_ignored() {
        val (s, _) = run(Focus("a", true), DwellElapsed("a", listOf(TRAILER, STREAM, BACKDROP)), SourceFailed("a", TRAILER))
        assertEquals(s to emptyList<TilePreviewEffect>(), L.reduce(s, SourceFailed("a", TRAILER)))
        assertEquals(s to emptyList<TilePreviewEffect>(), L.reduce(s, FirstFrame("a", TRAILER)))
        assertEquals(s to emptyList<TilePreviewEffect>(), L.reduce(s, FirstFrame("b", STREAM)))
    }

    @Test fun first_frame_marks_playing() {
        val (s, _) = run(Focus("a", true), DwellElapsed("a", listOf(STREAM, BACKDROP)), FirstFrame("a", STREAM))
        assertTrue((s as TilePreviewState.Expanded).playing)
    }

    @Test fun moving_focus_stops_playback_and_the_server_stream_at_once() {
        val (s, fx) = run(Focus("a", true), DwellElapsed("a", listOf(STREAM, BACKDROP)), FirstFrame("a", STREAM), Focus("b", true))
        assertEquals(TilePreviewState.Dwelling("b"), s)
        assertEquals(listOf(StopPlayer, StopServerStream, StartDwell("b")), fx.takeLast(3))
        val (s2, fx2) = run(Focus("a", true), DwellElapsed("a", listOf(TRAILER, BACKDROP)), Blur("a"))
        assertEquals(TilePreviewState.Idle, s2)
        assertEquals(listOf(StopPlayer), fx2.takeLast(1))
    }

    @Test fun cancel_and_disabled_stop_everything() {
        val (s, fx) = run(Focus("a", true), DwellElapsed("a", listOf(STREAM, BACKDROP)), Cancel)
        assertEquals(TilePreviewState.Idle, s)
        assertEquals(listOf(StopPlayer, StopServerStream), fx.takeLast(2))
        val (s2, fx2) = run(Focus("a", false))
        assertEquals(TilePreviewState.Idle, s2)
        assertTrue(fx2.isEmpty())
        val (s3, fx3) = run(Focus("a", true), Focus("b", false))
        assertEquals(TilePreviewState.Idle, s3)
        assertEquals(CancelDwell, fx3.last())
    }

    @Test fun refocusing_the_same_tile_keeps_it() {
        val (s, _) = run(Focus("a", true), DwellElapsed("a", listOf(TRAILER, BACKDROP)))
        assertEquals(s to emptyList<TilePreviewEffect>(), L.reduce(s, Focus("a", true)))
    }

    @Test fun ended_releases_the_player_and_pans() {
        val (s, fx) = run(Focus("a", true), DwellElapsed("a", listOf(TRAILER, STREAM, BACKDROP)), FirstFrame("a", TRAILER), Ended("a", TRAILER))
        assertEquals(BACKDROP, (s as TilePreviewState.Expanded).source)
        assertFalse(s.playing)
        assertEquals(StopPlayer, fx.last())
        val (s2, fx2) = run(Focus("a", true), DwellElapsed("a", listOf(STREAM, BACKDROP)), Ended("a", STREAM))
        assertEquals(BACKDROP, (s2 as TilePreviewState.Expanded).source)
        assertEquals(listOf(StopPlayer, StopServerStream), fx2.takeLast(2))
    }

    @Test fun empty_plan_falls_back_to_backdrop() {
        val (s, fx) = run(Focus("a", true), DwellElapsed("a", emptyList()))
        assertEquals(BACKDROP, (s as TilePreviewState.Expanded).source)
        assertEquals(StartSource("a", BACKDROP), fx.last())
    }

    @Test fun eligibility_dwell_and_width() {
        assertTrue(L.eligibleMode("movie"))
        assertTrue(L.eligibleMode("series"))
        for (m in listOf(null, "live", "disk", "__collection", "__more")) assertFalse(m.toString(), L.eligibleMode(m))
        assertEquals(2_500L, L.dwellOrDefault(null))
        assertEquals(1_500L, L.dwellOrDefault(1_500L))
        assertEquals(2_500L, L.dwellOrDefault(10L))
        assertEquals(362.67f, L.expandedWidthDp(136f), 0.01f)
    }

    @Test fun back_off_only_when_someone_is_watching() {
        assertTrue(L.backOffOn(409, "viewer"))
        assertTrue(L.backOffOn(409, "live-viewer"))
        assertTrue(L.backOffOn(409, "download"))
        assertFalse(L.backOffOn(409, "superseded")) // a newer focus of ours won: not someone watching
        assertTrue(L.backOffOn(409, null))
        for (r in listOf("provider", "play", "preview", "cooldown")) assertFalse(r, L.backOffOn(409, r))
        assertFalse(L.backOffOn(403, "viewer"))
        assertFalse(L.backOffOn(503, null))
    }

    @Test fun meta_line() {
        assertEquals("2021  ·  ★ 7.1  ·  PG-13  ·  1h 52m", TilePreviewMeta.line("2021", 7.1, "PG-13", 112, series = false))
        assertEquals("2020  ·  TV-14", TilePreviewMeta.line("2020-05-01", 0.0, "TV-14", 45, series = true))
        assertEquals("45m", TilePreviewMeta.line(null, null, " ", 45, series = false))
        assertEquals("", TilePreviewMeta.line("", null, null, null, series = false))
    }

    @Test fun panRunsOnceAndResumesWhereItStopped() {
        assertEquals(TilePreviewLogic.PAN_DURATION_MS, TilePreviewLogic.panRemainingMs(-1f))
        assertEquals(TilePreviewLogic.PAN_DURATION_MS / 2, TilePreviewLogic.panRemainingMs(0f))
        // At the end it holds still: nothing left to animate (no repeat / reverse).
        assertEquals(0, TilePreviewLogic.panRemainingMs(1f))
        assertEquals(0, TilePreviewLogic.panRemainingMs(1.5f))
        assertEquals(TilePreviewLogic.PAN_DURATION_MS, TilePreviewLogic.panRemainingMs(-3f))
    }

    @Test fun focusRedispatchedOnlyWhenComingBackWithATileFocused() {
        val f = TilePreviewFocus()
        f.focus("a")
        assertEquals(null, f.setStarted(true)) // already started: no re-dispatch
        assertEquals(null, f.setStarted(false))
        assertEquals("a", f.setStarted(true))
        f.setStarted(false)
        f.blur("a")
        assertEquals(null, f.setStarted(true)) // nothing focused any more
        f.focus("b")
        f.blur("a") // a stale blur doesn't clear the newer focus
        f.setStarted(false)
        assertEquals("b", f.setStarted(true))
    }

    @Test fun restoredFocusIsQuietUntilFocusMoves() {
        val f = TilePreviewFocus()
        f.armQuiet("a")
        assertEquals(false, f.focus("a")) // BACK from a detail put focus back: no dwell
        assertEquals("a", f.focusedKey)
        f.setStarted(false)
        assertEquals(null, f.setStarted(true)) // nor after the app resumes
        f.blur("a")
        assertEquals(true, f.focus("b")) // the user moved: normal dwell
        assertEquals(true, f.focus("a")) // and back again: the user's own focus
    }

    @Test fun quietIsForTheArmedTileAndOnlyOnce() {
        val f = TilePreviewFocus()
        f.armQuiet("a")
        assertEquals(true, f.focus("b")) // another tile took focus first: the arm is dropped
        assertEquals(true, f.focus("a"))
        f.armQuiet("c")
        f.clearQuiet("x") // another restore's cleanup leaves this arm alone
        assertEquals(false, f.focus("c"))
        f.armQuiet("d")
        f.clearQuiet("d") // the restore gave up
        assertEquals(true, f.focus("d"))
    }

    @Test fun heldQuietCoversEveryFocusUntilCleared() {
        val f = TilePreviewFocus()
        f.holdQuiet() // a top fallback: rail 0's entry redirect lands somewhere
        assertEquals(false, f.focus("a"))
        assertEquals(true, f.focusedQuietly)
        assertEquals(false, f.focus("b"))
        f.clearQuiet("b") // a key arm's cleanup doesn't end the hold
        assertEquals(false, f.focus("b"))
        f.releaseHold()
        f.setStarted(false)
        assertEquals(null, f.setStarted(true)) // "b" was a restore: still quiet
        assertEquals(true, f.focus("c"))
    }

    @Test fun dwellSoundIsCarriedIntoTheExpandedState() {
        val (s, _) = TilePreviewLogic.reduce(TilePreviewState.Dwelling("a"), DwellElapsed("a", listOf(TRAILER, BACKDROP), sound = false))
        assertEquals(false, (s as TilePreviewState.Expanded).sound)
        // Falling back keeps it.
        val (s2, _) = TilePreviewLogic.reduce(s, SourceFailed("a", TRAILER))
        assertEquals(false, (s2 as TilePreviewState.Expanded).sound)
    }

    @Test fun resumePlansStreamFirstThenTrailer() {
        assertEquals(listOf(STREAM, TRAILER, BACKDROP), TilePreviewLogic.plan(trailerUsable = true, streamUsable = true, resume = true))
        assertEquals(listOf(STREAM, BACKDROP), TilePreviewLogic.plan(trailerUsable = false, streamUsable = true, resume = true))
        // Non-resume ordering unchanged.
        assertEquals(listOf(TRAILER, STREAM, BACKDROP), TilePreviewLogic.plan(trailerUsable = true, streamUsable = true))
        assertEquals(listOf(TRAILER, STREAM, BACKDROP), TilePreviewLogic.plan(trailerUsable = true, streamUsable = true, resume = false))
    }

    @Test fun resumeWhileBackedOffGoesStraightToTheTrailer() {
        assertEquals(listOf(TRAILER, BACKDROP), TilePreviewLogic.plan(trailerUsable = true, streamUsable = false, resume = true))
        assertEquals(listOf(BACKDROP), TilePreviewLogic.plan(trailerUsable = false, streamUsable = false, resume = true))
    }

    @Test fun resumeStreamFailsThenTrailerPlaysThenPan() {
        val plan = TilePreviewLogic.plan(trailerUsable = true, streamUsable = true, resume = true)
        val (s1, fx1) = TilePreviewLogic.reduce(TilePreviewState.Dwelling("a"), DwellElapsed("a", plan))
        assertEquals(STREAM, (s1 as TilePreviewState.Expanded).source)
        assertEquals(listOf(StartSource("a", STREAM)), fx1)
        // 409 / timeout / no first frame / 410: stop the player + server stream, then the trailer.
        val (s2, fx2) = TilePreviewLogic.reduce(s1, SourceFailed("a", STREAM))
        assertEquals(TRAILER, (s2 as TilePreviewState.Expanded).source)
        assertEquals(listOf(StopPlayer, StopServerStream, StartSource("a", TRAILER)), fx2)
        val (s3, fx3) = TilePreviewLogic.reduce(s2, SourceFailed("a", TRAILER))
        assertEquals(BACKDROP, (s3 as TilePreviewState.Expanded).source)
        assertEquals(listOf(StopPlayer, StartSource("a", BACKDROP)), fx3)
    }

    @Test fun resumeDetection() {
        assertTrue(TilePreviewLogic.hasResume("movie", 1, 600.0, 6000.0, emptySet()))
        assertTrue(TilePreviewLogic.hasResume("movie", 1, 600.0, 0.0, emptySet())) // duration unknown
        assertFalse(TilePreviewLogic.hasResume("movie", 1, 59.0, 6000.0, emptySet()))
        assertFalse(TilePreviewLogic.hasResume("movie", 1, 5400.0, 6000.0, emptySet())) // >= 90 %: finished
        assertFalse(TilePreviewLogic.hasResume("movie", 1, null, null, emptySet()))
        assertTrue(TilePreviewLogic.hasResume("series", 42, null, null, setOf("42")))
        assertTrue(TilePreviewLogic.hasResume("series", 42, null, null, setOf("042")))
        assertFalse(TilePreviewLogic.hasResume("series", 42, null, null, setOf("7", "x")))
        assertFalse(TilePreviewLogic.hasResume("live", 42, 600.0, 6000.0, setOf("42")))
    }

    // --- Handoff: OK on a tile playing the title stream goes into the real player.

    private fun expanded(src: PreviewSource, playing: Boolean) =
        TilePreviewState.Expanded("k", listOf(src, BACKDROP), 0, playing = playing)

    @Test fun handOffOnlyForAPlayingStreamOnThatTile() {
        assertTrue(L.canHandOff(expanded(STREAM, true), "k"))
        assertFalse(L.canHandOff(expanded(STREAM, false), "k")) // no frame yet: detail as before
        assertFalse(L.canHandOff(expanded(TRAILER, true), "k"))
        assertFalse(L.canHandOff(expanded(BACKDROP, true), "k"))
        assertFalse(L.canHandOff(expanded(STREAM, true), "other"))
        assertFalse(L.canHandOff(TilePreviewState.Dwelling("k"), "k"))
        assertFalse(L.canHandOff(TilePreviewState.Idle, "k"))
        assertFalse(L.canHandOff(expanded(STREAM, true), null))
    }

    @Test fun handOffStopsThePlayerButLeavesTheServerSessionToTheRealPlay() {
        val (s, fx) = L.reduce(expanded(STREAM, true), TilePreviewEvent.HandOff("k"))
        assertEquals(TilePreviewState.Idle, s)
        assertEquals(listOf<TilePreviewEffect>(StopPlayer), fx)
        // Not a stream tile: nothing happens (the caller falls back to the detail page).
        val t = expanded(TRAILER, true)
        assertEquals(t to emptyList<TilePreviewEffect>(), L.reduce(t, TilePreviewEvent.HandOff("k")))
    }

    @Test fun handoffTargetMovieAtPreviewSpot() {
        val t = L.handoffTarget(TilePreviewStream("movie", 501, null, "mkv", 600), 12_345)
        assertEquals(TilePreviewPlay("movie", 501, "mp4", 0, 612_345), t)
    }

    @Test fun handoffTargetSeriesEpisodeWithParentAndContainer() {
        val t = L.handoffTarget(TilePreviewStream("series", 7012, 701, "mkv", 0), 4_000)
        assertEquals(TilePreviewPlay("series", 7012, "mkv", 701, 4_000), t)
    }

    @Test fun handoffTargetNeedsIds() {
        assertEquals(null, L.handoffTarget(TilePreviewStream("movie", null, null, null, 600), 0))
        assertEquals(null, L.handoffTarget(TilePreviewStream("series", 7012, null, "mkv", 0), 0))
        assertEquals(null, L.handoffTarget(TilePreviewStream("series", 7012, 701, null, 0), 0))
        assertEquals(null, L.handoffTarget(TilePreviewStream("series", 7012, 701, "../x", 0), 0))
        assertEquals(null, L.handoffTarget(TilePreviewStream("live", 5, null, "ts", 0), 0))
        // Negative inputs clamp to the source start.
        assertEquals(0L, L.handoffTarget(TilePreviewStream("movie", 1, null, null, -5), -9)?.startMs)
    }
}
