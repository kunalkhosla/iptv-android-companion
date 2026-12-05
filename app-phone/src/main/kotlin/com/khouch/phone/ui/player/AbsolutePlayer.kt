package com.khouch.phone.ui.player

import androidx.media3.common.C
import androidx.media3.common.ForwardingPlayer
import androidx.media3.exoplayer.source.ForwardingTimeline
import androidx.media3.common.Timeline
import androidx.media3.common.Player
import com.khouch.core.playback.PlaybackAnchor

// Wrapper handed to PlayerView so the native controller (scrubber, position
// and duration text, seek buttons) works in ABSOLUTE movie time even though an
// anchored transcode's playlist is relative to its `&t=` anchor and only holds
// what ffmpeg has encoded so far:
//   position/buffered = anchor + local
//   duration          = true runtime when known, else anchor + encoded edge
//   seeks             = native inside the encoded window, otherwise the
//                       transcode is restarted anchored at the target.
// Direct play and live have anchor 0, so everything passes straight through.
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class AbsolutePlayer(
    private val exo: Player,
    private val anchorMs: () -> Long,
    private val fullDurationMs: () -> Long,
    private val isTranscode: () -> Boolean,
    private val isReady: () -> Boolean,
    private val onReanchor: (absTargetMs: Long) -> Unit,
    // An in-window native seek happened: any pending debounced re-anchor is stale.
    private val onNativeSeek: () -> Unit = {},
) : ForwardingPlayer(exo) {

    override fun getCurrentPosition(): Long = anchorMs() + super.getCurrentPosition()
    override fun getContentPosition(): Long = anchorMs() + super.getContentPosition()
    override fun getBufferedPosition(): Long = anchorMs() + super.getBufferedPosition()
    override fun getContentBufferedPosition(): Long = anchorMs() + super.getContentBufferedPosition()

    override fun getDuration(): Long = absDuration()
    override fun getContentDuration(): Long = absDuration()

    private fun absDuration(): Long {
        val raw = super.getDuration()
        val d = PlaybackAnchor.absoluteDurationMs(
            fullDurationMs(), anchorMs(), if (raw == C.TIME_UNSET) 0L else raw, isTranscode(),
        )
        return if (d == PlaybackAnchor.NO_DURATION) C.TIME_UNSET else d
    }

    // PlayerControlView builds the time bar and duration text from the
    // timeline window's durationUs (not Player.getDuration()), so on a
    // transcode the window must carry the absolute duration too.
    override fun getCurrentTimeline(): Timeline {
        val tl = super.getCurrentTimeline()
        if (!isTranscode() || tl.isEmpty) return tl
        return AbsoluteTimeline(tl, anchorMs() * 1000L) {
            val d = absDuration()
            if (d == C.TIME_UNSET) C.TIME_UNSET else d * 1000L
        }
    }

    private class AbsoluteTimeline(
        delegate: Timeline,
        private val anchorUs: Long,
        private val durationUs: () -> Long,
    ) : ForwardingTimeline(delegate) {
        override fun getWindow(windowIndex: Int, window: Timeline.Window, defaultPositionProjectionUs: Long): Timeline.Window {
            super.getWindow(windowIndex, window, defaultPositionProjectionUs)
            window.durationUs = durationUs()
            if (window.defaultPositionUs != C.TIME_UNSET) window.defaultPositionUs += anchorUs
            return window
        }
    }

    override fun seekTo(positionMs: Long) = translated(positionMs) { super.seekTo(it) }

    override fun seekTo(mediaItemIndex: Int, positionMs: Long) =
        translated(positionMs) { super.seekTo(mediaItemIndex, it) }

    override fun seekToDefaultPosition() {
        if (isTranscode()) translated(0L) { super.seekTo(it) } else super.seekToDefaultPosition()
    }

    override fun seekForward() = relative(+super.getSeekForwardIncrement())
    override fun seekBack() = relative(-super.getSeekBackIncrement())

    private fun relative(deltaMs: Long) {
        if (!isTranscode()) {
            // Direct/live: native behaviour (anchor is 0 anyway).
            if (deltaMs > 0) super.seekForward() else super.seekBack()
            return
        }
        seekTo((currentPosition + deltaMs).coerceAtLeast(0L))
    }

    private fun translated(absTarget: Long, native: (Long) -> Unit) {
        if (absTarget == C.TIME_UNSET) { native(absTarget); return }
        val target = absTarget.coerceAtLeast(0L)
        if (!isTranscode()) {
            native(target)
            return
        }
        // A resolve is in flight / error-retry backoff pending: ignore.
        if (!isReady()) return
        val local = PlaybackAnchor.localSeekMs(anchorMs(), target, super.getDuration())
        if (local != null) {
            onNativeSeek()
            native(local)
        } else onReanchor(target)
    }
}
