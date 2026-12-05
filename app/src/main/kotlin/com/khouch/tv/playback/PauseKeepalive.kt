package com.khouch.tv.playback

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

// Pause keep-alive (server: POST /api/stream/heartbeat, docs in iptv-webui
// docs/PAUSE_KEEPALIVE.md). A PAUSED movie / episode / disk title makes no
// media requests, so the server's idle reaper frees the session (and its
// transcode) after ~3 min and the resume fails. While paused, heartbeat right
// away and then every INTERVAL_MS; stop after MAX_MS of continuous pause, and
// on play, player close, app background (ON_STOP) and cast hand-off. Live
// never heartbeats. Same numbers as the web and TV clients.
//
// Single-threaded: call it and run [scope] on the main thread.
// Copy of :core com.khouch.core.playback.PauseKeepalive (the TV app does not use :core).

sealed interface HeartbeatResult {
    data object Kept : HeartbeatResult
    data class NotKept(val reason: String) : HeartbeatResult // no-session / cap
    data object Displaced : HeartbeatResult                   // 410
    data object Rejected : HeartbeatResult                    // 400
    data object Failed : HeartbeatResult                      // network: try again next interval
}

class PauseKeepalive(
    private val scope: CoroutineScope,
    private val post: suspend (mode: String, id: Long) -> HeartbeatResult,
    private val now: () -> Long,
    private val intervalMs: Long = INTERVAL_MS,
    private val maxMs: Long = MAX_MS,
    private val sleep: suspend (Long) -> Unit = { delay(it) },
) {
    private var job: Job? = null
    private var gen = 0
    private var mode: String? = null
    private var id: Long = 0L
    private var started: Long = 0L

    /** When the running keep-alive's pause began, or null when idle. */
    val pausedAt: Long? get() = if (job != null) started else null
    val active: Boolean get() = job != null
    var stoppedBy: String? = null
        private set

    /** The player paused [mode]/[id]. Same title already running: no-op (the clock keeps running). */
    fun paused(mode: String, id: Long, at: Long = now()) {
        if (!eligible(mode)) { stop("unsupported"); return }
        if (job != null && this.mode == mode && this.id == id) return
        stop("retarget")
        this.mode = mode
        this.id = id
        started = at
        stoppedBy = null
        val myGen = ++gen
        // LAZY + start() after assignment: an immediate dispatcher may run the
        // body (and end it) synchronously inside start().
        val j = scope.launch(start = CoroutineStart.LAZY) {
            while (true) {
                if (now() - started >= maxMs) { finish(myGen, "cap"); return@launch }
                val why = stopReason(post(mode, id))
                if (gen != myGen) return@launch
                if (why != null) { finish(myGen, why); return@launch }
                sleep(minOf(intervalMs, maxMs - (now() - started)).coerceAtLeast(0L))
                if (gen != myGen) return@launch
            }
        }
        job = j
        j.start()
    }

    /** Foregrounded again while still paused: continue inside the ORIGINAL pause's budget. */
    fun resumeAfterBackground(mode: String, id: Long, originalPausedAt: Long?) {
        if (originalPausedAt == null || now() - originalPausedAt >= maxMs) return
        paused(mode, id, originalPausedAt)
    }

    // Always records the reason (even when idle) so a later "play" clears a
    // stale self-stop — see [spent].
    fun stop(reason: String) {
        gen++
        stoppedBy = reason
        val j = job ?: return
        job = null
        j.cancel()
    }

    /** This pause's keep-alive ended itself (cap / server refusal): a background round-trip must not restart it. */
    val spent: Boolean get() = job == null && stoppedBy in SELF_STOPS

    private fun finish(myGen: Int, reason: String) {
        if (gen != myGen) return
        job = null
        stoppedBy = reason
    }

    companion object {
        const val INTERVAL_MS = 60_000L
        const val MAX_MS = 60L * 60_000L
        private val SELF_STOPS = setOf("cap", "displaced", "rejected", "no-session", "not-kept")

        fun eligible(mode: String): Boolean = mode == "movie" || mode == "series" || mode == "disk"

        /** null = keep going; otherwise the reason to stop. */
        fun stopReason(r: HeartbeatResult): String? = when (r) {
            HeartbeatResult.Kept, HeartbeatResult.Failed -> null
            is HeartbeatResult.NotKept -> r.reason.ifBlank { "not-kept" }
            HeartbeatResult.Displaced -> "displaced"
            HeartbeatResult.Rejected -> "rejected"
        }

        /** Map the endpoint's HTTP status + body to a result. */
        fun resultOf(status: Int, kept: Boolean?, reason: String?): HeartbeatResult = when {
            status == 410 -> HeartbeatResult.Displaced
            // 400 bad body; 401/403 signed out; 404/405 a server without the endpoint.
            status == 400 || status == 401 || status == 403 || status == 404 || status == 405 -> HeartbeatResult.Rejected
            status in 200..299 && kept == true -> HeartbeatResult.Kept
            status in 200..299 && kept == false -> HeartbeatResult.NotKept(reason ?: "not-kept")
            else -> HeartbeatResult.Failed
        }
    }
}
