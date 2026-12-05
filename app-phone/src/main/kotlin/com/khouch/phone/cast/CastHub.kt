package com.khouch.phone.cast

import android.content.Context
import android.net.Uri
import android.util.Log
import com.google.android.gms.cast.MediaInfo
import com.google.android.gms.cast.MediaLoadRequestData
import com.google.android.gms.cast.MediaMetadata
import com.google.android.gms.cast.MediaSeekOptions
import com.google.android.gms.cast.framework.CastContext
import com.google.android.gms.cast.framework.CastSession
import com.google.android.gms.cast.framework.CastStateListener
import com.google.android.gms.cast.framework.SessionManagerListener
import com.google.android.gms.cast.framework.media.RemoteMediaClient
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability
import com.google.android.gms.common.images.WebImage
import com.khouch.core.data.model.AudioTrack
import com.khouch.core.data.prefs.UserPrefs
import com.khouch.core.data.repo.KhouchRepository
import com.khouch.core.playback.CastEvent
import com.khouch.core.playback.CastHubState
import com.khouch.core.playback.CastItem
import com.khouch.core.playback.CastPhase
import com.khouch.core.playback.CastPlanner
import com.khouch.core.playback.CastRouting
import com.khouch.core.playback.CastSeek
import com.khouch.core.playback.CastSessionModel
import com.khouch.core.playback.EpisodeOrder
import com.khouch.core.playback.PlaybackAnchor
import com.khouch.core.playback.PlayRoute
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Process-wide owner of the Chromecast session ("cast first", like Netflix):
 * the user picks a device from any screen, then Play loads the title straight
 * onto the receiver with no local ExoPlayer. Survives navigation, so the mini
 * controller and the expanded controller are views over [state].
 *
 * What the receiver gets is unchanged from the in-player hand-off: the server's
 * signed, cookie-less HLS transcode URL anchored at the absolute start position
 * (CastPlanner; never the panel / proxy URL). Progress is posted from the
 * receiver's position through the repository's outbox, so Continue Watching
 * follows the cast. The item's identity is written into the receiver's media
 * metadata so a restarted app (session auto-resumed by the Cast SDK) can adopt
 * it and keep posting progress.
 *
 * All Cast SDK calls happen on the main thread (scope is Main).
 */
