package com.khouch.tv.playback

// Copy of core/.../playback/PlaybackRecovery.kt: the TV module has its own
// API/repo copies and does not depend on :core. Keep the two in sync.

// Pure (Android-free) playback-recovery policy shared by the player view
// models: error classification, bounded retry/backoff, and the anchored-
// transcode position math. Kept free of media3 types so it is unit-testable;
// the error codes below are the literal values of
// androidx.media3.common.PlaybackException.ERROR_CODE_* (stable public API).

enum class PlaybackErrorKind {
    // Server answered HTTP 410 + Khouch-Displaced: another device took the
    // single provider slot. Never retried.
    DISPLACED,
    // Network blip / timeout / 5xx. Retried with backoff at the last good position.
    TRANSIENT,
    // HLS fell behind the live window. Immediate re-prepare.
    BEHIND_LIVE_WINDOW,
    // 429/458: the provider has not released the single slot yet (~6 s since
    // the previous connection dropped). Backs off through the ladder.
    SLOT_BUSY,
    // 401/403: auth / forbidden. One transcode fallback, then give up.
    REJECTED,
    // Codec / decoder / audio-sink failure: retrying the same stream can't help.
    DECODER,
    OTHER,
}

sealed class RecoveryAction {
    data class Retry(val delayMs: Long) : RecoveryAction()
    object FallbackTranscode : RecoveryAction()
    object ShowDisplaced : RecoveryAction()
    object GiveUp : RecoveryAction()
}

object PlaybackErrorPolicy {
    // Server SLOT_RELEASE_MS is 6 s for a cap=1 provider; the ladder spans it.
    val BACKOFF_MS = longArrayOf(1_000L, 3_000L, 6_000L, 10_000L)
    val MAX_RETRIES: Int get() = BACKOFF_MS.size

    const val DISPLACED_MESSAGE = "Another device started watching"

    private const val ERR_BEHIND_LIVE_WINDOW = 1002
    private const val ERR_TIMEOUT = 1003
    private const val ERR_IO_FIRST = 2000
    private const val ERR_IO_NETWORK_TIMEOUT = 2002
    private const val ERR_BAD_HTTP_STATUS = 2004
    private const val ERR_READ_POSITION_OUT_OF_RANGE = 2008
    private const val ERR_DECODER_FIRST = 4001
    private const val ERR_AUDIO_SINK_LAST = 5999

    // errorCode = PlaybackException.errorCode; httpStatus = response code of an
    // InvalidResponseCodeException in the cause chain, or 0 when none.
    fun classify(errorCode: Int, httpStatus: Int = 0): PlaybackErrorKind = when {
        httpStatus == 410 -> PlaybackErrorKind.DISPLACED
        errorCode == ERR_BEHIND_LIVE_WINDOW -> PlaybackErrorKind.BEHIND_LIVE_WINDOW
        httpStatus == 429 || httpStatus == 458 -> PlaybackErrorKind.SLOT_BUSY
        httpStatus == 401 || httpStatus == 403 -> PlaybackErrorKind.REJECTED
        httpStatus >= 500 -> PlaybackErrorKind.TRANSIENT
        errorCode == ERR_BAD_HTTP_STATUS -> PlaybackErrorKind.OTHER // other 4xx (404...)
        errorCode == ERR_READ_POSITION_OUT_OF_RANGE -> PlaybackErrorKind.OTHER
        errorCode == ERR_TIMEOUT -> PlaybackErrorKind.TRANSIENT
        errorCode in ERR_IO_FIRST..ERR_IO_NETWORK_TIMEOUT -> PlaybackErrorKind.TRANSIENT
        errorCode in ERR_DECODER_FIRST..ERR_AUDIO_SINK_LAST -> PlaybackErrorKind.DECODER
        else -> PlaybackErrorKind.OTHER
    }

