package com.khouch.phone.ui.player

import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Timeline
import androidx.media3.test.utils.StubPlayer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class AbsolutePlayerTest {
    // Raw ExoPlayer stand-in: local (playlist-relative) position/duration.
    private class FakeExo(var pos: Long, var dur: Long) : StubPlayer() {
        val seeks = mutableListOf<Long>()
        override fun getCurrentPosition() = pos
        override fun getContentPosition() = pos
        override fun getBufferedPosition() = pos
        override fun getContentBufferedPosition() = pos
        override fun getDuration() = dur
        override fun getSeekForwardIncrement() = 10_000L
        override fun getSeekBackIncrement() = 10_000L
        override fun getCurrentMediaItemIndex() = 0
        override fun seekTo(mediaItemIndex: Int, positionMs: Long, seekCommand: Int, isRepeatingCurrentItem: Boolean) {
            seeks += positionMs
        }
        override fun getCurrentTimeline(): Timeline = object : Timeline() {
            override fun getWindowCount() = 1
            override fun getWindow(i: Int, w: Window, d: Long): Window =
                w.set(Any(), MediaItem.EMPTY, null, C.TIME_UNSET, C.TIME_UNSET, C.TIME_UNSET,
                    true, false, null, 0L, dur * 1000L, 0, 0, 0L)
            override fun getPeriodCount() = 1
            override fun getPeriod(i: Int, p: Period, set: Boolean): Period =
                p.set(null, null, 0, dur * 1000L, 0L)
            override fun getIndexOfPeriod(uid: Any) = 0
            override fun getUidOfPeriod(i: Int): Any = 0
        }
    }

    private class Harness(
        val exo: FakeExo,
        var anchor: Long = 0L,
        var full: Long = 0L,
        var transcode: Boolean = true,
        var ready: Boolean = true,
    ) {
        val reanchors = mutableListOf<Long>()
        var nativeSeeks = 0
        val player = AbsolutePlayer(
            exo, { anchor }, { full }, { transcode }, { ready },
            onReanchor = { reanchors += it }, onNativeSeek = { nativeSeeks++ },
        )
    }

    @Test fun positionsAndDurationAreAbsoluteOnAnchoredTranscode() {
        val h = Harness(FakeExo(pos = 10_000, dur = 180_000), anchor = 2_400_000, full = 7_200_000)
        assertEquals(2_410_000L, h.player.currentPosition)
        assertEquals(7_200_000L, h.player.duration)
        // timeline window (what PlayerControlView reads) agrees
        val w = h.player.currentTimeline.getWindow(0, Timeline.Window())
        assertEquals(7_200_000_000L, w.durationUs)
    }

    @Test fun unknownRuntimeUsesAnchorPlusEncodedEdge() {
        val h = Harness(FakeExo(pos = 0, dur = 180_000), anchor = 2_400_000, full = 0)
        assertEquals(2_580_000L, h.player.duration)
        assertEquals(2_580_000_000L, h.player.currentTimeline.getWindow(0, Timeline.Window()).durationUs)
    }

    @Test fun directPlayPassesTimelineThroughAndPrefersRawDuration() {
        val h = Harness(FakeExo(pos = 5_000, dur = 6_000_000), anchor = 0, full = 7_200_000, transcode = false)
        assertEquals(6_000_000L, h.player.duration)
        assertSame(h.exo.currentTimeline.javaClass, h.player.currentTimeline.javaClass)
        h.player.seekTo(123_000)
        assertEquals(listOf(123_000L), h.exo.seeks)
    }

    @Test fun seekInsideEncodedWindowIsNativeAndTranslated() {
        val h = Harness(FakeExo(pos = 0, dur = 180_000), anchor = 2_400_000, full = 7_200_000)
        h.player.seekTo(2_460_000)
        assertEquals(listOf(60_000L), h.exo.seeks)
        assertEquals(1, h.nativeSeeks)
        assertTrue(h.reanchors.isEmpty())
    }

    @Test fun seekOutsideWindowReanchorsInsteadOfSeeking() {
        val h = Harness(FakeExo(pos = 0, dur = 180_000), anchor = 2_400_000, full = 7_200_000)
        h.player.seekTo(3_600_000) // past the encoded edge
        h.player.seekTo(1_000_000) // before the anchor
        assertTrue(h.exo.seeks.isEmpty())
        assertEquals(listOf(3_600_000L, 1_000_000L), h.reanchors)
    }

    @Test fun seeksIgnoredWhileNotReady() {
        val h = Harness(FakeExo(pos = 0, dur = 180_000), anchor = 2_400_000, full = 7_200_000, ready = false)
        h.player.seekTo(2_460_000)
        h.player.seekTo(3_600_000)
        assertTrue(h.exo.seeks.isEmpty())
        assertTrue(h.reanchors.isEmpty())
    }

    @Test fun seekForwardUsesAbsolutePositionPlusIncrement() {
        val h = Harness(FakeExo(pos = 20_000, dur = 180_000), anchor = 2_400_000, full = 7_200_000)
        h.player.seekForward()
        assertEquals(listOf(30_000L), h.exo.seeks)
        h.player.seekBack()
        assertEquals(listOf(30_000L, 10_000L), h.exo.seeks)
    }

    @Test fun timeUnsetSeekPassesThrough() {
        val h = Harness(FakeExo(pos = 0, dur = 180_000), anchor = 2_400_000, full = 7_200_000)
        h.player.seekTo(C.TIME_UNSET)
        assertEquals(listOf(C.TIME_UNSET), h.exo.seeks)
        assertFalse(h.reanchors.isNotEmpty())
    }
}
