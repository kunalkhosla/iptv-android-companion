package com.khouch.phone.ui.player

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.khouch.core.data.downloads.DownloadEntry
import com.khouch.core.data.downloads.DownloadsRepo
import com.khouch.core.data.model.AudioTrack
import com.khouch.core.data.repo.KhouchRepository
import com.khouch.core.playback.PlaybackAnchor
import com.khouch.core.playback.PlaybackErrorKind
import com.khouch.core.playback.PlaybackErrorPolicy
import com.khouch.core.playback.RecoveryAction
import com.khouch.core.playback.SubtitleCue
import com.khouch.core.playback.SubtitleEntry
import com.khouch.core.playback.SubtitleMessages
import com.khouch.core.playback.SubtitleResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.io.File
import androidx.compose.ui.graphics.asImageBitmap

sealed class PlaybackState {
    object Loading : PlaybackState()
    // nonce makes a re-publish of the same URL (retry) a distinct state so
    // the screen's LaunchedEffect(state) re-prepares the player.
    data class Ready(val url: String, val isTranscode: Boolean, val nonce: Int = 0) : PlaybackState()
    data class Error(val message: String, val displaced: Boolean = false) : PlaybackState()
}

// Video quality preference, mirroring the web client. "auto" plays the
// panel's stream directly (transcode only on the codec/error fallback);
// the presets force the server transcoder at a fixed resolution by
// appending &q=<key> to the signed transcode URL (q is outside the HMAC
// signature, so it's safe to append after ?s=…).
enum class Quality(val key: String, val label: String) {
    AUTO("auto", "Auto"),
    LOW("low", "480p"),
    MED("med", "720p"),
    HIGH("high", "1080p"),
}

