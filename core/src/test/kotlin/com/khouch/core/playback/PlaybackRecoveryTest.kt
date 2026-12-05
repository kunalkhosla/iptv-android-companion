package com.khouch.core.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackRecoveryTest {
    @Test fun classify410IsDisplacedEvenWithBadStatusCode() {
        assertEquals(PlaybackErrorKind.DISPLACED, PlaybackErrorPolicy.classify(2004, 410))
    }

    @Test fun classifyKinds() {
        assertEquals(PlaybackErrorKind.TRANSIENT, PlaybackErrorPolicy.classify(2001))
        assertEquals(PlaybackErrorKind.TRANSIENT, PlaybackErrorPolicy.classify(2002))
        assertEquals(PlaybackErrorKind.TRANSIENT, PlaybackErrorPolicy.classify(2004, 503))
        assertEquals(PlaybackErrorKind.SLOT_BUSY, PlaybackErrorPolicy.classify(2004, 458))
        assertEquals(PlaybackErrorKind.SLOT_BUSY, PlaybackErrorPolicy.classify(2004, 429))
        assertEquals(PlaybackErrorKind.REJECTED, PlaybackErrorPolicy.classify(2004, 403))
        assertEquals(PlaybackErrorKind.OTHER, PlaybackErrorPolicy.classify(2004, 404))
        assertEquals(PlaybackErrorKind.BEHIND_LIVE_WINDOW, PlaybackErrorPolicy.classify(1002))
        assertEquals(PlaybackErrorKind.DECODER, PlaybackErrorPolicy.classify(4003))
        assertEquals(PlaybackErrorKind.DECODER, PlaybackErrorPolicy.classify(5001))
        assertEquals(PlaybackErrorKind.OTHER, PlaybackErrorPolicy.classify(3001))
    }

    @Test fun displacedNeverRetries() {
        assertEquals(RecoveryAction.ShowDisplaced, PlaybackErrorPolicy.decide(PlaybackErrorKind.DISPLACED, 0, false))
        assertEquals(RecoveryAction.ShowDisplaced, PlaybackErrorPolicy.decide(PlaybackErrorKind.DISPLACED, 0, true))
    }

    @Test fun transientBacksOffThenFallsBackThenGivesUp() {
        val delays = (0 until 4).map {
            (PlaybackErrorPolicy.decide(PlaybackErrorKind.TRANSIENT, it, false) as RecoveryAction.Retry).delayMs
        }
        assertEquals(listOf(1000L, 3000L, 6000L, 10000L), delays)
        assertEquals(RecoveryAction.FallbackTranscode, PlaybackErrorPolicy.decide(PlaybackErrorKind.TRANSIENT, 4, false))
        assertEquals(RecoveryAction.GiveUp, PlaybackErrorPolicy.decide(PlaybackErrorKind.TRANSIENT, 4, true))
    }

    @Test fun nonTransientFallsBackOnceThenGivesUp() {
        for (k in listOf(PlaybackErrorKind.DECODER, PlaybackErrorKind.REJECTED, PlaybackErrorKind.OTHER)) {
            assertEquals(RecoveryAction.FallbackTranscode, PlaybackErrorPolicy.decide(k, 0, false))
            assertEquals(RecoveryAction.GiveUp, PlaybackErrorPolicy.decide(k, 0, true))
        }
    }

    @Test fun behindLiveWindowRetriesImmediatelyBounded() {
        assertEquals(RecoveryAction.Retry(0L), PlaybackErrorPolicy.decide(PlaybackErrorKind.BEHIND_LIVE_WINDOW, 0, true))
        assertEquals(RecoveryAction.GiveUp, PlaybackErrorPolicy.decide(PlaybackErrorKind.BEHIND_LIVE_WINDOW, 4, true))
    }

    @Test fun absoluteAndAnchorSecs() {
        assertEquals(4_210_000L, PlaybackAnchor.absoluteMs(4_200_000L, 10_000L))
        assertEquals(0L, PlaybackAnchor.absoluteMs(0L, -5L))
        assertEquals(0, PlaybackAnchor.anchorSecs(4_999L))
        assertEquals(5, PlaybackAnchor.anchorSecs(5_000L))
        assertEquals(4210, PlaybackAnchor.anchorSecs(4_210_900L))
    }

    @Test fun localSeekWithinWindowOrReanchor() {
        // anchor 40:00, encoded 3 min so far
        val a = 2_400_000L
        assertEquals(60_000L, PlaybackAnchor.localSeekMs(a, a + 60_000L, 180_000L))
        assertNull(PlaybackAnchor.localSeekMs(a, a - 1L, 180_000L)) // before anchor
        assertNull(PlaybackAnchor.localSeekMs(a, a + 179_000L, 180_000L)) // at the edge
        assertEquals(500_000L, PlaybackAnchor.localSeekMs(0L, 500_000L, PlaybackAnchor.NO_DURATION))
    }

    @Test fun errorRestartDoesNotClobberLargerResume() {
        // restarted at 0:10 while the saved resume is 1:10:00
        assertFalse(PlaybackAnchor.shouldSaveProgress(10_000L, 4_200_000L, true))
        assertTrue(PlaybackAnchor.shouldSaveProgress(10_000L, 4_200_000L, false))
        assertTrue(PlaybackAnchor.shouldSaveProgress(4_201_000L, 4_200_000L, true))
        assertTrue(PlaybackAnchor.shouldSaveProgress(10_000L, 0L, true))
        assertTrue(PlaybackAnchor.shouldSaveProgress(PlaybackAnchor.SUSPECT_PROGRESS_MS, 4_200_000L, true))
    }

    @Test fun upNextUsesTrueDuration() {
        // 2h episode, exo says 14 min encoded, abs position 13:50 -> not near end
        assertEquals(7_200_000L - 830_000L, PlaybackAnchor.remainingMs(7_200_000L, 840_000L, 830_000L, true))
        // unknown true duration on a transcode: no card
        assertNull(PlaybackAnchor.remainingMs(0L, 840_000L, 830_000L, true))
        // direct playback may use exo.duration
        assertEquals(10_000L, PlaybackAnchor.remainingMs(0L, 840_000L, 830_000L, false))
    }

    @Test fun slotBusyBacksOffThroughLadderBeforeFallback() {
        for (a in 0 until 4) {
            assertTrue(PlaybackErrorPolicy.decide(PlaybackErrorKind.SLOT_BUSY, a, false) is RecoveryAction.Retry)
        }
        // total backoff covers the ~6 s server slot release
        assertTrue(PlaybackErrorPolicy.BACKOFF_MS.take(2).sum() >= 4_000L)
        assertEquals(RecoveryAction.FallbackTranscode, PlaybackErrorPolicy.decide(PlaybackErrorKind.SLOT_BUSY, 4, false))
        assertEquals(RecoveryAction.GiveUp, PlaybackErrorPolicy.decide(PlaybackErrorKind.SLOT_BUSY, 4, true))
    }

    @Test fun transientApiStatuses() {
        assertTrue(PlaybackErrorPolicy.isTransientApiStatus(0))
        assertTrue(PlaybackErrorPolicy.isTransientApiStatus(502))
        assertTrue(PlaybackErrorPolicy.isTransientApiStatus(503))
        assertTrue(PlaybackErrorPolicy.isTransientApiStatus(504))
        assertTrue(PlaybackErrorPolicy.isTransientApiStatus(429))
        assertFalse(PlaybackErrorPolicy.isTransientApiStatus(401))
        assertFalse(PlaybackErrorPolicy.isTransientApiStatus(404))
        assertFalse(PlaybackErrorPolicy.isTransientApiStatus(410))
    }

    @Test fun unknownDurationOnTranscodeNeverPostsEncodedLength() {
        // 2h movie, panel gave no runtime, transcode encoded 14 min: d must be
        // 0 (unknown), never 840 s, or position 1:10:00 >= 95% would "finish" it.
        assertEquals(0.0, PlaybackAnchor.progressDurationSec(0L, 840_000L, true), 0.0)
        assertEquals(7200.0, PlaybackAnchor.progressDurationSec(7_200_000L, 840_000L, true), 0.0)
        assertEquals(840.0, PlaybackAnchor.progressDurationSec(0L, 840_000L, false), 0.0)
        assertEquals(0.0, PlaybackAnchor.progressDurationSec(0L, PlaybackAnchor.NO_DURATION, false), 0.0)
    }

    @Test fun liveNeverAnchorsOrResumes() {
        assertEquals(0, PlaybackAnchor.anchorSecs(4_200_000L, isLive = true))
        assertEquals(4200, PlaybackAnchor.anchorSecs(4_200_000L, isLive = false))
        assertEquals(0L, PlaybackAnchor.startMs(4_200_000L, isLive = true))
        assertEquals(4_200_000L, PlaybackAnchor.startMs(4_200_000L, isLive = false))
    }

    @Test fun tinyWindowHasNoEdgeSlack() {
        // 4 s encoded so far: a seek to 3.5 s is inside; with slack it'd be rejected
        assertEquals(3_500L, PlaybackAnchor.localSeekMs(0L, 3_500L, 4_000L))
        assertNull(PlaybackAnchor.localSeekMs(0L, 4_500L, 4_000L))
    }

    @Test fun absoluteDurationFallbacks() {
        val unset = PlaybackAnchor.NO_DURATION
        // transcode anchored at 40:00, 3 min encoded, true runtime known
        assertEquals(7_200_000L, PlaybackAnchor.absoluteDurationMs(7_200_000L, 2_400_000L, 180_000L, true))
        // transcode, runtime unknown: anchor + encoded edge
        assertEquals(2_580_000L, PlaybackAnchor.absoluteDurationMs(0L, 2_400_000L, 180_000L, true))
        assertEquals(unset, PlaybackAnchor.absoluteDurationMs(0L, 0L, unset, true))
        // direct prefers the raw duration, falls back to the runtime, else unknown (live)
        assertEquals(6_000_000L, PlaybackAnchor.absoluteDurationMs(7_200_000L, 0L, 6_000_000L, false))
        assertEquals(7_200_000L, PlaybackAnchor.absoluteDurationMs(7_200_000L, 0L, unset, false))
        assertEquals(unset, PlaybackAnchor.absoluteDurationMs(0L, 0L, unset, false))
    }
}