class CastHub(
    private val repo: KhouchRepository,
    private val prefs: UserPrefs,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val _state = MutableStateFlow(CastHubState())
    val state: StateFlow<CastHubState> = _state.asStateFlow()

    private var castContext: CastContext? = null
    private var initialized = false

    /** False without Google Play Services (or the Cast framework failed to start): hide every Cast UI. */
    val available: Boolean get() = castContext != null

    // Per-item bookkeeping (main thread only).
    private var loadStartAbsMs = 0L
    private var retried = false
    private var autoAdvanced = false
    private var sinceSave = 0
    private var lastPostedPhase: CastPhase? = null
    private var pollJob: Job? = null
    private var loadJob: Job? = null
    private var session: CastSession? = null
    private var endingAbs: Long? = null
    private var playingTicksSinceReload = 0
    // Streams we stopped / released ourselves: never re-adopt them from a stale status.
    private val released = LinkedHashSet<String>()
    // Our media to stop as soon as a suspended session comes back (the phone
    // already took over playback, the receiver must not keep pulling it).
    private var pendingStopUrl: String? = null
    // In-flight cast() request (mode/id): a recreated screen must not send it twice.
    private var inFlight: Pair<String, Long>? = null

    // Set when WE end the session (stop casting / hand back to the phone): only
    // then does the session end free the receiver's server transcoder. A phone
    // that merely dropped off Wi-Fi must not kill what the TV is playing.
    private var weEndedSession = false
    // True between onSessionSuspended and the session resuming / ending.
    private var suspended = false
    // In-flight fire-and-forget transcoder stops: all awaited before the phone
    // opens its own stream, so a late stop can never kill the phone's new one.
    private val stopJobs = mutableListOf<Job>()

    private fun launchStop(mode: String, id: Long) {
        stopJobs.removeAll { !it.isActive }
        stopJobs += scope.launch { repo.stopTranscode(mode, id) }
    }

    private suspend fun awaitPendingStop() {
        val jobs = stopJobs.toList()
        withTimeoutOrNull(3_000L) { jobs.forEach { it.join() } }
        stopJobs.removeAll { !it.isActive }
    }

    private fun stopOursOnReceiver(item: CastItem) {
        // Only if the receiver is still playing OUR stream (not something
        // another sender loaded since).
        rmc()?.takeIf { it.mediaInfo?.contentId == item.url }?.let { r -> runCatching { r.stop() } }
        markReleased(item.url)
        launchStop(item.mode, item.streamId)
    }

    /**
     * Runs BEFORE the server logout (KhouchRepository.beforeSignOut): our
     * receiver media is stopped and its transcoder freed while the session
     * cookie still works, then everything is released.
     */
    private suspend fun releaseForSignOut() = withContext(Dispatchers.Main.immediate) {
        _state.value.item?.let { stopOursOnReceiver(it) }
        dispatch(CastEvent.SignedOut)
        awaitPendingStop()
    }

    private fun markReleased(url: String) {
        if (url.isBlank()) return
        released.add(url)
        while (released.size > 20) released.remove(released.first())
    }

    private fun dispatch(e: CastEvent) {
        _state.value = CastSessionModel.reduce(_state.value, e)
    }

    /** Main thread. Idempotent; call from the activity's onCreate. */
    fun init(context: Context) {
        if (initialized) return
        initialized = true
        val gms = runCatching {
            GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(context) == ConnectionResult.SUCCESS
        }.getOrDefault(false)
        if (!gms) {
            Log.i(TAG, "Play Services unavailable: Cast disabled")
            return
        }
        val cc = runCatching { CastContext.getSharedInstance(context.applicationContext) }
            .onFailure { Log.w(TAG, "CastContext init failed", it) }
            .getOrNull() ?: return
        castContext = cc
        // Profile switch / sign-out: another profile's cast is dropped without
        // posting progress; a kids profile also stops it on the receiver.
        // A null profile is NOT a sign-out (selectProfile clears it before
        // bootstrap sets the new one; a failed bootstrap leaves it null).
        scope.launch {
            repo.profile.collect { p ->
                if (p == null) return@collect
                val item = _state.value.item
                if (item != null && item.profileId != p.id && p.kidsBirthYear != null) {
                    // Kids profile now active: an adult title must not keep playing.
                    stopOursOnReceiver(item)
                }
                dispatch(CastEvent.ProfileChanged(p.id))
            }
        }
        // Explicit sign-out: stop our media and release everything, before
        // the server session dies.
        repo.beforeSignOut = { releaseForSignOut() }
        // Session rejected (401): this phone no longer owns anything it cast;
        // the receiver keeps playing, but nothing is posted for it and it is
        // never re-adopted. No network call here (no 401 loop).
        scope.launch {
            com.khouch.core.data.api.AuthEvents.needsLogin.collect {
                val st = _state.value
                st.item?.let { markReleased(it.url) }
                st.lastItem?.let { markReleased(it.url) }
                dispatch(CastEvent.SignedOut)
            }
        }
        dispatch(CastEvent.Conn(CastSessionModel.connFromCastState(cc.castState)))
        cc.addCastStateListener(castStateListener)
        cc.sessionManager.addSessionManagerListener(sessionListener, CastSession::class.java)
        // A session the SDK already restored (app restart while casting).
        cc.sessionManager.currentCastSession?.takeIf { it.isConnected }?.let { s ->
            dispatch(CastEvent.SessionResumed(s.castDevice?.friendlyName))
            attach(s)
        }
    }

    private val castStateListener = CastStateListener { st ->
        dispatch(CastEvent.Conn(CastSessionModel.connFromCastState(st)))
    }

    private val sessionListener = object : SessionManagerListener<CastSession> {
        override fun onSessionStarting(s: CastSession) {}
        override fun onSessionStarted(s: CastSession, sessionId: String) {
            weEndedSession = false
            suspended = false
            dispatch(CastEvent.SessionStarted(s.castDevice?.friendlyName))
            attach(s)
        }
        override fun onSessionStartFailed(s: CastSession, error: Int) {
            weEndedSession = false
            dispatch(CastEvent.Notice("Couldn't connect to the Chromecast"))
        }
        override fun onSessionEnding(s: CastSession) {
            // The remote client is still valid here: capture and save the final position.
            pushRemoteStatus()
            endingAbs = _state.value.takeIf { it.item != null }?.positionAbsMs
            saveProgress(force = true)
        }
        override fun onSessionEnded(s: CastSession, error: Int) {
            sessionGone(error, endingAbs)
            endingAbs = null
        }
        override fun onSessionResuming(s: CastSession, sessionId: String) {}
        override fun onSessionResumed(s: CastSession, wasSuspended: Boolean) {
            weEndedSession = false
            suspended = false
            dispatch(CastEvent.SessionResumed(s.castDevice?.friendlyName))
            pendingStopUrl?.let { url ->
                pendingStopUrl = null
                val r = s.remoteMediaClient
                if (r?.mediaInfo?.contentId == url) runCatching { r.stop() }
            }
            attach(s)
        }
        override fun onSessionResumeFailed(s: CastSession, error: Int) {
            sessionGone(error, null)
        }
        override fun onSessionSuspended(s: CastSession, reason: Int) {
            suspended = true
            dispatch(CastEvent.SessionSuspended)
        }
    }

    // Session over (ended or failed to resume). Frees the receiver's server
    // transcoder only when CastSessionModel says the TV is really done with it.
    private fun sessionGone(error: Int, lastAbs: Long?) {
        val busy = _state.value.takeIf { it.busyWithOurs }?.item
        val free = CastSessionModel.shouldFreeTranscoderOnSessionEnd(weEndedSession, error, suspended)
        weEndedSession = false
        suspended = false
        detach()
        dispatch(CastEvent.SessionEnded(lastAbs))
        pendingStopUrl = null
        if (busy != null && free) {
            markReleased(busy.url)
            launchStop(busy.mode, busy.streamId)
        }
    }

    private val mediaCallback = object : RemoteMediaClient.Callback() {
        override fun onStatusUpdated() = pushRemoteStatus()
        override fun onMetadataUpdated() = pushRemoteStatus()
    }

    private fun attach(s: CastSession) {
        if (session !== s) {
            session?.remoteMediaClient?.unregisterCallback(mediaCallback)
            session = s
            s.remoteMediaClient?.registerCallback(mediaCallback)
        }
        pushRemoteStatus()
        if (pollJob?.isActive != true) pollJob = scope.launch { pollLoop() }
    }

    private fun detach() {
        pollJob?.cancel()
        pollJob = null
        loadJob?.cancel()
        session?.remoteMediaClient?.unregisterCallback(mediaCallback)
        session = null
    }

    private fun rmc(): RemoteMediaClient? = session?.takeIf { it.isConnected }?.remoteMediaClient

    private fun pushRemoteStatus() {
        val s = session ?: return
        if (!s.isConnected) return
        runCatching { dispatch(CastEvent.Volume(s.volume, s.isMute)) }
        val r = s.remoteMediaClient ?: return
        val info = r.mediaInfo
        if (_state.value.item == null && info != null) adopt(info, r.playerState)
        dispatch(
            CastEvent.Remote(
                playerState = r.playerState,
                idleReason = r.idleReason,
                contentId = info?.contentId,
                positionMs = r.approximateStreamPosition,
                streamDurationMs = r.streamDuration.coerceAtLeast(0L),
            ),
        )
    }

    // 1 s tick while a session is attached: status, progress, retry, auto-next.
    private suspend fun pollLoop() {
        while (true) {
            pushRemoteStatus()
            val st = _state.value
            if (st.item != null) {
                if (st.phase == CastPhase.PLAYING) playingTicksSinceReload++
                if (retried && CastSessionModel.retryRearmed(playingTicksSinceReload)) retried = false
                if (CastSessionModel.shouldRetryLoad(st, retried)) {
                    retried = true
                    val item = st.item!!
                    Log.w(TAG, "receiver error: reloading ${item.mode}/${item.streamId} once")
                    reload(item, if (st.playedSinceLoad) st.positionAbsMs else loadStartAbsMs, CastPlanner.explicitAudioOf(item.url))
                } else if (repo.autoplay().next && CastSessionModel.shouldAutoNext(st, autoAdvanced)) {
                    autoAdvanced = true
                    saveProgress(force = true)
                    playNextEpisode(st.item!!)
                } else {
                    sinceSave++
                    val phaseChanged = st.phase != lastPostedPhase &&
                        (st.phase == CastPhase.PAUSED || st.phase == CastPhase.ENDED)
                    if (sinceSave >= 30 || phaseChanged) saveProgress(force = st.phase == CastPhase.ENDED)
                }
            }
            delay(1000L)
        }
    }

    private fun saveProgress(force: Boolean) {
        val st = _state.value
        val item = st.item ?: return
        lastPostedPhase = st.phase
        // Only ever into the profile that cast it (switch / sign-out races).
        if (item.profileId == null || repo.profile.value?.id != item.profileId) return
        if (!force && !CastSessionModel.shouldPostProgress(st, loadStartAbsMs)) return
        if (force && !(st.playedSinceLoad && st.positionAbsMs >= PlaybackAnchor.MIN_ANCHOR_SECS * 1000L)) return
        sinceSave = 0
        repo.postProgressDetached(
            item.mode, item.streamId, st.positionAbsMs / 1000.0,
            PlaybackAnchor.progressDurationSec(item.durationMs, 0L, true),
        )
    }

    // --- Routing -----------------------------------------------------------

    /** Whether this profile may cast [mode] at all (kids / live / unreachable server rules). */
    suspend fun castAllowed(mode: String): Boolean {
        val prof = repo.profile.value ?: return false
        return CastPlanner.castAllowed(mode, prof.kidsBirthYear, prefs.serverUrlOnce())
    }

    /** Where a Play press goes right now. */
    suspend fun route(mode: String): PlayRoute {
        awaitPendingStop()
        if (!available) return PlayRoute.LOCAL
        // Profile loads asynchronously on a cold start: don't route a connected
        // session to local playback just because it isn't there yet.
        if (_state.value.connected && repo.profile.value == null) {
            withTimeoutOrNull(3_000L) { repo.profile.first { it != null } }
        }
        return CastRouting.route(_state.value, castAllowed(mode))
    }

    // --- Loading -------------------------------------------------------------

    data class Request(
        val mode: String,
        val streamId: Long,
        val ext: String,
        val parentId: Int = 0,
        val fromStart: Boolean = false,
        /** Explicit absolute start (hand-off from local playback); null = saved progress. */
        val startAbsMs: Long? = null,
        /** Explicit audio track; null = the server's per-profile default. */
        val audioTrack: Int? = null,
    )

    /** [cast] result: the same title is already being loaded by another caller. */
    val ALREADY_IN_FLIGHT: String = "\u0000in-flight"

    /**
     * Loads [req] on the connected receiver. Returns null on success,
     * [ALREADY_IN_FLIGHT] for a duplicate of a running request, else a
     * user-facing error (also left in state.message).
     */
    suspend fun cast(req: Request): String? {
        // CastState can say CONNECTED before onSessionStarted reached us: use
        // the SDK's current session directly.
        val s = session?.takeIf { it.isConnected }
            ?: castContext?.sessionManager?.currentCastSession?.takeIf { it.isConnected }?.also { attach(it) }
            ?: return fail("Not connected to a Chromecast")
        val key = req.mode to req.streamId
        if (inFlight == key) return ALREADY_IN_FLIGHT
        inFlight = key
        try {
            return castNow(s, req)
        } finally {
            if (inFlight == key) inFlight = null
        }
    }

    private suspend fun castNow(s: CastSession, req: Request): String? {
        if (!castAllowed(req.mode)) return fail(CastRouting.localReason(req.mode, repo.profile.value?.kidsBirthYear))
        // Whatever we were casting before keeps its resume point.
        if (_state.value.item != null) saveProgress(force = true)
        val meta = withTimeoutOrNull(5_000L) { describe(req) } ?: Described(title = "", poster = null, durationMs = 0L)
        val start = CastRouting.startAbsMs(repo.progressFor(req.mode, req.streamId)?.p, req.fromStart, req.startAbsMs)
        // Same side effects as local playback: recents, play event, series "last episode".
        if (req.mode == "series" && req.parentId > 0) repo.setLastEpisodeDetached(req.parentId, req.streamId, meta.season)
        scope.launch {
            runCatching { repo.pushRecent(req.mode, req.streamId) }
            runCatching { repo.playEvent(req.mode, req.streamId) }
        }
        val item = CastItem(
            mode = req.mode, streamId = req.streamId, ext = req.ext, parentId = req.parentId,
            title = meta.title, poster = meta.poster, url = "", anchorMs = 0L,
            durationMs = meta.durationMs, profileId = repo.profile.value?.id,
        )
        return if (load(s, item, start, req.audioTrack, resetRetry = true)) null else fail("Couldn't start casting")
    }

    private data class Described(val title: String, val poster: String?, val durationMs: Long, val season: Int = 0)

    private suspend fun describe(req: Request): Described {
        return when (req.mode) {
            "series" -> {
                val seriesStream = repo.lookupStream("series", req.parentId.toLong())
                val info = runCatching { repo.seriesInfo(req.parentId) }.getOrNull()
                val eps = info?.let { EpisodeOrder.flatten(it.episodes) }.orEmpty()
                val ep = eps.firstOrNull { it.id == req.streamId }
                val label = ep?.let { EpisodeOrder.label(it) }.orEmpty()
                val name = seriesStream?.name.orEmpty()
                Described(
                    title = listOf(name, label).filter { it.isNotBlank() }.joinToString(" — "),
                    poster = seriesStream?.icon,
                    durationMs = (ep?.durationSecs ?: 0) * 1000L,
                    season = ep?.season ?: 0,
                )
            }
            else -> {
                var st = repo.lookupStream(req.mode, req.streamId)
                if (st == null) {
                    runCatching { repo.loadIndex(req.mode) }
                    st = repo.lookupStream(req.mode, req.streamId)
                }
                val dur = if (req.mode == "movie") (repo.movieDurationSecs(req.streamId.toInt()) ?: 0) * 1000L else 0L
                Described(st?.name.orEmpty(), st?.icon, dur)
            }
        }
    }

    // Resolves the signed, anchored transcode URL and loads it. Main thread.
    private suspend fun load(s: CastSession, base: CastItem, startAbs: Long, audioTrack: Int?, resetRetry: Boolean): Boolean {
        val r = s.remoteMediaClient ?: return false
        val secs = PlaybackAnchor.anchorSecs(startAbs)
        val urls = try {
            repo.streamUrls(base.mode, base.streamId, base.ext, secs, seriesId = base.parentId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "stream url for cast failed", e)
            return false
        }
        // audioTrack null = keep the server's default pick (&ap on the URL);
        // a chosen track (0 included) goes as an explicit &at.
        val src = CastPlanner.pick(urls.transcode, audioTrack, secs) ?: return false
        val url = src.url
        if (!s.isConnected) return false
        // A URL that names no track (cold first play, reload without an explicit
        // pick) keeps the track already learned from currentTrack.
        val item = base.copy(url = url, anchorMs = src.anchorMs, audioTrack = CastPlanner.castTrack(url, CastPlanner.audioTrackOf(url), base.audioTrack))
        val md = MediaMetadata(if (item.mode == "series") MediaMetadata.MEDIA_TYPE_TV_SHOW else MediaMetadata.MEDIA_TYPE_MOVIE)
        item.title.takeIf { it.isNotBlank() }?.let { md.putString(MediaMetadata.KEY_TITLE, it) }
        item.poster?.takeIf { it.startsWith("http") }?.let { md.addImage(WebImage(Uri.parse(it))) }
        writeIdentity(md, item)
        val info = MediaInfo.Builder(url)
            .setStreamType(MediaInfo.STREAM_TYPE_BUFFERED)
            .setContentType(src.contentType)
            .setMetadata(md)
            .build()
        // The anchored playlist already starts at the resume point.
        val req = MediaLoadRequestData.Builder().setMediaInfo(info).setCurrentTime(0L).setAutoplay(true).build()
        loadStartAbsMs = startAbs
        if (resetRetry) retried = false
        playingTicksSinceReload = 0
        _state.value.item?.url?.takeIf { it != item.url }?.let { markReleased(it) }
        autoAdvanced = false
        sinceSave = 0
        lastPostedPhase = null
        dispatch(CastEvent.LoadStarted(item, startAbs))
        r.load(req).setResultCallback { res ->
            if (!res.status.isSuccess) {
                Log.w(TAG, "receiver load failed: ${res.status}")
                dispatch(CastEvent.LoadFailed("The Chromecast couldn't play this title"))
            }
        }
        return true
    }

    // audioTrack: the explicit pick to keep (null = the server's &ap default).
    private fun reload(item: CastItem, absMs: Long, audioTrack: Int?) {
        val s = session?.takeIf { it.isConnected } ?: return
        loadJob?.cancel()
        loadJob = scope.launch {
            if (!load(s, item, absMs.coerceAtLeast(0L), audioTrack, resetRetry = false)) {
                dispatch(CastEvent.LoadFailed("Couldn't restart casting"))
            }
        }
    }

    private suspend fun playNextEpisode(cur: CastItem) {
        val info = runCatching { repo.seriesInfo(cur.parentId) }.getOrNull() ?: return
        val next = EpisodeOrder.next(EpisodeOrder.flatten(info.episodes), cur.streamId) ?: return
        cast(Request("series", next.id, next.ext, parentId = cur.parentId, fromStart = true))
    }

    // A refused / failed cast request. Notice, not LoadFailed: whatever the
    // receiver is already playing for us is untouched (and must not be retried).
    private fun fail(msg: String): String {
        dispatch(CastEvent.Notice(msg))
        return msg
    }

    // --- Identity in receiver metadata (app-restart adoption) -----------------

    private fun writeIdentity(md: MediaMetadata, item: CastItem) {
        md.putString(K_MODE, item.mode)
        md.putString(K_ID, item.streamId.toString())
        md.putString(K_EXT, item.ext)
        md.putString(K_PARENT, item.parentId.toString())
        md.putString(K_ANCHOR, item.anchorMs.toString())
        md.putString(K_DURATION, item.durationMs.toString())
        md.putString(K_AUDIO, item.audioTrack.toString())
        item.profileId?.let { md.putString(K_PROFILE, it) }
    }

    // Only our own media, cast by this profile: a family member's cast from
    // another phone must never post progress into this profile.
    private fun adopt(info: MediaInfo, playerState: Int) {
        val md = info.metadata ?: return
        val profile = repo.profile.value?.id
        if (!CastSessionModel.shouldAdopt(playerState, info.contentId, md.getString(K_PROFILE), profile, released)) return
        val mode = md.getString(K_MODE) ?: return
        val id = md.getString(K_ID)?.toLongOrNull() ?: return
        val item = CastItem(
            mode = mode, streamId = id, ext = md.getString(K_EXT) ?: "mp4",
            parentId = md.getString(K_PARENT)?.toIntOrNull() ?: 0,
            title = md.getString(MediaMetadata.KEY_TITLE).orEmpty(),
            poster = md.images.firstOrNull()?.url?.toString(),
            url = info.contentId ?: return,
            anchorMs = md.getString(K_ANCHOR)?.toLongOrNull() ?: 0L,
            durationMs = md.getString(K_DURATION)?.toLongOrNull() ?: 0L,
            // From the URL itself (at, else ap) when the metadata lacks it.
            audioTrack = md.getString(K_AUDIO)?.toIntOrNull() ?: info.contentId?.let { CastPlanner.audioTrackOf(it) } ?: 0,
            profileId = profile,
        )
        loadStartAbsMs = item.anchorMs
        retried = false
        autoAdvanced = false
        Log.i(TAG, "adopted receiver item ${item.mode}/${item.streamId}")
        dispatch(CastEvent.Adopted(item))
    }

    // --- Controls ------------------------------------------------------------

    fun togglePlay() { rmc()?.togglePlayback() }

    fun seekBy(deltaMs: Long) {
        val st = _state.value
        val item = st.item ?: return
        seekTo(st.positionAbsMs + deltaMs, item)
    }

    fun seekTo(absMs: Long, item: CastItem? = _state.value.item) {
        item ?: return
        val r = rmc() ?: return
        when (val plan = CastSeek.plan(item, absMs, _state.value.remoteDurationMs, _state.value.positionAbsMs)) {
            is CastSeek.InPlace -> r.seek(MediaSeekOptions.Builder().setPosition(plan.remoteMs).build())
            is CastSeek.Reanchor -> {
                saveProgress(force = false)
                reload(item, plan.absMs, CastPlanner.explicitAudioOf(item.url))
            }
        }
    }

    fun setVolume(level: Double) {
        runCatching { session?.volume = level.coerceIn(0.0, 1.0) }
    }

    fun setAudioTrack(index: Int) {
        val st = _state.value
        val item = st.item ?: return
        if (index == item.audioTrack) return
        saveProgress(force = false)
        reload(item, st.positionAbsMs, index)
    }

    /** The loaded URL names no track and the server hasn't reported one yet (worth asking again). */
    @Volatile var currentTrackPending = false
        private set

    suspend fun audioTracks(): List<AudioTrack> {
        val item = _state.value.item ?: return emptyList()
        val r = runCatching { repo.tracks(item.mode, item.streamId, item.ext) }.getOrNull() ?: return emptyList()
        // Cold first play: the URL names no track, the server may have
        // restarted on another one; take its currentTrack so the picker marks
        // the right one and picking 0 is a real change.
        val track = CastPlanner.castTrack(item.url, item.audioTrack, r.currentTrack)
        currentTrackPending = r.currentTrack == null && com.khouch.core.playback.AudioSelection.serverPick(null, item.url) == null
        val now = _state.value
        val cur = now.item
        if (track != item.audioTrack && cur != null && cur.url == item.url) {
            _state.value = now.copy(item = cur.copy(audioTrack = track))
        }
        return r.audioTracks
    }

    /** Ends the session and closes the receiver app. */
    fun stopCasting() {
        val item = _state.value.item
        saveProgress(force = true)
        item?.let { markReleased(it.url) }
        weEndedSession = true
        runCatching { castContext?.sessionManager?.endCurrentSession(true) }
        if (item != null) launchStop(item.mode, item.streamId)
    }

    /**
     * Stops OUR media on the receiver (the session stays up) and frees its
     * server transcoder, so the phone can play without a second provider
     * stream. Suspends until the stop request has been sent to the server.
     */
    suspend fun stopRemoteMedia() {
        val item = _state.value.item ?: return
        saveProgress(force = true)
        markReleased(item.url)
        val r = rmc()
        if (r != null) {
            runCatching { r.stop() }
        } else {
            // Session suspended / lost: we cannot reach the receiver now. End
            // the session (stops the receiver app if it is reachable) and stop
            // our media the moment a resume still shows it.
            pendingStopUrl = item.url
            weEndedSession = true
            runCatching { castContext?.sessionManager?.endCurrentSession(true) }
        }
        dispatch(CastEvent.Stopped)
        val t0 = System.currentTimeMillis()
        withTimeoutOrNull(3_000L) { repo.stopTranscode(item.mode, item.streamId) }
        // Give the receiver a moment to drop its segment fetches before the
        // phone opens its own stream.
        val left = RELEASE_SETTLE_MS - (System.currentTimeMillis() - t0)
        if (left > 0) delay(left)
    }

    /** Before playing [mode]/[id] on the phone after a cast: stop its server transcoder (best effort, bounded). */
    suspend fun releaseServerStream(mode: String, id: Long) {
        awaitPendingStop()
        withTimeoutOrNull(3_000L) { repo.stopTranscode(mode, id) }
    }

    fun clearMessage() = dispatch(CastEvent.ClearMessage)

    private companion object {
        const val TAG = "KhouchCast"
        const val RELEASE_SETTLE_MS = 1_000L
        const val K_MODE = "khouch.mode"
        const val K_ID = "khouch.id"
        const val K_EXT = "khouch.ext"
        const val K_PARENT = "khouch.parent"
        const val K_ANCHOR = "khouch.anchor"
        const val K_DURATION = "khouch.duration"
        const val K_AUDIO = "khouch.audio"
        const val K_PROFILE = "khouch.profile"
    }
}
