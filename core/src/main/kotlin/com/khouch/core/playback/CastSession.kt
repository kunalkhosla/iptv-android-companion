package com.khouch.core.playback

// Pure model for "cast first" (pick a Chromecast before pressing Play, like
// Netflix). The phone's CastHub feeds Cast SDK callbacks in as CastEvents and
// renders CastHubState; every decision lives here so it is unit-testable
// without Android or Play Services.

/** What the receiver is playing for us. Positions are ABSOLUTE source time. */
data class CastItem(
    val mode: String,
    val streamId: Long,
    val ext: String,
    val parentId: Int = 0,
    val title: String = "",
    val poster: String? = null,
    /** Signed transcode URL loaded on the receiver (its contentId). */
    val url: String,
    /** Source offset (ms) at which the receiver's HLS playlist starts. */
    val anchorMs: Long,
    /** Full source runtime (ms); 0 = unknown. */
    val durationMs: Long = 0L,
    val audioTrack: Int = 0,
    /** Profile that cast it: progress is only ever posted for this profile. */
    val profileId: String? = null,
)

enum class CastConn { UNAVAILABLE, NO_DEVICES, NOT_CONNECTED, CONNECTING, CONNECTED }

enum class CastPhase { IDLE, LOADING, BUFFERING, PLAYING, PAUSED, ENDED, ERROR }

data class CastHubState(
    val conn: CastConn = CastConn.UNAVAILABLE,
    val device: String? = null,
    val item: CastItem? = null,
    val phase: CastPhase = CastPhase.IDLE,
    val positionAbsMs: Long = 0L,
    /** Receiver playlist length so far (ms, relative to the anchor); 0 = unknown. */
    val remoteDurationMs: Long = 0L,
    val volume: Double = 1.0,
    val muted: Boolean = false,
    /** One-line status for the controller (errors, take-over, disconnect). */
    val message: String? = null,
    /** The item the last session was playing when it ended (for "Play on this phone"). */
    val lastItem: CastItem? = null,
    val lastPositionAbsMs: Long = 0L,
    /** Consecutive status ticks showing someone else's media on the receiver. */
    val foreignTicks: Int = 0,
    /** True once the current item has reported PLAYING (gates progress saves). */
    val playedSinceLoad: Boolean = false,
    /** +1 per newly started Cast session (not on resume): lets a screen react only to a NEW session. */
    val sessionEpoch: Int = 0,
) {
    val connected: Boolean get() = conn == CastConn.CONNECTED
    /** The receiver is busy with OUR media (its stream holds the provider slot). */
    val busyWithOurs: Boolean get() = item != null && phase != CastPhase.ENDED && phase != CastPhase.IDLE
}

sealed interface CastEvent {
    /** Cast SDK CastState changed (see [CastSessionModel.connFromCastState]). */
    data class Conn(val conn: CastConn) : CastEvent
    data class SessionStarted(val device: String?) : CastEvent
    data class SessionResumed(val device: String?) : CastEvent
    object SessionSuspended : CastEvent
    data class SessionEnded(val lastAbsMs: Long?) : CastEvent
    /** A user-facing note that changes nothing else (start failure, refused cast). */
    data class Notice(val message: String) : CastEvent
    data class LoadStarted(val item: CastItem, val startAbsMs: Long) : CastEvent
    data class LoadFailed(val message: String) : CastEvent
    /** Item recovered from the receiver's metadata (app restarted mid-cast). */
    data class Adopted(val item: CastItem) : CastEvent
    /**
     * Media status. Ints mirror com.google.android.gms.cast.MediaStatus
     * PLAYER_STATE_* / IDLE_REASON_*; contentId null = nothing loaded.
     */
    data class Remote(
        val playerState: Int,
        val idleReason: Int,
        val contentId: String?,
        val positionMs: Long,
        val streamDurationMs: Long = 0L,
    ) : CastEvent
    data class Volume(val level: Double, val muted: Boolean) : CastEvent
    /** We stopped the receiver's media ourselves (stop / hand back to phone). */
    object Stopped : CastEvent
    object ClearMessage : CastEvent
    /** The active profile changed; null (switch in progress, failed bootstrap) changes nothing. */
    data class ProfileChanged(val profileId: String?) : CastEvent
    /** Explicit sign-out (or the session was rejected): release everything. */
    object SignedOut : CastEvent
}

