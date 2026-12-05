package com.khouch.tv.playback

/**
 * Pure stall tracker. Media3 can swallow load failures (e.g. an HLS playlist
 * with zero variants -> IndexOutOfBounds inside LoadTask) so no onPlayerError
 * ever fires and the spinner never ends. Feed it a sample once a second;
 * it reports true once the player has sat in BUFFERING/IDLE without reaching
 * READY or advancing position for longer than the limit.
 */
class StallWatchdog(private val limitMs: Long) {
    private var stalledSince = -1L
    private var lastPos = Long.MIN_VALUE

    /** @return true when the stall limit has been exceeded (then resets). */
    fun sample(nowMs: Long, ready: Boolean, wantsPlay: Boolean, positionMs: Long): Boolean {
        if (ready || !wantsPlay || positionMs != lastPos && lastPos != Long.MIN_VALUE) {
            stalledSince = -1L
            lastPos = positionMs
            return false
        }
        lastPos = positionMs
        if (stalledSince < 0) { stalledSince = nowMs; return false }
        if (nowMs - stalledSince >= limitMs) { stalledSince = -1L; return true }
        return false
    }

    companion object {
        const val LIVE_LIMIT_MS = 12_000L
        const val VOD_LIMIT_MS = 45_000L
        const val RETRY_LIMIT_MS = 10_000L
        fun limitFor(live: Boolean) = if (live) LIVE_LIMIT_MS else VOD_LIMIT_MS
    }
}
