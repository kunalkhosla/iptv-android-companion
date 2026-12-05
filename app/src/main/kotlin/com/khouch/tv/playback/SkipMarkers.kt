package com.khouch.tv.playback

import kotlinx.serialization.Serializable

// Copy of :core's com.khouch.core.playback.SkipMarkers (the phone uses that one; :app does not depend
// on :core) -- keep the two in sync.

/**
 * GET /api/markers/{movie|series|disk}/{id} (iptv-webui
 * docs/NETFLIX_FEATURES.md section 2). Seconds from the start of the title;
 * any field may be null = unknown: no button for it. Recap is never detected
 * and movies always come back null.
 */
@Serializable
data class SkipMarkers(
    val introStart: Double? = null,
    val introEnd: Double? = null,
    val recapStart: Double? = null,
    val recapEnd: Double? = null,
    val creditsStart: Double? = null,
    val analysed: MarkersAnalysed? = null,
)

@Serializable
data class MarkersAnalysed(val head: Boolean = false, val tail: Boolean = false)

enum class SkipKind { INTRO, RECAP, CREDITS }

data class SkipAction(val kind: SkipKind, val targetSec: Double?, val label: String)

object SkipLogic {
    /** Auto-next countdown once the credits start (series with a next episode). */
    const val CREDITS_COUNTDOWN_SEC = 10
    /** A null-marker response with an unanalysed head is worth one re-fetch after this much playback. */
    const val REFETCH_AFTER_MS = 120_000L
    /** Intro / recap shorter than this is not worth a button. */
    private const val MIN_SPAN_SEC = 5.0

    fun supported(mode: String): Boolean = mode == "series" || mode == "disk"

    /**
     * The skip button to show at [posSec], or null. Intro / recap: inside their
     * span, target = the span end. Credits: only when [hasNext] (a series with a
     * next episode; the action plays it) and the credits start lies before the
     * known end ([durationSec] <= 0 = unknown, accepted).
     */
    fun action(m: SkipMarkers?, posSec: Double, durationSec: Double, hasNext: Boolean): SkipAction? {
        if (m == null || posSec < 0) return null
        span(m.recapStart, m.recapEnd, posSec)?.let { return SkipAction(SkipKind.RECAP, it, "Skip recap") }
        span(m.introStart, m.introEnd, posSec)?.let { return SkipAction(SkipKind.INTRO, it, "Skip intro") }
        if (inCredits(m, posSec, durationSec) && hasNext) return SkipAction(SkipKind.CREDITS, null, "Next episode")
        return null
    }

    fun inCredits(m: SkipMarkers?, posSec: Double, durationSec: Double): Boolean {
        val c = m?.creditsStart ?: return false
        if (c <= 0.0) return false
        if (durationSec > 0 && c >= durationSec) return false
        return posSec >= c
    }

    private fun span(start: Double?, end: Double?, pos: Double): Double? {
        if (start == null || end == null) return null
        if (end - start < MIN_SPAN_SEC || start < 0) return null
        // Leave the button up to 1 s before the end: a tap there would be a no-op seek.
        return if (pos >= start && pos < end - 1.0) end else null
    }

    /** Seconds left in the credits countdown after [playedMs] of credits playback. */
    fun countdownLeft(playedMs: Long): Int {
        val elapsed = (playedMs.coerceAtLeast(0L) / 1000L).toInt()
        return (CREDITS_COUNTDOWN_SEC - elapsed).coerceAtLeast(0)
    }

    /** All-null markers whose head was not analysed yet: re-fetch once later. */
    fun worthRefetch(m: SkipMarkers?): Boolean =
        m != null && m.introStart == null && m.creditsStart == null && m.analysed?.head != true
}

/**
 * "Still watching?" (Netflix-style): after [LIMIT] consecutive auto-played
 * episodes with no user input, the next one opens paused behind a prompt.
 * Process-wide (an auto-advance replaces the player screen), so a plain
 * object; every method runs on the main thread.
 */
object StillWatching {
    const val LIMIT = 3
    private var autoPlays = 0
    private var autoStartPending = false

    /** The player is about to auto-advance to the next episode. */
    fun noteAutoAdvance() {
        autoPlays++
        autoStartPending = true
    }

    /**
     * A player screen opened: true when it must start behind the prompt.
     * A screen not opened by an auto-advance (a manual pick) resets the run.
     * [limit] = the profile's autoplay stopAfter (0 = never ask).
     */
    fun onPlayerStart(limit: Int = LIMIT): Boolean {
        val auto = autoStartPending
        autoStartPending = false
        if (!auto) autoPlays = 0
        return auto && limit > 0 && autoPlays >= limit
    }

    /** An auto-advanced title went to the Cast receiver instead of a local player. */
    fun cancelPendingAutoStart() { autoStartPending = false }

    /** Any touch / key / control in the player. */
    fun onUserInteraction() { autoPlays = 0 }

    /** Test hook. */
    fun reset() { autoPlays = 0; autoStartPending = false }

    fun autoPlayCount(): Int = autoPlays
}