object CastSessionModel {
    // com.google.android.gms.cast.framework.CastState
    const val CAST_NO_DEVICES = 1
    const val CAST_NOT_CONNECTED = 2
    const val CAST_CONNECTING = 3
    const val CAST_CONNECTED = 4

    // com.google.android.gms.cast.MediaStatus
    const val PLAYER_UNKNOWN = 0
    const val PLAYER_IDLE = 1
    const val PLAYER_PLAYING = 2
    const val PLAYER_PAUSED = 3
    const val PLAYER_BUFFERING = 4
    const val PLAYER_LOADING = 5
    const val IDLE_NONE = 0
    const val IDLE_FINISHED = 1
    const val IDLE_CANCELED = 2
    const val IDLE_INTERRUPTED = 3
    const val IDLE_ERROR = 4

    /** Status ticks (about 1 s each) of foreign media before we let go of the receiver. */
    const val FOREIGN_TICKS_TO_RELEASE = 10

    const val MSG_TAKEN_OVER = "Another app took over the Chromecast"
    const val MSG_PLAYBACK_FAILED = "Cast playback failed"
    const val MSG_RECONNECTING = "Reconnecting to the Chromecast..."

    fun connFromCastState(castState: Int): CastConn = when (castState) {
        CAST_NO_DEVICES -> CastConn.NO_DEVICES
        CAST_NOT_CONNECTED -> CastConn.NOT_CONNECTED
        CAST_CONNECTING -> CastConn.CONNECTING
        CAST_CONNECTED -> CastConn.CONNECTED
        else -> CastConn.UNAVAILABLE
    }

    fun reduce(s: CastHubState, e: CastEvent): CastHubState = when (e) {
        is CastEvent.Conn -> {
            // The SessionManager callbacks own CONNECTED and the end of a
            // session (CastState can report CONNECTED before onSessionStarted,
            // when there is no CastSession to load on yet). CastState only
            // refines availability while no session is up.
            if (s.connected || e.conn == CastConn.CONNECTED) s else s.copy(conn = e.conn)
        }
        is CastEvent.SessionStarted -> s.copy(
            conn = CastConn.CONNECTED, device = e.device, item = null, phase = CastPhase.IDLE,
            positionAbsMs = 0L, remoteDurationMs = 0L, message = null, foreignTicks = 0, playedSinceLoad = false,
            sessionEpoch = s.sessionEpoch + 1,
        )
        is CastEvent.SessionResumed -> s.copy(
            conn = CastConn.CONNECTED, device = e.device ?: s.device,
            message = if (s.message == MSG_RECONNECTING) null else s.message,
        )
        CastEvent.SessionSuspended -> s.copy(conn = CastConn.CONNECTING, message = MSG_RECONNECTING)
        is CastEvent.SessionEnded -> {
            val endedItem = s.item
            val endedAt = e.lastAbsMs?.takeIf { it > 0L } ?: s.positionAbsMs
            CastHubState(
                conn = CastConn.NOT_CONNECTED,
                volume = s.volume,
                lastItem = endedItem ?: s.lastItem,
                lastPositionAbsMs = if (endedItem != null) endedAt else s.lastPositionAbsMs,
                message = if (endedItem != null && s.device != null) "Stopped casting to ${s.device}" else null,
                sessionEpoch = s.sessionEpoch,
            )
        }
        is CastEvent.Notice -> s.copy(message = e.message)
        is CastEvent.LoadStarted -> s.copy(
            item = e.item, phase = CastPhase.LOADING, positionAbsMs = e.startAbsMs.coerceAtLeast(0L),
            remoteDurationMs = 0L, message = null, foreignTicks = 0, playedSinceLoad = false,
        )
        is CastEvent.LoadFailed -> s.copy(phase = CastPhase.ERROR, message = e.message)
        is CastEvent.Adopted -> if (s.item != null) s else s.copy(
            item = e.item, phase = CastPhase.BUFFERING, foreignTicks = 0, playedSinceLoad = true,
        )
        is CastEvent.Remote -> reduceRemote(s, e)
        is CastEvent.Volume -> s.copy(volume = e.level.coerceIn(0.0, 1.0), muted = e.muted)
        CastEvent.Stopped -> s.copy(
            lastItem = s.item ?: s.lastItem,
            lastPositionAbsMs = if (s.item != null) s.positionAbsMs else s.lastPositionAbsMs,
            item = null, phase = CastPhase.IDLE, foreignTicks = 0, playedSinceLoad = false,
        )
        CastEvent.ClearMessage -> s.copy(message = null)
        // Another profile's cast is not ours: drop it without posting progress,
        // and do not offer it for "Play on this phone" either.
        // Signed out: nothing cast belongs to anyone on this phone any more.
        CastEvent.SignedOut -> s.copy(
            item = null, lastItem = null, phase = CastPhase.IDLE, foreignTicks = 0, playedSinceLoad = false,
        )
        // null = a profile switch is in progress (selectProfile clears the
        // profile before bootstrap sets the new one) or bootstrap failed: not
        // a sign-out, so keep everything until a real profile arrives.
        is CastEvent.ProfileChanged -> if (e.profileId == null) s else {
            val keepItem = s.item?.takeIf { it.profileId == e.profileId }
            val keepLast = s.lastItem?.takeIf { it.profileId == e.profileId }
            if (keepItem === s.item && keepLast === s.lastItem) s
            else s.copy(
                item = keepItem, lastItem = keepLast,
                phase = if (keepItem == null) CastPhase.IDLE else s.phase,
                foreignTicks = 0, playedSinceLoad = keepItem != null && s.playedSinceLoad,
            )
        }
    }

