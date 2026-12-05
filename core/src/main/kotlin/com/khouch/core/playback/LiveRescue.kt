package com.khouch.core.playback

// Live buffering rescue (server contract: iptv-webui docs/LIVE_RESCUE.md).
// Pure logic, no Android types, so the JVM tests cover it. The TV app keeps
// its own copy in com.khouch.tv.playback (it doesn't depend on :core).

object LiveRescueRules {
    const val STALL_WINDOW_MS = 90_000L
    const val STALLS_IN_WINDOW = 2
    const val LONG_STALL_MS = 7_000L
    const val RECONNECT_WINDOW_MS = 180_000L
    const val RECONNECTS_IN_WINDOW = 2
    const val NO_FRAME_MS = 15_000L
    const val MAX_SWITCHES = 2
    const val SWITCH_WINDOW_MS = 600_000L
    const val UNDO_MS = 10_000L
    const val UNDO_COOLDOWN_MS = 600_000L
    const val SCORE_FLOOR = 55.0
}

data class LiveHealthReport(
    val ttffMs: Long?,
    val stalls: Int,
    val stallMs: Long,
    val reconnects: Int,
    val watchedMs: Long,
    val failed: Boolean,
    val reason: String,
)

/**
 * One live session: a channel copy from the play request until stop, zap,
 * rescue, background or exit. Feed it player events with a monotonic clock
 * (ms). Running totals (for the health report) are kept apart from the
 * detection windows (cleared by [deferRescue]).
 *
 * [continued]: a session resumed after the app came back to the foreground
 * on a copy that already showed a picture. It reports no TTFF (the viewer
 * didn't wait for one) and can't be "noframe".
 */
class LiveSessionMonitor(private val startMs: Long, continued: Boolean = false) {
    var firstFrameMs: Long? = if (continued) startMs else null
        private set
    private val reportTtff = !continued
    // Detection windows.
    private val stallStarts = ArrayList<Long>()
    private val reconnectTimes = ArrayList<Long>()
    // Running totals.
    private var stallCount = 0
    private var reconnectCount = 0
    private var stallMsTotal = 0L
    private var playingSince: Long? = null
    private var watchedMsTotal = 0L
    // Open stall: when it started counting (after any grace), and whether it
    // has been counted yet (a stall inside the grace never is).
    private var stallOpenSince: Long? = null
    private var stallCounted = false
    // The open stall was already in the totals before [deferRescue] restarted
    // its clock: re-counting it feeds the detection window only.
    private var stallInTotals = false
    // Paused / backgrounded inside a counted stall: the same stall re-announced
    // right after resuming (until this time) is not counted again.
    private var pausedInStall = false
    private var carryStallUntil = -1L
    // The open stall is that carried one: its start is already in the window.
    private var stallCarried = false
    // Evaluation only while the screen is started and the viewer wants
    // playback; a stall while paused / backgrounded isn't a stall.
    var active = true
        private set
    private var noFrameFrom = startMs
    private var quietUntil = 0L
    private var ignoreBufferingUntil = 0L
    var verdict: String? = null
        private set

    val hasFirstFrame: Boolean get() = firstFrameMs != null

    fun onFirstFrame(now: Long) {
        if (firstFrameMs == null) firstFrameMs = now
    }

    /**
     * The viewer seeked, pressed play, or the player re-prepared after
     * BehindLiveWindow: the buffering that follows within [USER_GRACE_MS] is
     * expected, not a stall.
     */
    fun onUserAction(now: Long) {
        ignoreBufferingUntil = now + USER_GRACE_MS
        val s = stallOpenSince
        if (s != null && !stallCounted) stallOpenSince = maxOf(s, ignoreBufferingUntil)
    }

    /** Player entered buffering. Only counts after the first frame, while active. */
    fun onBufferingStart(now: Long) {
        if (!active || firstFrameMs == null || stallOpenSince != null) return
        stallOpenSince = maxOf(now, ignoreBufferingUntil)
        stallCounted = false
        stallCarried = now <= carryStallUntil
        stallInTotals = stallCarried
        carryStallUntil = -1L
        countStallIfDue(now)
    }

