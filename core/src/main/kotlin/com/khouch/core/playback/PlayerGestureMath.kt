package com.khouch.core.playback

// Pure math for the phone player's touch gestures (double-tap seek,
// brightness/volume swipes) so it can be unit tested without a device.
object PlayerGestureMath {
    enum class Zone { LEFT, CENTER, RIGHT }

    const val SEEK_STEP_MS = 10_000L
    // Fraction of the width each side zone occupies; the middle is left to
    // PlayerView's own centre controls (play/pause, rewind, fast-forward).
    const val SIDE_FRACTION = 0.35f
    // Taps after a double tap keep seeking while they land within this window.
    const val CHAIN_WINDOW_MS = 650L
    const val DOUBLE_TAP_WINDOW_MS = 300L
    const val END_GUARD_MS = 1_000L

    fun zone(x: Float, width: Float): Zone = when {
        width <= 0f -> Zone.CENTER
        x < width * SIDE_FRACTION -> Zone.LEFT
        x > width * (1f - SIDE_FRACTION) -> Zone.RIGHT
        else -> Zone.CENTER
    }

    // Which half a vertical swipe belongs to (brightness left, volume right).
    fun half(x: Float, width: Float): Zone = if (x < width / 2f) Zone.LEFT else Zone.RIGHT

    // Reserved strips: the top chrome row and the bottom band that belongs to
    // the scrubber / system gesture exclusion zone.
    fun inExcludedBand(y: Float, height: Float, topPx: Float, bottomPx: Float): Boolean =
        y < topPx || y > height - bottomPx

    fun isDoubleTap(
        prevUpTimeMs: Long, prevX: Float, prevY: Float,
        downTimeMs: Long, x: Float, y: Float, radiusPx: Float,
    ): Boolean {
        if (prevUpTimeMs <= 0L) return false
        val dt = downTimeMs - prevUpTimeMs
        if (dt < 0 || dt > DOUBLE_TAP_WINDOW_MS) return false
        val dx = x - prevX
        val dy = y - prevY
        return dx * dx + dy * dy <= radiusPx * radiusPx
    }

    // Is this still a tap-chain continuation (YouTube-style rapid repeats)?
    fun isChainTap(lastSeekTimeMs: Long, downTimeMs: Long): Boolean =
        lastSeekTimeMs > 0L && downTimeMs - lastSeekTimeMs in 0..CHAIN_WINDOW_MS

    /**
     * Absolute target for a seek of [direction] (-1 / +1) steps from [baseMs],
     * clamped to [0, durationMs] when the duration is known (> 0).
     */
    fun seekTarget(baseMs: Long, direction: Int, durationMs: Long, stepMs: Long = SEEK_STEP_MS): Long {
        val t = baseMs + direction * stepMs
        // Stop 1 s short of the end so a double-tap can't trigger STATE_ENDED.
        val upper = if (durationMs > 0) (durationMs - END_GUARD_MS).coerceAtLeast(0L) else Long.MAX_VALUE
        return t.coerceIn(0L, upper)
    }

    // A drag is a brightness/volume swipe once it moved past [slopPx] and is
    // clearly vertical (so a lazy diagonal doesn't change levels).
    fun isVerticalDrag(dx: Float, dy: Float, slopPx: Float): Boolean {
        val ady = kotlin.math.abs(dy)
        return ady > slopPx && ady > kotlin.math.abs(dx) * 1.5f
    }

    /**
     * New 0..1 level after dragging [dyPx] pixels (negative = up = increase)
     * from [start]. A swipe across [travelFraction] of the height spans 0..1.
     */
    fun adjustLevel(start: Float, dyPx: Float, heightPx: Float, travelFraction: Float = 0.8f): Float {
        if (heightPx <= 0f) return start.coerceIn(0f, 1f)
        return (start - dyPx / (heightPx * travelFraction)).coerceIn(0f, 1f)
    }

    fun volumeIndex(level: Float, maxIndex: Int): Int =
        Math.round(level.coerceIn(0f, 1f) * maxIndex).coerceIn(0, maxIndex)

    fun percent(level: Float): Int = Math.round(level.coerceIn(0f, 1f) * 100)
}