    private fun reduceRemote(s: CastHubState, e: CastEvent.Remote): CastHubState {
        val item = s.item ?: return s
        val content = e.contentId
        // Still loading ours: the receiver can report the previous media (or
        // nothing) for a moment. Don't call that a take-over.
        if (content != null && content != item.url) {
            if (s.phase == CastPhase.LOADING) return s
            val ticks = s.foreignTicks + 1
            return if (ticks >= FOREIGN_TICKS_TO_RELEASE) {
                s.copy(
                    lastItem = item, lastPositionAbsMs = s.positionAbsMs,
                    item = null, phase = CastPhase.IDLE, foreignTicks = 0, message = MSG_TAKEN_OVER,
                )
            } else s.copy(foreignTicks = ticks)
        }
        if (content == null) {
            // Nothing loaded. While our load is in flight that is expected.
            if (s.phase == CastPhase.LOADING) return s
            return when (e.idleReason) {
                IDLE_ERROR -> s.copy(phase = CastPhase.ERROR, message = MSG_PLAYBACK_FAILED, foreignTicks = 0)
                IDLE_FINISHED -> s.copy(phase = CastPhase.ENDED, foreignTicks = 0)
                else -> s
            }
        }
        val pos = if (e.positionMs >= 0L) PlaybackAnchor.absoluteMs(item.anchorMs, e.positionMs) else s.positionAbsMs
        val base = s.copy(foreignTicks = 0, remoteDurationMs = e.streamDurationMs.coerceAtLeast(0L))
        return when (e.playerState) {
            PLAYER_PLAYING -> base.copy(phase = CastPhase.PLAYING, positionAbsMs = pos, playedSinceLoad = true, message = null)
            PLAYER_PAUSED -> base.copy(phase = CastPhase.PAUSED, positionAbsMs = pos)
            PLAYER_BUFFERING, PLAYER_LOADING -> base.copy(
                phase = CastPhase.BUFFERING, positionAbsMs = if (s.playedSinceLoad) pos else s.positionAbsMs,
            )
            PLAYER_IDLE -> when (e.idleReason) {
                IDLE_ERROR -> base.copy(phase = CastPhase.ERROR, message = MSG_PLAYBACK_FAILED)
                IDLE_FINISHED -> base.copy(phase = CastPhase.ENDED)
                // Our own load replacing the previous media reports the old
                // one as interrupted / canceled: not a release of the new one.
                IDLE_CANCELED, IDLE_INTERRUPTED -> if (s.phase == CastPhase.LOADING) s else base.copy(
                    lastItem = item, lastPositionAbsMs = s.positionAbsMs,
                    item = null, phase = CastPhase.IDLE,
                )
                // IDLE/NONE right after a load: still starting.
                else -> base
            }
            else -> base
        }
    }

    /**
     * Whether a progress tick may be posted for the receiver's position.
     * Only once our media has actually played since the load (a fresh
     * receiver reports 0 while buffering, which must not overwrite the
     * resume point it was started at), and only while playing or paused.
     */
    fun shouldPostProgress(s: CastHubState, startAbsMs: Long): Boolean {
        val item = s.item ?: return false
        if (item.mode == "live") return false
        if (s.phase != CastPhase.PLAYING && s.phase != CastPhase.PAUSED) return false
        if (!s.playedSinceLoad) return false
        return PlaybackAnchor.shouldSaveProgress(s.positionAbsMs, startAbsMs, restartedOrUnplayed = false) &&
            s.positionAbsMs >= PlaybackAnchor.MIN_ANCHOR_SECS * 1000L
    }