    /** Player left buffering (any state), or stopped wanting to play. */
    fun onBufferingEnd(now: Long) {
        val s = stallOpenSince ?: return
        countStallIfDue(now)
        if (stallCounted) stallMsTotal += (now - s).coerceAtLeast(0L)
        stallOpenSince = null
        stallCounted = false
        stallInTotals = false
        stallCarried = false
    }

    private fun countStallIfDue(now: Long) {
        val s = stallOpenSince ?: return
        if (stallCounted || now < s) return
        stallCounted = true
        if (!stallCarried) stallStarts.add(s)
        stallCarried = false
        if (!stallInTotals) stallCount++
        stallInTotals = true
    }

    fun onReconnect(now: Long) {
        reconnectTimes.add(now)
        reconnectCount++
    }

    fun setPlaying(playing: Boolean, now: Long) {
        if (playing) {
            if (playingSince == null) playingSince = now
        } else {
            playingSince?.let { watchedMsTotal += (now - it).coerceAtLeast(0L) }
            playingSince = null
        }
    }

    /**
     * Screen started && playWhenReady. Going inactive closes an open stall
     * and drops any verdict; coming back waits [USER_GRACE_MS] and restarts
     * the no-picture clock, so nothing decided before the pause acts after.
     */
    fun setActive(on: Boolean, now: Long) {
        if (on == active) return
        active = on
        verdict = null
        if (!on) {
            pausedInStall = stallOpenSince != null && stallInTotals
            onBufferingEnd(now)
        } else {
            carryStallUntil = if (pausedInStall) now + USER_GRACE_MS else -1L
            pausedInStall = false
            quietUntil = maxOf(quietUntil, now + USER_GRACE_MS)
            ignoreBufferingUntil = maxOf(ignoreBufferingUntil, now + USER_GRACE_MS)
            if (firstFrameMs == null) noFrameFrom = now
        }
    }

    /**
     * The stream request finally succeeded after a wait (post-cast / 410
     * retries): the no-picture clock starts now, not at the session start.
     */
    fun onResolved(now: Long) {
        if (firstFrameMs == null) noFrameFrom = now
    }

    /** Reason this copy is struggling, or null. Sticky until [deferRescue]. */
    fun check(now: Long): String? {
        if (!active || now < quietUntil) return null
        countStallIfDue(now)
        verdict?.let { return it }
        val v = when {
            firstFrameMs == null && now - noFrameFrom >= LiveRescueRules.NO_FRAME_MS -> "noframe"
            stallOpenSince?.let { stallCounted && now - it >= LiveRescueRules.LONG_STALL_MS } == true -> "stall7s"
            stallStarts.count { now - it <= LiveRescueRules.STALL_WINDOW_MS } >= LiveRescueRules.STALLS_IN_WINDOW -> "stalls"
            reconnectTimes.count { now - it <= LiveRescueRules.RECONNECT_WINDOW_MS } >= LiveRescueRules.RECONNECTS_IN_WINDOW -> "reconnects"
            else -> null
        }
        verdict = v
        return v
    }

    /**
     * The verdict couldn't be acted on (no healthy copy, lookup failed, switch
     * budget spent, screen went away): forget the detection windows behind it
     * and stay quiet for a minute before asking again. Totals are kept.
     */
    fun deferRescue(now: Long) {
        verdict = null
        quietUntil = now + RETRY_AFTER_MS
        stallStarts.clear()
        reconnectTimes.clear()
        // An open stall restarts its 7 s clock after the quiet period.
        if (stallOpenSince != null) {
            if (stallCounted) stallMsTotal += (now - stallOpenSince!!).coerceAtLeast(0L)
            stallOpenSince = quietUntil
            stallCounted = false
            stallCarried = false
        }
        if (firstFrameMs == null) noFrameFrom = now
    }

    companion object {
        const val RETRY_AFTER_MS = 60_000L
        const val USER_GRACE_MS = 2_000L
    }

    fun report(now: Long, reason: String): LiveHealthReport {
        val openStall = stallOpenSince?.takeIf { stallCounted }?.let { (now - it).coerceAtLeast(0L) } ?: 0L
        val watching = playingSince?.let { (now - it).coerceAtLeast(0L) } ?: 0L
        return LiveHealthReport(
            ttffMs = if (reportTtff) firstFrameMs?.let { (it - startMs).coerceAtLeast(0L) } else null,
            stalls = stallCount,
            stallMs = stallMsTotal + openStall,
            reconnects = reconnectCount,
            watchedMs = watchedMsTotal + watching,
            failed = firstFrameMs == null,
            reason = reason,
        )
    }