class PlayerViewModel(
    private val repo: KhouchRepository,
    private val downloads: DownloadsRepo,
    prefs: com.khouch.core.data.prefs.UserPrefs,
    val mode: String,
    val streamId: Long,
    private val ext: String,
    private val parentId: Int = 0,
    fromStart: Boolean = false,
    // Live only: opened from the guide on a past programme (epoch seconds).
    private var startAtSec: Long = 0L,
    // Continue-here: an exact start (ms, -1 = none) that wins over the saved progress.
    private val startAtMs: Long = -1L,
) : ViewModel() {
    private var startAtPending = startAtMs >= 0L

    // Playback speed (player controls; never at the live edge). Carries only
    // from one episode to the next of the same series.
    private val _speed = MutableStateFlow(
        if (mode == "series") com.khouch.core.playback.SpeedCarry.take(parentId) else 1f,
    )
    val speed = _speed.asStateFlow()

    fun setSpeed(v: Float) { _speed.value = v }

    // --- Rewind live TV (channels with tv_archive) -------------------------
    // Non-null = behind live, playing the archive from this epoch second.
    private val _catchup = MutableStateFlow<Long?>(null)
    val catchup = _catchup.asStateFlow()
    private val _rewindNote = MutableStateFlow<String?>(null)
    val rewindNote = _rewindNote.asStateFlow()
    private var catchupJob: Job? = null
    private var catchupPlayed = false
    private var catchupRetried = false
    /** Set by the screen: stop + clear the player NOW (one provider connection). */
    var releasePlayer: () -> Unit = {}

    private val _archiveSecs = MutableStateFlow(0L)
    /** Seconds of archive this channel keeps (0 = no rewind). */
    val archiveSecs = _archiveSecs.asStateFlow()

    private suspend fun loadArchive() {
        if (mode != "live") return
        if (repo.lookupStream("live", streamId) == null) runCatching { repo.loadIndex("live") }
        val s = repo.lookupStream("live", streamId) ?: return
        _archiveSecs.value = com.khouch.core.playback.RewindRules.archiveSecs(s.tvArchive, s.tvArchiveDuration)
    }

    /** Replayable programmes, oldest first. */
    suspend fun programmes(): List<com.khouch.core.data.model.CatchupProgramme> =
        runCatching { repo.catchupProgrammes(streamId) }.getOrDefault(emptyList())

    /** False: nothing to do (no archive, or already live) - the caller plays live. */
    fun rewindTo(targetSec: Long): Boolean {
        if (closedRemotely) return false
        val span = _archiveSecs.value
        if (span <= 0L) return false
        val now = System.currentTimeMillis() / 1000
        if (com.khouch.core.playback.RewindRules.isLive(targetSec, now)) {
            if (_catchup.value == null) return false
            goLive()
            return true
        }
        val target = com.khouch.core.playback.RewindRules.clamp(targetSec, now, span)
        resolveJob?.cancel()
        catchupJob?.cancel()
        cancelPendingSeek()
        retryPending = false
        _rescueTarget.value = null
        endLiveSession("end")
        releasePlayer()
        _state.value = PlaybackState.Loading
        _catchup.value = target
        _recoveryNote.value = null
        catchupPlayed = false
        catchupJob = viewModelScope.launch {
            val r = try {
                repo.catchup(streamId, target)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (PlaybackErrorPolicy.apiErrorStatus(e) == 410) fail(PlaybackErrorKind.DISPLACED)
                else backToLive("Couldn't rewind this channel")
                return@launch
            }
            val url = r.url
            if (r.live || url == null) {
                goLive()
                return@launch
            }
            _catchup.value = r.start
            _anchorMs.value = 0L
            _state.value = PlaybackState.Ready(url, isTranscode = true, nonce = ++nonce)
        }
        return true
    }

    private fun leaveCatchup() {
        catchupJob?.cancel()
        if (_catchup.value == null) return
        _catchup.value = null
        catchupRetried = false
        _speed.value = 1f
    }

    fun goLive() {
        releasePlayer()
        leaveCatchup()
        triedTranscode = false
        attempt = 0
        lastGoodAbsMs = 0L
        _recoveryNote.value = null
        _state.value = PlaybackState.Loading
        startLiveSession()
        launchResolve(0L, forceTranscode = false)
    }

    private fun backToLive(note: String) {
        goLive()
        _rewindNote.value = note
        viewModelScope.launch {
            delay(4_000L)
            _rewindNote.value = null
        }
    }

    private fun catchupPosition(localMs: Long): Long = (_catchup.value ?: 0L) + localMs / 1000

    /** The archive stretch ran out. */
    fun onCatchupEnded(localMs: Long) {
        val pos = catchupPosition(localMs)
        val now = System.currentTimeMillis() / 1000
        if (com.khouch.core.playback.RewindRules.endedGoesLive(pos, now, localMs / 1000)) goLive() else rewindTo(pos)
    }

    private fun onCatchupError(errorCode: Int, httpStatus: Int, localMs: Long) {
        if (PlaybackErrorPolicy.classify(errorCode, httpStatus) == PlaybackErrorKind.DISPLACED) {
            fail(PlaybackErrorKind.DISPLACED)
            return
        }
        // Played and then lost (a long pause, a blip): ask once more from here.
        if (catchupPlayed && !catchupRetried) {
            catchupRetried = true
            rewindTo(catchupPosition(localMs))
        } else {
            backToLive("Not available to replay")
        }
    }

    // One-shot: an auto-advanced episode starts fresh the FIRST time only. If
    // the screen is recreated (the VM survives) resolve() runs again and must
    // resume from saved progress instead of restarting at 0:00.
    private var fromStartPending = fromStart

    private val _state = MutableStateFlow<PlaybackState>(PlaybackState.Loading)
    val state = _state.asStateFlow()

    // Saved position found at the initial resolve (null when starting fresh).
    // Drives the "Resuming at ... / Start over" chip.
    private val _savedResumeMs = MutableStateFlow<Long?>(null)
    val savedResumeMs = _savedResumeMs.asStateFlow()

    private val _resumeMs = MutableStateFlow(0L)
    val resumeMs = _resumeMs.asStateFlow()
    private var resumeApplied = false

    // Next episode after the currently-playing one, in playback order.
    // Populated on resolve() when mode=="series" by walking seriesInfo's
    // (season, episode) list. Null on last-episode-of-last-season, on
    // movies/live, or until seriesInfo lands. PlayerScreen reads this
    // when ExoPlayer fires STATE_ENDED and navigates accordingly, and
    // surfaces `label` ("S<n>E<m>") in the near-end Up-Next card so the
    // user can tap to skip ahead.
    data class NextEpisode(val id: Int, val ext: String, val label: String)

    // This profile's autoplay setting (server-stored), read at each decision so a
    // profile that loads after the player opened still counts.
    val autoplay: com.khouch.core.data.model.AutoplaySetting get() = repo.autoplay()

    // --- Episodes sheet (series): every episode in viewing order with the
    // series-detail rules (core PlayerEpisodes); /api/episodes read once.
    val episodesSupported: Boolean = mode == "series" && parentId > 0
    private val _panelEpisodes = MutableStateFlow<List<com.khouch.core.series.PanelEpisode>>(emptyList())
    val panelEpisodes = _panelEpisodes.asStateFlow()
    private var panelMeta: Map<String, com.khouch.core.data.model.EpisodeMeta>? = null
    private var panelMetaJob: Job? = null

    /** (Re)builds the rows (progress may have moved since the last open). */
    fun loadEpisodesPanel() {
        if (!episodesSupported) return
        viewModelScope.launch { rebuildPanel() }
        if (panelMeta != null || panelMetaJob?.isActive == true) return
        panelMetaJob = viewModelScope.launch {
            runCatching { repo.episodes("series", parentId.toLong()) }.onSuccess {
                panelMeta = com.khouch.core.series.EpisodeMetaLogic.byId(it)
                rebuildPanel()
            }
        }
    }

    // seriesInfo is uncached in :core: one read per player, rows rebuilt from it.
    private var panelInfo: com.khouch.core.data.model.SeriesInfoResponse? = null
    private suspend fun rebuildPanel() {
        val info = panelInfo ?: runCatching { repo.seriesInfo(parentId) }.getOrNull()?.also { panelInfo = it } ?: return
        _panelEpisodes.value = com.khouch.core.series.PlayerEpisodes.build(info, panelMeta.orEmpty()) { repo.progressFor("series", it) }
    }
    private val _nextEpisode = MutableStateFlow<NextEpisode?>(null)
    val nextEpisode = _nextEpisode.asStateFlow()

    // Human title for the player overlay (movie/channel name, or
    // "Series — S1E2"). Web and TV already show this; phone never did.
    // Resolved cheaply: movie/live from the repo's cached index (O(1)),
    // series from seriesInfo (already fetched for computeNextEpisode,
    // no extra network call). Empty until known.
    private val _title = MutableStateFlow("")
    val title = _title.asStateFlow()

    // Poster / channel icon for the lock-screen + notification artwork.
    private val _poster = MutableStateFlow<String?>(null)
    val poster = _poster.asStateFlow()

    // "Keep playing in background" setting (default off). Read live by the
    // ON_STOP handler and the notification policy.
    val backgroundPlay = kotlinx.coroutines.flow.combine(prefs.backgroundPlay, repo.profile) { on, prof ->
        on && prof != null && prof.kidsBirthYear == null
    }.stateIn(
        viewModelScope, kotlinx.coroutines.flow.SharingStarted.Eagerly, false,
    )

    // Cast is offered for VOD on non-kids profiles whose server URL a
    // Chromecast can reach (see CastPlanner).
    val castAllowed = kotlinx.coroutines.flow.combine(prefs.serverUrl, repo.profile) { url, prof ->
        prof != null && com.khouch.core.playback.CastPlanner.castAllowed(mode, prof.kidsBirthYear, url)
    }.stateIn(
        viewModelScope, kotlinx.coroutines.flow.SharingStarted.Eagerly, false,
    )

    private var currentSeason = 0
    private var currentEpisode = 0

    private suspend fun computeNextEpisode() {
        currentSeason = 0
        currentEpisode = 0
        if (mode != "series" || parentId <= 0) return
        val info = runCatching { repo.seriesInfo(parentId) }.getOrNull() ?: return
        val seriesName = repo.lookupStream("series", parentId.toLong())?.name.orEmpty()
        _poster.value = repo.lookupStream("series", parentId.toLong())?.icon
        val seasonsSorted = info.episodes.keys
            .mapNotNull { it.toIntOrNull()?.let { n -> n to it } }
            .sortedBy { it.first }
        // Walk seasons in order, then episodes; when we hit the current
        // streamId, return the next one (rolling over to the next
        // season's first episode if we're at the season finale).
        var found = false
        for ((seasonNum, seasonKey) in seasonsSorted) {
            for (ep in info.episodes[seasonKey].orEmpty()) {
                if (found) {
                    val nextId = ep.id.toIntOrNull() ?: return
                    val epNum = (ep.episodeNum as? kotlinx.serialization.json.JsonPrimitive)
                        ?.content ?: "?"
                    _nextEpisode.value = NextEpisode(
                        id = nextId,
                        ext = ep.container ?: "mp4",
                        label = "S${seasonNum}E$epNum",
                    )
                    return
                }
                if (ep.id.toLongOrNull() == streamId) {
                    found = true
                    currentSeason = seasonNum
                    currentEpisode = (ep.episodeNum as? kotlinx.serialization.json.JsonPrimitive)
                        ?.content?.toIntOrNull() ?: 0
                    val epNum = (ep.episodeNum as? kotlinx.serialization.json.JsonPrimitive)
                        ?.content ?: "?"
                    val epLabel = "S${seasonNum}E$epNum"
                    _title.value = if (seriesName.isNotBlank()) "$seriesName — $epLabel" else epLabel
                    // Real episode runtime from the panel blob. Movies get this
                    // via repo.movieDurationSecs; series otherwise never do,
                    // leaving the scrubber on the growing encoded length and the
                    // saved resume `d` bogus. seriesInfo is already fetched — no
                    // extra network call.
                    episodeDurationSecs(ep.info)?.let { _fullDurationMs.value = it * 1000L }
                }
            }
        }
    }

    // Real episode runtime (seconds) from the panel's get_series_info `info`
    // blob: `duration_secs` (numeric) or `duration` ("HH:MM:SS"). null =
    // unknown (leaves _fullDurationMs at 0 → scrubber falls back to exo.duration).
    private fun episodeDurationSecs(info: kotlinx.serialization.json.JsonElement?): Int? {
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

    private val _quality = MutableStateFlow(Quality.AUTO)
    val quality = _quality.asStateFlow()

    // Audio tracks the server's transcoder can target for this title,
    // and the currently-selected track index. Populated fire-and-forget
    // after a movie/series episode resolves; empty for live or until the
    // /api/tracks fetch lands. 0 = the default first track. The picker is
    // only shown when there's >1 track.
    private val _audioTracks = MutableStateFlow<List<AudioTrack>>(emptyList())
    val audioTracks = _audioTracks.asStateFlow()

    // The track the menu highlights = what is playing now (AudioSelection):
    // the user's explicit pick, else on a transcode the server's pick
    // (/api/stream audioTrack / &ap, or /api/tracks currentTrack), else the
    // file default for direct play.
    private val _audioTrackIndex = MutableStateFlow(0)
    val audioTrackIndex = _audioTrackIndex.asStateFlow()
    // The user's pick (0 included); null = never picked (server default).
    private var explicitAudio: Int? = null
    // The server's pick for the current transcode (null = unknown: a first
    // play the server may restart on another track).
    private var serverAudioPick: Int? = null
    // /api/tracks `currentTrack`: the track the running transcode maps.
    private var tracksCurrent: Int? = null
    // Direct play: the audio ordinal ExoPlayer selected and how many audio
    // groups it saw (onTracksChanged); see AudioSelection.directTrack.
    private var directAudio: Int? = null
    private var directGroups = 0
    private var tracksJob: Job? = null
    private var askedCurrent = false

    private fun onTranscodeNowReady(): Boolean = (_state.value as? PlaybackState.Ready)?.isTranscode == true

    private fun refreshAudioIndex() {
        _audioTrackIndex.value = com.khouch.core.playback.AudioSelection.current(
            explicit = explicitAudio,
            serverPick = serverAudioPick,
            onTranscode = onTranscodeNowReady(),
            fileDefault = com.khouch.core.playback.AudioSelection.directTrack(
                directAudio, directGroups, _audioTracks.value.size, com.khouch.core.playback.AudioSelection.fileDefault(_audioTracks.value),
            ),
            transcodeCurrent = tracksCurrent,
        )
    }

    /** Every onTracksChanged: on a transcode, ask for its current track; on direct play, the selected ordinal. */
    fun onPlayerAudioTracks(ordinal: Int?, groupCount: Int) {
        // A transcode the player has started reading: its ffmpeg is running
        // now, so /api/tracks can report the track it maps.
        if (onTranscodeNowReady()) {
            if (groupCount > 0) askCurrentTrackOnce()
            return
        }
        if (ordinal == null) return
        directAudio = ordinal
        directGroups = groupCount
        refreshAudioIndex()
    }

    // Movie/live title for the overlay, from the repo's cached index
    // (O(1) once loaded). Series is set by computeNextEpisode instead
    // (needs the "SxEy" label, not just the series name). Fire-and-forget
    // like fetchTracks() below — must never block the actual playback
    // resolution in resolve()'s main coroutine.
    private fun fetchTitle() {
        if (mode == "series") return
        viewModelScope.launch {
            // MovieDetailScreen's own load() already primes the index
            // before Play is reachable, but don't depend on caller
            // timing — fall back to an explicit load if the index
            // genuinely isn't there yet (e.g. a fast tap-through, or a
            // future entry point that skips the detail screen).
            var name = repo.lookupStream(mode, streamId)?.name.orEmpty()
            if (name.isBlank()) {
                runCatching { repo.loadIndex(mode) }
                name = repo.lookupStream(mode, streamId)?.name.orEmpty()
                // If it's STILL blank here, this id genuinely isn't in
                // /api/index/{mode} — confirmed via live testing (both a
                // "For You" pick and a Continue Watching item, so not an
                // AI-rail-staleness theory) that some ids reachable from
                // Home rails and directly playable via /api/stream don't
                // appear in the full index dump. Pre-existing server-side
                // data-consistency gap, unrelated to this feature or to
                // tonight's M4 dedup fix (confirmed the affected ids were
                // never touched by M4's 5 call sites). Title silently
                // stays blank for these — correct, safe degradation,
                // not a crash — but flagged for a follow-up investigation.
            }
            _title.value = name
            _poster.value = repo.lookupStream(mode, streamId)?.icon
        }
    }

    private fun fetchTracks() {
        if (mode == "live") return
        tracksJob?.cancel()
        tracksJob = viewModelScope.launch {
            runCatching { repo.tracks(mode, streamId, ext) }
                .onSuccess {
                    if (it.audioTracks.isNotEmpty() || _audioTracks.value.isEmpty()) _audioTracks.value = it.audioTracks
                    // Kept even before Ready: a first play's server auto-pick
                    // is only known once its transcoder read the file.
                    it.currentTrack?.let { c -> tracksCurrent = c }
                    refreshAudioIndex()
                }
        }
    }

    // After a transcode whose track only the server knows (no &ap/&at, first
    // play): ask /api/tracks once more, it waits for that ffmpeg's dump and
    // returns currentTrack.
    private fun askCurrentTrackOnce() {
        if (askedCurrent) return
        if (!com.khouch.core.playback.AudioSelection.shouldAskCurrent(explicitAudio, serverAudioPick, onTranscodeNowReady())) return
        askedCurrent = true
        // Up to 3 tries, 3 s apart, until the server names the track.
        tracksJob?.cancel()
        tracksJob = viewModelScope.launch {
            repeat(3) { attempt ->
                if (attempt > 0) delay(3_000L)
                val r = runCatching { repo.tracks(mode, streamId, ext) }.getOrNull() ?: return@repeat
                if (r.audioTracks.isNotEmpty()) _audioTracks.value = r.audioTracks
                if (r.currentTrack != null) {
                    tracksCurrent = r.currentTrack
                    refreshAudioIndex()
                    return@launch
                }
                refreshAudioIndex()
            }
        }
    }

    // Build the suffix appended to the signed transcode URL, combining the
    // user's explicit audio track (&at=<index>, 0 included: it must beat the
    // server's own &ap pick already on the URL) with a non-auto quality
    // preset (&q=<key>). Both are outside the HMAC signature, so safe to
    // append after ?s=…. An explicit audio pick forces transcode.
    private fun transcodeSuffix(): String = buildString {
        append(com.khouch.core.playback.AudioSelection.suffix(explicitAudio))
        val q = _quality.value
        if (q != Quality.AUTO) append("&q=${q.key}")
    }

    // Full source-side duration in ms. ExoPlayer's `duration` only
    // reflects the encoded HLS playlist length while transcoding is
    // still in progress, which can look like "this 2h38m movie is 14
    // minutes long". The player overlays this for a correct scrubber.
    // 0 means unknown (live mode, or panel didn't supply it).
    private val _fullDurationMs = MutableStateFlow(0L)
    val fullDurationMs = _fullDurationMs.asStateFlow()

    private var triedTranscode = false

    fun consumeResumeMs(): Long {
        if (resumeApplied) return 0L
        resumeApplied = true
        return _resumeMs.value
    }

    private var resolveStarted = false

    fun resolve() {
        if (closedRemotely) return
        // The screen re-runs this on recreation; the VM (and its state)
        // survive, so a second run must not restart playback.
        if (resolveStarted) return
        resolveStarted = true
        startLiveSession()
        // Reset per-title audio state so a new episode/movie doesn't
        // inherit the previous one's track selection or list, then fetch
        // this title's tracks fire-and-forget.
        _audioTracks.value = emptyList()
        _audioTrackIndex.value = 0
        explicitAudio = null
        serverAudioPick = null
        tracksCurrent = null
        directAudio = null
        directGroups = 0
        askedCurrent = false
        fetchTracks()
        // Own coroutine, independent of the stream-resolution flow below —
        // a cold/fallback loadIndex() here must never delay playback
        // start. (First draft had this inline in the main resolve()
        // coroutine; on a cold app launch the fallback loadIndex() call
        // could take a few seconds and, being sequential with the actual
        // streamUrls() fetch further down, stalled playback itself
        // waiting on a title. Caught live on emulator-5554 — the player
        // sat stuck at 0:00 well past when it should have started.)
        fetchTitle()
        loadExtras()
        viewModelScope.launch {
            if (mode != "live") {
                // fromStart=true (an auto-advanced next episode) starts
                // fresh, ignoring any saved position.
                if (startAtPending) {
                    startAtPending = false
                    _resumeMs.value = startAtMs
                    resumeFloorMs = maxOf(resumeFloorMs, startAtMs)
                    noteAbs(startAtMs)
                    if (startAtMs == 0L) resumeApplied = true
                } else if (fromStartPending) {
                    fromStartPending = false
                    resumeApplied = true
                } else {
                    val p = repo.progressFor(mode, streamId)
                    // No duration comparison — a saved entry with d=0 (the
                    // encoded HLS playlist hadn't reported a duration yet
                    // when progress was posted) used to make `p.p < (0 -
                    // 10).coerceAtLeast(0.0)` == `p.p < 0.0`, always false,
                    // silently dropping every resume point. Matches TV's
                    // PlayerViewModel.resolve() gate.
                    if (p != null && p.p > 5) {
                        _resumeMs.value = (p.p * 1000.0).toLong()
                        _savedResumeMs.value = _resumeMs.value
                        resumeFloorMs = maxOf(resumeFloorMs, _resumeMs.value)
                        noteAbs(_resumeMs.value)
                    }
                }
                if (mode == "movie") {
                    // movieDurationSecs/downloads (below) are movie/series-
                    // only concepts, still Int-keyed — safe to narrow here,
                    // this branch only ever sees a real (small) panel id.
                    repo.movieDurationSecs(streamId.toInt())?.let { secs ->
                        _fullDurationMs.value = secs * 1000L
                    }
                }
                // Pre-compute the next episode so auto-play on STATE_ENDED
                // doesn't wait on a network call when the episode ends.
                if (mode == "series") {
                    _nextEpisode.value = null
                    computeNextEpisode()
                    // Record lastEpisode on EVERY series resolve — manual pick
                    // and autoplay both land here — so cross-device "Continue
                    // Watching" tracks the episode the user is actually on
                    // after a binge, not the one they manually started.
                    if (parentId > 0) repo.setLastEpisodeDetached(parentId, streamId, currentSeason)
                }
            }
            runCatching { repo.pushRecent(mode, streamId) }
            runCatching { repo.playEvent(mode, streamId) }
            // Only a replay waits for the channel index; live starts at once.
            val at = startAtSec
            startAtSec = 0L
            if (at > 0L) {
                loadArchive()
                if (rewindTo(at)) return@launch
            } else {
                viewModelScope.launch { loadArchive() }
            }

            // If this item is already on disk, play the local file — no
            // panel hop, works offline, doesn't burn the panel's
            // max_connections=1 slot. Only for completed downloads with
            // a non-empty file (DownloadManager occasionally reports
            // "SUCCESSFUL" on a 0-byte response — see DownloadsRepo).
            // Phone downloads are movie/series-only (never disk, never a
            // ~2^52 id) — truncating here is safe: a disk id just never
            // matches an entry, correctly falling through to streaming.
            val local = downloads.entryFor(mode, streamId.toInt())
            if (local != null && local.status == DownloadEntry.Status.COMPLETED) {
                val f = File(local.localPath)
                if (f.exists() && f.length() > 0) {
                    _state.value = PlaybackState.Ready(
                        "file://${f.absolutePath}", isTranscode = false
                    )
                    return@launch
                }
            }

            launchResolve(maxOf(lastGoodAbsMs, if (resumeApplied) 0L else _resumeMs.value), forceTranscode = false)
        }
    }

    // --- Anchored recovery ---------------------------------------------
    //
    // Source-side offset (ms) at which the current transcode's playlist
    // starts (`&t=` on /api/stream). ExoPlayer positions are relative to it,
    // so absolute movie time = anchorMs + exo.currentPosition. 0 for direct
    // play and for transcodes started from the beginning.
    private val _anchorMs = MutableStateFlow(0L)
    val anchorMs = _anchorMs.asStateFlow()

    // Short "Reconnecting..." note shown over the video during backoff.
    private val _recoveryNote = MutableStateFlow<String?>(null)
    val recoveryNote = _recoveryNote.asStateFlow()

    private var lastGoodAbsMs = 0L
    private var hasPlayed = false
    private var errorRestarted = false
    // Largest saved resume point we know of; error restarts must not
    // overwrite it with a tiny position.
    private var resumeFloorMs = 0L
    private var attempt = 0
    private var recoveryBaseMs = 0L
    private var nonce = 0
    private var resolveJob: Job? = null
    private companion object { const val SEEK_DEBOUNCE_MS = 500L }

    fun absMs(localMs: Long): Long = PlaybackAnchor.absoluteMs(_anchorMs.value, localMs)

    private fun noteAbs(absMs: Long) {
        if (absMs > 0L) lastGoodAbsMs = absMs
    }

    private fun onTranscodeNow(): Boolean =
        (_state.value as? PlaybackState.Ready)?.isTranscode ?: triedTranscode

    // Screen heartbeat (about every 500 ms while playing).
    fun reportPosition(localMs: Long) {
        if (_catchup.value != null) {
            catchupPlayed = true
            if (localMs > 30_000L) catchupRetried = false
            return
        }
        val abs = absMs(localMs)
        if (abs <= 0L) return
        hasPlayed = true
        lastGoodAbsMs = abs
        // Healthy again once playback has advanced well past the recovery
        // point: reset the retry budget so a later blip gets a full ladder.
        if (abs >= recoveryBaseMs + 10_000L) {
            attempt = 0
            _recoveryNote.value = null
        }
    }

    fun onPlaybackReady() { _recoveryNote.value = null }

    // What to seek the player to when a (possibly new) ExoPlayer attaches to
    // an already-resolved state: the pending resume, else wherever we last
    // were (screen recreated mid-playback), relative to the current anchor.
    fun attachSeekMs(): Long {
        if (mode == "live") return 0L
        val pending = consumeResumeMs()
        if (pending > 0L) return pending
        return (lastGoodAbsMs - _anchorMs.value).coerceAtLeast(0L)
    }

    // Single resolve path for initial start, retries, fallback, quality/audio
    // switch and seeks outside the encoded window. Plays at `absMs`:
    // direct via resume-seek, transcode via the `&t=` anchor.
    // True only while an error-retry backoff delay is pending (seeks are
    // ignored then). Unlike recoveryNote it can't go stale on a stuck buffer.
    @Volatile var retryPending = false
        private set

    private fun launchResolve(requestedAbsMs: Long, forceTranscode: Boolean, delayMs: Long = 0L) {
        if (closedRemotely) return
        resolveJob?.cancel()
        retryPending = delayMs > 0L
        // Live never resumes, anchors or sends `t`.
        val live = mode == "live"
        val absMs = PlaybackAnchor.startMs(requestedAbsMs, live)
        resolveJob = viewModelScope.launch {
            if (delayMs > 0L) delay(delayMs)
            retryPending = false
            val wantTranscode = forceTranscode || triedTranscode ||
                _quality.value != Quality.AUTO || com.khouch.core.playback.AudioSelection.forcesTranscode(explicitAudio)
            val secs = if (wantTranscode) PlaybackAnchor.anchorSecs(absMs, live) else 0
            val urls = try {
                repo.streamUrls(mode, streamId, ext, secs, seriesId = parentId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                onResolveFailed(e, absMs, forceTranscode)
                return@launch
            }
            val direct = urls.direct?.takeIf { it.isNotBlank() }
            val transcode = urls.transcode?.takeIf { it.isNotBlank() }
            if (!wantTranscode && direct == null && transcode != null) {
                // No direct URL (disk file, forced transcode): redo the
                // request anchored so the resume position isn't lost.
                triedTranscode = true
                launchResolve(absMs, forceTranscode = true)
                return@launch
            }
            nonce++
            // Waited out a displaced slot: the no-picture clock starts now.
            if (postCastRetry > 0 || lastResolve410) liveMonitor?.onResolved(clock())
            postCastRetry = -1
            lastResolve410 = false
            // Anchor and state are published together (no suspension between).
            if (wantTranscode && transcode != null) {
                triedTranscode = true
                _anchorMs.value = secs * 1000L
                // The anchored playlist already starts at `secs`.
                _resumeMs.value = 0L
                resumeApplied = true
                serverAudioPick = com.khouch.core.playback.AudioSelection.serverPick(urls.audioTrack, transcode)
                _state.value = PlaybackState.Ready("$transcode${transcodeSuffix()}", isTranscode = true, nonce = nonce)
                refreshAudioIndex()
            } else if (direct != null) {
                if (com.khouch.core.playback.LiveAvailability.shouldPrecheck(live, false, attempt, direct) &&
                    !repo.livePlaylistPlayable(direct)
                ) {
                    _recoveryNote.value = null
                    _state.value = PlaybackState.Error(com.khouch.core.playback.LiveAvailability.UNAVAILABLE_MESSAGE)
                    return@launch
                }
                // (also: transcode wanted but the server only offered direct)
                _anchorMs.value = 0L
                reanchor(if (live) 0L else absMs)
                _state.value = PlaybackState.Ready(direct, isTranscode = false, nonce = nonce)
                refreshAudioIndex()
            } else {
                _state.value = PlaybackState.Error("No playable URL returned")
            }
            recoveryBaseMs = absMs
        }
    }

    // The stream-URL request itself failed (offline, server hiccup, 410).
    private fun onResolveFailed(e: Exception, absMs: Long, forceTranscode: Boolean) {
        if (com.khouch.core.playback.LiveAvailability.isChannelUnavailable(e)) {
            // Dead/empty channel: no backoff ladder, no transcode fallback.
            _recoveryNote.value = null
            _state.value = PlaybackState.Error(com.khouch.core.playback.LiveAvailability.UNAVAILABLE_MESSAGE)
            return
        }
        val code = PlaybackErrorPolicy.apiErrorStatus(e)
        lastResolve410 = code == 410
        if (code == 410 && postCastRetry in 0..2) {
            val d = longArrayOf(5_000L, 15_000L, 30_000L)[postCastRetry++]
            _recoveryNote.value = "Reconnecting..."
            launchResolve(absMs, forceTranscode, d)
            return
        }
        if (code == 410) {
            _recoveryNote.value = null
            _state.value = PlaybackState.Error(PlaybackErrorPolicy.DISPLACED_MESSAGE, displaced = true)
            return
        }
        val backoff = PlaybackErrorPolicy.backoffMs(attempt)
        if (backoff != null && PlaybackErrorPolicy.isTransientApiStatus(code)) {
            attempt++
            errorRestarted = true
            onLiveReconnect()
            _recoveryNote.value = "Reconnecting..."
            launchResolve(absMs, forceTranscode, backoff)
        } else {
            _recoveryNote.value = null
            _state.value = PlaybackState.Error("Couldn't start playback. ${com.khouch.core.util.friendlyError(e)}")
        }
    }

    // ExoPlayer error (code + HTTP status from the cause chain, 0 if none).
    // `localMs` is exo.currentPosition. Resumes near the last good position
    // instead of restarting from 0.
    fun onPlayerError(errorCode: Int, httpStatus: Int, localMs: Long) {
        if (closedRemotely) return
        if (_state.value is PlaybackState.Error) return
        if (_catchup.value != null) {
            onCatchupError(errorCode, httpStatus, localMs)
            return
        }
        cancelPendingSeek()
        reportPositionForError(localMs)
        errorRestarted = true
        val kind = PlaybackErrorPolicy.classify(errorCode, httpStatus)
        when (val a = PlaybackErrorPolicy.decide(kind, attempt, onTranscodeNow())) {
            is RecoveryAction.Retry -> {
                attempt++
                onLiveReconnect()
                _recoveryNote.value = "Reconnecting..."
                launchResolve(lastGoodAbsMs, forceTranscode = onTranscodeNow(), delayMs = a.delayMs)
            }
            RecoveryAction.FallbackTranscode -> {
                onLiveReconnect()
                attempt = 0
                _recoveryNote.value = "Switching stream..."
                launchResolve(lastGoodAbsMs, forceTranscode = true)
            }
            RecoveryAction.ShowDisplaced -> fail(kind)
            RecoveryAction.GiveUp -> fail(kind)
        }
    }

    private fun reportPositionForError(localMs: Long) {
        val abs = absMs(localMs)
        if (abs > 0L) lastGoodAbsMs = abs
    }

    private fun fail(kind: PlaybackErrorKind) {
        cancelPendingSeek()
        retryPending = false
        resolveJob?.cancel()
        _recoveryNote.value = null
        _state.value = PlaybackState.Error(
            PlaybackErrorPolicy.messageFor(kind),
            displaced = kind == PlaybackErrorKind.DISPLACED,
        )
    }

    // Unsupported-audio fallback from onTracksChanged: go to the transcode
    // at the current position (no-op when already on one).
    fun fallbackToTranscode(localMs: Long) {
        if (onTranscodeNow()) return
        cancelPendingSeek()
        reportPositionForError(localMs)
        errorRestarted = true
        attempt = 0
        // Loading first: the screen stops the old player (and its provider
        // connection) before the server spawns the transcoder.
        _state.value = PlaybackState.Loading
        launchResolve(lastGoodAbsMs, forceTranscode = true)
    }

    // Error-screen Retry: fresh retry budget, resume at the last good position.
    fun retry() {
        cancelPendingSeek()
        leaveCatchup()
        startLiveSession()
        attempt = 0
        _recoveryNote.value = null
        _state.value = PlaybackState.Loading
        launchResolve(lastGoodAbsMs, forceTranscode = triedTranscode)
    }

    // A seek that lands outside the encoded window of the current transcode:
    // restart the transcode anchored at the target.
    // Debounced so a scrubbing drag costs one transcode restart, not many.
    private var seekJob: Job? = null

    // Any other transition (native seek, quality/audio switch, retry, error,
    // fallback) makes a pending debounced re-anchor stale.
    fun cancelPendingSeek() {
        seekJob?.cancel()
        seekJob = null
    }

    fun seekReanchor(absTargetMs: Long) {
        if (mode == "live") return
        seekJob?.cancel()
        seekJob = viewModelScope.launch {
            delay(SEEK_DEBOUNCE_MS)
            if (_state.value !is PlaybackState.Ready) return@launch
            noteAbs(absTargetMs)
            _state.value = PlaybackState.Loading
            launchResolve(absTargetMs.coerceAtLeast(0L), forceTranscode = true)
        }
    }

    // Switch the active quality preset mid-playback. `absPositionMs` is the
    // absolute (source) position, i.e. vm.absMs(exo.currentPosition): the new
    // stream is anchored there so the switch neither restarts at 0:00 nor
    // lands on the wrong spot of a still-encoding playlist.
    fun setQuality(q: Quality, absPositionMs: Long) {
        // Behind live there is one quality.
        if (q == _quality.value || _catchup.value != null) return
        cancelPendingSeek()
        _quality.value = q
        // "auto" re-arms direct play (re-arms the codec/error fallback too).
        if (q == Quality.AUTO && explicitAudio == null) triedTranscode = false
        attempt = 0
        noteAbs(absPositionMs)
        _state.value = PlaybackState.Loading
        launchResolve(absPositionMs, forceTranscode = false)
    }

    // Switch the active audio track mid-playback. Any pick that differs from
    // the track playing now goes through the server transcoder with an
    // explicit &at=<index> (0 included). Same absolute-position contract as
    // setQuality().
    // True once the user picked a track (an explicit 0 included): a cast
    // hand-off then keeps exactly that track instead of the server default.
    private val _audioTrackChosen = MutableStateFlow(false)
    val audioTrackChosen = _audioTrackChosen.asStateFlow()

    fun setAudioTrack(index: Int, absPositionMs: Long) {
        if (!com.khouch.core.playback.AudioSelection.isChange(index, _audioTrackIndex.value)) return
        _audioTrackChosen.value = true
        cancelPendingSeek()
        explicitAudio = index
        _audioTrackIndex.value = index
        attempt = 0
        noteAbs(absPositionMs)
        _state.value = PlaybackState.Loading
        launchResolve(absPositionMs, forceTranscode = false)
    }

    // Re-arm the resume mechanism so the next Ready seeks to `positionMs`
    // instead of restarting. consumeResumeMs() is one-shot.
    private fun reanchor(positionMs: Long) {
        _resumeMs.value = positionMs.coerceAtLeast(0L)
        resumeApplied = false
    }

    // `localPosMs` is exo.currentPosition; posted progress is absolute source
    // time. After an error restart (or before anything played) a tiny position
    // must not overwrite a larger saved resume point.
    fun recordProgress(localPosMs: Long, durationSec: Double) {
        if (mode == "live") return
        val abs = absMs(localPosMs)
        val floor = maxOf(resumeFloorMs, lastGoodAbsMs)
        if (!PlaybackAnchor.shouldSaveProgress(abs, floor, errorRestarted || !hasPlayed)) return
        repo.postProgressDetached(mode, streamId, abs / 1000.0, durationSec)
    }

    // --- Cast ----------------------------------------------------------------
    //
    // Casting itself lives in CastHub; the player only hands off to it.

    // Absolute position a cast hand-off should start at: the live player
    // position, the last good one, or a resume point not yet applied locally.
    fun castStartAbsMs(localMs: Long): Long {
        val pending = if (resumeApplied) 0L else _resumeMs.value
        return maxOf(absMs(localMs), lastGoodAbsMs, pending).coerceAtLeast(0L)
    }

    // Right after a cast the server can still hold this phone's old stream
    // entry as displaced for up to ~60 s: retry the resolve on 410 (5/15/30 s)
    // rather than showing "Another device started watching" at once.
    // -1 = not armed.
    private var postCastRetry = -1

    // "Play on this phone" after a cast of this title: resume where the
    // receiver left off (CastHub posted it to the progress mirror). A VM that
    // already resolved once (same nav entry as the cast) restarts its resolve.
    fun resumeAfterCast() {
        postCastRetry = 0
        // Back on this phone: live rescue runs again (fresh session, set up
        // by resolve() or below; the new screen pushes its gate first).
        liveCastAway = false
        if (!resolveStarted) {
            resolve()
            return
        }
        val saved = repo.progressFor(mode, streamId)?.p?.takeIf { it > 0.0 }?.let { (it * 1000.0).toLong() }
        val abs = saved ?: lastGoodAbsMs
        cancelPendingSeek()
        attempt = 0
        noteAbs(abs)
        _state.value = PlaybackState.Loading
        startLiveSession()
        launchResolve(abs.coerceAtLeast(0L), forceTranscode = triedTranscode)
    }

    // --- Trick-play frames + skip markers (iptv-webui docs/NETFLIX_FEATURES.md) ---
    //
    // Both are partial by design (only what a transcode / the Disk offline
    // pass covered): none = plain seek bar, no skip buttons.

    private val _trickplay = MutableStateFlow<com.khouch.core.playback.TrickplayInfo?>(null)
    val trickplay = _trickplay.asStateFlow()
    private val _markers = MutableStateFlow<com.khouch.core.playback.SkipMarkers?>(null)
    val markers = _markers.asStateFlow()
    private val frameCache = android.util.LruCache<String, androidx.compose.ui.graphics.ImageBitmap>(24)

    private fun loadExtras() {
        if (com.khouch.core.playback.Trickplay.supported(mode)) {
            viewModelScope.launch {
                runCatching { repo.trickplay(mode, streamId) }.onSuccess { _trickplay.value = it }
                // A transcode grows the list as it encodes; re-read it now and then.
                while (true) {
                    delay(com.khouch.core.playback.Trickplay.REFRESH_MS)
                    if (!com.khouch.core.playback.Trickplay.mayGrow(_trickplay.value, onTranscodeNowReady())) continue
                    runCatching { repo.trickplay(mode, streamId) }.onSuccess { _trickplay.value = it }
                }
            }
        }
        if (com.khouch.core.playback.SkipLogic.supported(mode)) {
            viewModelScope.launch {
                val m = runCatching { repo.markers(mode, streamId) }.getOrNull()
                _markers.value = m
                // Markers can appear once this play's transcode passes the 10 min mark: one later re-read.
                if (com.khouch.core.playback.SkipLogic.worthRefetch(m)) {
                    delay(com.khouch.core.playback.SkipLogic.REFETCH_AFTER_MS)
                    runCatching { repo.markers(mode, streamId) }.onSuccess { _markers.value = it }
                }
            }
        }
    }

    fun cachedTrickplayFrame(t: Double): androidx.compose.ui.graphics.ImageBitmap? =
        frameCache.get(com.khouch.core.playback.Trickplay.frameToken(t))

    /** The preview frame for second [t] (null: none / not fetched / failed). */
    suspend fun trickplayFrame(t: Double): androidx.compose.ui.graphics.ImageBitmap? {
        val key = com.khouch.core.playback.Trickplay.frameToken(t)
        frameCache.get(key)?.let { return it }
        val bytes = try {
            repo.trickplayFrame(mode, streamId, t)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        } ?: return null
        val bmp = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
            runCatching { android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size) }.getOrNull()
        } ?: return null
        return bmp.asImageBitmap().also { frameCache.put(key, it) }
    }

    // --- Subtitles ---------------------------------------------------------
    //
    // Never requested automatically (OpenSubtitles quota): the list is fetched
    // when the user opens the picker, the VTT when they pick a language. The
    // last language used on this profile is only offered as a hint, because the
    // server doesn't say whether that VTT is already cached.

    data class SubtitleUi(
        val supported: Boolean = false,
        val options: List<SubtitleEntry> = emptyList(),
        val optionsLoaded: Boolean = false,
        val loading: Boolean = false,
        val selected: String? = null,
        val message: String? = null,
        val lastLang: String? = null,
    )

    private val _subtitleUi = MutableStateFlow(SubtitleUi(supported = mode == "movie" || (mode == "series" && parentId > 0)))
    val subtitleUi = _subtitleUi.asStateFlow()

    private val _cues = MutableStateFlow<List<SubtitleCue>>(emptyList())
    val cues = _cues.asStateFlow()

    private val _subtitleOffsetMs = MutableStateFlow(0L)
    val subtitleOffsetMs = _subtitleOffsetMs.asStateFlow()

    private val _subtitleSizeIdx = MutableStateFlow(1)
    val subtitleSizeIdx = _subtitleSizeIdx.asStateFlow()

    private var subtitleJob: Job? = null

    private fun subtitleSeriesId(): Long = if (mode == "series") parentId.toLong() else streamId

    fun onSubtitlePickerOpened() {
        val ui = _subtitleUi.value
        if (!ui.supported) return
        viewModelScope.launch {
            _subtitleSizeIdx.value = runCatching { repo.subtitleSizeIdx() }.getOrDefault(1).coerceIn(0, SUBTITLE_SIZES.size - 1)
            val last = runCatching { repo.rememberedSubtitleLang() }.getOrNull()
            _subtitleUi.value = _subtitleUi.value.copy(lastLang = last)
        }
        if (ui.optionsLoaded && ui.options.isNotEmpty()) return
        loadSubtitleOptions()
    }

    private fun loadSubtitleOptions() {
        if (mode == "series" && (currentSeason <= 0 || currentEpisode <= 0)) {
            _subtitleUi.value = _subtitleUi.value.copy(message = SubtitleMessages.NOT_FOUND, optionsLoaded = true)
            return
        }
        _subtitleUi.value = _subtitleUi.value.copy(loading = true, message = null)
        viewModelScope.launch {
            val season = currentSeason.takeIf { mode == "series" }
            val episode = currentEpisode.takeIf { mode == "series" }
            try {
                val opts = repo.subtitleOptions(mode, subtitleSeriesId(), season, episode)
                _subtitleUi.value = _subtitleUi.value.copy(
                    options = opts, optionsLoaded = true, loading = false,
                    message = if (opts.isEmpty()) SubtitleMessages.NOT_FOUND else null,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _subtitleUi.value = _subtitleUi.value.copy(loading = false, message = subtitleErrorMessage(e))
            }
        }
    }

    private fun subtitleErrorMessage(e: Exception): String = when (PlaybackErrorPolicy.apiErrorStatus(e)) {
        404 -> SubtitleMessages.NOT_FOUND
        401 -> SubtitleMessages.UNAUTHORIZED
        503 -> SubtitleMessages.busy(10)
        else -> if (e is java.io.InterruptedIOException) SubtitleMessages.TIMEOUT
            else if (e is java.io.IOException) SubtitleMessages.OFFLINE else "Couldn't load subtitles"
    }

    /** lang == null turns subtitles off. */
    fun selectSubtitle(lang: String?) {
        subtitleJob?.cancel()
        if (lang == null) {
            _cues.value = emptyList()
            _subtitleUi.value = _subtitleUi.value.copy(selected = null, loading = false, message = null)
            return
        }
        val entry = _subtitleUi.value.options.firstOrNull { it.lang == lang } ?: return
        _subtitleUi.value = _subtitleUi.value.copy(loading = true, message = null)
        subtitleJob = viewModelScope.launch {
            when (val r = repo.fetchSubtitleVtt(entry.url)) {
                is SubtitleResult.Ok -> {
                    if (r.cues.isEmpty()) {
                        _subtitleUi.value = _subtitleUi.value.copy(loading = false, message = SubtitleMessages.NOT_FOUND)
                    } else {
                        // The saved sync for this title + language applies before the first cue.
                        val key = com.khouch.core.playback.SubtitleSync.offsetKey(mode, streamId, lang)
                        offsetKey = key
                        _subtitleOffsetMs.value = runCatching { repo.subtitleOffset(key) }.getOrNull() ?: 0L
                        _cues.value = r.cues
                        _subtitleUi.value = _subtitleUi.value.copy(
                            selected = lang, loading = false, lastLang = lang,
                            message = com.khouch.core.playback.SubtitleSync.cutMismatchHint(r.cues, _fullDurationMs.value),
                        )
                        runCatching { repo.rememberSubtitleLang(lang) }
                    }
                }
                else -> {
                    // 404 means the server learned there's none: drop it from the list.
                    val remaining = if (r is SubtitleResult.NotFound)
                        _subtitleUi.value.options.filter { it.lang != lang } else _subtitleUi.value.options
                    _subtitleUi.value = _subtitleUi.value.copy(
                        loading = false, options = remaining, message = SubtitleMessages.forResult(r),
                    )
                }
            }
        }
    }

    // Persisted per title + language (profile-scoped); the repo debounces
    // the write on its own scope, so closing the player doesn't drop it.
    private var offsetKey: String? = null

    fun nudgeSubtitleOffset(deltaMs: Long) =
        setSubtitleOffset(com.khouch.core.playback.SubtitleSync.nudge(_subtitleOffsetMs.value, deltaMs))

    fun resetSubtitleOffset() = setSubtitleOffset(0L)

    fun flushSubtitleOffset() = repo.flushSubtitleOffset()

    private fun setSubtitleOffset(ms: Long) {
        _subtitleOffsetMs.value = ms
        offsetKey?.let { repo.saveSubtitleOffset(it, ms) }
    }

    // --- Pause keep-alive (PauseKeepalive; iptv-webui docs/PAUSE_KEEPALIVE.md).
    // A paused VOD makes no media requests; without this the server reaps the
    // session after ~3 min and the resume fails. Started by the screen when
    // the player pauses while the app is in the foreground; stopped on play,
    // end, close, background (ON_STOP) and cast hand-off. Max 60 min.
    private val pauseKeepalive = com.khouch.core.playback.PauseKeepalive(
        scope = viewModelScope,
        post = { m, i ->
            repo.streamHeartbeat(m, i).also { android.util.Log.i(PAUSE_KA_TAG, "heartbeat $m:$i -> $it") }
        },
        now = { android.os.SystemClock.elapsedRealtime() },
    )
    private var pauseKeepaliveBgAt: Long? = null

    fun onVodPaused() {
        if (!com.khouch.core.playback.PauseKeepalive.eligible(mode) || pauseKeepalive.active) return
        android.util.Log.i(PAUSE_KA_TAG, "paused $mode:$streamId — keeping the session alive")
        pauseKeepalive.paused(mode, streamId)
    }

    fun stopPauseKeepalive(reason: String) {
        if (pauseKeepalive.active) android.util.Log.i(PAUSE_KA_TAG, "stop ($reason)")
        pauseKeepalive.stop(reason)
        if (reason != "background") pauseKeepaliveBgAt = null
    }

    fun onPauseKeepaliveBackground() {
        // SPENT: this pause's keep-alive already ended itself; don't restart it.
        pauseKeepaliveBgAt = if (pauseKeepalive.spent) PAUSE_KA_SPENT else pauseKeepalive.pausedAt
        stopPauseKeepalive("background")
    }

    // Foreground again while paused: the same pause continues inside its
    // 60-min budget (not reset by backgrounding); a pause that happened while
    // stopped starts fresh.
    fun onPauseKeepaliveForeground(stillPaused: Boolean) {
        val at = pauseKeepaliveBgAt
        pauseKeepaliveBgAt = null
        if (!stillPaused || at == PAUSE_KA_SPENT) return
        if (at == null) { onVodPaused(); return } // paused while stopped (focus loss, notification)
        android.util.Log.i(PAUSE_KA_TAG, "foreground, still paused — resuming keep-alive")
        pauseKeepalive.resumeAfterBackground(mode, streamId, at)
    }

    // Stopped from another device: let go now, not when the screen is
    // eventually cleared, and never start again.
    private var closedRemotely = false
    fun closeForRemote() {
        closedRemotely = true
        // Nothing still on its way may open another stream.
        resolveJob?.cancel()
        catchupJob?.cancel()
        seekJob?.cancel()
        if (_catchup.value != null) repo.stopRewindDetached(streamId)
    }

    override fun onCleared() {
        if (_catchup.value != null) repo.stopRewindDetached(streamId)
        stopPauseKeepalive("close")
        repo.flushSubtitleOffset()
        endLiveSession("end")
        // The undo offer for this copy dies with it (the original's VM keeps it
        // alive across the nav replace: it isn't for that copy).
        if (mode == "live") governor.dismissUndoFor(streamId)
        super.onCleared()
    }

    // --- Live buffering rescue (core/playback/LiveRescue.kt) ---------------
    //
    // A struggling copy (stalls, reconnects, no picture) is swapped for
    // another copy of the same channel the server ranks healthy. The VM only
    // publishes [rescueTarget]; the screen stops this player first (one-stream
    // account), then opens the new copy. Evaluated only while the screen is
    // attached, started and the viewer wants playback, and never after the
    // title was handed to a Cast receiver ([setLiveGate], [onCastHandoff]).
    data class RescueTarget(val fromId: Long, val id: Long, val name: String, val reason: String)
    private val _rescueTarget = MutableStateFlow<RescueTarget?>(null)
    val rescueTarget = _rescueTarget.asStateFlow()
    private val governor = com.khouch.core.playback.RescueGovernor.shared
    private var liveMonitor: com.khouch.core.playback.LiveSessionMonitor? = null
    private var liveTicker: kotlinx.coroutines.Job? = null
    private var rescueBusy = false
    private var liveStarted = true
    private var liveGateOpen = true
    private var liveHadFrame = false
    // Handed to a Cast receiver: no more local sessions for this VM.
    private var liveCastAway = false
    // The last stream request answered 410 (displaced), retried or not.
    private var lastResolve410 = false
    private fun clock() = android.os.SystemClock.elapsedRealtime()

    private fun startLiveSession(continued: Boolean = false) {
        if (mode != "live" || liveMonitor != null || liveCastAway || _catchup.value != null) return
        val now = clock()
        liveMonitor = com.khouch.core.playback.LiveSessionMonitor(now, continued).also {
            if (!liveGateOpen) it.setActive(false, now)
        }
        if (liveTicker != null) return
        liveTicker = viewModelScope.launch {
            while (true) {
                delay(1_000L)
                checkLiveStruggle()
            }
        }
        viewModelScope.launch {
            com.khouch.core.playback.RescueTestHooks.events.collect { onTestEvent(it) }
        }
    }

    fun onLiveFirstFrame() {
        liveHadFrame = true
        liveMonitor?.onFirstFrame(clock())
    }
    fun onLiveBuffering(buffering: Boolean) {
        val m = liveMonitor ?: return
        if (buffering) m.onBufferingStart(clock()) else m.onBufferingEnd(clock())
    }
    fun onLivePlaying(playing: Boolean) { liveMonitor?.setPlaying(playing, clock()) }
    fun onLiveReconnect() { liveMonitor?.onReconnect(clock()) }
    /** Seek, play, or a BehindLiveWindow re-prepare: the next ~2 s of buffering is expected. */
    fun onLiveUserAction() { liveMonitor?.onUserAction(clock()) }

    /**
     * [started]: the screen is attached and its activity started. [open]:
     * also playWhenReady and not casting. Stopping (background, leaving the
     * screen) ends the session with its health report; starting again
     * continues on the same copy with a fresh one.
     */
    fun setLiveGate(started: Boolean, open: Boolean) {
        if (mode != "live") return
        val wasStarted = liveStarted
        liveStarted = started
        liveGateOpen = started && open
        if (!liveGateOpen) _rescueTarget.value = null
        if (wasStarted && !started) {
            endLiveSession("end")
        } else if (!wasStarted && started && resolveStarted && _state.value !is PlaybackState.Error) {
            startLiveSession(continued = liveHadFrame)
        }
        liveMonitor?.setActive(liveGateOpen, clock())
    }

    /** Playback moved to a Cast receiver: this phone's session is over. */
    fun onCastHandoff() {
        stopPauseKeepalive("cast")
        // The receiver plays the channel live, at normal speed.
        leaveCatchup()
        _speed.value = 1f
        liveCastAway = true
        _rescueTarget.value = null
        endLiveSession("end")
    }

    private fun onTestEvent(e: String) {
        android.util.Log.i(RESCUE_TAG, "test event $e")
        when (e) {
            "firstframe" -> onLiveFirstFrame()
            "stallstart" -> onLiveBuffering(true)
            "stallend" -> onLiveBuffering(false)
            "reconnect" -> onLiveReconnect()
        }
    }

    // Another device took the line (or is about to, right after a cast).
    private fun isDisplaced(): Boolean =
        (_state.value as? PlaybackState.Error)?.displaced == true || lastResolve410 || postCastRetry > 0

    private fun checkLiveStruggle() {
        val m = liveMonitor ?: return
        if (!liveGateOpen || rescueBusy || _rescueTarget.value != null) return
        // Switching copies would fight the device that displaced us.
        if (isDisplaced()) return
        val now = clock()
        val reason = m.check(now) ?: return
        val fromId = streamId
        if (!governor.canAutoSwitch(fromId, now)) { m.deferRescue(now); return }
        rescueBusy = true
        viewModelScope.launch {
            try {
                val resp = runCatching { repo.liveAlternates(fromId, reason) }.getOrNull()
                val pickId = resp?.let {
                    com.khouch.core.playback.RescueGovernor.pick(it.alternates.map { a -> a.id to a.score }, it.floor) { id ->
                        // Never back to a copy a rescue just left (no A->B->A).
                        governor.isExcluded(id, clock())
                    }
                }
                if (resp == null || pickId == null) { m.deferRescue(clock()); return@launch }
                // The screen went away / paused, or we were displaced, while asking.
                if (liveMonitor !== m || !liveGateOpen || isDisplaced()) { m.deferRescue(clock()); return@launch }
                val alt = resp.alternates.first { it.id == pickId }
                val altName = com.khouch.core.util.normalizeChannelName(alt.name)
                android.util.Log.i(RESCUE_TAG, "rescue target $fromId -> ${alt.id} ($reason): waiting for the screen to stop the player")
                _rescueTarget.value = RescueTarget(fromId, alt.id, altName, reason)
            } finally {
                rescueBusy = false
            }
        }
    }

    /**
     * Screen side, before stopping the player for [t]: false = stale or no
     * longer allowed (paused / backgrounded meanwhile); the switch is dropped.
     */
    fun claimRescue(t: RescueTarget, playWhenReady: Boolean): Boolean {
        if (_rescueTarget.value != t) return false
        _rescueTarget.value = null
        if (!liveGateOpen || !playWhenReady || isDisplaced() || liveMonitor == null) {
            liveMonitor?.deferRescue(clock())
            android.util.Log.i(RESCUE_TAG, "rescue to ${t.id} dropped (paused, backgrounded or displaced)")
            return false
        }
        android.util.Log.i(RESCUE_TAG, "rescue to ${t.id}: stopping this player, then opening the new copy")
        endLiveSession(t.reason)
        governor.noteSwitch(t.fromId, _title.value, t.id, t.name, clock())
        return true
    }

    // One health report per session (close, rescue, background, cast).
    private fun endLiveSession(reason: String) {
        val m = liveMonitor ?: return
        liveMonitor = null
        val now = clock()
        if (!m.isWorthReporting(now)) return
        repo.postLiveHealthDetached(streamId, m.report(now, reason))
    }

    // OK on the "Switched to" toast: back to the copy we came from.
    fun undoRescue(): Long? = governor.noteUndo(clock())?.originalId

    fun pendingUndo(): com.khouch.core.playback.RescueUndo? =
        if (mode == "live") governor.undoFor(streamId, clock()) else null

    fun setSubtitleSizeIdx(idx: Int) {
        val i = idx.coerceIn(0, SUBTITLE_SIZES.size - 1)
        _subtitleSizeIdx.value = i
        viewModelScope.launch { runCatching { repo.setSubtitleSizeIdx(i) } }
    }
}

// Subtitle text size steps (multiplier on the base size) and the largest sync
// offset the picker allows.
// Same names and steps as the TV's Settings > Subtitles (playback/SubtitleStyle).
val SUBTITLE_SIZES = listOf("Small" to 0.8f, "Medium" to 1.0f, "Large" to 1.3f, "Huge" to 1.7f)

private const val RESCUE_TAG = "LiveRescue"
private const val PAUSE_KA_TAG = "PauseKeepalive"
private const val PAUSE_KA_SPENT = Long.MIN_VALUE
