package com.khouch.tv.playback

import kotlinx.serialization.Serializable

// Copy of :core's com.khouch.core.playback.Trickplay (the phone uses that one; :app does not depend
// on :core) -- keep the two in sync.

/**
 * GET /api/trickplay/{movie|series|disk}/{id}: seek-bar preview frames
 * (iptv-webui docs/NETFLIX_FEATURES.md section 1). Coverage is partial by
 * design (only what a transcode or the Disk offline pass encoded), so "none"
 * is the common case: no frames = plain seek bar.
 */
@Serializable
data class TrickplayInfo(
    val interval: Double = 10.0,
    val width: Int? = null,
    val height: Int? = null,
    val complete: Boolean = false,
    val count: Int = 0,
    // Seconds with a JPEG, ascending; spacing is irregular.
    val frames: List<Double> = emptyList(),
)

object Trickplay {
    /** Re-fetch the frame list at most this often while a transcode is growing it. */
    const val REFRESH_MS = 30_000L

    /** Modes the server keeps frames for (live never has any). */
    fun supported(mode: String): Boolean = mode == "movie" || mode == "series" || mode == "disk"

    /**
     * The frame to show at [positionSec]: the largest frame <= position, else
     * the next one. Null when there are none or both are more than
     * 3 x [intervalSec] away (a part of the title nothing encoded: a far-off
     * frame would mislead).
     * [frames] is ascending (server contract); binary search, no allocation.
     */
    fun frameFor(frames: List<Double>, positionSec: Double, intervalSec: Double = 10.0): Double? {
        if (frames.isEmpty()) return null
        var lo = 0
        var hi = frames.size - 1
        var best = -1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (frames[mid] <= positionSec) { best = mid; lo = mid + 1 } else hi = mid - 1
        }
        val gap = maxOf(intervalSec, 1.0) * MAX_GAP_INTERVALS
        // The frame at/before the position when close enough, else the next one if close.
        if (best >= 0 && positionSec - frames[best] <= gap) return frames[best]
        val after = frames.getOrNull(best + 1) ?: return null
        return after.takeIf { it - positionSec <= gap }
    }

    private const val MAX_GAP_INTERVALS = 3.0

    /** Path segment for a frame second: integral seconds without a ".0". */
    fun frameToken(t: Double): String =
        if (t == Math.floor(t) && !t.isInfinite()) t.toLong().toString() else t.toString()

    /** Server-relative path of one frame JPEG. */
    fun framePath(mode: String, id: Long, t: Double): String =
        "/api/trickplay/$mode/$id/${frameToken(t)}.jpg"

    /** Whether the list may still grow (worth a periodic re-fetch). */
    fun mayGrow(info: TrickplayInfo?, onTranscode: Boolean): Boolean =
        onTranscode && info?.complete != true

    /**
     * Left edge (px) of a preview of [previewW] centred on [fraction] of a bar
     * that starts at [barLeft] and is [barWidth] wide, kept inside [0, containerW].
     */
    fun previewLeft(fraction: Float, barLeft: Float, barWidth: Float, previewW: Float, containerW: Float): Float {
        val center = barLeft + fraction.coerceIn(0f, 1f) * barWidth
        val maxLeft = (containerW - previewW).coerceAtLeast(0f)
        return (center - previewW / 2f).coerceIn(0f, maxLeft)
    }
}