    /** Worth sending: something was watched or something went wrong. */
    fun isWorthReporting(now: Long): Boolean {
        val r = report(now, "")
        return r.watchedMs >= 1_000L || r.stalls > 0 || r.reconnects > 0 || r.ttffMs != null ||
            now - startMs >= LiveRescueRules.NO_FRAME_MS
    }
}

data class RescueUndo(
    val originalId: Long,
    val originalName: String,
    val altId: Long,
    val altName: String,
    val expiresAt: Long,
)

/**
 * Process-wide rate limit for automatic switches (max 2 per 10 min), the
 * per-channel cooldown after an undo, and the pending undo offer (the phone
 * re-creates its player for the new copy, so the offer must outlive it).
 */
class RescueGovernor {
    private val switches = ArrayList<Long>()
    private val cooldownUntil = HashMap<Long, Long>()
    // Copies a rescue switch just left: not offered again inside the switch
    // window (no A->B->A ping-pong).
    private val leftAt = HashMap<Long, Long>()
    var pendingUndo: RescueUndo? = null
        private set

    @Synchronized
    fun canAutoSwitch(channelId: Long, now: Long): Boolean {
        switches.removeAll { now - it > LiveRescueRules.SWITCH_WINDOW_MS }
        val until = cooldownUntil[channelId]
        if (until != null && now < until) return false
        return switches.size < LiveRescueRules.MAX_SWITCHES
    }

    @Synchronized
    fun noteSwitch(originalId: Long, originalName: String, altId: Long, altName: String, now: Long) {
        switches.add(now)
        recordSwitch(originalId, now)
        pendingUndo = RescueUndo(originalId, originalName, altId, altName, now + LiveRescueRules.UNDO_MS)
    }

    /** A rescue switch left [fromId]: keep it out of [pick] for the switch window. */
    @Synchronized
    fun recordSwitch(fromId: Long, now: Long) {
        leftAt.entries.removeAll { now - it.value >= LiveRescueRules.SWITCH_WINDOW_MS }
        leftAt[fromId] = now
    }

    /** [id] was left by a rescue switch less than the switch window ago. */
    @Synchronized
    fun isExcluded(id: Long, now: Long): Boolean {
        val t = leftAt[id] ?: return false
        return now - t < LiveRescueRules.SWITCH_WINDOW_MS
    }

    /** The undo offer for the copy now playing, if still open. */
    @Synchronized
    fun undoFor(playingId: Long, now: Long): RescueUndo? {
        val u = pendingUndo ?: return null
        if (u.altId != playingId || now >= u.expiresAt) return null
        return u
    }

    /** OK pressed: no automatic switching away from the original for 10 min. */
    @Synchronized
    fun noteUndo(now: Long): RescueUndo? {
        val u = pendingUndo ?: return null
        pendingUndo = null
        if (now >= u.expiresAt) return null
        cooldownUntil[u.originalId] = now + LiveRescueRules.UNDO_COOLDOWN_MS
        return u
    }

    @Synchronized
    fun dismissUndo() { pendingUndo = null }

    /** Drop the offer only if it is for [altId] (the copy being closed). */
    @Synchronized
    fun dismissUndoFor(altId: Long) {
        if (pendingUndo?.altId == altId) pendingUndo = null
    }

    companion object {
        val shared = RescueGovernor()

        /**
         * First offered copy at or above the floor (never below
         * [LiveRescueRules.SCORE_FLOOR]) that [isExcluded] doesn't rule out.
         */
        fun pick(
            alternates: List<Pair<Long, Double>>,
            floor: Double = LiveRescueRules.SCORE_FLOOR,
            isExcluded: (Long) -> Boolean = { false },
        ): Long? {
            val f = maxOf(floor, LiveRescueRules.SCORE_FLOOR)
            return alternates.firstOrNull { it.second >= f && !isExcluded(it.first) }?.first
        }
    }
}