    // attempt = retries already spent since playback was last healthy.
    fun decide(kind: PlaybackErrorKind, attempt: Int, onTranscode: Boolean): RecoveryAction {
        val fallbackOrGiveUp =
            if (onTranscode) RecoveryAction.GiveUp else RecoveryAction.FallbackTranscode
        return when (kind) {
            PlaybackErrorKind.DISPLACED -> RecoveryAction.ShowDisplaced
            PlaybackErrorKind.BEHIND_LIVE_WINDOW ->
                if (attempt < MAX_RETRIES) RecoveryAction.Retry(0L) else RecoveryAction.GiveUp
            PlaybackErrorKind.TRANSIENT, PlaybackErrorKind.SLOT_BUSY ->
                backoffMs(attempt)?.let { RecoveryAction.Retry(it) } ?: fallbackOrGiveUp
            PlaybackErrorKind.REJECTED,
            PlaybackErrorKind.DECODER,
            PlaybackErrorKind.OTHER -> fallbackOrGiveUp
        }
    }

    // HTTP status of a failed API call (Retrofit), 0 when it wasn't an HTTP error.
    fun apiErrorStatus(e: Throwable): Int = (e as? retrofit2.HttpException)?.code() ?: 0

    // A failed /api/stream call worth retrying: no HTTP response at all
    // (offline, timeout), 429, or a 5xx (502/503/504 while the server restarts).
    fun isTransientApiStatus(status: Int): Boolean = status == 0 || status == 429 || status >= 500

    fun backoffMs(attempt: Int): Long? = BACKOFF_MS.getOrNull(attempt)

    fun messageFor(kind: PlaybackErrorKind): String = when (kind) {
        PlaybackErrorKind.DISPLACED -> DISPLACED_MESSAGE
        PlaybackErrorKind.SLOT_BUSY -> "The provider is busy. Try again in a moment."
        PlaybackErrorKind.REJECTED -> "The provider refused the stream."
        PlaybackErrorKind.TRANSIENT, PlaybackErrorKind.BEHIND_LIVE_WINDOW ->
            "Connection problem. Playback couldn't recover."
        PlaybackErrorKind.DECODER -> "This device couldn't decode the stream."
        PlaybackErrorKind.OTHER -> "Playback failed."
    }
}

// Live channel availability. The server answers HTTP 503 {error:
// "channel_unavailable"} for a dead/empty channel, and a provider can also
// hand out an EMPTY HLS playlist (media3 then throws inside LoadTask and
// never raises onPlayerError). Both map to one friendly, non-retried error.
object LiveAvailability {
    const val UNAVAILABLE_MESSAGE = "This channel isn't available right now."
    const val ERROR_CODE = "channel_unavailable"
    const val PRECHECK_TIMEOUT_MS = 3_000L

    fun isChannelUnavailableBody(body: String?): Boolean =
        body != null && body.contains("\"$ERROR_CODE\"")

    // 503 + channel_unavailable body, from a Retrofit call. Reads the error
    // body (consumed once), so call it only on the failure path.
    fun isChannelUnavailable(e: Throwable): Boolean {
        val he = e as? retrofit2.HttpException ?: return false
        if (he.code() != 503) return false
        val body = runCatching { he.response()?.errorBody()?.string() }.getOrNull()
        return isChannelUnavailableBody(body)
    }

    // A playable HLS playlist names at least one segment (media) or variant (master).
    fun playlistLooksPlayable(body: String?): Boolean =
        body != null && (body.contains("#EXTINF") || body.contains("#EXT-X-STREAM-INF"))

    // Only a direct live HLS URL is checked (not VOD, not transcode, and not on retries).
    fun shouldPrecheck(live: Boolean, isTranscode: Boolean, attempt: Int, url: String): Boolean =
        live && !isTranscode && attempt == 0 &&
            url.substringBefore('?').substringBefore('#').endsWith(".m3u8", ignoreCase = true)

    // true = let ExoPlayer try (playable, or we can't tell); false = channel unavailable.
    // Only a 2xx body that is not a playlist, or a 503 channel_unavailable, blocks:
    // other statuses (401, 429/458 slot busy, 5xx...) keep their normal recovery path.
    fun precheckAllows(httpStatus: Int, body: String?): Boolean = when {
        httpStatus == 503 -> !isChannelUnavailableBody(body)
        httpStatus in 200..299 -> playlistLooksPlayable(body)
        else -> true
    }
}

// Anchored-transcode math. A transcode started with &t=<secs> begins its HLS
// playlist at that source offset, so ExoPlayer's position is relative to the
// anchor: absolute (source) time = anchorMs + exoPositionMs.
object PlaybackAnchor {
    const val NO_DURATION = Long.MIN_VALUE + 1 // == C.TIME_UNSET