    /** com.google.android.gms.cast.CastStatusCodes.SUCCESS */
    const val CAST_STATUS_SUCCESS = 0

    /**
     * Whether a session end frees our title's server transcoder. Yes when we
     * ended it, or when it ended cleanly (Stop casting from the route dialog,
     * media notification / lock screen, receiver app closed). No when the phone
     * merely lost the receiver (suspended, then ended with an error): the TV
     * may still be playing it.
     */
    fun shouldFreeTranscoderOnSessionEnd(weEnded: Boolean, error: Int, wasSuspended: Boolean): Boolean =
        weEnded || (error == CAST_STATUS_SUCCESS && !wasSuspended)

    /** PLAYING ticks (about 1 s) after a reload before the one-shot error retry is re-armed. */
    const val RETRY_REARM_TICKS = 30

    /** Re-arm the single error retry once the reloaded item has played steadily. */
    fun retryRearmed(playingTicksSinceReload: Int): Boolean = playingTicksSinceReload >= RETRY_REARM_TICKS

    /**
     * Adopt what the receiver is playing (app restarted mid-cast) only when it
     * is actually playing, was cast by THIS profile, and is not a stream we
     * stopped / released ourselves (a stale status must not resurrect it).
     */
    fun shouldAdopt(
        playerState: Int, contentId: String?, castByProfile: String?, currentProfile: String?,
        released: Set<String>,
    ): Boolean {
        if (contentId.isNullOrBlank() || currentProfile == null) return false
        if (playerState != PLAYER_PLAYING && playerState != PLAYER_PAUSED && playerState != PLAYER_BUFFERING) return false
        if (castByProfile != currentProfile) return false
        return contentId !in released
    }

    /**
     * Local playback hands off to the receiver only for a session that
     * started AFTER the player opened (entryEpoch): a session that was already
     * up (e.g. "Play on this phone" while still connected) must not bounce
     * the title straight back to the Chromecast.
     */
    fun shouldHandOff(entryEpoch: Int, s: CastHubState, castAllowed: Boolean): Boolean =
        castAllowed && s.connected && s.sessionEpoch > entryEpoch

    /** Controllers show only this profile's cast. */
    fun showsController(s: CastHubState, profileId: String?): Boolean =
        s.item != null && s.item.profileId == profileId &&
            (s.conn == CastConn.CONNECTED || s.conn == CastConn.CONNECTING)

    /** Within this of the runtime, a finished episode counts as watched (auto-next). */
    const val AUTO_NEXT_TAIL_MS = 5 * 60_000L

    /**
     * Auto-play the next episode on the receiver: only a series episode that
     * finished near its known runtime (a transcode that stops early must not
     * skip ahead), and only once per item.
     */
    fun shouldAutoNext(s: CastHubState, alreadyAdvanced: Boolean): Boolean {
        val item = s.item ?: return false
        if (alreadyAdvanced || !s.connected || s.phase != CastPhase.ENDED) return false
        if (item.mode != "series" || item.parentId <= 0 || item.durationMs <= 0L) return false
        return s.positionAbsMs >= item.durationMs - AUTO_NEXT_TAIL_MS
    }

    /** The receiver errored on our item: reload once at the last good position, then give up. */
    fun shouldRetryLoad(s: CastHubState, alreadyRetried: Boolean): Boolean =
        s.item != null && s.phase == CastPhase.ERROR && !alreadyRetried && s.connected
}

/** Where a Play press goes while the phone may hold a Cast session. */
enum class PlayRoute {
    /** Load it straight onto the receiver; no local player at all. */
    CAST,
    /** Play on the phone. */
    LOCAL,
    /**
     * Play on the phone, but first stop our media on the receiver: the
     * provider allows one connection, so the phone must never open a second
     * stream while the Chromecast plays one (e.g. a live channel, which the
     * receiver path does not support, picked while a movie is casting).
     */
    LOCAL_STOP_REMOTE,
}

object CastRouting {
    fun route(state: CastHubState, castAllowedForTitle: Boolean): PlayRoute = when {
        state.connected && castAllowedForTitle -> PlayRoute.CAST
        state.busyWithOurs -> PlayRoute.LOCAL_STOP_REMOTE
        else -> PlayRoute.LOCAL
    }