    // Resume points under this are not worth anchoring (matches resolve()'s gate).
    const val MIN_ANCHOR_SECS = 5

    // Progress below this right after an error restart is suspect.
    const val SUSPECT_PROGRESS_MS = 30_000L

    // Slack before the encoded edge: a seek this close snaps to the live edge.
    const val EDGE_SLACK_MS = 3_000L

    fun absoluteMs(anchorMs: Long, exoPositionMs: Long): Long =
        (anchorMs + exoPositionMs.coerceAtLeast(0L)).coerceAtLeast(0L)

    // Whole-second anchor for the `t=` query param; 0 = don't anchor.
    fun anchorSecs(absMs: Long, isLive: Boolean = false): Int {
        if (isLive) return 0
        val s = (absMs / 1000L).toInt()
        return if (s >= MIN_ANCHOR_SECS) s else 0
    }

    // Translate an absolute seek target into the current playlist, or null when
    // the target lies outside the encoded window and needs a re-anchor.
    // exoDurationMs <= 0 / unknown means we can't judge the edge: accept >= 0.
    fun localSeekMs(anchorMs: Long, absTargetMs: Long, exoDurationMs: Long): Long? {
        val local = absTargetMs - anchorMs
        if (local < 0L) return null
        if (exoDurationMs > 0L) {
            // No slack on a tiny window (just started encoding): it would
            // reject every seek, and re-anchoring there gains nothing.
            val slack = if (exoDurationMs <= 2 * EDGE_SLACK_MS) 0L else EDGE_SLACK_MS
            if (local > exoDurationMs - slack) return null
        }
        return local
    }

    // Duration to report to the controller, in absolute movie time. Direct play:
    // the player's own duration when known, else the panel runtime. Transcode:
    // the true runtime when known, else anchor + encoded edge (the raw playlist
    // duration is relative to the anchor and only the encoded-so-far length).
    // NO_DURATION when nothing is known (live).
    fun absoluteDurationMs(fullDurationMs: Long, anchorMs: Long, rawExoDurationMs: Long, isTranscode: Boolean): Long {
        val rawKnown = rawExoDurationMs > 0L
        return if (!isTranscode) {
            when {
                rawKnown -> rawExoDurationMs
                fullDurationMs > 0L -> fullDurationMs
                else -> NO_DURATION
            }
        } else {
            when {
                fullDurationMs > 0L -> fullDurationMs
                rawKnown -> anchorMs + rawExoDurationMs
                else -> NO_DURATION
            }
        }
    }

    // Position to start/resume at: live never resumes or anchors.
    fun startMs(absMs: Long, isLive: Boolean): Long = if (isLive) 0L else absMs.coerceAtLeast(0L)

    // Duration (s) to post with progress. The server treats position >= 95% of
    // d as finished (deleting the resume point), so an encoded-so-far
    // transcode duration must never be sent: 0 = unknown, server ignores it.
    fun progressDurationSec(fullDurationMs: Long, exoDurationMs: Long, isTranscode: Boolean): Double = when {
        fullDurationMs > 0L -> fullDurationMs / 1000.0
        !isTranscode && exoDurationMs > 0L -> exoDurationMs / 1000.0
        else -> 0.0
    }

    // Progress must not clobber a larger saved resume point with a tiny
    // position produced by an error restart (or by never having played).
    fun shouldSaveProgress(absMs: Long, floorMs: Long, restartedOrUnplayed: Boolean): Boolean =
        !(restartedOrUnplayed && absMs < SUSPECT_PROGRESS_MS && floorMs > absMs)

    // Remaining time for the Up Next card, or null when it can't be trusted.
    // exo.duration on a growing transcode is the encoded-so-far length, so it
    // is only used for non-transcode playback; otherwise the server-provided
    // full duration is required.
    fun remainingMs(fullDurationMs: Long, exoDurationMs: Long, absPositionMs: Long, isTranscode: Boolean): Long? {
        val dur = when {
            fullDurationMs > 0L -> fullDurationMs
            !isTranscode && exoDurationMs > 0L -> exoDurationMs
            else -> return null
        }
        return dur - absPositionMs
    }
}