    /** Message shown when a connected session cannot take this title. */
    fun localReason(mode: String, kidsBirthYear: Int?): String = when {
        mode == "live" -> "Live TV can't be cast yet, playing on this phone"
        kidsBirthYear != null -> "Casting is off for kids profiles, playing on this phone"
        else -> "This server can't be reached by the Chromecast, playing on this phone"
    }

    /** Cast button: hidden for kids profiles, unreachable servers, and without Play Services. */
    // Deliberately NOT gated on the Cast state: the SDK only scans actively
    // while a MediaRouteButton is registered, so hiding it until a device is
    // found (NO_DEVICES) meant it was never found. The button is always-visible
    // and tapping it opens the chooser, which scans.
    fun buttonVisible(playServices: Boolean, kidsBirthYear: Int?, serverUrl: String): Boolean =
        playServices && kidsBirthYear == null && CastPlanner.receiverCanReach(serverUrl)

    /** Where cast-first playback starts: the saved resume point, unless told to start over. */
    fun startAbsMs(savedProgressSecs: Double?, fromStart: Boolean, explicitAbsMs: Long? = null): Long = when {
        explicitAbsMs != null -> explicitAbsMs.coerceAtLeast(0L)
        fromStart -> 0L
        savedProgressSecs != null && savedProgressSecs > PlaybackAnchor.MIN_ANCHOR_SECS -> (savedProgressSecs * 1000.0).toLong()
        else -> 0L
    }
}

/** A seek on the receiver: in place within the encoded window, or a reload anchored at the target. */
sealed interface CastSeek {
    data class InPlace(val remoteMs: Long) : CastSeek
    data class Reanchor(val absMs: Long) : CastSeek

    companion object {
        fun plan(item: CastItem, absTargetMs: Long, remoteDurationMs: Long, currentAbsMs: Long): CastSeek {
            val target = if (item.durationMs > 0L) absTargetMs.coerceIn(0L, item.durationMs) else absTargetMs.coerceAtLeast(0L)
            // Unknown encoded window: anything between the anchor and where the
            // receiver already is has been encoded, so seek there in place. A
            // seek ahead could land past what the transcoder has produced and
            // stall the receiver, so re-anchor.
            if (remoteDurationMs <= 0L) {
                return if (target >= item.anchorMs && target <= currentAbsMs) InPlace(target - item.anchorMs) else Reanchor(target)
            }
            val local = PlaybackAnchor.localSeekMs(item.anchorMs, target, remoteDurationMs)
            return if (local != null) InPlace(local) else Reanchor(target)
        }
    }
}

/** Series episode order, for the cast title label and auto-next on the receiver. */
object EpisodeOrder {
    data class Ep(val id: Long, val season: Int, val episode: String, val ext: String, val durationSecs: Int?)

    fun flatten(episodes: Map<String, List<com.khouch.core.data.model.Episode>>): List<Ep> =
        episodes.keys
            .mapNotNull { k -> k.toIntOrNull()?.let { it to k } }
            .sortedBy { it.first }
            .flatMap { (season, key) ->
                episodes[key].orEmpty().mapNotNull { ep ->
                    val id = ep.id.toLongOrNull() ?: return@mapNotNull null
                    val num = (ep.episodeNum as? kotlinx.serialization.json.JsonPrimitive)?.content ?: "?"
                    Ep(id, season, num, ep.container ?: "mp4", durationSecs(ep.info))
                }
            }

    fun label(ep: Ep): String = "S${ep.season}E${ep.episode}"

    fun next(list: List<Ep>, currentId: Long): Ep? {
        val i = list.indexOfFirst { it.id == currentId }
        return if (i < 0) null else list.getOrNull(i + 1)
    }

    fun durationSecs(info: kotlinx.serialization.json.JsonElement?): Int? {
        val obj = info as? kotlinx.serialization.json.JsonObject ?: return null
        (obj["duration_secs"] as? kotlinx.serialization.json.JsonPrimitive)?.content?.toIntOrNull()
            ?.takeIf { it > 0 }?.let { return it }
        val hms = (obj["duration"] as? kotlinx.serialization.json.JsonPrimitive)?.content
        if (hms != null && hms.contains(":")) {
            val p = hms.split(":").mapNotNull { it.trim().toIntOrNull() }
            if (p.size == 3) return (p[0] * 3600 + p[1] * 60 + p[2]).takeIf { it > 0 }
        }
        return null
    }
}
