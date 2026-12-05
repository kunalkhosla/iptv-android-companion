@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)

package com.khouch.tv.ui.player

import com.khouch.tv.data.api.ProfileLock
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.foundation.focusable
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.ViewModel
import com.khouch.tv.playback.SubItem
import com.khouch.tv.playback.SubtitleCue
import com.khouch.tv.playback.SubtitleCues
import com.khouch.tv.playback.SubtitleEntry
import com.khouch.tv.playback.SubtitleMenu
import com.khouch.tv.playback.SubtitleMessages
import com.khouch.tv.playback.SubtitleResult
import com.khouch.tv.playback.SubtitleUi
import androidx.lifecycle.viewModelScope
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackGroup
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.ui.PlayerView
import androidx.tv.material3.Text
import com.khouch.tv.data.repo.KhouchRepository
import com.khouch.tv.playback.LivePlayback
import com.khouch.tv.playback.PlaybackAnchor
import com.khouch.tv.playback.PlaybackErrorKind
import com.khouch.tv.playback.PlaybackErrorPolicy
import com.khouch.tv.playback.RecoveryAction
import com.khouch.tv.ui.theme.KhouchColors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import com.khouch.tv.ui.guide.GuideEpgCache
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.koin.androidx.compose.koinViewModel
import org.koin.core.parameter.parametersOf

// Dropped video frames that flip a direct stream over to the server
// transcoder. Some TV decoders (e.g. a Chromecast) *accept* a
// 10-bit HEVC stream the chip can't keep up with — they don't raise a
// PlaybackException (the onPlayerError fallback never fires), they just
// silently drop frames and the picture stutters. A real decode wall
// drops frames continuously (dozens per second), so we count drops only
// while they keep coming: the accumulator DECAYS — a quiet gap longer
// than DROPPED_FRAME_DECAY_MS resets it. That way a sustained stutter
// crosses the threshold in a second or two, but the handful of frames a
// seek/keyframe-flush sheds on an otherwise-smooth device (a
// Sony TV decoding native 10-bit + Atmos) decays away and never
// accumulates — so a smooth device is never demoted to AAC transcode,
// even over a long movie with many seeks. Single-shot via triedTranscode.
private const val DROPPED_FRAME_FALLBACK_THRESHOLD = 50
private const val DROPPED_FRAME_DECAY_MS = 4_000L

// Quality picker, mirroring the web client's QUALITY_OPTIONS. "auto" is
// panel-direct (transcode only on auto-fallback); the presets force the
// server transcode at the labeled resolution via a `&q=<key>` suffix.
private data class QualityOption(val key: String, val label: String)
private val QUALITY_OPTIONS = listOf(
    QualityOption("auto", "Auto (recommended)"),
    QualityOption("low", "Data saver (480p)"),
    QualityOption("med", "Good (720p)"),
    QualityOption("high", "Best (1080p)"),
)
private val QUALITY_KEYS = QUALITY_OPTIONS.map { it.key }.toSet()
private fun qualityLabel(key: String) =
    QUALITY_OPTIONS.firstOrNull { it.key == key }?.label ?: "Auto (recommended)"

// Human-readable audio-track row, e.g. "English · 5.1" or "Hindi · AC3".
// Prefers the server's `label`; otherwise builds one from lang + a
// channel-count name (2→Stereo, 6→5.1, 8→7.1) falling back to the codec.
private fun audioTrackLabel(t: com.khouch.tv.data.model.AudioTrack): String {
    t.label?.takeIf { it.isNotBlank() }?.let { return it }
    val lang = t.lang?.takeIf { it.isNotBlank() }?.replaceFirstChar { c -> c.uppercase() }
        ?: "Track ${t.index + 1}"
    val ch = when (t.channels) {
        1 -> "Mono"
        2 -> "Stereo"
        6 -> "5.1"
        8 -> "7.1"
        null, 0 -> t.codec?.uppercase()
        else -> "${t.channels}ch"
    }
    return if (ch.isNullOrBlank()) lang else "$lang · $ch"
}

// Quiet time after the last UP/DOWN/number press before the channel switches.
private const val ZAP_SETTLE_MS = 400L
private const val RESCUE_TAG = "LiveRescue"
private const val PAUSE_KA_TAG = "PauseKeepalive"
private const val PAUSE_KA_SPENT = Long.MIN_VALUE
// How long the channel banner stays up after a zap / channel start.
private const val BANNER_MS = 3_000L

// Last-channel memory (process lifetime): LEFT / KEYCODE_LAST_CHANNEL on live
// jumps back to the previously watched channel.

internal object LiveHistory {
    var cur: Long? = null
    var prev: Long? = null
    fun note(id: Long) { if (cur != id) { prev = cur; cur = id } }
}

sealed class PlaybackState {
    object Loading : PlaybackState()
    // nonce makes a re-publish of the same URL (retry) a distinct state so
    // the screen's LaunchedEffect(state) re-prepares the player.
    data class Ready(val url: String, val isTranscode: Boolean, val nonce: Int = 0) : PlaybackState()
    data class Error(val message: String, val displaced: Boolean = false) : PlaybackState()
}

class PlayerViewModel(
    private val repo: KhouchRepository,
    private val mode: String,
    initialStreamId: Long,
    private val ext: String,
    private val parentId: Int = 0,
    private val fromStart: Boolean = false,
    // A tile preview handed over at this spot (ms, -1 = none): wins over the saved progress
    // until this player has posted progress of its own (a Retry before that keeps the spot).
    private val startAtMs: Long = -1L,
) : ViewModel() {
    private var startAtPending = startAtMs >= 0L
    // streamId is mutable so the CH UP / CH DOWN remote keys can walk
    // through the live channel list without recreating the ViewModel
    // or popping / pushing nav entries.
    private var streamId: Long = initialStreamId
        private set
    private val _channelId = MutableStateFlow(initialStreamId)
    /** The channel being watched (changes on a zap). */
    val channelId = _channelId.asStateFlow()
    private val _state = MutableStateFlow<PlaybackState>(PlaybackState.Loading)
    val state = _state.asStateFlow()

    // Resume position read from server-side userState.progress on
    // first resolve. ExoPlayer seeks here once the media is prepared.
    // Live mode skips this (no concept of position).
    private val _resumeMs = MutableStateFlow(0L)
    val resumeMs = _resumeMs.asStateFlow()
    private var resumeApplied = false
    fun consumeResumeMs(): Long {
        if (resumeApplied) return 0L
        resumeApplied = true
        return _resumeMs.value
    }

    // User-selected quality preset, mirroring the web client's picker.
    // "auto" = play the panel-direct stream (the existing auto-fallback
    // still demotes it to transcode on a decode wall / dropped frames /
    // unsupported audio). "low" / "med" / "high" FORCE the server
    // transcode at 480p / 720p / 1080p — the preset rides on the signed
    // transcode URL as a `&q=<key>` suffix (q is NOT part of the HMAC
    // signature, so appending after the `?s=…` is safe).
    private val _quality = MutableStateFlow("auto")
    val quality = _quality.asStateFlow()

    // Audio tracks probed for the current VOD title, fetched
    // fire-and-forget after resolve(). Empty for live, or until the
    // /api/tracks call lands (or if it fails — the picker just stays
    // hidden). PlayerScreen shows the picker only when size > 1.
    private val _audioTracks = MutableStateFlow<List<com.khouch.tv.data.model.AudioTrack>>(emptyList())
    val audioTracks = _audioTracks.asStateFlow()

    // The audio track playing now, which the picker highlights
    // (AudioSelection): the user's explicit pick, else on a transcode the
    // server's pick (/api/stream audioTrack / the URL's &ap, or /api/tracks
    // currentTrack), else the file default for direct play. A user pick
    // FORCES the server transcode with an explicit `&at=<index>` (0
    // included; at is NOT part of the HMAC signature, like q).
    private val _audioTrack = MutableStateFlow(0)
    val audioTrack = _audioTrack.asStateFlow()
    // The user's pick; null = never picked (server default).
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

    private fun onTranscodeReady(): Boolean = (_state.value as? PlaybackState.Ready)?.isTranscode == true

    private fun refreshAudioTrack() {
        _audioTrack.value = com.khouch.tv.playback.AudioSelection.current(
            explicit = explicitAudio,
            serverPick = serverAudioPick,
            onTranscode = onTranscodeReady(),
            fileDefault = com.khouch.tv.playback.AudioSelection.directTrack(
                directAudio, directGroups, _audioTracks.value.size, com.khouch.tv.playback.AudioSelection.fileDefault(_audioTracks.value),
            ),
            transcodeCurrent = tracksCurrent,
        )
    }

    /** Every onTracksChanged: on a transcode, ask for its current track; on direct play, the selected ordinal. */
    fun onPlayerAudioTracks(ordinal: Int?, groupCount: Int) {
        // A transcode the player has started reading: its ffmpeg is running
        // now, so /api/tracks can report the track it maps.
        if (onTranscodeReady()) {
            if (groupCount > 0) askCurrentTrackOnce()
            return
        }
        if (ordinal == null) return
        directAudio = ordinal
        directGroups = groupCount
        refreshAudioTrack()
    }

    // /api/tracks for THIS title; a re-resolve (next episode, zap) cancels
    // it, and a late answer for another id is ignored.
    private fun fetchTracks() {
        tracksJob?.cancel()
        val sid = streamId
        tracksJob = viewModelScope.launch {
            runCatching { repo.tracks(mode, sid, ext) }
                .onSuccess {
                    if (sid != streamId) return@onSuccess
                    if (it.audioTracks.isNotEmpty() || _audioTracks.value.isEmpty()) _audioTracks.value = it.audioTracks
                    // Kept even before Ready: a first play's server auto-pick
                    // is only known once its transcoder read the file.
                    it.currentTrack?.let { c -> tracksCurrent = c }
                    refreshAudioTrack()
                }
        }
    }

    // After a transcode whose track only the server knows (no &ap/&at, first
    // play): ask /api/tracks once more for its currentTrack.
    private fun askCurrentTrackOnce() {
        if (askedCurrent || mode == "live") return
        if (!com.khouch.tv.playback.AudioSelection.shouldAskCurrent(explicitAudio, serverAudioPick, onTranscodeReady())) return
        askedCurrent = true
        // Up to 3 tries, 3 s apart, until the server names the track.
        tracksJob?.cancel()
        val sid = streamId
        tracksJob = viewModelScope.launch {
            repeat(3) { attempt ->
                if (attempt > 0) delay(3_000L)
                val r = runCatching { repo.tracks(mode, sid, ext) }.getOrNull() ?: return@repeat
                if (sid != streamId) return@launch
                if (r.audioTracks.isNotEmpty()) _audioTracks.value = r.audioTracks
                if (r.currentTrack != null) {
                    tracksCurrent = r.currentTrack
                    refreshAudioTrack()
                    return@launch
                }
                refreshAudioTrack()
            }
        }
    }

    // Playback speed (Options row; never at the live edge). Carries only from
    // one episode to the next of the same series.
    private val _speed = MutableStateFlow(
        if (mode == "series") com.khouch.tv.playback.SpeedCarry.take(parentId) else 1f,
    )
    val speed = _speed.asStateFlow()
    // Bitstream audio ignores the speed: ask for the stereo transcode instead.
    private var forceStereo = false

    fun setSpeed(v: Float) {
        _speed.value = v
        if (v == 1f && mode != "live") forceStereo = false
    }

    /** The playing audio's mime (null = unknown); [localPosMs] = exo.currentPosition. */
    fun onAudioFormat(mime: String?, localPosMs: Long) {
        if (mode == "live" || forceStereo || _state.value !is PlaybackState.Ready) return
        if (!com.khouch.tv.playback.PlaybackSpeeds.needsPcm(_speed.value, mime)) return
        forceStereo = true
        val at = absMs(localPosMs).takeIf { it > 0L } ?: _resumeMs.value
        noteAbs(at)
        _state.value = PlaybackState.Loading
        launchResolve(at, forceTranscode = true)
    }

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

    /** Seconds of archive the current channel keeps (0 = no rewind). */
    fun archiveSecs(): Long {
        if (mode != "live") return 0L
        val s = repo.lookupStream("live", streamId) ?: return 0L
        return com.khouch.tv.playback.RewindRules.archiveSecs(s.tvArchive, s.tvArchiveDuration)
    }

    /** False: nothing to do (no archive, or already live) - the caller plays live. */
    fun rewindTo(targetSec: Long): Boolean {
        if (closedRemotely) return false
        val span = archiveSecs()
        if (span <= 0L) return false
        val now = System.currentTimeMillis() / 1000
        if (com.khouch.tv.playback.RewindRules.isLive(targetSec, now)) {
            if (_catchup.value == null) return false
            goLive()
            return true
        }
        val target = com.khouch.tv.playback.RewindRules.clamp(targetSec, now, span)
        val sid = streamId
        // A "go live" still starting must not publish over this.
        initJob?.cancel()
        resolveJob?.cancel()
        catchupJob?.cancel()
        zapJob?.cancel()
        pendingZap = null
        retryPending = false
        dropRescueUndo()
        _rescueTarget.value = null
        endLiveSession("end")
        releasePlayer()
        _state.value = PlaybackState.Loading
        _catchup.value = target
        _recoveryNote.value = null
        catchupPlayed = false
        catchupJob = viewModelScope.launch {
            val r = try {
                repo.catchup(sid, target)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (PlaybackErrorPolicy.apiErrorStatus(e) == 410) {
                    _state.value = PlaybackState.Error(PlaybackErrorPolicy.DISPLACED_MESSAGE, displaced = true)
                } else {
                    backToLive("Couldn't rewind this channel")
                }
                return@launch
            }
            if (sid != streamId) return@launch
            val url = r.url
            if (r.live || url == null) {
                goLive()
                return@launch
            }
            _catchup.value = r.start
            _transcodeAnchorMs.value = 0L
            _state.value = PlaybackState.Ready(url, isTranscode = true, nonce = ++nonce)
        }
        return true
    }

    private fun leaveCatchup() {
        catchupJob?.cancel()
        if (_catchup.value == null) return
        releasePlayer()
        _catchup.value = null
        catchupRetried = false
        _speed.value = 1f
    }

    fun goLive() {
        leaveCatchup()
        triedTranscode = false
        triedStereoFallback = false
        resumeApplied = true
        _state.value = PlaybackState.Loading
        resolve()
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
        if (com.khouch.tv.playback.RewindRules.endedGoesLive(pos, now, localMs / 1000)) goLive() else rewindTo(pos)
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

    private var triedTranscode = false
    // One-shot: after a transcode fails, we retry ONCE on stereo AAC if the
    // failed transcode was surround (E-AC3) — some devices advertise E-AC3
    // output but can't actually play our E-AC3 HLS transcode. Guards against
    // a surround→stereo→surround retry loop.
    private var triedStereoFallback = false

    // --- Anchored recovery (port of the phone's PlayerViewModel) ----------
    //
    // Any ExoPlayer error resumes near the last good position: bounded
    // backoff (1/3/6/10 s), then ONE transcode fallback, then a final Error
    // screen with Retry/Back. HTTP 410 "displaced" is shown as such, never
    // retried. Applies to live AND VOD.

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
    private var initJob: Job? = null
    // True only while an error-retry backoff delay is pending.
    @Volatile var retryPending = false
        private set

    private fun resetRecovery() {
        resolveJob?.cancel()
        initJob?.cancel()
        retryPending = false
        lastGoodAbsMs = 0L
        hasPlayed = false
        errorRestarted = false
        resumeFloorMs = 0L
        attempt = 0
        recoveryBaseMs = 0L
        _recoveryNote.value = null
    }

    // Build the unsigned query suffix that carries the active quality
    // preset and/or audio-track selection onto the signed transcode
    // URL. Neither key is part of the HMAC, so appending after `?s=…`
    // is safe. Empty string when both are at their defaults.
    private fun transcodeSuffix(): String {
        val sb = StringBuilder()
        if (_quality.value != "auto") sb.append("&q=").append(_quality.value)
        sb.append(com.khouch.tv.playback.AudioSelection.suffix(explicitAudio))
        return sb.toString()
    }

    // Append the suffix, first dropping any q / at already on the URL so ours
    // is the only one. The server's own default pick (&ap=) is left alone:
    // without a user pick it is what plays, and an explicit &at (0 included)
    // overrides it server-side.
    private fun withSuffix(url: String): String {
        val suffix = transcodeSuffix()
        var u = url
        if (_quality.value != "auto") u = u.replace(Regex("&q=[^&#]*"), "")
        if (explicitAudio != null) u = u.replace(Regex("&at=[^&#]*"), "")
        return u + suffix
    }

    // Source-side anchor of the current transcode (in ms of real
    // movie time). 0 means the playlist started from the beginning;
    // non-zero after the client has re-anchored to fast-forward past
    // the encoded edge. The PlayerScreen adds this to exo.currentPosition
    // to compute the "true" position the user is at in the movie.
    private val _transcodeAnchorMs = MutableStateFlow(0L)
    val transcodeAnchorMs = _transcodeAnchorMs.asStateFlow()

    // Full source-side duration of the title, fetched from
    // /api/movie/info. exo.duration only reflects the encoded HLS
    // playlist length (which grows linearly as ffmpeg catches up to
    // the source), so without this the scrubber would say "this
    // 2h38m movie is 14 minutes long" — and the user wouldn't know
    // they can jump ahead via the re-anchor path. 0 means unknown
    // (live mode, or panel didn't provide it).
    private val _fullDurationMs = MutableStateFlow(0L)
    val fullDurationMs = _fullDurationMs.asStateFlow()

    // Next episode after the currently-playing one, in playback order.
    // Populated on resolve() when mode=="series" by walking seriesInfo's
    // (season, episode) list. Null on last-episode-of-last-season, on
    // movies/live, or until seriesInfo lands. PlayerScreen reads this
    // when ExoPlayer fires STATE_ENDED and navigates accordingly —
    // see #11 (auto-play next episode). `label` is the "S<n>E<m>"
    // string surfaced by the near-end overlay so users can fast-skip.
    data class NextEpisode(val id: Int, val ext: String, val label: String)
    private val _nextEpisode = MutableStateFlow<NextEpisode?>(null)
    val nextEpisode = _nextEpisode.asStateFlow()

    // This profile's autoplay setting (server-stored), read at each decision so a
    // profile that loads after the player opened still counts.
    val autoplay: com.khouch.tv.data.model.AutoplaySetting get() = repo.autoplay()
    val subtitleStyle = repo.subtitleStyle

    // --- In-player Episodes panel (series): every episode in viewing order
    // with the same title / meta / still / progress rules as series detail.
    val episodesSupported: Boolean = mode == "series" && parentId > 0
    private val _panelEpisodes = MutableStateFlow<List<PanelEpisode>>(emptyList())
    val panelEpisodes = _panelEpisodes.asStateFlow()
    private var panelMeta: Map<String, com.khouch.tv.data.model.EpisodeMeta>? = null
    private var panelMetaJob: Job? = null

    /** (Re)builds the rows (progress may have moved); /api/episodes is read once per player. */
    fun loadEpisodesPanel() {
        if (!episodesSupported) return
        viewModelScope.launch { rebuildPanel() }
        if (panelMeta != null || panelMetaJob?.isActive == true) return
        panelMetaJob = viewModelScope.launch {
            runCatching { repo.episodes("series", parentId.toLong()) }.onSuccess {
                panelMeta = com.khouch.tv.ui.detail.EpisodeMetaLogic.byId(it)
                rebuildPanel()
            }
        }
    }

    private suspend fun rebuildPanel() {
        val info = runCatching { repo.seriesInfo(parentId) }.getOrNull() ?: return
        _panelEpisodes.value = PlayerEpisodes.build(info, panelMeta.orEmpty()) { repo.progressFor("series", it) }
    }

    fun playingEpisodeId(): Long = streamId

    // Human title for the controller overlay (movie/channel name, or
    // "Series — S1E2"). Resolved cheaply: movie/live from the repo's
    // cached index (O(1)), series from seriesInfo. Empty until known.
    private val _title = MutableStateFlow("")
    val title = _title.asStateFlow()

    // Live only: guide entries for the current channel (now/next strip).
    private val _epg = MutableStateFlow<List<com.khouch.tv.data.model.EpgEntry>>(emptyList())
    val epg = _epg.asStateFlow()
    // --- Server subtitles (movies / series only) ---------------------------
    // The list is cheap and fetched on resolve; the VTT itself (OpenSubtitles
    // quota) is only fetched when the user picks a language, or when the
    // remembered language is already cached server-side.
    val subtitlesSupported: Boolean = mode == "movie" || (mode == "series" && parentId > 0)
    private val _subtitleUi = MutableStateFlow(SubtitleUi())
    val subtitleUi = _subtitleUi.asStateFlow()
    private val _cues = MutableStateFlow<List<SubtitleCue>>(emptyList())
    val cues = _cues.asStateFlow()
    private val _subtitleOffsetMs = MutableStateFlow(0L)
    val subtitleOffsetMs = _subtitleOffsetMs.asStateFlow()
    // Frame-rate speed factor (SubtitleSpeed presets); 1.0 = Normal.
    private val _subtitleScale = MutableStateFlow(1.0)
    val subtitleScale = _subtitleScale.asStateFlow()
    // Last VTT fetch outcome, for the Subtitles-sheet debug readout.
    private val _subtitleFetch = MutableStateFlow<com.khouch.tv.playback.SubtitleFetchInfo?>(null)
    val subtitleFetch = _subtitleFetch.asStateFlow()
    private var subtitleJob: kotlinx.coroutines.Job? = null
    private var subtitleOptionsLoaded = false
    private var currentSeason = 0
    private var currentEpisode = 0

    private fun subtitleSeriesId(): Long = if (mode == "series") parentId.toLong() else streamId

    fun loadSubtitleOptions() {
        if (!subtitlesSupported || subtitleOptionsLoaded) return
        if (mode == "series" && (currentSeason <= 0 || currentEpisode <= 0)) return
        subtitleOptionsLoaded = true
        viewModelScope.launch {
            try {
                val opts = repo.subtitleOptions(
                    mode, subtitleSeriesId(),
                    currentSeason.takeIf { mode == "series" }, currentEpisode.takeIf { mode == "series" },
                )
                _subtitleUi.value = com.khouch.tv.playback.SubtitleState.withOptions(_subtitleUi.value, opts)
                val auto = SubtitleMenu.autoApplyLang(opts, runCatching { repo.rememberedSubtitleLang() }.getOrNull())
                if (auto != null && _subtitleUi.value.selected == null) selectSubtitle(auto)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                subtitleOptionsLoaded = false
                _subtitleUi.value = _subtitleUi.value.copy(message = subtitleErrorMessage(e))
            }
        }
    }

    private fun subtitleErrorMessage(e: Exception): String = when ((e as? retrofit2.HttpException)?.code() ?: 0) {
        404 -> SubtitleMessages.NOT_FOUND
        401 -> SubtitleMessages.UNAUTHORIZED
        503 -> SubtitleMessages.busy(10)
        else -> if (e is java.io.InterruptedIOException) SubtitleMessages.TIMEOUT
            else if (e is java.io.IOException) SubtitleMessages.OFFLINE else "Couldn't load subtitles"
    }

    /** lang == null turns server subtitles off. */
    fun selectSubtitle(lang: String?) {
        if (com.khouch.tv.playback.SubtitleState.isNoop(_subtitleUi.value, lang, _cues.value.isNotEmpty())) return
        subtitleJob?.cancel()
        if (lang == null) {
            _cues.value = emptyList()
            _subtitleUi.value = com.khouch.tv.playback.SubtitleState.off(_subtitleUi.value)
            return
        }
        val entry = _subtitleUi.value.options.firstOrNull { it.lang == lang } ?: return
        _subtitleUi.value = com.khouch.tv.playback.SubtitleState.loading(_subtitleUi.value)
        subtitleJob = viewModelScope.launch {
            val r = repo.fetchSubtitleVtt(entry.url)
            if (com.khouch.tv.playback.SubtitleMenu.debugReadoutEnabled()) _subtitleFetch.value = com.khouch.tv.playback.SubtitleFetchInfo(
                lang,
                when (r) {
                    is SubtitleResult.Ok -> "OK ${r.chars} chars, ${r.cues.size} cues"
                    is SubtitleResult.Busy -> "busy (retry ${r.retryAfterSecs}s)"
                    is SubtitleResult.Failed -> "failed (${r.code})"
                    else -> r.javaClass.simpleName
                },
                System.currentTimeMillis(),
            )
            if (r is SubtitleResult.Ok && r.cues.isNotEmpty()) {
                // The saved sync (offset + speed) for this title + language applies before the first cue shows.
                val key = SubtitleMenu.offsetKey(mode, streamId, lang)
                offsetKey = key
                val saved = runCatching { repo.subtitleSync(key) }.getOrNull()
                _subtitleOffsetMs.value = saved?.first ?: 0L
                _subtitleScale.value = saved?.second ?: 1.0
                _cues.value = r.cues
                val hint = SubtitleMenu.cutMismatchHint(r.cues, _fullDurationMs.value, _subtitleOffsetMs.value, _subtitleScale.value)
                _subtitleUi.value = com.khouch.tv.playback.SubtitleState.loaded(
                    _subtitleUi.value, lang, hint ?: (SubtitleMenu.langName(entry) + " subtitles on"),
                )
                runCatching { repo.rememberSubtitleLang(lang) }
            } else {
                _subtitleUi.value = com.khouch.tv.playback.SubtitleState.failed(_subtitleUi.value, lang, r)
            }
        }
    }

    // Persisted per title + language (profile-scoped); the repo debounces
    // the write on its own scope, so closing the player doesn't drop it.
    private var offsetKey: String? = null

    fun nudgeSubtitleOffset(deltaMs: Long) = setSubtitleOffset(SubtitleMenu.nudge(_subtitleOffsetMs.value, deltaMs))

    fun resetSubtitleOffset() = setSubtitleOffset(0L)

    fun flushSubtitleOffset() = repo.flushSubtitleOffset()

    // The cut-mismatch hint depends on offset + speed, so re-derive it whenever either changes.
    private fun refreshCutHint() {
        val ui = _subtitleUi.value
        val lang = ui.selected ?: return
        val cues = _cues.value
        if (ui.loading || cues.isEmpty()) return
        val entry = ui.options.firstOrNull { it.lang == lang } ?: return
        val hint = SubtitleMenu.cutMismatchHint(cues, _fullDurationMs.value, _subtitleOffsetMs.value, _subtitleScale.value)
        _subtitleUi.value = com.khouch.tv.playback.SubtitleState.loaded(ui, lang, hint ?: (SubtitleMenu.langName(entry) + " subtitles on"))
    }

    private fun setSubtitleOffset(ms: Long) {
        _subtitleOffsetMs.value = ms
        refreshCutHint()
        offsetKey?.let { repo.saveSubtitleSync(it, ms, _subtitleScale.value) }
    }

    /** LEFT (-1) / RIGHT (+1) on the Speed row: next frame-rate preset. */
    fun cycleSubtitleSpeed(direction: Int) = setSubtitleScale(com.khouch.tv.playback.SubtitleSpeed.cycle(_subtitleScale.value, direction))

    fun resetSubtitleSpeed() = setSubtitleScale(1.0)

    private fun setSubtitleScale(scale: Double) {
        _subtitleScale.value = scale
        refreshCutHint()
        offsetKey?.let { repo.saveSubtitleSync(it, _subtitleOffsetMs.value, scale) }
    }

    // --- Pause keep-alive (PauseKeepalive; iptv-webui docs/PAUSE_KEEPALIVE.md).
    // A paused VOD makes no media requests; without this the server reaps the
    // session after ~3 min and the resume fails. Started by the screen when
    // the player pauses while the app is in the foreground; stopped on play,
    // end, close, background (ON_STOP) and cast hand-off. Max 60 min.
    private val pauseKeepalive = com.khouch.tv.playback.PauseKeepalive(
        scope = viewModelScope,
        post = { m, i ->
            repo.streamHeartbeat(m, i).also { android.util.Log.i(PAUSE_KA_TAG, "heartbeat $m:$i -> $it") }
        },
        now = { android.os.SystemClock.elapsedRealtime() },
    )
    private var pauseKeepaliveBgAt: Long? = null

    fun onVodPaused() {
        if (!com.khouch.tv.playback.PauseKeepalive.eligible(mode) || pauseKeepalive.active) return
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
        initJob?.cancel()
        resolveJob?.cancel()
        catchupJob?.cancel()
        zapJob?.cancel()
        if (_catchup.value != null) repo.stopRewindDetached(streamId)
    }

    override fun onCleared() {
        if (_catchup.value != null) repo.stopRewindDetached(streamId)
        stopPauseKeepalive("close")
        repo.flushSubtitleOffset()
        endLiveSession("end")
        governor.dismissUndoFor(streamId)
        super.onCleared()
    }

    // --- Live buffering rescue (playback/LiveRescue.kt) --------------------
    //
    // A struggling copy (stalls, reconnects, no picture) is swapped for
    // another copy of the same channel the server ranks healthy, with
    // "Switched to <copy>" and OK to undo for 10 s. The switch is a
    // handshake: the VM publishes [rescueTarget], the screen calls
    // [confirmRescue], which validates it, has the screen stop the old player
    // and only then resolves the new copy (one-stream account). Evaluated only while the screen is
    // started and the viewer wants playback ([setLiveGate]).
    data class RescueTarget(val fromId: Long, val altId: Long, val altName: String, val reason: String)
    private val governor = com.khouch.tv.playback.RescueGovernor.shared
    private var liveMonitor: com.khouch.tv.playback.LiveSessionMonitor? = null
    private var liveMonitorId = 0L
    private var liveTicker: Job? = null
    private var rescueBusy = false
    private var liveStarted = true
    private var livePlayWhenReady = true
    // A copy showed a picture this session (a session resumed after the app
    // was backgrounded continues without a fresh first frame).
    private var liveHadFrame = false
    private val _rescueTarget = MutableStateFlow<RescueTarget?>(null)
    val rescueTarget = _rescueTarget.asStateFlow()
    private val _rescueUndo = MutableStateFlow<com.khouch.tv.playback.RescueUndo?>(null)
    val rescueUndo = _rescueUndo.asStateFlow()
    private fun clock() = android.os.SystemClock.elapsedRealtime()
    private val liveGateOpen get() = liveStarted && livePlayWhenReady

    private fun startLiveSession(continued: Boolean = false) {
        if (mode != "live" || _catchup.value != null) return
        endLiveSession("end")
        _rescueTarget.value = null
        if (!continued) liveHadFrame = false
        val now = clock()
        liveMonitor = com.khouch.tv.playback.LiveSessionMonitor(now, continued).also {
            if (!liveGateOpen) it.setActive(false, now)
        }
        liveMonitorId = streamId
        if (liveTicker == null) {
            liveTicker = viewModelScope.launch {
                while (true) {
                    delay(1_000L)
                    checkLiveStruggle()
                }
            }
            viewModelScope.launch {
                com.khouch.tv.playback.RescueTestHooks.events.collect { e ->
                    android.util.Log.i(RESCUE_TAG, "test event $e")
                    when (e) {
                        "firstframe" -> onLiveFirstFrame()
                        "stallstart" -> onLiveBuffering(true)
                        "stallend" -> onLiveBuffering(false)
                        "reconnect" -> onLiveReconnect()
                    }
                }
            }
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
     * Screen lifecycle + playWhenReady. Stopping (background) ends the
     * session (health report) and starting again continues on the same copy
     * with a fresh one.
     */
    fun setLiveGate(started: Boolean, playWhenReady: Boolean) {
        if (mode != "live") return
        val wasStarted = liveStarted
        liveStarted = started
        livePlayWhenReady = playWhenReady
        if (!liveGateOpen) _rescueTarget.value = null
        if (wasStarted && !started) {
            endLiveSession("end")
        } else if (!wasStarted && started && liveMonitor == null && _state.value !is PlaybackState.Error) {
            startLiveSession(continued = liveHadFrame)
        }
        liveMonitor?.setActive(liveGateOpen, clock())
    }

    private fun isDisplaced() = (_state.value as? PlaybackState.Error)?.displaced == true

    private fun checkLiveStruggle() {
        val m = liveMonitor ?: return
        if (!liveGateOpen || rescueBusy || pendingZap != null || _rescueTarget.value != null) return
        // Another device took the line: switching copies would fight it.
        if (isDisplaced()) return
        val now = clock()
        val reason = m.check(now) ?: return
        val fromId = liveMonitorId
        if (!governor.canAutoSwitch(fromId, now)) { m.deferRescue(now); return }
        rescueBusy = true
        viewModelScope.launch {
            try {
                val resp = runCatching { repo.liveAlternates(fromId, reason) }.getOrNull()
                val pickId = resp?.let {
                    com.khouch.tv.playback.RescueGovernor.pick(it.alternates.map { a -> a.id to a.score }, it.floor) { id ->
                        // Never back to a copy a rescue just left (no A->B->A).
                        governor.isExcluded(id, clock())
                    }
                }
                if (resp == null || pickId == null) { m.deferRescue(clock()); return@launch }
                // The viewer zapped away meanwhile: nothing to rescue.
                if (streamId != fromId || liveMonitor !== m || pendingZap != null) return@launch
                // Displaced (410) or the screen went away / paused while we asked.
                if (isDisplaced() || !liveGateOpen) { m.deferRescue(clock()); return@launch }
                val alt = resp.alternates.first { it.id == pickId }
                val altName = com.khouch.tv.ui.live.normalizeChannelName(alt.name)
                android.util.Log.i(RESCUE_TAG, "rescue target $fromId -> ${alt.id} ($reason): waiting for the screen to stop the player")
                _rescueTarget.value = RescueTarget(fromId, alt.id, altName, reason)
            } finally {
                rescueBusy = false
            }
        }
    }

    /**
     * Screen side: validate [t]; if still wanted, [stopPlayer] (old copy off
     * the one-stream account) and switch. False = stale target, nothing
     * stopped or switched.
     */
    fun confirmRescue(t: RescueTarget, stopPlayer: () -> Unit): Boolean {
        if (_rescueTarget.value != t) return false
        _rescueTarget.value = null
        val m = liveMonitor
        if (streamId != t.fromId || liveMonitorId != t.fromId || pendingZap != null || isDisplaced() || !liveGateOpen) {
            m?.deferRescue(clock())
            return false
        }
        stopPlayer()
        android.util.Log.i(RESCUE_TAG, "rescue confirmed (old player stopped): resolving ${t.altId}")
        endLiveSession(t.reason)
        governor.noteSwitch(t.fromId, _title.value, t.altId, t.altName, clock())
        switchTo(t.altId)
        _rescueUndo.value = governor.undoFor(t.altId, clock())
        launchUndoExpiry()
        return true
    }

    /** Screen side: the target can't be acted on now (backgrounded / paused). */
    fun cancelRescue(t: RescueTarget) {
        if (_rescueTarget.value != t) return
        _rescueTarget.value = null
        liveMonitor?.deferRescue(clock())
    }

    private var undoJob: Job? = null
    private fun launchUndoExpiry() {
        undoJob?.cancel()
        val u = _rescueUndo.value ?: return
        undoJob = viewModelScope.launch {
            delay((u.expiresAt - clock()).coerceAtLeast(0L))
            if (_rescueUndo.value == u) _rescueUndo.value = null
        }
    }

    /** OK while "Switched to" shows: back to the original copy. */
    fun undoRescue(): Boolean {
        val u = governor.noteUndo(clock())
        _rescueUndo.value = null
        undoJob?.cancel()
        if (u == null || u.altId != streamId) return u != null
        zapJob?.cancel()
        pendingZap = null
        android.util.Log.i(RESCUE_TAG, "undo: back to ${u.originalId}")
        switchTo(u.originalId)
        return true
    }

    private fun dropRescueUndo() {
        _rescueTarget.value = null
        if (_rescueUndo.value == null) return
        governor.dismissUndo()
        _rescueUndo.value = null
        undoJob?.cancel()
    }

    // One health report per session (zap, rescue, background, exit).
    private fun endLiveSession(reason: String) {
        val m = liveMonitor ?: return
        liveMonitor = null
        val now = clock()
        if (!m.isWorthReporting(now)) return
        repo.postLiveHealthDetached(liveMonitorId, m.report(now, reason))
    }

    /** Replayable programmes of the current channel, oldest first. */
    suspend fun programmes(): List<com.khouch.tv.data.model.CatchupProgramme> =
        runCatching { repo.catchupProgrammes(streamId) }.getOrDefault(emptyList())

    fun currentStreamId(): Long = streamId
    fun isFavorite(): Boolean = repo.isFavorite(mode, streamId)
    suspend fun toggleFavorite(): Boolean = runCatching { repo.toggleFavorite(mode, streamId) }
        .getOrDefault(isFavorite()).also { zapSnapshot = null }
    fun goLastChannel() {
        if (mode != "live") return
        val p = LiveHistory.prev ?: return
        if (p == streamId) return
        dropRescueUndo()
        zapJob?.cancel()
        pendingZap = null
        switchTo(p)
    }

    private suspend fun computeNextEpisode() {
        if (mode != "series" || parentId <= 0) return
        val info = runCatching { repo.seriesInfo(parentId) }.getOrNull() ?: return
        val seriesName = repo.lookupStream("series", parentId.toLong())?.name.orEmpty()
        val seasonsSorted = info.episodes.keys
            .mapNotNull { it.toIntOrNull()?.let { n -> n to it } }
            .sortedBy { it.first }
        // Walk seasons in order, then episodes; when we hit the current
        // streamId, capture its "SxEy" for the title overlay and return
        // the next one (rolling over to the next season's first episode
        // if we're at the season finale).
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
                    val epNum = (ep.episodeNum as? kotlinx.serialization.json.JsonPrimitive)
                        ?.content ?: "?"
                    currentSeason = seasonNum
                    currentEpisode = epNum.toIntOrNull() ?: 0
                    val epLabel = "S${seasonNum}E$epNum"
                    _title.value = if (seriesName.isNotBlank()) "$seriesName — $epLabel" else epLabel
                    // Real episode runtime from the panel blob. Movies get this
                    // via repo.movieDurationSecs; series otherwise never do,
                    // leaving the scrubber on the growing encoded length and the
                    // saved resume `d` bogus. seriesInfo is already fetched — no
                    // extra network call.
                    episodeDurationSecs(ep.info)?.let { _fullDurationMs.value = it * 1000L; refreshCutHint() }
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

    // --- Trick-play frames + skip markers (iptv-webui docs/NETFLIX_FEATURES.md) ---
    //
    // Both are partial by design (only what a transcode / the Disk offline
    // pass covered): none = plain seek bar, no skip buttons. Same ids as the
    // stream (movie id, series EPISODE id, disk file id).
    private val _trickplay = MutableStateFlow<com.khouch.tv.playback.TrickplayInfo?>(null)
    val trickplay = _trickplay.asStateFlow()
    private val _markers = MutableStateFlow<com.khouch.tv.playback.SkipMarkers?>(null)
    val markers = _markers.asStateFlow()
    private val frameCache = android.util.LruCache<String, androidx.compose.ui.graphics.ImageBitmap>(24)
    private var extrasLoaded = false

    private fun loadExtras() {
        if (extrasLoaded) return
        extrasLoaded = true
        val id = streamId
        if (com.khouch.tv.playback.Trickplay.supported(mode)) {
            viewModelScope.launch {
                runCatching { repo.trickplay(mode, id) }.onSuccess { _trickplay.value = it }
                // A transcode grows the list as it encodes; re-read it now and then.
                while (true) {
                    delay(com.khouch.tv.playback.Trickplay.REFRESH_MS)
                    if (!com.khouch.tv.playback.Trickplay.mayGrow(_trickplay.value, onTranscodeNow())) continue
                    runCatching { repo.trickplay(mode, id) }.onSuccess { _trickplay.value = it }
                }
            }
        }
        if (com.khouch.tv.playback.SkipLogic.supported(mode)) {
            viewModelScope.launch {
                val m = runCatching { repo.markers(mode, id) }.getOrNull()
                _markers.value = m
                // Markers can appear once this play's transcode passes the 10 min mark: one later re-read.
                if (com.khouch.tv.playback.SkipLogic.worthRefetch(m)) {
                    delay(com.khouch.tv.playback.SkipLogic.REFETCH_AFTER_MS)
                    runCatching { repo.markers(mode, id) }.onSuccess { _markers.value = it }
                }
            }
        }
    }

    fun cachedTrickplayFrame(t: Double): androidx.compose.ui.graphics.ImageBitmap? =
        frameCache.get(com.khouch.tv.playback.Trickplay.frameToken(t))

    /** The preview frame for second [t] (null: none / not fetched / failed). */
    suspend fun trickplayFrame(t: Double): androidx.compose.ui.graphics.ImageBitmap? {
        val key = com.khouch.tv.playback.Trickplay.frameToken(t)
        frameCache.get(key)?.let { return it }
        val bytes = try {
            repo.trickplayFrame(mode, streamId, t)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        } ?: return null
        val bmp = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
            runCatching { android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size) }.getOrNull()
        } ?: return null
        return bmp.asImageBitmap().also { frameCache.put(key, it) }
    }

    fun resolve() {
        if (closedRemotely) return
        resetRecovery() // fresh stream → full retry budget
        startLiveSession()
        if (mode != "live") loadExtras()
        initJob = viewModelScope.launch {
            // Title for the controller overlay: movie/channel name from the
            // repo's cached index (O(1)); series is set by computeNextEpisode.
            if (mode != "series") _title.value = repo.lookupStream(mode, streamId)?.name
                ?.let { if (mode == "live") com.khouch.tv.ui.live.normalizeChannelName(it) else it }.orEmpty()
            if (mode == "live") {
                LiveHistory.note(streamId)
                showBanner(streamId)
                val sid = streamId
                _epg.value = emptyList()
                // One fetch per channel start (showBanner above, via the
                // TTL'd shared cache); mirror that channel's entries here.
                epgJob?.cancel()
                epgJob = viewModelScope.launch {
                    GuideEpgCache.flow(sid.toInt()).collect { if (sid == streamId) _epg.value = it }
                }
            }
            // Resume position from server-side userState.progress.
            // Stored as { p: positionSeconds, d: duration, t: ms-since-epoch }.
            // The detail screen has already shown the timestamp and let
            // the user pick — fromStart=true means "start fresh, ignore
            // the saved position." Otherwise honor any p > 5s (we no
            // longer gate on duration because some titles save with d=0
            // when the encoded HLS playlist hadn't reported a duration
            // yet, which was silently hiding the resume point).
            if (mode != "live") {
                // Reset audio-track state for the (possibly new) title and
                // fire-and-forget the probe. >1 track surfaces the picker.
                // Failure leaves the list empty → picker stays hidden.
                _audioTracks.value = emptyList()
                _audioTrack.value = 0
                explicitAudio = null
                serverAudioPick = null
                tracksCurrent = null
                directAudio = null
                directGroups = 0
                askedCurrent = false
                fetchTracks()
                if (startAtPending && mode != "live") {
                    // Handoff from a tile preview: continue exactly where it was. Progress is
                    // written from here on like any play (the preview itself never wrote it).
                    _resumeMs.value = startAtMs
                    resumeFloorMs = maxOf(resumeFloorMs, startAtMs)
                    noteAbs(startAtMs)
                    if (startAtMs == 0L) resumeApplied = true
                } else if (fromStart) {
                    // Mark resume as already consumed so the seek-to-resume
                    // pass in PlayerScreen is a no-op. Leaves _resumeMs at 0.
                    resumeApplied = true
                } else {
                    val p = repo.progressFor(mode, streamId)
                    if (p != null && p.p > 5) {
                        _resumeMs.value = (p.p * 1000.0).toLong()
                        resumeFloorMs = maxOf(resumeFloorMs, _resumeMs.value)
                        noteAbs(_resumeMs.value)
                    }
                }
                // Fetch the real source duration so the player can
                // render a scrubber spanning the whole movie. Failure
                // (panel didn't return it) just leaves _fullDurationMs
                // at 0 and the player falls back to exo.duration —
                // same as before this feature existed.
                if (mode == "movie") {
                    repo.movieDurationSecs(streamId.toInt())?.let { secs ->
                        _fullDurationMs.value = secs * 1000L
                        refreshCutHint()
                    }
                }
                // Pre-compute the next episode so auto-play on STATE_ENDED
                // doesn't need to wait on a network call when the current
                // episode ends. seriesInfoCache makes the second visit
                // essentially free.
                if (mode == "series") {
                    _nextEpisode.value = null
                    computeNextEpisode()
                    // Record lastEpisode on EVERY series resolve — manual pick
                    // and autoplay both land here — so cross-device "Continue
                    // Watching" tracks the episode the user is actually on
                    // after a binge, not the one they manually started.
                    if (parentId > 0) repo.setLastEpisodeDetached(parentId, streamId)
                }
                loadSubtitleOptions()
            }
            // Push to userState.recents[mode] AND fire play-event for the
            // lastPlayed timestamp — the web client's "Recently Played"
            // rail reads from recents and the catalog sort reads from
            // lastPlayed. Both need to move for the TV play to surface
            // on the web side cleanly.
            val recentId = if (parentId > 0) parentId.toLong() else streamId
            runCatching { repo.pushRecent(mode, recentId) }
            runCatching { repo.playEvent(mode, streamId) }
            warmNeighbours()
            // If this device has already proven it can't decode the panel's
            // native (10-bit HEVC) streams, skip the direct attempt and go
            // straight to the transcoder, anchored at the resume point — no
            // ~1s direct-then-fallback hitch on every title. Learned
            // per-device; a capable TV never sets this and keeps direct play.
            val learnedTranscode = mode != "live" &&
                runCatching { repo.shouldTranscodeVod() }.getOrDefault(false)
            // Opened from the guide on a past programme: [startAtMs] is wall-clock time.
            if (mode == "live" && startAtPending) {
                startAtPending = false
                if (rewindTo(startAtMs / 1000)) return@launch
            }
            val startMs = if (mode == "live" || resumeApplied) 0L else _resumeMs.value
            launchResolve(startMs, forceTranscode = learnedTranscode)
        }
    }

    // Absolute (source) movie time for an ExoPlayer position.
    fun absMs(localMs: Long): Long = PlaybackAnchor.absoluteMs(_transcodeAnchorMs.value, localMs)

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

    // Single resolve path for initial start, retries, fallback, quality/audio
    // switch and seeks outside the encoded window. Plays at `requestedAbsMs`:
    // direct via resume-seek, transcode via the `&t=` anchor. The transcode
    // URL always carries the active quality/audio suffix.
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
                _quality.value != "auto" || com.khouch.tv.playback.AudioSelection.forcesTranscode(explicitAudio)
            val secs = if (wantTranscode) PlaybackAnchor.anchorSecs(absMs, live) else 0
            val urls = try {
                repo.streamUrls(mode, streamId, ext, secs, seriesId = parentId, stereo = forceStereo)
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
            // Anchor and state are published together (no suspension between).
            if (wantTranscode && transcode != null) {
                triedTranscode = true
                _transcodeAnchorMs.value = secs * 1000L
                // The anchored playlist already starts at `secs`.
                _resumeMs.value = 0L
                resumeApplied = true
                serverAudioPick = com.khouch.tv.playback.AudioSelection.serverPick(urls.audioTrack, transcode)
                _state.value = PlaybackState.Ready(withSuffix(transcode), isTranscode = true, nonce = nonce)
                refreshAudioTrack()
            } else if (direct != null) {
                if (com.khouch.tv.playback.LiveAvailability.shouldPrecheck(live, false, attempt, direct) &&
                    !repo.livePlaylistPlayable(direct)
                ) {
                    _recoveryNote.value = null
                    _state.value = PlaybackState.Error(com.khouch.tv.playback.LiveAvailability.UNAVAILABLE_MESSAGE)
                    return@launch
                }
                _transcodeAnchorMs.value = 0L
                reanchor(if (live) 0L else absMs)
                _state.value = PlaybackState.Ready(direct, isTranscode = false, nonce = nonce)
                refreshAudioTrack()
            } else {
                _state.value = PlaybackState.Error("No playable URL returned")
            }
            recoveryBaseMs = absMs
        }
    }

    // The stream-URL request itself failed (offline, server hiccup, 410).
    private fun onResolveFailed(e: Exception, absMs: Long, forceTranscode: Boolean) {
        if (com.khouch.tv.playback.LiveAvailability.isChannelUnavailable(e)) {
            // Dead/empty channel: no backoff ladder, no transcode fallback.
            _recoveryNote.value = null
            _state.value = PlaybackState.Error(com.khouch.tv.playback.LiveAvailability.UNAVAILABLE_MESSAGE)
            return
        }
        val code = PlaybackErrorPolicy.apiErrorStatus(e)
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
            _state.value = PlaybackState.Error(com.khouch.tv.ui.live.friendlyError(e, "start playback"))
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
        noteAbs(absMs(localMs))
        errorRestarted = true
        val kind = PlaybackErrorPolicy.classify(errorCode, httpStatus)
        val onTranscode = onTranscodeNow()
        when (val a = PlaybackErrorPolicy.decide(kind, attempt, onTranscode)) {
            is RecoveryAction.Retry -> {
                attempt++
                onLiveReconnect()
                _recoveryNote.value = "Reconnecting..."
                launchResolve(lastGoodAbsMs, forceTranscode = onTranscode, delayMs = a.delayMs)
            }
            RecoveryAction.FallbackTranscode -> {
                onLiveReconnect()
                attempt = 0
                _recoveryNote.value = "Switching stream..."
                // Only a true decoder error condemns the device to always-
                // transcode; a transient panel/network error must not.
                if (kind == PlaybackErrorKind.DECODER && mode != "live") {
                    viewModelScope.launch { runCatching { repo.rememberTranscodeVod() } }
                }
                launchResolve(lastGoodAbsMs, forceTranscode = true)
            }
            RecoveryAction.ShowDisplaced -> fail(kind)
            RecoveryAction.GiveUp -> giveUp(kind)
        }
    }

    // The transcode itself failed past the retry ladder. If it was a surround
    // (E-AC3) transcode, this device advertised E-AC3 output but can't
    // actually play our E-AC3 HLS (it dies mid-stream) — remember that
    // per-device and retry ONCE on stereo AAC, which every device decodes,
    // before showing the error. (Google TV Streamer: E-AC3 dies
    // ~20s in; the old Chromecast used stereo.)
    private fun giveUp(kind: PlaybackErrorKind) {
        if (triedStereoFallback || !onTranscodeNow()) {
            fail(kind)
            return
        }
        triedStereoFallback = true
        resolveJob?.cancel()
        resolveJob = viewModelScope.launch {
            if (runCatching { repo.usingSurround(mode) }.getOrDefault(false)) {
                // Only a decode-type failure says surround is broken; a plain
                // network outage must not mark it permanently.
                if (kind == PlaybackErrorKind.DECODER || kind == PlaybackErrorKind.OTHER) {
                    runCatching { repo.rememberSurroundBroken() }
                }
                attempt = 0
                _recoveryNote.value = "Switching stream..."
                launchResolve(lastGoodAbsMs, forceTranscode = true) // streamUrls now yields stereo
            } else {
                fail(kind)
            }
        }
    }

    private fun fail(kind: PlaybackErrorKind) {
        resolveJob?.cancel()
        retryPending = false
        _recoveryNote.value = null
        _state.value = PlaybackState.Error(
            PlaybackErrorPolicy.messageFor(kind),
            displaced = kind == PlaybackErrorKind.DISPLACED,
        )
    }

    // Re-arm the resume mechanism so the next direct Ready seeks to
    // `positionMs` instead of restarting. consumeResumeMs() is one-shot.
    private fun reanchor(positionMs: Long) {
        _resumeMs.value = positionMs.coerceAtLeast(0L)
        resumeApplied = false
    }

    // Error-screen Retry: fresh retry budget, resume at the last good position.
    fun retry() {
        attempt = 0
        triedStereoFallback = false
        _recoveryNote.value = null
        leaveCatchup()
        startLiveSession()
        _state.value = PlaybackState.Loading
        launchResolve(lastGoodAbsMs, forceTranscode = triedTranscode)
    }

    // Unsupported-audio / dropped-frames fallback: go to the transcode at the
    // current position (no-op when already on one). `localMs` is
    // exo.currentPosition. `remember` = the fallback was driven by a device
    // decode limitation, not a transient panel error — persist it so future
    // VOD starts on the transcoder up front.
    fun fallbackToTranscode(localMs: Long, remember: Boolean = false) {
        if (onTranscodeNow()) return
        noteAbs(absMs(localMs))
        errorRestarted = true
        attempt = 0
        if (remember && mode != "live") {
            viewModelScope.launch { runCatching { repo.rememberTranscodeVod() } }
        }
        // Loading first: the screen stops the old player (and its provider
        // connection) before the server spawns the transcoder.
        _state.value = PlaybackState.Loading
        launchResolve(lastGoodAbsMs, forceTranscode = true)
    }

    // User-driven quality switch, mirroring the web client's picker. "auto"
    // plays the panel-direct stream (re-arming the auto-fallback); a preset
    // forces the server transcode (`&q=<preset>`). `absPositionMs` is the
    // absolute (source) position: the new stream is anchored there so the
    // switch neither restarts at 0:00 nor lands on the wrong spot.
    fun setQuality(q: String, absPositionMs: Long) {
        // Behind live there is one quality.
        if (q !in QUALITY_KEYS || _catchup.value != null) return
        if (q == _quality.value) return
        _quality.value = q
        // "auto" re-arms direct play (re-arms the codec/error fallback too).
        if (q == "auto" && explicitAudio == null) triedTranscode = false
        attempt = 0
        noteAbs(absPositionMs)
        // Loading first: the screen stops the old stream before the resolve.
        _state.value = PlaybackState.Loading
        launchResolve(absPositionMs, forceTranscode = false)
    }

    // User-driven audio-track switch. Any pick that differs from the track
    // playing now goes through the server transcode with an explicit
    // `&at=<index>` (0 included, so it beats the server's &ap default),
    // keeping an active quality preset. Same absolute-position contract as
    // setQuality().
    fun setAudioTrack(index: Int, absPositionMs: Long) {
        if (!com.khouch.tv.playback.AudioSelection.isChange(index, _audioTrack.value)) return
        explicitAudio = index
        _audioTrack.value = index
        attempt = 0
        noteAbs(absPositionMs)
        _state.value = PlaybackState.Loading
        launchResolve(absPositionMs, forceTranscode = false)
    }

    // Restart the transcode with ffmpeg anchored at `targetSecs` of the
    // source. Triggered when the user seeks past the encoded edge of the
    // current playlist. The new playlist starts at 0:00 representing
    // `targetSecs` of real movie time (anchor), and keeps the active
    // quality/audio selection.
    fun reanchorTranscode(targetSecs: Int) {
        if (mode == "live") return
        val absMs = targetSecs.coerceAtLeast(0) * 1000L
        noteAbs(absMs)
        launchResolve(absMs, forceTranscode = true)
    }

    // --- Channel surfing (live) --------------------------------------------
    //
    // UP/DOWN and CH+/CH- walk the zap list (favourites, then recently
    // watched; ui/live/ChannelSurf.kt), number keys 1-9 jump to the nth
    // favourite. Presses settle for ZAP_SETTLE_MS before the switch so a
    // burst of presses opens ONE stream (cap=1 panel), not one per press;
    // the banner follows the pending target immediately. Neighbours only get
    // their guide data warmed: /api/stream/live may probe the panel for an
    // unknown channel, so it is never called ahead of a real switch.
    private var zapSnapshot: List<Long>? = null
    private var pendingZap: Long? = null
    private var zapJob: Job? = null
    private var epgJob: Job? = null

    // Channel the banner describes; nonce re-arms its ~3 s timer.
    data class Banner(val id: Long, val nonce: Int)
    private val _banner = MutableStateFlow<Banner?>(null)
    val banner = _banner.asStateFlow()
    private var bannerNonce = 0
    private fun showBanner(id: Long) {
        _banner.value = Banner(id, ++bannerNonce)
        fetchEpg(id)
    }

    // Guide data via the shared cache (TTL'd); skipped for channels with no
    // EPG id (the server has nothing for them).
    private fun fetchEpg(id: Long) {
        if (repo.lookupStream("live", id)?.epgChannelId.isNullOrBlank()) return
        GuideEpgCache.fetch(repo, id.toInt())
    }

    private val kid: Boolean get() = com.khouch.tv.ui.main.isKidProfile(repo.profile.value)

    // Frozen for this player session so the order doesn't shuffle under the
    // user as each zap is pushed to recents. Rebuilt after a favourite toggle.
    private fun zapList(): List<Long> {
        zapSnapshot?.let { return it }
        val us = repo.userState.value
        val core = com.khouch.tv.ui.live.zapList(
            us.favorites["live"].orEmpty(), us.recents["live"].orEmpty(),
            exists = { repo.lookupStream("live", it) != null },
        )
        // Nothing to surf yet (no favourites / history): the current
        // channel's category, capped. Not cached until the index is loaded.
        val pick = com.khouch.tv.ui.live.pickZapList(core) {
            com.khouch.tv.ui.live.categoryFallback(repo.streamsForMode("live"), streamId)
        }
        if (pick.cacheable) zapSnapshot = pick.list
        return pick.list
    }

    fun liveFavourites(): List<Long> = repo.userState.value.favorites["live"].orEmpty()
        .filter { repo.lookupStream("live", it) != null }

    fun channelName(id: Long): String = repo.lookupStream("live", id)?.name
        ?.let { com.khouch.tv.ui.live.normalizeChannelName(it) }.orEmpty()

    fun changeChannel(direction: Int) {
        if (mode != "live" || kid) return
        val target = com.khouch.tv.ui.live.zapStep(zapList(), pendingZap ?: streamId, direction) ?: return
        queueZap(target)
    }

    fun jumpToFavourite(digit: Int) {
        if (mode != "live" || kid) return
        val target = com.khouch.tv.ui.live.favouriteForDigit(liveFavourites(), digit) ?: return
        queueZap(target)
    }

    private fun queueZap(target: Long) {
        if (kid) return
        dropRescueUndo()
        zapJob?.cancel()
        if (target == streamId) {
            pendingZap = null
            showBanner(target)
            return
        }
        pendingZap = target
        showBanner(target)
        zapJob = viewModelScope.launch {
            delay(ZAP_SETTLE_MS)
            pendingZap = null
            if (target != streamId) switchTo(target)
        }
    }

    private fun warmNeighbours() {
        if (mode != "live") return
        com.khouch.tv.ui.live.zapNeighbours(zapList(), streamId)
            .forEach { fetchEpg(it) }
    }

    private fun switchTo(newId: Long) {
        leaveCatchup()
        forceStereo = false
        streamId = newId
        _channelId.value = newId
        triedTranscode = false
        triedStereoFallback = false
        resumeApplied = true   // skip resume seek on the new channel
        // Loading makes the screen stop the old channel's player right away
        // (no ghost audio / open panel connection while the new one resolves).
        _state.value = PlaybackState.Loading
        resolve()
    }

    // `localPosMs` is exo.currentPosition; posted progress is absolute source
    // time. After an error restart (or before anything played) a tiny position
    // must not overwrite a larger saved resume point.
    fun recordProgress(localPosMs: Long, durationSec: Double) {
        if (mode == "live" || localPosMs < 0) return
        val abs = absMs(localPosMs)
        val floor = maxOf(resumeFloorMs, lastGoodAbsMs)
        if (!PlaybackAnchor.shouldSaveProgress(abs, floor, errorRestarted || !hasPlayed)) return
        // Detached so the navigation pop doesn't cancel the in-flight
        // request (the ViewModel's scope dies the moment the player
        // composable disposes). repo.postProgressDetached uses a process-
        // lifetime scope and also writes the entry into the local userState
        // immediately so the Resume button reflects the new position.
        repo.postProgressDetached(mode, streamId, abs / 1000.0, durationSec)
        startAtPending = false
    }

    // Duration (s) to post with progress; never the encoded-so-far length.
    fun progressDurationSec(exoDurationMs: Long): Double = PlaybackAnchor.progressDurationSec(
        _fullDurationMs.value, exoDurationMs, onTranscodeNow(),
    )

    // Remaining time for the Up Next card (null = unknown, hide the card).
    fun remainingMs(exoDurationMs: Long, exoPositionMs: Long): Long? = PlaybackAnchor.remainingMs(
        _fullDurationMs.value, exoDurationMs, absMs(exoPositionMs), onTranscodeNow(),
    )
}

@Composable
fun PlayerScreen(
    mode: String,
    streamId: Long,
    ext: String,
    onBack: () -> Unit,
    parentId: Int = 0,
    fromStart: Boolean = false,
    startAtMs: Long = -1L,
    onAutoNext: ((nextId: Int, ext: String, fromStart: Boolean) -> Unit)? = null,
) {
    // The exact spot is used once; a screen restored after process death resumes
    // from the saved progress instead.
    var spotUsed by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    val spot = remember { if (spotUsed) -1L else startAtMs }
    androidx.compose.runtime.SideEffect { spotUsed = true }
    val vm: PlayerViewModel = koinViewModel { parametersOf(mode, streamId, ext, parentId, fromStart, spot) }
    // A tile preview handed over to this player holds its last frame on top until ours shows.
    val tilePreview = com.khouch.tv.ui.common.LocalTilePreview.current
    DisposableEffect(Unit) { onDispose { tilePreview?.handoffPlayerReady() } }
    val state by vm.state.collectAsState()
    val title by vm.title.collectAsState()
    val quality by vm.quality.collectAsState()
    val rescueUndo by vm.rescueUndo.collectAsState()
    val context = LocalContext.current

    // Idempotent back: any of BackHandler / onPreviewKeyEvent /
    // PlayerView.setOnKeyListener may fire depending on focus, but
    // only the first one within a 500ms window actually pops.
    var backFired by remember { mutableStateOf(false) }
    val doBack: () -> Unit = {
        if (!backFired) {
            backFired = true
            onBack()
        }
    }
    // The rewind panel takes BACK first (set below, once its state exists).
    val backIntercept = remember { arrayOf<(() -> Boolean)?>(null) }
    BackHandler { if (backIntercept[0]?.invoke() != true) doBack() }
    // "Still watching?": the profile's autoplay stopAfter-th (default 3, kids 2)
    // consecutive auto-advance opens behind a prompt and does not open the stream (the provider allows one connection) until
    // someone presses a key. Saveable: a recreated screen keeps asking.
    var stillWatching by androidx.compose.runtime.saveable.rememberSaveable {
        mutableStateOf(com.khouch.tv.playback.StillWatching.onPlayerStart(vm.autoplay.stopAfter))
    }
    // Autoplay off (or the Episodes panel open at the end): the episode ended and
    // waits on the Up Next card.
    var endedNoAuto by remember { mutableStateOf(false) }
    // Read by the ExoPlayer listener (not Compose): the Episodes panel is open.
    val panelOpenRef = remember { booleanArrayOf(false) }
    LaunchedEffect(streamId, stillWatching) { if (!stillWatching) vm.resolve() }
    // One-shot hop to the next episode: the end of the episode, the credits
    // countdown and the Up Next / Next episode buttons can all fire (a remote
    // mashing OK, or the credits running out during the nav transition).
    // [auto] = no button pressed: counts toward "Still watching?". The Episodes
    // panel passes fromStart = false so a half-watched pick resumes.
    val advanced = remember { booleanArrayOf(false) }
    val speed by vm.speed.collectAsState()
    val catchup by vm.catchup.collectAsState()
    val goEpisode: (Int, String, Boolean, Boolean) -> Unit = { id, e, auto, fromStart ->
        if (!advanced[0] && onAutoNext != null) {
            advanced[0] = true
            com.khouch.tv.playback.SpeedCarry.put(parentId, vm.speed.value)
            if (auto) com.khouch.tv.playback.StillWatching.noteAutoAdvance()
            onAutoNext.invoke(id, e, fromStart)
        }
    }
    val goNext: (Int, String, Boolean) -> Unit = { id, e, auto -> goEpisode(id, e, auto, true) }

    val remoteClosed = remember { booleanArrayOf(false) }
    var behindLiveRetries = 0
    // Activity started (from the lifecycle observer below, not Compose:
    // recomposition is paused while stopped). Gates the live rescue.
    val liveStartedRef = remember { booleanArrayOf(true) }
    val exo = remember {
        // Deep buffer — the default (~50s max, and much less near a live
        // edge) let a 1-2s Wi-Fi/Bluetooth blip or a brief panel stall drain
        // the buffer and stall, where Netflix/YouTube (which buffer minutes
        // ahead) ride straight through. Buffer up to 2 min ahead + a back
        // buffer so a rebuffer/seek is instant; start playback after 2.5s.
        val loadControl = androidx.media3.exoplayer.DefaultLoadControl.Builder()
            .setBufferDurationsMs(
                /* minBufferMs = */ 30_000,
                /* maxBufferMs = */ 120_000,
                // Live starts sooner (faster zaps): it sits ~25 s behind the
                // edge, so the segments are already there to keep filling.
                /* bufferForPlaybackMs = */ if (mode == "live") 1_500 else 2_500,
                /* bufferForPlaybackAfterRebufferMs = */ 5_000,
            )
            .setBackBuffer(/* backBufferDurationMs = */ 30_000, /* retainBackBufferFromKeyframe = */ true)
            .build()
        ExoPlayer.Builder(context).setLoadControl(loadControl).build().apply {
            playWhenReady = true
            // Audio attributes still matter for routing, but focus itself
            // is requested/released manually (see the AudioManager
            // DisposableEffect below) instead of handleAudioFocus=true —
            // ExoPlayer's built-in AudioFocusManager paused instantly on
            // ANY focus signal, including the sub-second
            // AUDIOFOCUS_LOSS_TRANSIENT a SofaBaton remote's Bluetooth
            // reconnect throws (it grabs the mic via HFP). Manual handling
            // lets us debounce a blip that reverses itself before it ever
            // needs to touch playback.
            setAudioAttributes(
                androidx.media3.common.AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                    .build(),
                /* handleAudioFocus = */ false,
            )
            // Hold a wake lock for the duration of playback so the TV
            // screensaver doesn't kick in mid-stream. WAKE_MODE_NETWORK
            // also covers the case where the underlying socket would
            // otherwise drop on suspend.
            setWakeMode(C.WAKE_MODE_NETWORK)
            // Snap seeks to the nearest keyframe instead of decoding
            // frame-by-frame to the exact target (the EXACT default). On
            // this weak 10-bit-HEVC decoder EXACT seeks are what made
            // fwd/rewind crawl; keyframe seeks are near-instant, and being
            // within a couple seconds of the target is imperceptible for
            // the 15 s+ step sizes. (YouTube/Netflix keyframe-seek too.)
            setSeekParameters(androidx.media3.exoplayer.SeekParameters.CLOSEST_SYNC)
            addListener(object : Player.Listener {
                override fun onPlayerError(error: PlaybackException) {
                    // BehindLiveWindowException is recoverable: the HLS
                    // playlist moved past the segment we were playing. Jump
                    // back into the current window (bounded; reset on READY).
                    if (error.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW &&
                        behindLiveRetries < 3) {
                        behindLiveRetries++
                        vm.onLiveReconnect()
                        vm.onLiveUserAction()
                        seekToDefaultPosition()
                        prepare()
                        return
                    }
                    // Everything else: resume near the last good position
                    // (1/3/6/10 s backoff, one transcode fallback, then the
                    // Error screen with Retry/Back). 410 = displaced.
                    vm.onPlayerError(error.errorCode, httpStatusOf(error), currentPosition)
                }
            })
            // Auto-play next episode (#11) — when a series episode
            // reaches its natural end, navigate to the next one. Live
            // and movie modes never reach STATE_ENDED in practice
            // (live is endless, movies fall through to the credits and
            // the user typically backs out before STATE_ENDED) and
            // even if they did, vm.nextEpisode is null so onAutoNext
            // would be a no-op. Listener is separate from the error
            // listener above to keep concerns isolated.
            addListener(object : Player.Listener {
                override fun onRenderedFirstFrame() {
                    tilePreview?.handoffPlayerReady()
                    if (mode == "live") vm.onLiveFirstFrame()
                }
                override fun onIsPlayingChanged(isPlaying: Boolean) {
                    if (mode == "live") vm.onLivePlaying(isPlaying)
                }
                override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                    if (mode != "live") {
                        // Pause keep-alive: only a pause while the activity is started
                        // (liveStartedRef[0]), never at the end of the title.
                        if (!playWhenReady && liveStartedRef[0] &&
                            playbackState != Player.STATE_ENDED && playbackState != Player.STATE_IDLE) vm.onVodPaused()
                        else vm.stopPauseKeepalive(if (playWhenReady) "play" else "not-eligible")
                        return
                    }
                    // Pausing closes an open stall through the gate (setActive(false)),
                    // which also remembers it so the resume re-announce isn't a new one.
                    if (playWhenReady) vm.onLiveUserAction()
                    vm.setLiveGate(liveStartedRef[0], playWhenReady)
                    // A stall that began while paused sent no state change: re-announce it.
                    if (liveStartedRef[0] && playWhenReady && playbackState == Player.STATE_BUFFERING) vm.onLiveBuffering(true)
                }
                override fun onPositionDiscontinuity(
                    oldPosition: Player.PositionInfo,
                    newPosition: Player.PositionInfo,
                    reason: Int,
                ) {
                    if (mode == "live" && reason == Player.DISCONTINUITY_REASON_SEEK) vm.onLiveUserAction()
                }
                override fun onPlaybackStateChanged(playbackState: Int) {
                    // Stopped (error / reload): nothing paused to keep.
                    if (playbackState == Player.STATE_IDLE) vm.stopPauseKeepalive("idle")
                    if (mode == "live") {
                        // Any way out of BUFFERING (READY, IDLE on stop, ENDED) closes the stall.
                        vm.onLiveBuffering(playbackState == Player.STATE_BUFFERING && playWhenReady)
                    }
                    // A clean READY means the (re)prepare worked — clear the
                    // live-retry budget so a later, unrelated hiccup gets the
                    // full allowance again.
                    if (playbackState == Player.STATE_READY) {
                        behindLiveRetries = 0
                        endedNoAuto = false
                        vm.onPlaybackReady()
                    }
                    if (playbackState != Player.STATE_ENDED) return
                    vm.stopPauseKeepalive("ended")
                    if (mode == "live" && vm.catchup.value != null) {
                        vm.onCatchupEnded(currentPosition)
                        return
                    }
                    val next = vm.nextEpisode.value ?: return
                    if (vm.autoplay.next && !panelOpenRef[0]) goNext(next.id, next.ext, true) else endedNoAuto = true
                }
            })
        }
    }
    // Parental PIN: what "something is playing" means here.
    androidx.compose.runtime.DisposableEffect(exo) {
        val playing = {
            exo.playWhenReady && (exo.playbackState == Player.STATE_READY || exo.playbackState == Player.STATE_BUFFERING)
        }
        ProfileLock.register(playing)
        onDispose { ProfileLock.unregister(playing) }
    }

    // Live rescue gate: started + playWhenReady. Stopping (background) ends
    // the live session; the next start continues it.
    DisposableEffect(Unit) {
        val lifecycle = (context as? androidx.lifecycle.LifecycleOwner)?.lifecycle
        val obs = androidx.lifecycle.LifecycleEventObserver { _, event ->
            when (event) {
                androidx.lifecycle.Lifecycle.Event.ON_START -> {
                    liveStartedRef[0] = true
                    vm.setLiveGate(true, exo.playWhenReady)
                    if (exo.playWhenReady && exo.playbackState == Player.STATE_BUFFERING) vm.onLiveBuffering(true)
                    vm.onPauseKeepaliveForeground(
                        stillPaused = mode != "live" && !exo.playWhenReady &&
                            exo.playbackState != Player.STATE_ENDED && exo.playbackState != Player.STATE_IDLE,
                    )
                }
                androidx.lifecycle.Lifecycle.Event.ON_STOP -> {
                    liveStartedRef[0] = false
                    vm.setLiveGate(false, exo.playWhenReady)
                    // Backgrounded / screen off: no pause keep-alive (normal reaping applies).
                    vm.onPauseKeepaliveBackground()
                }
                else -> {}
            }
        }
        lifecycle?.addObserver(obs)
        onDispose { lifecycle?.removeObserver(obs) }
    }
    // Rescue handshake: stop the struggling copy first (one-stream account),
    // then let the VM resolve the new one. Collected, not state-keyed, so it
    // runs off the flow, never off a stale recomposition.
    LaunchedEffect(Unit) {
        vm.rescueTarget.collect { t ->
            if (t == null) return@collect
            if (!liveStartedRef[0] || !exo.playWhenReady) {
                vm.cancelRescue(t)
                return@collect
            }
            // Validated first; the player is stopped only for a switch that happens.
            vm.confirmRescue(t) {
                android.util.Log.i("LiveRescue", "stopping the player before switching to ${t.altId}")
                exo.stop()
            }
        }
    }

    // Manual audio focus, replacing handleAudioFocus=true above. A BT
    // reconnect (SofaBaton grabbing the mic via HFP) throws a transient,
    // sub-second focus loss that reverses itself almost immediately — but
    // ExoPlayer's own AudioFocusManager reacted to it instantly, pausing
    // and forcing a multi-second rebuffer for no real reason. No other app
    // on the TV holds MEDIA focus continuously the way a live stream does,
    // which is why Khouch was the only one visibly affected. Debounce
    // transient loss for a short grace window: if focus comes back before
    // the window elapses, we never touch playback at all; a real, sustained
    // loss (or a non-transient AUDIOFOCUS_LOSS) still pauses like before.
    //
    // `resumeOnRegain` must only ever trigger a resume WE decided to defer —
    // any explicit play/pause (remote key, auto-play-next, channel switch)
    // goes through userPlay()/userPause() below, which clear it. Otherwise
    // a focus regain could override a pause the user made on purpose during
    // the debounce window.
    val audioManager = remember {
        context.getSystemService(android.content.Context.AUDIO_SERVICE) as android.media.AudioManager
    }
    val focusHandler = remember { android.os.Handler(android.os.Looper.getMainLooper()) }
    var pendingFocusPause by remember { mutableStateOf<Runnable?>(null) }
    var resumeOnRegain by remember { mutableStateOf(false) }
    val mediaFocus = remember {
        com.khouch.tv.playback.MediaFocus(audioManager, focusHandler) { change ->
            when (change) {
                android.media.AudioManager.AUDIOFOCUS_GAIN -> {
                    pendingFocusPause?.let { focusHandler.removeCallbacks(it) }
                    pendingFocusPause = null
                    if (resumeOnRegain) {
                        resumeOnRegain = false
                        exo.playWhenReady = true
                    }
                }
                android.media.AudioManager.AUDIOFOCUS_LOSS -> {
                    pendingFocusPause?.let { focusHandler.removeCallbacks(it) }
                    pendingFocusPause = null
                    resumeOnRegain = false
                    exo.playWhenReady = false
                }
                android.media.AudioManager.AUDIOFOCUS_LOSS_TRANSIENT,
                android.media.AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                    val runnable = Runnable {
                        resumeOnRegain = true
                        exo.playWhenReady = false
                    }
                    pendingFocusPause = runnable
                    focusHandler.postDelayed(runnable, 1_500L)
                }
            }
        }
    }

    // Every explicit play/pause — remote key, auto-play-next, a fresh
    // channel/title becoming Ready — goes through these two so a focus
    // regain never fights a decision the user (or the app) already made,
    // and so resuming after a real AUDIOFOCUS_LOSS re-claims focus the way
    // handleAudioFocus=true used to (a bare exo.play() does not).
    fun userPause() {
        pendingFocusPause?.let { focusHandler.removeCallbacks(it) }
        pendingFocusPause = null
        resumeOnRegain = false
        exo.pause()
    }
    fun userPlay() {
        pendingFocusPause?.let { focusHandler.removeCallbacks(it) }
        pendingFocusPause = null
        resumeOnRegain = false
        mediaFocus.request()
        exo.play()
    }

    DisposableEffect(Unit) {
        val granted = mediaFocus.request() ==
            android.media.AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        if (!granted) {
            android.util.Log.w("PlayerScreen", "Audio focus request denied at player start")
        }
        onDispose {
            pendingFocusPause?.let { focusHandler.removeCallbacks(it) }
            mediaFocus.abandon()
        }
    }

    // Keep the screen on for the entire lifetime of the player screen.
    // The view-level PlayerView.keepScreenOn flag isn't honored by
    // every Android TV firmware — Sony Bravias and some Fire
    // TV builds tripped the launcher's daydream / ambient screensaver
    // mid-movie. Setting FLAG_KEEP_SCREEN_ON on the *Activity window*
    // is the recommended Android pattern and works on every TV
    // firmware we've tested.
    val activity = (context as? android.app.Activity)
    // Not while "Still watching?" waits, nor on the ended Up Next card (autoplay
    // off): whoever fell asleep gets a screensaver.
    DisposableEffect(activity, stillWatching, endedNoAuto) {
        if (stillWatching || endedNoAuto) return@DisposableEffect onDispose { }
        activity?.window?.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onDispose {
            activity?.window?.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    // Periodic progress posts while playback is alive. The onDispose
    // version fires only on player exit, which means a VPS restart
    // (CI auto-deploy) mid-movie used to drop the position entirely
    // — user came back, opened the same title, and it played from
    // 0:00. Every 30 s we now push the current position; the server
    // de-dupes via timestamp so the cost is minimal.
    LaunchedEffect(state, mode) {
        if (mode == "live" || state !is PlaybackState.Ready) return@LaunchedEffect
        while (true) {
            delay(30_000L)
            if (exo.isPlaying) {
                vm.recordProgress(exo.currentPosition, vm.progressDurationSec(exo.duration))
            }
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            // Capture position before any release work — it's only
            // valid while the player is still alive.
            // Closed from elsewhere: the spot is already saved and may be newer there.
            if (!remoteClosed[0]) vm.recordProgress(exo.currentPosition, vm.progressDurationSec(exo.duration))
            vm.stopPauseKeepalive("close")
            // ExoPlayer.release() must be called from the same thread
            // that owns the player (main), but it does ~200-500ms of
            // codec / surface teardown that — if run synchronously
            // here — stutters the nav exit animation and makes the
            // BACK press feel slow. Defer the whole tear-down to the
            // next main-thread frame so navigation pops first and the
            // user gets immediate "back" feedback. Audio cuts ~16 ms
            // later, well under the perception threshold.
            val player = exo
            android.os.Handler(android.os.Looper.getMainLooper()).post {
                runCatching {
                    player.stop()
                    player.clearMediaItems()
                    player.release()
                }
            }
        }
    }

    LaunchedEffect(state) {
        val s = state
        if (s is PlaybackState.Ready && !remoteClosed[0]) {
            when {
                // The archive playlist grows from 0: start there, not at its end.
                mode == "live" && vm.catchup.value != null ->
                    exo.setMediaSource(LivePlayback.catchupMediaSource(s.url), 0L)
                mode == "live" -> exo.setMediaSource(LivePlayback.mediaSource(context, s.url))
                s.isTranscode -> exo.setMediaItem(LivePlayback.vodTranscodeMediaItem(s.url))
                else -> exo.setMediaItem(MediaItem.fromUri(s.url))
            }
            exo.prepare()
            // Seek to the resume position read from userState.progress
            // on first prepare. consumeResumeMs returns 0 on subsequent
            // calls so a transcode-fallback re-prepare doesn't yank us
            // back to the resume point after the user has already
            // scrubbed away.
            val seekTo = vm.consumeResumeMs()
            if (seekTo > 0) exo.seekTo(seekTo)
            userPlay()
        } else {
            if (s is PlaybackState.Error) tilePreview?.handoffPlayerReady()
            // Loading / Error: the PlayerView is gone; make sure nothing
            // keeps playing (or holding the provider connection) behind it
            // (CH+/CH- ghost audio during Loading).
            exo.stop()
        }
    }

    DisposableEffect(exo) {
        vm.releasePlayer = {
            exo.stop()
            exo.clearMediaItems()
        }
        onDispose { vm.releasePlayer = {} }
    }
    // Speed: pitch is preserved; 1x at the live edge. Bitstream audio ignores
    // it, so the audio's format goes back to the VM (stereo transcode).
    LaunchedEffect(speed, catchup, state) {
        exo.setPlaybackSpeed(if (mode == "live" && catchup == null) 1f else speed)
    }
    DisposableEffect(exo, speed) {
        fun report() {
            val mime = exo.currentTracks.groups
                .firstOrNull { it.type == C.TRACK_TYPE_AUDIO && it.isSelected }
                ?.let { g -> (0 until g.length).firstOrNull { g.isTrackSelected(it) }?.let { g.getTrackFormat(it).sampleMimeType } }
            if (mime != null) vm.onAudioFormat(mime, exo.currentPosition)
        }
        val l = object : Player.Listener {
            override fun onTracksChanged(tracks: Tracks) = report()
        }
        exo.addListener(l)
        report()
        onDispose { exo.removeListener(l) }
    }
    // Position heartbeat for error recovery: the VM resumes near the last
    // good position. Only while the player is on the item this state
    // published, so a stale position can't pair with a fresh anchor.
    LaunchedEffect(state, mode) {
        val s = state
        if (s !is PlaybackState.Ready) return@LaunchedEffect
        while (true) {
            delay(500L)
            if (exo.isPlaying &&
                exo.currentMediaItem?.localConfiguration?.uri?.toString() == s.url) {
                vm.reportPosition(exo.currentPosition)
            }
        }
    }

    // CC (subtitle) menu state — declared here (ahead of the
    // onTracksChanged listener below, which populates ccGroups) rather
    // than alongside the quality/audio menu state further down, purely
    // because Kotlin local declarations must precede their use.
    var ccMenuOpen by remember { mutableStateOf(false) }
    var ccHighlight by remember { mutableStateOf(0) }
    var ccGroups by remember { mutableStateOf<List<Tracks.Group>>(emptyList()) }
    // Once the user makes an explicit choice (Off or a specific track),
    // stop the auto-enable-when-present logic in onTracksChanged from
    // overriding it — onTracksChanged fires again on every quality/audio
    // switch and manifest reload, and without this an explicit "Off"
    // would silently flip back on shortly after.
    var ccUserOverridden by remember { mutableStateOf(false) }
    var ccOff by remember { mutableStateOf(false) }
    val subUi by vm.subtitleUi.collectAsState()
    val subCues by vm.cues.collectAsState()
    val subOffsetMs by vm.subtitleOffsetMs.collectAsState()
    val subScale by vm.subtitleScale.collectAsState()
    val subFetch by vm.subtitleFetch.collectAsState()
    // Active server cue (overlay below); also echoed in the sheet while syncing.
    var subText by remember { mutableStateOf<String?>(null) }
    var subNear by remember { mutableStateOf(com.khouch.tv.playback.CueNeighbours()) }
    var syncAppliedAt by remember { mutableStateOf(0L) }
    // Leaving the Subtitles list writes a pending sync offset right away.
    LaunchedEffect(ccMenuOpen) { if (!ccMenuOpen) vm.flushSubtitleOffset() }
    val subItems = SubtitleMenu.items(
        if (vm.subtitlesSupported) subUi.options else emptyList(), ccGroups.size, subUi.selected != null,
    )
    var ccSelectedGroup by remember { mutableStateOf<Tracks.Group?>(null) }
    fun ccTrackLabel(g: Tracks.Group): String {
        val fmt = g.getTrackFormat(0)
        return fmt.label?.ifBlank { null } ?: fmt.language?.uppercase()?.ifBlank { null }
            ?: "Track ${ccGroups.indexOf(g) + 1}"
    }
    // Highlight to open the CC menu on. If the user already made an
    // explicit choice, restore it. Otherwise — before any explicit
    // choice — reflect whatever ExoPlayer actually auto-selected (per
    // the auto-enable-when-present default), not just "the first row":
    // a bare OK-press should confirm the status quo, not silently
    // switch to a different track than what's already playing.
    fun ccActiveEmbedded(): Int? = SubtitleMenu.activeEmbedded(
        ccOff, subUi.selected != null,
        ccSelectedGroup?.let { ccGroups.indexOf(it) } ?: -1,
        ccGroups.indexOfFirst { it.isTrackSelected(0) },
    )
    fun ccInitialHighlight(): Int = ccActiveEmbedded()?.plus(1) ?: 0
    // A genuinely new title (live channel hop via CHANNEL_UP/DOWN, or a
    // series auto-next-episode) must not inherit the previous title's CC
    // choice — vm.title only changes for an actual content switch, not a
    // same-title transcode-fallback re-prepare (StateFlow conflates
    // identical consecutive values), so this won't fire mid-playback.
    LaunchedEffect(title) {
        ccUserOverridden = false
        ccOff = false
        ccSelectedGroup = null
    }

    // CC: ExoPlayer surfaces available text tracks via Tracks; auto-
    // enabled by default when present (until the user makes an explicit
    // choice via the CC menu below — see ccUserOverridden). The picker
    // itself reuses the quality/audio menu machinery (RIGHT from Audio,
    // or the remote's CAPTIONS key) instead of a separate focus-owning
    // overlay, which is what previously broke BACK navigation here.
    //
    // Audio codec sanity: many Indian-panel channels broadcast AC3 /
    // E-AC3 / MP1 audio that the Chromecast's hardware decoder doesn't
    // support. Video plays fine and ExoPlayer doesn't raise a
    // PlaybackException, but the audio track is silently dropped — the
    // symptom is "video plays, no sound, on a subset of channels". If
    // the manifest advertises audio tracks but ExoPlayer can't select a
    // supported one, fall back to the server's transcoder which always
    // re-encodes to AAC 192k.
    LaunchedEffect(exo) {
        exo.addListener(object : Player.Listener {
            override fun onTracksChanged(tracks: Tracks) {
                ccGroups = tracks.groups.filter { it.type == C.TRACK_TYPE_TEXT && it.length > 0 }
                val hasText = ccGroups.isNotEmpty()
                // Only apply the auto-enable-when-present default before
                // the user has made an explicit CC choice — otherwise an
                // explicit "Off" gets silently re-enabled on the next
                // track-change event (quality switch, manifest reload).
                if (!ccUserOverridden) {
                    exo.trackSelectionParameters = exo.trackSelectionParameters.buildUpon()
                        .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, !hasText)
                        .build()
                }

                val audioGroups = tracks.groups.filter { it.type == C.TRACK_TYPE_AUDIO }
                // Transcode: learn its current track; direct play: highlight the track ExoPlayer chose.
                vm.onPlayerAudioTracks(
                    com.khouch.tv.playback.AudioSelection.selectedOrdinal(audioGroups.map { it.isSelected }),
                    audioGroups.size,
                )
                if (audioGroups.isNotEmpty()) {
                    // Check the track ExoPlayer actually *selected*, not
                    // "any track in any group is supported". A file can
                    // carry a stray AC3 track the device nominally lists
                    // while the default track it picked (a DTS / TrueHD
                    // surround mix, e.g. The Martian) plays silent — the
                    // old any-track test passed and never fell back, so
                    // the symptom was "video plays, no sound". If no
                    // selected audio track is supported, transcode.
                    val selectedAudioPlayable = audioGroups.any { g ->
                        (0 until g.length).any { i -> g.isTrackSelected(i) && g.isTrackSupported(i) }
                    }
                    if (!selectedAudioPlayable && state is PlaybackState.Ready
                        && !(state as PlaybackState.Ready).isTranscode) {
                        vm.fallbackToTranscode(exo.currentPosition, remember = true)
                    }
                }
            }
        })

        // Stuttering 10-bit HEVC that the decoder accepts but can't keep
        // up with raises no error, so the onPlayerError fallback never
        // sees it. Watch cumulative dropped frames instead and switch to
        // the transcoder once they cross the threshold. Live is excluded
        // — there a frame-drop spike is usually a network blip, not a
        // decode-perf wall, and the transcoder can't outrun a bad link.
        var droppedAccum = 0
        var lastDropMs = 0L
        exo.addAnalyticsListener(object : AnalyticsListener {
            override fun onDroppedVideoFrames(
                eventTime: AnalyticsListener.EventTime,
                droppedFrames: Int,
                elapsedMs: Long,
            ) {
                if (mode == "live") return
                val now = android.os.SystemClock.elapsedRealtime()
                // Decay: drops spaced further apart than the window aren't a
                // decode wall (a seek flush, a one-off hiccup, or the start of
                // a new title) — start the count over so only *sustained*
                // dropping accumulates.
                if (now - lastDropMs > DROPPED_FRAME_DECAY_MS) droppedAccum = 0
                lastDropMs = now
                droppedAccum += droppedFrames
                if (droppedAccum >= DROPPED_FRAME_FALLBACK_THRESHOLD
                    && state is PlaybackState.Ready
                    && !(state as PlaybackState.Ready).isTranscode) {
                    vm.fallbackToTranscode(exo.currentPosition, remember = true)
                }
            }
        })
    }

    // Compose-level key handling so DPAD_CENTER catches regardless of
    // which view inside PlayerView holds focus. The PlayerView's own
    // setOnKeyListener only fires when the View itself (not its
    // controller children) has focus, which isn't reliable after the
    // controller auto-hides at 5s. onPreviewKeyEvent fires first, so
    // we own the CENTER behavior end-to-end: toggle play/pause and
    // surface the controller overlay together.
    val playerViewRef = remember { mutableStateOf<PlayerView?>(null) }
    val focusReq = remember { FocusRequester() }
    // Settings > Subtitles: the custom overlay below and Media3's caption view
    // (embedded text tracks) both follow it.
    val subStyle by vm.subtitleStyle.collectAsState(initial = com.khouch.tv.playback.SubtitleStyle())
    LaunchedEffect(subStyle, playerViewRef.value) {
        playerViewRef.value?.subtitleView?.let { applyCaptionStyle(it, subStyle) }
    }
    // The ended Up Next card (autoplay off) lets the screen sleep.
    LaunchedEffect(endedNoAuto, playerViewRef.value) { playerViewRef.value?.keepScreenOn = !endedNoAuto }
    // Auto-focused "Up Next" card (#11). When visible during the last
    // ~20 s of a series episode, the card steals focus so OK skips
    // straight to the next episode. UP / LEFT / RIGHT defocus the card
    // back to the player without skipping. BACK still exits the player.
    val nextOverlayFocus = remember { FocusRequester() }
    var nextOverlayFocused by remember { mutableStateOf(false) }
    val nextEpState by vm.nextEpisode.collectAsState()
    // Remaining time from the TRUE duration (exo.duration on a growing
    // transcode is only the encoded-so-far length). null = unknown: no card.
    var remainingMs by remember { mutableStateOf<Long?>(null) }
    val showNextOverlay = mode == "series" &&
        nextEpState != null &&
        (endedNoAuto || remainingMs?.let { it in 1..20_000L } == true)
    LaunchedEffect(state, mode, nextEpState) {
        if (mode != "series" || nextEpState == null) return@LaunchedEffect
        if (state !is PlaybackState.Ready) return@LaunchedEffect
        while (true) {
            remainingMs = vm.remainingMs(exo.duration, exo.currentPosition)
            delay(1000L)
        }
    }
    LaunchedEffect(state) {
        if (state is PlaybackState.Ready) runCatching { focusReq.requestFocus() }
    }
    // Startup/stall watchdog: Media3 can swallow a load failure (empty HLS
    // variant list -> IndexOutOfBounds in LoadTask) and sit in BUFFERING
    // forever with no onPlayerError. Treat a long no-READY/no-progress stall
    // as a TRANSIENT timeout so the normal ladder runs (retry, transcode
    // fallback, Error screen). Keyed on the Ready state so each (re)resolve
    // starts a fresh timer.
    var stallFires by remember { androidx.compose.runtime.mutableIntStateOf(0) }
    LaunchedEffect(state) {
        if (state !is PlaybackState.Ready) return@LaunchedEffect
        // First stall gets the full allowance; after that each ladder step
        // (retry / transcode fallback) gets a short one so a dead channel
        // reaches the Error screen in ~2 min instead of ~4.5.
        val wd = com.khouch.tv.playback.StallWatchdog(
            // The server may take a while to open an archive stretch.
            if (vm.catchup.value != null) com.khouch.tv.playback.StallWatchdog.VOD_LIMIT_MS
            else if (stallFires == 0) com.khouch.tv.playback.StallWatchdog.limitFor(mode == "live")
            else com.khouch.tv.playback.StallWatchdog.RETRY_LIMIT_MS,
        )
        while (true) {
            delay(1_000L)
            if (remoteClosed[0]) break
            val stalled = wd.sample(
                nowMs = android.os.SystemClock.elapsedRealtime(),
                ready = exo.playbackState == Player.STATE_READY || exo.playbackState == Player.STATE_ENDED,
                wantsPlay = exo.playWhenReady,
                positionMs = exo.currentPosition,
            )
            if (stalled) {
                stallFires++
                vm.onPlayerError(PlaybackException.ERROR_CODE_TIMEOUT, 0, exo.currentPosition)
                break
            }
        }
    }

    // Seek by a fixed step on D-pad LEFT/RIGHT and the dedicated
    // media FF/REW keys. PlayerView's default time-bar handler scrubs
    // by 5% of duration per press (≈9 min on a 3-hour movie), which
    // makes precise seek-back impossible — onPreviewKeyEvent runs
    // before PlayerView's child views, so intercepting here keeps the
    // scrubber out of the picture entirely.
    //
    // Behavior:
    //  - Rapid presses are coalesced: each press adds to
    //    pendingSeekDeltaMs and resets a 250 ms debounce; only one
    //    real exo.seekTo() runs per burst, so HLS doesn't rebuffer
    //    once per tap.
    //  - Holding a key accelerates: KeyEvent.repeatCount grows on
    //    each repeat, and stepForRepeat picks bigger jumps the
    //    longer you hold (15s → 30s → 60s).
    //  - A pill overlay shows the running pending delta and the
    //    final delta after the seek commits; it fades after 800 ms.
    //  - A spinner overlays the player while ExoPlayer reports
    //    STATE_BUFFERING after the seek (HLS keyframe wait) so the
    //    screen doesn't look frozen.
    // ───── Seek + scrubber state (PlayerSeekController-equivalent, inline) ─────
    // Design notes: issue #8.
    // Key correctness rules:
    //   - pendingSeekDeltaMs is CLAMPED so an extra mash can never command
    //     a target past the source bounds (the old "20 mashes → crash" path)
    //   - acceleration tier = max(holdRepeatCount, mashFrequency) so both
    //     hold-the-key and mash-the-key escalate to +30 s / +60 s tiers
    //   - single in-flight reanchor: drop any reanchor call within 3 s of
    //     the previous one or while state is Loading
    //   - singleton watchdog: cancel the previous before starting a new one
    //   - lastGoodRealPosMs is captured on each successful Ready transition
    //     so a failed reanchor can fall back instead of restarting from 0
    //   - actionable scrubber: UP focuses it, LEFT/RIGHT preview, OK commits,
    //     BACK cancels
    val coScope = rememberCoroutineScope()
    var pendingSeekDeltaMs by remember { mutableStateOf(0L) }
    var seekJob by remember { mutableStateOf<Job?>(null) }
    var pillHideJob by remember { mutableStateOf<Job?>(null) }
    var isBuffering by remember { mutableStateOf(false) }
    var scrubberVisible by remember { mutableStateOf(false) }
    var scrubberHideJob by remember { mutableStateOf<Job?>(null) }
    var lastReanchorAtMs by remember { mutableStateOf(0L) }
    var watchdogJob by remember { mutableStateOf<Job?>(null) }
    var lastGoodRealPosMs by remember { mutableStateOf(0L) }
    val pressHistory = remember { mutableListOf<Long>() }
    // Scrubber focus mode — separate from the brief auto-show timer. While
    // scrubFocused is true, the player's main key handler routes everything
    // to the scrubber state instead of queueing seeks directly.
    var scrubFocused by remember { mutableStateOf(false) }
    var scrubPreviewMs by remember { mutableStateOf(0L) }
    // Quality menu (mirrors the web's quality picker). Opened with D-pad
    // DOWN on the main surface; UP/DOWN move the highlight, OK applies,
    // BACK closes. `qualityHighlight` is the row the D-pad cursor is on
    // (independent of the active selection so the user can browse).
    var qualityMenuOpen by remember { mutableStateOf(false) }
    // The single Options sheet (opened with DOWN). Rows: 0 Subtitles,
    // 1 Audio, 2 Quality, 3 Favourite (live only). OK on a row opens its
    // existing sub-list (the *MenuOpen flags below); BACK closes the
    // sub-list first, then the sheet, then the overlay.
    var optionsOpen by remember { mutableStateOf(false) }
    var optionsRow by remember { mutableStateOf(0) }
    // Series: the Episodes / Next episode / Options bar under the scrubber
    // (DOWN focuses it) and the in-player Episodes panel. Both are driven by
    // the root key handler, like the menus.
    val panelEpisodes by vm.panelEpisodes.collectAsState()
    var actionFocused by remember { mutableStateOf(false) }
    var actionIdx by remember { mutableStateOf(0) }
    var episodesOpen by remember { mutableStateOf(false) }
    var epSeason by remember { mutableStateOf(0) }
    var epHighlight by remember { mutableStateOf(0) }
    LaunchedEffect(Unit) { vm.loadEpisodesPanel() }
    // Keyed on the panel too: a card that appeared behind it takes focus once it closes.
    LaunchedEffect(showNextOverlay && !episodesOpen && !actionFocused) {
        if (showNextOverlay && !episodesOpen && !actionFocused) {
            // Tiny delay so the card actually exists in the tree
            // before we try to focus it (composition order race).
            delay(50L)
            runCatching { nextOverlayFocus.requestFocus() }
        }
    }
    var isFav by remember { mutableStateOf(false) }
    val epg by vm.epg.collectAsState()
    // Rows after Subtitles / Audio / Quality.
    val extraRows: List<OptionRow> = buildList {
        if (mode == "live") add(OptionRow.FAVOURITE)
        if (mode == "live" && vm.archiveSecs() > 0L) add(OptionRow.REWIND)
        if (mode != "live" || catchup != null) add(OptionRow.SPEED)
    }
    val optionRowCount = 3 + extraRows.size
    var rewindOpen by remember { mutableStateOf(false) }
    val rewind = remember { RewindPanelState() }
    backIntercept[0] = {
        if (rewindOpen) {
            if (!rewind.closeEarlier()) rewindOpen = false
            true
        } else false
    }
    // A zap or leaving the archive closes the panel.
    LaunchedEffect(state is PlaybackState.Error) { if (state is PlaybackState.Error) rewindOpen = false }
    val channelId by vm.channelId.collectAsState()
    // One guide request at a time; dropped when the panel or the channel goes.
    val rewindJob = remember { arrayOf<kotlinx.coroutines.Job?>(null) }
    LaunchedEffect(channelId) { rewindOpen = false }
    LaunchedEffect(rewindOpen) { if (!rewindOpen) rewindJob[0]?.cancel() }
    // The wall-clock second being watched.
    fun watchedSec(): Long = catchup?.let { it + exo.currentPosition / 1000 }
        ?: (System.currentTimeMillis() - (exo.currentLiveOffset.takeIf { it != C.TIME_UNSET && it > 0 } ?: 0L)) / 1000
    fun rewindSeek(target: Long) {
        val now = System.currentTimeMillis() / 1000
        val pos = watchedSec()
        val start = catchup
        val delta = (target - pos) * 1000
        val local = exo.currentPosition + delta
        when {
            // Within what the player already holds.
            start != null && target >= start && local < exo.bufferedPosition - 2_000 -> exo.seekTo(local.coerceAtLeast(0L))
            start == null && delta < 0 && delta >= -30_000 && local >= 0 -> exo.seekTo(local)
            // Forward again after a step back inside the live buffer.
            start == null && delta > 0 ->
                if (com.khouch.tv.playback.RewindRules.isLive(target, now) || local >= exo.bufferedPosition) exo.seekToDefaultPosition()
                else exo.seekTo(local)
            start != null && com.khouch.tv.playback.RewindRules.isLive(target, now) -> vm.goLive()
            // A short step back from live the buffer can't serve: the nearest the archive has.
            start == null && delta < 0 -> vm.rewindTo(minOf(target, now - 30))
            start != null -> vm.rewindTo(target)
        }
    }
    fun openRewind() {
        if (vm.archiveSecs() <= 0L) return
        optionsOpen = false
        rewind.open(watchedSec())
        rewindOpen = true
    }
    fun runRewind(action: RewindAction) {
        when (action) {
            is RewindAction.Jump -> rewindSeek(watchedSec() + action.secs)
            is RewindAction.Seek -> { rewindSeek(action.atSec); rewindOpen = false }
            is RewindAction.Replay -> { vm.rewindTo(action.startSec); rewindOpen = false }
            RewindAction.StartOver -> if (rewindJob[0]?.isActive != true) rewindJob[0] = coScope.launch {
                val pos = watchedSec()
                val cur = vm.programmes().lastOrNull { it.startTs <= pos && it.stopTs > pos }
                if (cur == null) android.widget.Toast.makeText(context, "No guide information for this programme", android.widget.Toast.LENGTH_SHORT).show()
                else { vm.rewindTo(cur.startTs); rewindOpen = false }
            }
            RewindAction.Earlier -> if (rewindJob[0]?.isActive != true) rewindJob[0] = coScope.launch {
                val list = vm.programmes().asReversed()
                if (list.isEmpty()) android.widget.Toast.makeText(context, "No earlier programmes in the guide", android.widget.Toast.LENGTH_SHORT).show()
                else rewind.showEarlier(list)
            }
            RewindAction.GoLive -> {
                if (catchup != null) vm.goLive() else exo.seekToDefaultPosition()
                rewindOpen = false
            }
            RewindAction.Close -> rewindOpen = false
            RewindAction.None -> {}
        }
    }
    var qualityHighlight by remember { mutableStateOf(0) }
    // Tracks the PlayerView controller's visibility so the Quality/Audio
    // pill rides with the controls (appears when they're up, auto-hides
    // with them) instead of sitting on screen permanently during clean
    // playback. Set from the controller-visibility listener below.
    var controlsVisible by remember { mutableStateOf(false) }
    // Audio-track menu, a sibling of the quality menu. Opened with D-pad
    // RIGHT on the main surface (only when >1 track exists); UP/DOWN move
    // the highlight, OK applies, BACK/RIGHT close. `audioHighlight` is the
    // row the cursor sits on, independent of the active selection.
    var audioMenuOpen by remember { mutableStateOf(false) }
    LaunchedEffect(state) {
        if (state !is PlaybackState.Ready) {
            qualityMenuOpen = false
            audioMenuOpen = false
            ccMenuOpen = false
            optionsOpen = false
            scrubFocused = false
            actionFocused = false
            episodesOpen = false
        }
    }
    var audioHighlight by remember { mutableStateOf(0) }
    val audioTracks by vm.audioTracks.collectAsState()
    val audioTrack by vm.audioTrack.collectAsState()
    fun showScrubberBriefly() {
        scrubberVisible = true
        scrubberHideJob?.cancel()
        scrubberHideJob = coScope.launch { delay(3000L); scrubberVisible = false }
    }
    val transcodeAnchorMs by vm.transcodeAnchorMs.collectAsState()
    val fullDurMsState by vm.fullDurationMs.collectAsState()

    // Real position = transcode anchor + ExoPlayer position. Used for
    // both the scrubber and the resume-progress recording path.
    fun realPosMsNow(): Long =
        (transcodeAnchorMs + exo.currentPosition.coerceAtLeast(0L)).coerceAtLeast(0L)

    // Prefer the panel-supplied full duration; fall back to exo.duration
    // (which on a transcoded HLS playlist only reflects the encoded-so-far
    // length and would clamp seeks wrongly to 14 min on a 2 h movie).
    fun bestDurMsNow(): Long {
        if (fullDurMsState > 0L) return fullDurMsState
        return exo.duration.takeIf { it > 0 } ?: 0L
    }

    // This player as the phone remote / continue-here see it (remote/Remote.kt).
    val remoteSource = remember {
        object : com.khouch.tv.remote.RemoteSource {
            var onSnapshot: () -> com.khouch.tv.remote.RemotePlaying? = { null }
            var onCommand: (com.khouch.tv.remote.RemoteCommand) -> Unit = {}
            override fun snapshot() = onSnapshot()
            override fun command(c: com.khouch.tv.remote.RemoteCommand) = onCommand(c)
            var onClose: () -> Unit = {}
            var closed = false
            override fun close() = onClose()
        }
    }

    // Acceleration tier from press history. Holding a key increments the
    // OS-emitted repeatCount; mashing the key keeps repeatCount=0 but
    // produces many press events in quick succession. Take the worse of
    // the two — both UX patterns should produce the same +30/+60 ladder.
    fun stepForBurst(repeatCount: Int): Long {
        val now = System.currentTimeMillis()
        pressHistory.removeAll { now - it > 1_500L }
        pressHistory.add(now)
        val tier = maxOf(repeatCount, pressHistory.size)
        return when {
            tier < 4 -> 15_000L
            tier < 10 -> 30_000L
            else -> 60_000L
        }
    }

    // Commit any seek (from the press-mash debounce OR the scrubber's OK)
    // through one path so the anti-hang rules apply uniformly.
    fun commitSeekToRealMs(targetRealMs: Long) {
        val isTranscoded = (state as? PlaybackState.Ready)?.isTranscode == true
        val curAnchor = transcodeAnchorMs
        val exoTarget = targetRealMs - curAnchor
        val exoDur = exo.duration
        val outOfWindow = isTranscoded &&
            (exoTarget < 0L || (exoDur > 0 && exoTarget > exoDur - 1_000L))
        val now = System.currentTimeMillis()
        val recentReanchor = now - lastReanchorAtMs < 3_000L
        val isLoading = state is PlaybackState.Loading

        if (outOfWindow) {
            // Single in-flight reanchor. Drop if one is already in flight
            // or fired within the last 3 s; the user's last delta will be
            // captured on the next non-coalesced press.
            if (recentReanchor || isLoading) return
            lastReanchorAtMs = now
            vm.reanchorTranscode((targetRealMs / 1000L).toInt())
            return
        }
        val clampedExoTarget = if (exoDur > 0)
            exoTarget.coerceIn(0L, exoDur - 1_000L)
        else exoTarget.coerceAtLeast(0L)
        exo.seekTo(clampedExoTarget)
        playerViewRef.value?.showController()

        // Singleton "stuck buffering" watchdog. Replaces the per-seek
        // launch that used to fire 10 watchdogs after 10 mashes and
        // produce a reanchor stampede.
        watchdogJob?.cancel()
        if (!isTranscoded) {
            watchdogJob = coScope.launch {
                delay(8_000L)
                if (exo.playbackState == Player.STATE_BUFFERING) {
                    if (System.currentTimeMillis() - lastReanchorAtMs >= 3_000L) {
                        lastReanchorAtMs = System.currentTimeMillis()
                        vm.reanchorTranscode((targetRealMs / 1000L).toInt())
                    }
                }
            }
        }
    }

    // Re-bound every composition so the phone remote sees current values.
    remoteSource.onSnapshot = snapshot@{
        if (remoteSource.closed || state is PlaybackState.Error) return@snapshot null
        val live = mode == "live"
        val ready = state is PlaybackState.Ready
        com.khouch.tv.remote.RemotePlaying(
            mode = mode,
            id = vm.currentStreamId().toString(),
            ext = ext,
            seriesId = parentId.takeIf { mode == "series" && it > 0 }?.toString(),
            title = title,
            positionMs = if (live) 0L else if (ready && exo.currentPosition > 0) realPosMsNow()
                else maxOf(vm.resumeMs.value, spot, 0L),
            durationMs = if (live) 0L else bestDurMsNow(),
            paused = ready && !exo.playWhenReady,
            canNext = mode == "series" && nextEpState != null && onAutoNext != null,
        )
    }
    remoteSource.onCommand = command@{ c ->
        com.khouch.tv.playback.StillWatching.onUserInteraction()
        val seekable = mode != "live" && state is PlaybackState.Ready
        when (c.type) {
            "pause" -> userPause()
            "resume" -> userPlay()
            "seek", "skip" -> if (seekable) {
                val dur = bestDurMsNow()
                val to = if (c.type == "seek") c.positionMs ?: return@command else realPosMsNow() + (c.deltaMs ?: 0L)
                commitSeekToRealMs(if (dur > 0) to.coerceIn(0L, (dur - 5_000L).coerceAtLeast(0L)) else to.coerceAtLeast(0L))
            }
            "next" -> nextEpState?.let { goNext(it.id, it.ext, false) }
        }
    }
    val tvRemote: com.khouch.tv.remote.TvRemote = org.koin.compose.koinInject()
    // Stopped from elsewhere: save the spot and release now. Compose may be
    // paused (app in the background), so don't wait for the screen to leave.
    remoteSource.onClose = {
        if (!remoteSource.closed) {
            vm.recordProgress(exo.currentPosition, vm.progressDurationSec(exo.duration))
            vm.stopPauseKeepalive("remote")
            vm.closeForRemote()
            remoteSource.closed = true
            remoteClosed[0] = true
            exo.stop()
            exo.clearMediaItems()
            userPause()
            tvRemote.agent.detach(remoteSource)
            doBack()
        }
    }
    DisposableEffect(Unit) {
        tvRemote.agent.attach(remoteSource)
        onDispose { tvRemote.agent.detach(remoteSource) }
    }

    // Press-mash entry point. Clamps the pending delta to source bounds
    // BEFORE the 250 ms debounce so the user can mash forever without
    // ever commanding a target past the end of the file.
    fun queueSeek(direction: Int, repeatCount: Int) {
        val step = stepForBurst(repeatCount)
        val proposed = pendingSeekDeltaMs + step * direction
        val cur = realPosMsNow()
        val dur = bestDurMsNow()
        val minDelta = -cur
        val maxDelta = if (dur > 0) (dur - 5_000L - cur) else Long.MAX_VALUE
        pendingSeekDeltaMs = proposed.coerceIn(minDelta, maxDelta)
        pillHideJob?.cancel()
        seekJob?.cancel()
        seekJob = coScope.launch {
            delay(250L)
            val target = (realPosMsNow() + pendingSeekDeltaMs).let {
                if (dur > 0) it.coerceIn(0L, dur - 5_000L) else it.coerceAtLeast(0L)
            }
            commitSeekToRealMs(target)
            pillHideJob = coScope.launch {
                delay(800L)
                pendingSeekDeltaMs = 0L
            }
        }
    }

    // Scrubber focus mode helpers. Enter via D-pad UP on the main surface.
    // Exit via BACK (cancel) or OK (commit).
    fun enterScrubMode() {
        scrubPreviewMs = realPosMsNow()
        scrubFocused = true
        scrubberVisible = true
        scrubberHideJob?.cancel() // don't auto-hide while in scrub mode
    }
    fun exitScrubMode(commit: Boolean) {
        if (commit) {
            val dur = bestDurMsNow()
            val target = if (dur > 0) scrubPreviewMs.coerceIn(0L, dur - 5_000L) else scrubPreviewMs
            commitSeekToRealMs(target)
        }
        scrubFocused = false
        showScrubberBriefly() // re-arm the auto-hide
    }
    fun scrubMove(direction: Int, repeatCount: Int) {
        val step = stepForBurst(repeatCount)
        val dur = bestDurMsNow()
        val target = (scrubPreviewMs + step * direction).let {
            if (dur > 0) it.coerceIn(0L, dur - 5_000L) else it.coerceAtLeast(0L)
        }
        scrubPreviewMs = target
    }

    // Buffering listener — STATE_BUFFERING fires while ExoPlayer
    // waits for the next keyframe after a seek, especially on HLS
    // transcodes. The spinner gives the user feedback that something
    // is happening when the screen would otherwise be frozen. We
    // also snapshot the real position into lastGoodRealPosMs on each
    // STATE_READY so a failing reanchor can fall back to the last
    // known-good moment instead of restarting from 0.
    DisposableEffect(exo) {
        val l = object : Player.Listener {
            override fun onPlaybackStateChanged(s: Int) {
                isBuffering = s == Player.STATE_BUFFERING
                if (s == Player.STATE_READY) {
                    val cur = realPosMsNow()
                    if (cur > 0) lastGoodRealPosMs = cur
                }
            }
        }
        exo.addListener(l)
        onDispose { exo.removeListener(l) }
    }
    // Cancel the singleton watchdog when the screen disposes so it
    // doesn't fire a reanchor against a destroyed player.
    DisposableEffect(Unit) {
        onDispose { watchdogJob?.cancel(); seekJob?.cancel(); pillHideJob?.cancel() }
    }

    fun openOptions() {
        optionsRow = 0
        isFav = vm.isFavorite()
        optionsOpen = true
        playerViewRef.value?.showController()
    }
    val barActions = PlayerEpisodes.actions(
        hasEpisodes = vm.episodesSupported && onAutoNext != null && panelEpisodes.isNotEmpty(),
        hasNext = nextEpState != null && onAutoNext != null,
    )
    // Movies / live / disk have only Options: DOWN keeps opening the sheet.
    val hasActionBar = mode == "series" && barActions.size > 1
    // The bar never holds the remote while it isn't drawn or an item went away.
    LaunchedEffect(hasActionBar, barActions.size) {
        if (!hasActionBar) actionFocused = false
        actionIdx = actionIdx.coerceIn(0, (barActions.size - 1).coerceAtLeast(0))
    }
    panelOpenRef[0] = episodesOpen
    fun openEpisodes() {
        vm.loadEpisodesPanel()
        // The panel hides the Up Next card: never leave focus on it.
        if (nextOverlayFocused) { nextOverlayFocused = false; runCatching { focusReq.requestFocus() } }
        val cur = vm.playingEpisodeId()
        epSeason = PlayerEpisodes.openingSeason(panelEpisodes, cur) ?: return
        epHighlight = PlayerEpisodes.highlightFor(panelEpisodes, epSeason, cur)
        actionFocused = false
        episodesOpen = true
    }
    fun runAction(a: PlayerEpisodes.Action) {
        actionFocused = false
        when (a) {
            PlayerEpisodes.Action.EPISODES -> openEpisodes()
            PlayerEpisodes.Action.NEXT -> nextEpState?.let { goNext(it.id, it.ext, false) }
            PlayerEpisodes.Action.OPTIONS -> openOptions()
        }
    }
    // The bar lets go of the remote after a while without a key.
    LaunchedEffect(actionFocused, actionIdx) {
        if (!actionFocused) return@LaunchedEffect
        delay(8_000L)
        actionFocused = false
    }
    fun togglePlayPause() {
        when {
            exo.isPlaying -> userPause()
            exo.playbackState == Player.STATE_IDLE ||
            exo.playerError != null -> {
                // The VM owns recovery while a backoff is pending.
                if (!vm.retryPending) {
                    exo.prepare()
                    userPlay()
                }
            }
            else -> userPlay()
        }
        playerViewRef.value?.showController()
        showScrubberBriefly()
    }

    // --- Skip intro / credits (server markers; null = no button) and the
    // credits countdown to the next episode (series with a next episode).
    // Scrubbing / seeking / a menu / the Up Next card: the skip area waits.
    fun skipBusyNow(): Boolean = scrubFocused || pendingSeekDeltaMs != 0L || optionsOpen || qualityMenuOpen ||
        audioMenuOpen || ccMenuOpen || nextOverlayFocused || actionFocused || episodesOpen
    val markers by vm.markers.collectAsState()
    var skip by remember { mutableStateOf<com.khouch.tv.playback.SkipAction?>(null) }
    // Credits played so far while the countdown runs; null = not in the credits.
    var creditsPlayedMs by remember { mutableStateOf<Long?>(null) }
    // "Watch credits": no countdown for the rest of this episode.
    var creditsDismissed by remember { mutableStateOf(false) }
    LaunchedEffect(state, markers, nextEpState) {
        val m = markers
        if (state !is PlaybackState.Ready || m == null) { skip = null; creditsPlayedMs = null; return@LaunchedEffect }
        var lastTick = android.os.SystemClock.elapsedRealtime()
        while (true) {
            val posSec = realPosMsNow() / 1000.0
            val durSec = bestDurMsNow() / 1000.0
            val ne = nextEpState
            val hasNext = mode == "series" && ne != null && onAutoNext != null
            skip = com.khouch.tv.playback.SkipLogic.action(m, posSec, durSec, hasNext)
            val inCredits = hasNext && !creditsDismissed && com.khouch.tv.playback.SkipLogic.inCredits(m, posSec, durSec)
            // Counts only while playing and nobody is scrubbing / in a menu (a paused
            // screen never advances on its own). Real elapsed time, so a restarted loop adds nothing.
            val now = android.os.SystemClock.elapsedRealtime()
            val step = (now - lastTick).coerceIn(0L, 1_000L)
            lastTick = now
            // Autoplay off: the card shows without counting down.
            creditsPlayedMs = if (!inCredits) null
                else (creditsPlayedMs ?: 0L) + if (vm.autoplay.next && exo.isPlaying && !skipBusyNow()) step else 0L
            if (vm.autoplay.next && creditsPlayedMs?.let { com.khouch.tv.playback.SkipLogic.countdownLeft(it) } == 0 && ne != null) {
                creditsPlayedMs = null
                userPause()
                vm.stopPauseKeepalive("next")
                goNext(ne.id, ne.ext, true)
                break
            }
            delay(500L)
        }
    }
    val creditsLeft = creditsPlayedMs?.let { com.khouch.tv.playback.SkipLogic.countdownLeft(it) }
    // What the skip area shows: the credits countdown, a Skip intro / recap
    // button, or nothing. Its key changes per span so a dismissed one stays dismissed.
    val skipKey = when {
        creditsLeft != null -> "credits"
        skip?.let { it.kind != com.khouch.tv.playback.SkipKind.CREDITS } == true -> "${skip?.kind}:${skip?.targetSec}"
        else -> null
    }
    // The skip area holds the remote (OK skips) when it appears, except while
    // the user is scrubbing / seeking or in a menu; it takes it once they're done.
    // A direction key hands the remote back for the rest of that span.
    var skipFocused by remember { mutableStateOf(false) }
    var skipDismissedKey by remember { mutableStateOf<String?>(null) }
    // Countdown buttons: 0 = Watch credits, 1 = Next episode.
    var creditsButton by remember { mutableStateOf(1) }
    val skipBusy = skipBusyNow()
    LaunchedEffect(skipKey, skipBusy, skipDismissedKey) {
        skipFocused = skipKey != null && !skipBusy && skipDismissedKey != skipKey
        if (skipKey == "credits" && skipFocused) creditsButton = 1
    }

    // --- Trick-play: the frame at the scrub position above the scrubber.
    val trickplay by vm.trickplay.collectAsState()
    // (frame second, bitmap): the latest fetched frame, shown until the wanted one arrives.
    var scrubFrame by remember { mutableStateOf<Pair<Double, androidx.compose.ui.graphics.ImageBitmap>?>(null) }
    // A finished scrub forgets its frame: the next one never opens on a stale picture.
    val scrubbingNow = scrubFocused || pendingSeekDeltaMs != 0L
    LaunchedEffect(scrubbingNow) { if (!scrubbingNow) scrubFrame = null }

    // Nothing else is focusable while the stream is held back: the prompt's keys
    // arrive through the root handler below. Retried: during the nav transition
    // from the previous screen the first request can be dropped (seen on the
    // emulator: the first OK only woke focus up).
    var rootFocused by remember { mutableStateOf(false) }
    // The countdown replaces the Up Next card: if that card held focus it is gone, so
    // clear its flag (else the countdown would wait on it forever) and refocus the root.
    LaunchedEffect(creditsLeft != null) {
        if (creditsLeft != null) {
            nextOverlayFocused = false
            if (!rootFocused) runCatching { focusReq.requestFocus() }
        }
    }
    LaunchedEffect(stillWatching) {
        if (!stillWatching) return@LaunchedEffect
        repeat(40) {
            delay(50L)
            if (rootFocused) return@LaunchedEffect
            runCatching { focusReq.requestFocus() }
        }
    }

    Box(modifier = Modifier
        .fillMaxSize()
        .background(Color.Black)
        .focusRequester(focusReq)
        .onFocusChanged { rootFocused = it.isFocused }
        .focusable()
        .onPreviewKeyEvent { e ->
            if (e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
            // Any remote key is user input: resets the "Still watching?" run.
            com.khouch.tv.playback.StillWatching.onUserInteraction()
            if (stillWatching) {
                // BACK leaves; any other key continues (and opens the stream).
                when (e.nativeKeyEvent.keyCode) {
                    android.view.KeyEvent.KEYCODE_BACK,
                    android.view.KeyEvent.KEYCODE_ESCAPE -> doBack()
                    else -> if (e.nativeKeyEvent.repeatCount == 0) stillWatching = false
                }
                return@onPreviewKeyEvent true
            }
            // "Switched to <copy>": OK goes back to the original copy.
            // Not while a menu owns the D-pad (OK applies its highlight there).
            if (rescueUndo != null && !rewindOpen && e.nativeKeyEvent.repeatCount == 0 &&
                !qualityMenuOpen && !audioMenuOpen && !optionsOpen && !ccMenuOpen &&
                (e.nativeKeyEvent.keyCode == android.view.KeyEvent.KEYCODE_DPAD_CENTER ||
                    e.nativeKeyEvent.keyCode == android.view.KeyEvent.KEYCODE_ENTER)) {
                vm.undoRescue()
                return@onPreviewKeyEvent true
            }
            // Rewind panel (live catch-up): owns the D-pad while open.
            if (rewindOpen) {
                val k = e.nativeKeyEvent.keyCode
                if (k == android.view.KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE) togglePlayPause()
                else runRewind(rewind.onKey(k, e.nativeKeyEvent.repeatCount, watchedSec(), vm.archiveSecs()))
                return@onPreviewKeyEvent true
            }
            // Loading / Error: none of the player controls apply. BACK exits,
            // CH+/CH- still hop channels; everything else (DPAD, OK) goes to
            // the focused Retry / Back buttons on the Error screen.
            if (state !is PlaybackState.Ready) {
                return@onPreviewKeyEvent when (e.nativeKeyEvent.keyCode) {
                    android.view.KeyEvent.KEYCODE_BACK,
                    android.view.KeyEvent.KEYCODE_ESCAPE -> { doBack(); true }
                    android.view.KeyEvent.KEYCODE_CHANNEL_UP -> { vm.changeChannel(+1); true }
                    android.view.KeyEvent.KEYCODE_CHANNEL_DOWN -> { vm.changeChannel(-1); true }
                    // Surfing keeps going through a dead / still-connecting
                    // channel (Retry / Back sit side by side: LEFT/RIGHT).
                    android.view.KeyEvent.KEYCODE_DPAD_UP -> if (mode == "live") {
                        if (e.nativeKeyEvent.repeatCount == 0) vm.changeChannel(+1); true
                    } else false
                    android.view.KeyEvent.KEYCODE_DPAD_DOWN -> if (mode == "live") {
                        if (e.nativeKeyEvent.repeatCount == 0) vm.changeChannel(-1); true
                    } else false
                    else -> {
                        val d = com.khouch.tv.ui.live.digitForKeyCode(e.nativeKeyEvent.keyCode)
                        if (mode == "live" && d != null) { vm.jumpToFavourite(d); true } else false
                    }
                }
            }
            // Episodes panel: UP / DOWN move inside the season, LEFT / RIGHT switch
            // season, OK plays the episode (the playing one just closes it), BACK closes.
            if (episodesOpen) {
                val rows = PlayerEpisodes.inSeason(panelEpisodes, epSeason)
                val k = e.nativeKeyEvent.keyCode
                when (k) {
                    android.view.KeyEvent.KEYCODE_DPAD_UP,
                    android.view.KeyEvent.KEYCODE_DPAD_DOWN ->
                        epHighlight = PlayerEpisodes.moveRow(epHighlight, if (k == android.view.KeyEvent.KEYCODE_DPAD_UP) -1 else 1, rows.size)
                    android.view.KeyEvent.KEYCODE_DPAD_LEFT,
                    android.view.KeyEvent.KEYCODE_DPAD_RIGHT -> if (e.nativeKeyEvent.repeatCount == 0) {
                        PlayerEpisodes.stepSeason(PlayerEpisodes.seasons(panelEpisodes), epSeason,
                            if (k == android.view.KeyEvent.KEYCODE_DPAD_LEFT) -1 else 1)?.let { s2 ->
                            epSeason = s2
                            epHighlight = PlayerEpisodes.highlightFor(panelEpisodes, s2, vm.playingEpisodeId())
                        }
                    }
                    android.view.KeyEvent.KEYCODE_DPAD_CENTER,
                    android.view.KeyEvent.KEYCODE_ENTER -> if (e.nativeKeyEvent.repeatCount == 0) {
                        val pick = rows.getOrNull(epHighlight)
                        episodesOpen = false
                        // A watched pick starts over (its saved position is at the end).
                        if (pick != null && pick.id != vm.playingEpisodeId()) {
                            goEpisode(pick.id.toInt(), pick.ext, false, pick.watched)
                        }
                    }
                    android.view.KeyEvent.KEYCODE_BACK,
                    android.view.KeyEvent.KEYCODE_ESCAPE -> episodesOpen = false
                    // Play / pause and the media keys keep working behind the panel.
                    android.view.KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> togglePlayPause()
                }
                return@onPreviewKeyEvent true
            }
            // Action bar (series): LEFT / RIGHT move, OK runs the item, UP / BACK
            // hand the remote back to the player.
            // Any other key (play / pause, media keys) lets go of the bar and acts as usual.
            if (actionFocused) {
                val n = barActions.size
                var handled = true
                when (e.nativeKeyEvent.keyCode) {
                    android.view.KeyEvent.KEYCODE_DPAD_LEFT -> actionIdx = (actionIdx - 1).coerceIn(0, n - 1)
                    android.view.KeyEvent.KEYCODE_DPAD_RIGHT -> actionIdx = (actionIdx + 1).coerceIn(0, n - 1)
                    android.view.KeyEvent.KEYCODE_DPAD_CENTER,
                    android.view.KeyEvent.KEYCODE_ENTER -> if (e.nativeKeyEvent.repeatCount == 0) {
                        barActions.getOrNull(actionIdx)?.let { runAction(it) }
                    }
                    android.view.KeyEvent.KEYCODE_DPAD_UP,
                    android.view.KeyEvent.KEYCODE_BACK,
                    android.view.KeyEvent.KEYCODE_ESCAPE -> actionFocused = false
                    android.view.KeyEvent.KEYCODE_DPAD_DOWN -> {}
                    else -> { actionFocused = false; handled = false }
                }
                if (handled) return@onPreviewKeyEvent true
            }
            // While the quality menu is open it owns the D-pad: UP/DOWN
            // move the highlight, OK applies the highlighted preset
            // (re-resolved at the current source position so playback
            // doesn't restart at 0:00), BACK / LEFT close it.
            if (qualityMenuOpen) {
                when (e.nativeKeyEvent.keyCode) {
                    android.view.KeyEvent.KEYCODE_DPAD_UP -> {
                        qualityHighlight = (qualityHighlight - 1 + QUALITY_OPTIONS.size) % QUALITY_OPTIONS.size
                        return@onPreviewKeyEvent true
                    }
                    android.view.KeyEvent.KEYCODE_DPAD_DOWN -> {
                        qualityHighlight = (qualityHighlight + 1) % QUALITY_OPTIONS.size
                        return@onPreviewKeyEvent true
                    }
                    android.view.KeyEvent.KEYCODE_DPAD_CENTER,
                    android.view.KeyEvent.KEYCODE_ENTER -> {
                        vm.setQuality(QUALITY_OPTIONS[qualityHighlight].key, realPosMsNow())
                        qualityMenuOpen = false
                        optionsOpen = false
                        return@onPreviewKeyEvent true
                    }
                    android.view.KeyEvent.KEYCODE_BACK,
                    android.view.KeyEvent.KEYCODE_ESCAPE,
                    android.view.KeyEvent.KEYCODE_DPAD_LEFT,
                    android.view.KeyEvent.KEYCODE_DPAD_RIGHT -> {
                        qualityMenuOpen = false
                        return@onPreviewKeyEvent true
                    }
                }
                return@onPreviewKeyEvent true
            }
            // Audio-track menu — sibling of the quality menu. UP/DOWN move
            // the highlight, OK applies the track (re-resolved at the
            // current source position so playback doesn't restart at
            // 0:00), LEFT slides back to Quality, BACK/RIGHT close.
            if (audioMenuOpen) {
                val n = audioTracks.size.coerceAtLeast(1)
                when (e.nativeKeyEvent.keyCode) {
                    android.view.KeyEvent.KEYCODE_DPAD_UP -> {
                        audioHighlight = (audioHighlight - 1 + n) % n
                        return@onPreviewKeyEvent true
                    }
                    android.view.KeyEvent.KEYCODE_DPAD_DOWN -> {
                        audioHighlight = (audioHighlight + 1) % n
                        return@onPreviewKeyEvent true
                    }
                    android.view.KeyEvent.KEYCODE_DPAD_CENTER,
                    android.view.KeyEvent.KEYCODE_ENTER -> {
                        audioTracks.getOrNull(audioHighlight)?.let {
                            vm.setAudioTrack(it.index, realPosMsNow())
                        }
                        audioMenuOpen = false
                        optionsOpen = false
                        return@onPreviewKeyEvent true
                    }
                    android.view.KeyEvent.KEYCODE_DPAD_LEFT,
                    android.view.KeyEvent.KEYCODE_DPAD_RIGHT -> {
                        audioMenuOpen = false
                        return@onPreviewKeyEvent true
                    }
                    android.view.KeyEvent.KEYCODE_BACK,
                    android.view.KeyEvent.KEYCODE_ESCAPE -> {
                        audioMenuOpen = false
                        return@onPreviewKeyEvent true
                    }
                }
                return@onPreviewKeyEvent true
            }
            // CC (subtitle) menu — sibling of Audio. Row 0 is always
            // "Off"; rows 1..n mirror ccGroups. UP/DOWN move the
            // highlight, OK applies, LEFT slides back to Audio (or closes
            // if this title has no audio-track choice either), BACK
            // closes outright.
            if (ccMenuOpen) {
                val n = subItems.size
                when (e.nativeKeyEvent.keyCode) {
                    android.view.KeyEvent.KEYCODE_DPAD_UP -> {
                        ccHighlight = (ccHighlight - 1 + n) % n
                        return@onPreviewKeyEvent true
                    }
                    android.view.KeyEvent.KEYCODE_DPAD_DOWN -> {
                        ccHighlight = (ccHighlight + 1) % n
                        return@onPreviewKeyEvent true
                    }
                    android.view.KeyEvent.KEYCODE_DPAD_CENTER,
                    android.view.KeyEvent.KEYCODE_ENTER -> {
                        fun disableEmbedded() {
                            ccOff = true
                            ccSelectedGroup = null
                            exo.trackSelectionParameters = exo.trackSelectionParameters.buildUpon()
                                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                                .build()
                        }
                        when (val it = subItems.getOrNull(ccHighlight)) {
                            SubItem.Sync -> {
                                // OK on Sync resets; the sheet stays open.
                                vm.resetSubtitleOffset()
                                return@onPreviewKeyEvent true
                            }
                            SubItem.Speed -> {
                                // OK on Speed goes back to Normal; the sheet stays open.
                                vm.resetSubtitleSpeed()
                                return@onPreviewKeyEvent true
                            }
                            SubItem.Off -> {
                                ccUserOverridden = true
                                vm.selectSubtitle(null)
                                disableEmbedded()
                            }
                            is SubItem.Server -> {
                                ccUserOverridden = true
                                disableEmbedded()
                                vm.selectSubtitle(it.entry.lang)
                            }
                            is SubItem.Embedded -> {
                                ccUserOverridden = true
                                val g = ccGroups.getOrNull(it.index)
                                if (g != null) {
                                    vm.selectSubtitle(null)
                                    ccOff = false
                                    ccSelectedGroup = g
                                    exo.trackSelectionParameters = exo.trackSelectionParameters.buildUpon()
                                        .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                                        .setOverrideForType(TrackSelectionOverride(g.mediaTrackGroup, 0))
                                        .build()
                                }
                            }
                            null -> {}
                        }
                        ccMenuOpen = false
                        optionsOpen = false
                        return@onPreviewKeyEvent true
                    }
                    android.view.KeyEvent.KEYCODE_DPAD_LEFT,
                    android.view.KeyEvent.KEYCODE_DPAD_RIGHT -> {
                        if (subItems.getOrNull(ccHighlight) == SubItem.Speed) {
                            // Speed row: one preset per press (key repeats ignored).
                            if (e.nativeKeyEvent.repeatCount == 0) {
                                vm.cycleSubtitleSpeed(if (e.nativeKeyEvent.keyCode == android.view.KeyEvent.KEYCODE_DPAD_LEFT) -1 else 1)
                            }
                        } else if (subItems.getOrNull(ccHighlight) == SubItem.Sync) {
                            // Sync row: LEFT earlier / RIGHT later; holding speeds up
                            // by held time, throttled to ~4 steps a second.
                            val ev = e.nativeKeyEvent
                            if (SubtitleMenu.shouldApplySync(ev.repeatCount, ev.eventTime, syncAppliedAt)) {
                                syncAppliedAt = ev.eventTime
                                val dir = if (ev.keyCode == android.view.KeyEvent.KEYCODE_DPAD_LEFT) -1 else 1
                                vm.nudgeSubtitleOffset(SubtitleMenu.syncStep(dir, ev.eventTime - ev.downTime))
                            }
                        } else {
                            ccMenuOpen = false
                        }
                        return@onPreviewKeyEvent true
                    }
                    android.view.KeyEvent.KEYCODE_BACK,
                    android.view.KeyEvent.KEYCODE_ESCAPE -> {
                        ccMenuOpen = false
                        return@onPreviewKeyEvent true
                    }
                }
                return@onPreviewKeyEvent true
            }
            if (mode == "live" && !optionsOpen && vm.archiveSecs() > 0L) {
                val k = e.nativeKeyEvent.keyCode
                val opens = k == android.view.KeyEvent.KEYCODE_DPAD_RIGHT ||
                    k == android.view.KeyEvent.KEYCODE_MEDIA_REWIND ||
                    (catchup != null && (k == android.view.KeyEvent.KEYCODE_DPAD_LEFT ||
                        k == android.view.KeyEvent.KEYCODE_MEDIA_FAST_FORWARD))
                if (opens) {
                    if (e.nativeKeyEvent.repeatCount == 0) openRewind()
                    return@onPreviewKeyEvent true
                }
            }
            // Options sheet (rows: Subtitles / Audio / Quality [/ Favourite / Rewind / Speed]).
            // UP/DOWN move the row, OK opens that row's list (or toggles
            // Favourite), BACK closes the sheet. A row's open sub-list is
            // handled by the blocks above, so BACK closes it first.
            if (optionsOpen) {
                when (e.nativeKeyEvent.keyCode) {
                    android.view.KeyEvent.KEYCODE_DPAD_UP ->
                        optionsRow = (optionsRow - 1 + optionRowCount) % optionRowCount
                    android.view.KeyEvent.KEYCODE_DPAD_DOWN ->
                        optionsRow = (optionsRow + 1) % optionRowCount
                    android.view.KeyEvent.KEYCODE_DPAD_CENTER,
                    android.view.KeyEvent.KEYCODE_ENTER -> when (optionsRow) {
                        0 -> if (vm.subtitlesSupported || ccGroups.isNotEmpty()) {
                            vm.loadSubtitleOptions()
                            val items = SubtitleMenu.items(
                                if (vm.subtitlesSupported) subUi.options else emptyList(), ccGroups.size, subUi.selected != null,
                            )
                            val ini = ccInitialHighlight()
                            ccHighlight = when {
                                subUi.selected != null -> items.indexOfFirst { it is SubItem.Server && it.entry.lang == subUi.selected }.coerceAtLeast(0)
                                ini > 0 -> items.indexOfFirst { it is SubItem.Embedded && it.index == ini - 1 }.coerceAtLeast(0)
                                else -> 0
                            }
                            ccMenuOpen = true
                        }
                        1 -> if (audioTracks.size > 1) {
                            audioHighlight = audioTracks.indexOfFirst { it.index == audioTrack }.coerceAtLeast(0)
                            audioMenuOpen = true
                        }
                        2 -> if (catchup == null) {
                            qualityHighlight = QUALITY_OPTIONS.indexOfFirst { it.key == quality }.coerceAtLeast(0)
                            qualityMenuOpen = true
                        }
                        else -> when (extraRows.getOrNull(optionsRow - 3)) {
                            OptionRow.FAVOURITE -> coScope.launch { isFav = vm.toggleFavorite() }
                            OptionRow.REWIND -> openRewind()
                            OptionRow.SPEED -> vm.setSpeed(com.khouch.tv.playback.PlaybackSpeeds.cycle(speed))
                            null -> {}
                        }
                    }
                    android.view.KeyEvent.KEYCODE_DPAD_LEFT,
                    android.view.KeyEvent.KEYCODE_DPAD_RIGHT ->
                        if (extraRows.getOrNull(optionsRow - 3) == OptionRow.SPEED) {
                            val dir = if (e.nativeKeyEvent.keyCode == android.view.KeyEvent.KEYCODE_DPAD_LEFT) -1 else 1
                            vm.setSpeed(com.khouch.tv.playback.PlaybackSpeeds.step(speed, dir))
                        }
                    android.view.KeyEvent.KEYCODE_BACK,
                    android.view.KeyEvent.KEYCODE_ESCAPE -> optionsOpen = false
                }
                return@onPreviewKeyEvent true
            }
            // While the scrubber is the focused surface, LEFT/RIGHT move
            // a preview thumb without committing; OK commits; BACK cancels
            // and returns focus to the main surface (does NOT exit the
            // player itself). DOWN also exits scrub mode without committing.
            if (scrubFocused && mode != "live") {
                when (e.nativeKeyEvent.keyCode) {
                    android.view.KeyEvent.KEYCODE_DPAD_LEFT,
                    android.view.KeyEvent.KEYCODE_MEDIA_REWIND,
                    android.view.KeyEvent.KEYCODE_MEDIA_SKIP_BACKWARD,
                    android.view.KeyEvent.KEYCODE_MEDIA_PREVIOUS -> {
                        scrubMove(-1, e.nativeKeyEvent.repeatCount); return@onPreviewKeyEvent true
                    }
                    android.view.KeyEvent.KEYCODE_DPAD_RIGHT,
                    android.view.KeyEvent.KEYCODE_MEDIA_FAST_FORWARD,
                    android.view.KeyEvent.KEYCODE_MEDIA_SKIP_FORWARD,
                    android.view.KeyEvent.KEYCODE_MEDIA_NEXT -> {
                        scrubMove(+1, e.nativeKeyEvent.repeatCount); return@onPreviewKeyEvent true
                    }
                    android.view.KeyEvent.KEYCODE_DPAD_CENTER,
                    android.view.KeyEvent.KEYCODE_ENTER -> {
                        exitScrubMode(commit = true); return@onPreviewKeyEvent true
                    }
                    android.view.KeyEvent.KEYCODE_BACK,
                    android.view.KeyEvent.KEYCODE_ESCAPE,
                    android.view.KeyEvent.KEYCODE_DPAD_DOWN -> {
                        exitScrubMode(commit = false); return@onPreviewKeyEvent true
                    }
                }
            }
            // Skip area (Skip intro / credits countdown) holding the remote.
            if (skipFocused && skipKey != null) {
                val code = e.nativeKeyEvent.keyCode
                val isOk = code == android.view.KeyEvent.KEYCODE_DPAD_CENTER || code == android.view.KeyEvent.KEYCODE_ENTER
                if (skipKey == "credits") {
                    val ne = nextEpState
                    when (code) {
                        android.view.KeyEvent.KEYCODE_DPAD_LEFT -> { creditsButton = 0; return@onPreviewKeyEvent true }
                        android.view.KeyEvent.KEYCODE_DPAD_RIGHT -> { creditsButton = 1; return@onPreviewKeyEvent true }
                        android.view.KeyEvent.KEYCODE_DPAD_UP,
                        android.view.KeyEvent.KEYCODE_DPAD_DOWN -> { skipDismissedKey = skipKey; return@onPreviewKeyEvent true }
                    }
                    if (isOk) {
                        if (e.nativeKeyEvent.repeatCount > 0) return@onPreviewKeyEvent true
                        if (creditsButton == 1 && ne != null) {
                            creditsPlayedMs = null
                            goNext(ne.id, ne.ext, false)
                        } else {
                            creditsDismissed = true
                            creditsPlayedMs = null
                        }
                        return@onPreviewKeyEvent true
                    }
                } else {
                    when (code) {
                        android.view.KeyEvent.KEYCODE_DPAD_LEFT,
                        android.view.KeyEvent.KEYCODE_DPAD_RIGHT,
                        android.view.KeyEvent.KEYCODE_DPAD_UP,
                        android.view.KeyEvent.KEYCODE_DPAD_DOWN -> { skipDismissedKey = skipKey; return@onPreviewKeyEvent true }
                    }
                    if (isOk) {
                        if (e.nativeKeyEvent.repeatCount > 0) return@onPreviewKeyEvent true
                        skip?.targetSec?.let { t ->
                            skipDismissedKey = skipKey
                            commitSeekToRealMs((t * 1000.0).toLong())
                        }
                        return@onPreviewKeyEvent true
                    }
                }
                // BACK, play/pause and the media keys keep their usual meaning.
            }
            // While the auto-focused Up-Next card has focus, route key
            // events to its actions: OK skips to the next episode; any
            // navigation key defocuses back to the player so the user
            // can resume normal controls.
            if (nextOverlayFocused) {
                val ne = nextEpState
                when (e.nativeKeyEvent.keyCode) {
                    android.view.KeyEvent.KEYCODE_DPAD_CENTER,
                    android.view.KeyEvent.KEYCODE_ENTER -> {
                        if (ne != null) goNext(ne.id, ne.ext, false)
                        return@onPreviewKeyEvent true
                    }
                    android.view.KeyEvent.KEYCODE_DPAD_UP,
                    android.view.KeyEvent.KEYCODE_DPAD_LEFT,
                    android.view.KeyEvent.KEYCODE_DPAD_RIGHT,
                    android.view.KeyEvent.KEYCODE_DPAD_DOWN -> {
                        runCatching { focusReq.requestFocus() }
                        return@onPreviewKeyEvent true
                    }
                    // BACK falls through to the existing handler (exits player).
                }
            }
            when (e.nativeKeyEvent.keyCode) {
                android.view.KeyEvent.KEYCODE_BACK,
                android.view.KeyEvent.KEYCODE_ESCAPE -> { doBack(); return@onPreviewKeyEvent true }
                // Live ignores key repeats on UP/DOWN/OK: a held key must
                // not race through channels or re-open the sheet (one zap
                // per press; mash to move faster, the settle coalesces it).
                android.view.KeyEvent.KEYCODE_DPAD_UP -> {
                    // VOD: UP focuses the scrubber so the user can drag a
                    // preview thumb to an exact position. Live: channel up.
                    if (mode != "live") enterScrubMode()
                    else if (e.nativeKeyEvent.repeatCount == 0) vm.changeChannel(+1)
                    true
                }
                android.view.KeyEvent.KEYCODE_DPAD_DOWN -> {
                    // VOD: DOWN opens the Options sheet (series: focuses the
                    // Episodes / Next episode / Options bar). Live: channel down
                    // (the sheet is on OK there).
                    if (mode != "live" && hasActionBar) {
                        if (e.nativeKeyEvent.repeatCount == 0) {
                            actionIdx = PlayerEpisodes.initialAction(barActions)
                            actionFocused = true
                            showScrubberBriefly()
                            playerViewRef.value?.showController()
                        }
                    } else if (mode != "live") openOptions()
                    else if (e.nativeKeyEvent.repeatCount == 0) vm.changeChannel(-1)
                    true
                }
                android.view.KeyEvent.KEYCODE_DPAD_CENTER,
                android.view.KeyEvent.KEYCODE_ENTER -> {
                    if (mode == "live") {
                        if (e.nativeKeyEvent.repeatCount == 0) openOptions()
                        return@onPreviewKeyEvent true
                    }
                    // Autoplay off, episode over: OK plays the Up Next card's episode.
                    val ended = nextEpState
                    if (endedNoAuto && ended != null) {
                        if (e.nativeKeyEvent.repeatCount == 0) goNext(ended.id, ended.ext, false)
                        return@onPreviewKeyEvent true
                    }
                    togglePlayPause()
                    true
                }
                android.view.KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> {
                    togglePlayPause()
                    true
                }
                android.view.KeyEvent.KEYCODE_DPAD_RIGHT,
                android.view.KeyEvent.KEYCODE_MEDIA_FAST_FORWARD,
                android.view.KeyEvent.KEYCODE_MEDIA_SKIP_FORWARD,
                android.view.KeyEvent.KEYCODE_MEDIA_NEXT -> {
                    if (mode != "live") {
                        queueSeek(+1, e.nativeKeyEvent.repeatCount)
                        showScrubberBriefly()
                        true
                    } else false
                }
                android.view.KeyEvent.KEYCODE_DPAD_LEFT,
                android.view.KeyEvent.KEYCODE_MEDIA_REWIND,
                android.view.KeyEvent.KEYCODE_MEDIA_SKIP_BACKWARD,
                android.view.KeyEvent.KEYCODE_MEDIA_PREVIOUS -> {
                    if (mode != "live") {
                        queueSeek(-1, e.nativeKeyEvent.repeatCount)
                        showScrubberBriefly()
                        true
                    } else if (e.nativeKeyEvent.keyCode == android.view.KeyEvent.KEYCODE_DPAD_LEFT) {
                        vm.goLastChannel(); true
                    } else false
                }
                android.view.KeyEvent.KEYCODE_CHANNEL_UP -> {
                    vm.changeChannel(+1); true
                }
                android.view.KeyEvent.KEYCODE_CHANNEL_DOWN -> {
                    vm.changeChannel(-1); true
                }
                android.view.KeyEvent.KEYCODE_LAST_CHANNEL -> {
                    vm.goLastChannel(); true
                }
                in android.view.KeyEvent.KEYCODE_0..android.view.KeyEvent.KEYCODE_9,
                in android.view.KeyEvent.KEYCODE_NUMPAD_0..android.view.KeyEvent.KEYCODE_NUMPAD_9 -> {
                    val d = com.khouch.tv.ui.live.digitForKeyCode(e.nativeKeyEvent.keyCode)
                    if (mode == "live" && d != null) { vm.jumpToFavourite(d); true } else false
                }
                // Direct shortcut for remotes with a dedicated CC button —
                // D-pad access is via RIGHT from the Audio menu (see
                // above), same lateral pattern Quality uses to reach
                // Audio, for remotes without one.
                android.view.KeyEvent.KEYCODE_CAPTIONS -> {
                    if (ccGroups.isNotEmpty()) {
                        ccHighlight = subItems.indexOfFirst { it is SubItem.Embedded && it.index == ccInitialHighlight() - 1 }.coerceAtLeast(0)
                        ccMenuOpen = true
                        playerViewRef.value?.showController()
                        true
                    } else false
                }
                else -> false
            }
        }
    ) {
        when (val s = state) {
            is PlaybackState.Loading -> if (!stillWatching) Column(
                modifier = Modifier.align(Alignment.Center),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                CircularProgressIndicator(modifier = Modifier.size(56.dp), color = KhouchColors.Accent)
                Spacer(Modifier.height(20.dp))
                if (title.isNotBlank()) Text(title, color = KhouchColors.Fg, fontSize = 24.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.height(6.dp))
                Text("Connecting…", color = KhouchColors.FgDim, fontSize = 18.sp)
            }
            is PlaybackState.Error -> {
                // Final error screen: Retry (focused first) + Back, both
                // reachable with the DPAD.
                val retryFocus = remember { FocusRequester() }
                LaunchedEffect(s) {
                    delay(50L)
                    runCatching { retryFocus.requestFocus() }
                }
                Column(
                    modifier = Modifier.padding(32.dp).align(Alignment.Center),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        s.message,
                        color = if (s.displaced) KhouchColors.Fg else KhouchColors.Accent,
                        fontSize = 18.sp,
                    )
                    Spacer(Modifier.height(24.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                        androidx.tv.material3.Button(
                            onClick = { vm.retry() },
                            colors = com.khouch.tv.ui.common.primaryButtonColors(),
                            modifier = Modifier.focusRequester(retryFocus),
                        ) {
                            Text("Retry", fontSize = 16.sp, modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp))
                        }
                        androidx.tv.material3.Button(
                            onClick = { doBack() },
                            colors = com.khouch.tv.ui.common.secondaryButtonColors(),
                        ) {
                            Text("Back", fontSize = 16.sp, modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp))
                        }
                    }
                }
            }
            is PlaybackState.Ready -> {
                AndroidView(
                    factory = { ctx ->
                        PlayerView(ctx).apply {
                            playerViewRef.value = this
                            player = exo
                            // PlayerView swallows the first BACK to hide
                            // its controller, then needs a second BACK
                            // to actually exit — that was the "back is
                            // slow" feeling. Hide-on-back off so the
                            // first BACK reaches our BackHandler and
                            // pops navigation immediately. Controls
                            // still surface on D-pad CENTER.
                            useController = true
                            // Keep the controller bar pinned so the user
                            // can always see CC + play/pause + scrubber
                            // without needing to wake it via D-pad first.
                            // It auto-hides after 5s of true inactivity.
                            controllerAutoShow = true
                            controllerHideOnTouch = false
                            controllerShowTimeoutMs = 5000
                            setShowSubtitleButton(true)
                            // No on-screen FF/REW buttons — the D-pad
                            // arrows and dedicated FF/REW remote keys
                            // already handle ±15s seek, and the
                            // circular ⏪5 / 15⏩ buttons just confused
                            // people about whether they should be
                            // clicked or were live indicators.
                            setShowFastForwardButton(false)
                            setShowRewindButton(false)
                            // Hide PlayerView's built-in time bar and
                            // position/duration text. They reflect the
                            // encoded HLS playlist length (e.g. "0:14 /
                            // 0:40" for a still-transcoding 2h38m mkv),
                            // which is misleading next to our Compose
                            // overlay that shows the real movie
                            // duration. Findviewbyid is the only way
                            // — PlayerView has no setShowTimeBar API
                            // and Media3's XML can't be tweaked per
                            // instance without a custom layout file.
                            post {
                                listOf(
                                    androidx.media3.ui.R.id.exo_progress,
                                    androidx.media3.ui.R.id.exo_position,
                                    androidx.media3.ui.R.id.exo_duration,
                                    androidx.media3.ui.R.id.exo_progress_placeholder,
                                    androidx.media3.ui.R.id.exo_settings,
                                ).forEach { findViewById<android.view.View?>(it)?.visibility = android.view.View.GONE }
                            }
                            // Hide |◁ / ▷| — there's no playlist concept
                            // for movies, and series episode-walk isn't
                            // wired through ExoPlayer's queue (we navigate
                            // out of the player and back in instead). The
                            // buttons just looked like dead controls.
                            setShowPreviousButton(false)
                            setShowNextButton(false)
                            setBackgroundColor(android.graphics.Color.BLACK)
                            // Mirror the controller's show/hide into Compose
                            // so the Quality/Audio pill only shows with the
                            // controls (not permanently on the clean frame).
                            setControllerVisibilityListener(
                                PlayerView.ControllerVisibilityListener { vis ->
                                    controlsVisible = vis == android.view.View.VISIBLE
                                }
                            )
                            // Pair with ExoPlayer's wake mode so the
                            // Android TV screensaver doesn't kick in
                            // mid-playback.
                            keepScreenOn = true
                            // Intercept BACK so it pops navigation on
                            // the first press (otherwise PlayerView
                            // swallows it to hide its controller).
                            // Everything else — play/pause, seek, channel
                            // step — is handled by the outer Compose
                            // onPreviewKeyEvent which runs first; if it
                            // didn't claim the event, falling through to
                            // PlayerView's default time-bar would scrub
                            // in huge 5%-of-duration jumps (≈9 min on a
                            // 3-hour movie), so swallow the leftover
                            // D-pad keys here too.
                            setOnKeyListener { _, keyCode, event ->
                                if (event.action != android.view.KeyEvent.ACTION_DOWN) return@setOnKeyListener false
                                when (keyCode) {
                                    android.view.KeyEvent.KEYCODE_BACK -> {
                                        // PlayerView would otherwise swallow BACK to hide its
                                        // controller. doBack() is idempotent so it's safe even
                                        // if other handlers also see the event.
                                        doBack(); true
                                    }
                                    android.view.KeyEvent.KEYCODE_DPAD_LEFT,
                                    android.view.KeyEvent.KEYCODE_DPAD_RIGHT,
                                    android.view.KeyEvent.KEYCODE_MEDIA_FAST_FORWARD,
                                    android.view.KeyEvent.KEYCODE_MEDIA_REWIND,
                                    android.view.KeyEvent.KEYCODE_MEDIA_SKIP_FORWARD,
                                    android.view.KeyEvent.KEYCODE_MEDIA_SKIP_BACKWARD,
                                    android.view.KeyEvent.KEYCODE_MEDIA_NEXT,
                                    android.view.KeyEvent.KEYCODE_MEDIA_PREVIOUS -> true
                                    else -> false
                                }
                            }
                        }
                    },
                    modifier = Modifier.fillMaxSize(),
                )
                // Seek-delta pill — appears while a burst of FF/REW
                // presses is being accumulated, and lingers for 800 ms
                // after the seek commits so the user sees the total
                // jump that was applied. Hidden at zero so normal
                // playback stays clean.
                if (pendingSeekDeltaMs != 0L) {
                    val sec = (kotlin.math.abs(pendingSeekDeltaMs) / 1000L).toInt()
                    val sign = if (pendingSeekDeltaMs > 0) "+" else "−"
                    val pretty = when {
                        sec < 60 -> "$sign${sec}s"
                        sec % 60 == 0 -> "$sign${sec / 60}m"
                        else -> "$sign${sec / 60}m ${sec % 60}s"
                    }
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(24.dp)
                            .background(
                                KhouchColors.Scrim.copy(alpha = 0.72f),
                                shape = RoundedCornerShape(20.dp),
                            )
                            .padding(horizontal = 18.dp, vertical = 8.dp),
                    ) {
                        Text(
                            text = pretty,
                            color = KhouchColors.Accent,
                            fontSize = 22.sp,
                        )
                    }
                }
                // Title of what's playing (movie/channel name, or
                // "Series — S1E2"). Rides with the controls: appears on
                // pause / OK-press with the controller, hidden during the
                // clean playing frame. Centered at the top, clear of the
                // quality pill (TopStart) and the seek pill (TopEnd).
                if (controlsVisible && title.isNotBlank()) Box(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .padding(top = 24.dp)
                        .background(KhouchColors.Scrim.copy(alpha = 0.72f), shape = RoundedCornerShape(20.dp))
                        .padding(horizontal = 20.dp, vertical = 10.dp),
                ) {
                    Text(
                        text = title,
                        color = KhouchColors.Fg,
                        fontSize = 20.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                // Top-left: live now/next strip (when guide data exists) and a
                // visible Options hint. Rides with the controller.
                if (controlsVisible && !optionsOpen) Column(
                    modifier = Modifier.align(Alignment.TopStart).padding(24.dp),
                ) {
                    if (mode == "live") {
                        val nn = com.khouch.tv.ui.live.nowNext(epg, System.currentTimeMillis())
                        val nowT = nn.now?.title?.takeIf { it.isNotBlank() }
                        if (nowT != null) Column(
                            modifier = Modifier
                                .width(340.dp)
                                .background(KhouchColors.Scrim.copy(alpha = 0.72f), shape = RoundedCornerShape(12.dp))
                                .padding(horizontal = 16.dp, vertical = 10.dp),
                        ) {
                            Text("NOW  $nowT", color = KhouchColors.Fg, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            nn.progress?.let { f ->
                                Spacer(Modifier.height(6.dp))
                                Box(Modifier.fillMaxWidth().height(4.dp).background(KhouchColors.Track, RoundedCornerShape(2.dp))) {
                                    Box(Modifier.fillMaxWidth(f).height(4.dp).background(KhouchColors.Accent, RoundedCornerShape(2.dp)))
                                }
                            }
                            nn.next?.title?.takeIf { it.isNotBlank() }?.let {
                                Spacer(Modifier.height(6.dp))
                                Text("NEXT  $it", color = KhouchColors.FgDim, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                        Spacer(Modifier.height(8.dp))
                    }
                    Box(
                        modifier = Modifier
                            .background(KhouchColors.Scrim.copy(alpha = 0.72f), shape = RoundedCornerShape(20.dp))
                            .padding(horizontal = 16.dp, vertical = 8.dp),
                    ) {
                        Text(
                            text = (if (mode == "live") "OK  Options    ▴▾  Channels" else if (hasActionBar) "▾ Episodes · Options" else "▾ Options") +
                                (if (mode == "live" && catchup == null && LiveHistory.prev != null) "    ◂ Last channel" else "") +
                                (if (mode == "live" && vm.archiveSecs() > 0L) "    ▸ Rewind" else "") +
                                (if ((mode != "live" || catchup != null) && speed != 1f) "    ${com.khouch.tv.playback.PlaybackSpeeds.label(speed)}" else ""),
                            color = KhouchColors.Fg,
                            fontSize = 16.sp,
                        )
                    }
                }
                // Options bottom sheet.
                if (optionsOpen) Box(
                    modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 48.dp),
                ) {
                    Column(
                        modifier = Modifier
                            .width(760.dp)
                            .background(KhouchColors.Scrim.copy(alpha = 0.94f), shape = RoundedCornerShape(20.dp))
                            .padding(20.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text("Options", color = KhouchColors.Fg, fontSize = 22.sp)
                        val ccValue = when {
                            subUi.loading -> "Getting subtitles…"
                            subUi.selected != null -> subUi.options.firstOrNull { it.lang == subUi.selected }
                                ?.let {
                                    SubtitleMenu.langName(it) +
                                        listOf(SubtitleMenu.offsetLabel(subOffsetMs), com.khouch.tv.playback.SubtitleSpeed.shortLabel(subScale))
                                            .filter { t -> t.isNotEmpty() }.joinToString(", ").let { o -> if (o.isEmpty()) "" else "  ($o)" }
                                } ?: "On"
                            ccGroups.isEmpty() && !vm.subtitlesSupported -> "None available"
                            ccGroups.isEmpty() && subUi.options.isEmpty() -> subUi.message ?: "Off"
                            ccOff -> "Off"
                            else -> ccActiveEmbedded()?.let { ccGroups.getOrNull(it) }?.let(::ccTrackLabel) ?: "Off"
                        }
                        val audioValue = if (audioTracks.size > 1)
                            audioTracks.firstOrNull { it.index == audioTrack }?.let { audioTrackLabel(it) } ?: "Default"
                        else "Default"
                        val rows = buildList {
                            add(Triple("Subtitles", ccValue, ccGroups.isNotEmpty() || vm.subtitlesSupported))
                            add(Triple("Audio", audioValue, audioTracks.size > 1))
                            add(Triple("Quality", qualityLabel(quality), catchup == null))
                            extraRows.forEach { row ->
                                add(when (row) {
                                    OptionRow.FAVOURITE -> Triple("Favourite", if (isFav) "★ Starred (OK to remove)" else "☆ Not starred (OK to add)", true)
                                    OptionRow.REWIND -> Triple("Rewind", if (catchup == null) "Start over, jump back" else "Behind live", true)
                                    OptionRow.SPEED -> Triple("Playback speed", "◂  ${com.khouch.tv.playback.PlaybackSpeeds.label(speed)}  ▸", true)
                                })
                            }
                        }
                        val anySub = ccMenuOpen || audioMenuOpen || qualityMenuOpen
                        Column(
                            modifier = Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState()),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                        rows.forEachIndexed { i, (label, value, enabled) ->
                            val rowSub = (i == 0 && ccMenuOpen) || (i == 1 && audioMenuOpen) || (i == 2 && qualityMenuOpen)
                            if (anySub && !rowSub) return@forEachIndexed
                            val sel = i == optionsRow
                            val rowBivr = remember { BringIntoViewRequester() }
                            LaunchedEffect(sel) { if (sel) rowBivr.bringIntoView() }
                            Row(
                                modifier = Modifier
                                    .bringIntoViewRequester(rowBivr)
                                    .fillMaxWidth()
                                    .background(if (sel && rowSub) KhouchColors.Selected else if (sel) KhouchColors.Focus else Color.Transparent, RoundedCornerShape(12.dp))
                                    .padding(horizontal = 18.dp, vertical = 14.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                val fg = when {
                                    sel && rowSub -> KhouchColors.AccentInk
                                    sel -> KhouchColors.OnFocus
                                    !enabled -> KhouchColors.FgDim
                                    else -> KhouchColors.Fg
                                }
                                Text(label, color = fg, fontSize = 20.sp, modifier = Modifier.width(180.dp))
                                Text(value, color = fg, fontSize = 20.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                                if (enabled && i < 3) Text("▸", color = fg, fontSize = 20.sp)
                            }
                            // Inline sub-list for the open row.
                            val subOpen = (i == 0 && ccMenuOpen) || (i == 1 && audioMenuOpen) || (i == 2 && qualityMenuOpen)
                            if (subOpen) {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .background(KhouchColors.Bg3, RoundedCornerShape(12.dp))
                                        .padding(6.dp),
                                ) {
                                    val items: List<Triple<String, Boolean, Boolean>> = when (i) {
                                        0 -> subItems.mapIndexed { k, it ->
                                            when (it) {
                                                SubItem.Off -> Triple("Off", subUi.selected == null && ccActiveEmbedded() == null, ccHighlight == k)
                                                is SubItem.Server -> Triple(
                                                    SubtitleMenu.langName(it.entry) + if (it.entry.cached) "" else "  (downloads on select)",
                                                    subUi.selected == it.entry.lang, ccHighlight == k,
                                                )
                                                is SubItem.Embedded -> Triple(
                                                    ccGroups.getOrNull(it.index)?.let(::ccTrackLabel) ?: "Track ${it.index + 1}",
                                                    subUi.selected == null && ccActiveEmbedded() == it.index,
                                                    ccHighlight == k,
                                                )
                                                SubItem.Sync -> Triple(SubtitleMenu.syncLabel(subOffsetMs), false, ccHighlight == k)
                                                SubItem.Speed -> Triple(com.khouch.tv.playback.SubtitleSpeed.rowLabel(subScale), false, ccHighlight == k)
                                            }
                                        }
                                        1 -> audioTracks.mapIndexed { k, t ->
                                            Triple(audioTrackLabel(t), t.index == audioTrack, k == audioHighlight)
                                        }
                                        else -> QUALITY_OPTIONS.mapIndexed { k, o ->
                                            Triple(o.label, o.key == quality, k == qualityHighlight)
                                        }
                                    }
                                    items.forEach { (text, active, hi) ->
                                        val bivr = remember { BringIntoViewRequester() }
                                        LaunchedEffect(hi) { if (hi) bivr.bringIntoView() }
                                        Box(
                                            modifier = Modifier
                                                .bringIntoViewRequester(bivr)
                                                .fillMaxWidth()
                                                .background(if (hi) KhouchColors.Focus else Color.Transparent, RoundedCornerShape(8.dp))
                                                .padding(horizontal = 16.dp, vertical = 10.dp),
                                        ) {
                                            Text(
                                                (if (active) "● " else "   ") + text,
                                                color = if (hi) KhouchColors.OnFocus else if (active) KhouchColors.Accent else KhouchColors.Fg,
                                                fontSize = 18.sp,
                                            )
                                        }
                                    }
                                    // Syncing: the overlay is hidden behind the sheet, so show
                                    // the line on now (or when the next one is) to match the audio.
                                    val hiItem = if (i == 0) subItems.getOrNull(ccHighlight) else null
                                    if (hiItem == SubItem.Sync || hiItem == SubItem.Speed) {
                                        SubtitleMenu.syncNote(subText, subNear).forEach { line ->
                                            Text(
                                                line,
                                                color = KhouchColors.Fg,
                                                fontSize = 16.sp,
                                                maxLines = 2,
                                                overflow = TextOverflow.Ellipsis,
                                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp),
                                            )
                                        }
                                        Text(
                                            if (hiItem == SubItem.Speed) "◂ ▸ frame-rate preset   OK back to Normal"
                                            else "◂ earlier   ▸ later   hold to go faster   OK resets",
                                            color = KhouchColors.FgDim,
                                            fontSize = 14.sp,
                                            maxLines = 1,
                                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                                        )
                                    }
                                    // Debug readout: debug builds only.
                                    if (i == 0 && com.khouch.tv.playback.SubtitleMenu.debugReadoutEnabled()) {
                                        SubtitleDebugReadout(
                                            exo = exo,
                                            subUi = subUi,
                                            cues = subCues,
                                            offsetMs = subOffsetMs,
                                            scale = subScale,
                                            anchorMs = transcodeAnchorMs,
                                            isTranscode = (state as? PlaybackState.Ready)?.isTranscode == true,
                                            fetch = subFetch,
                                        )
                                    }
                                }
                            }
                        }
                        }
                        Text("UP / DOWN to move   OK to choose   BACK to close", color = KhouchColors.FgDim, fontSize = 14.sp)
                    }
                }
                // Server subtitle overlay: cue text for the ABSOLUTE movie time
                // (ExoPlayer position + transcode anchor) plus the sync offset,
                // clear of the overscan edge; lifted above any bottom chrome
                // (scrubber row, scrub hint pill, native controller) while visible.
                run {
                    val config = androidx.compose.ui.platform.LocalConfiguration.current
                    // Scrubber row ~50-60dp, scrub hint pill spans ~80-112dp; 124dp clears both
                    // and the native controller bar. No chrome → title-safe ~7%.
                    val chromeUp = scrubFocused || controlsVisible || actionFocused || (mode != "live" && scrubberVisible)
                    val restBottom = (config.screenHeightDp * 0.07f).dp
                    val subBottom by androidx.compose.animation.core.animateDpAsState(
                        targetValue = if (chromeUp) maxOf(restBottom, 124.dp) else restBottom,
                        label = "subBottom",
                    )
                    var cueLayout by remember { mutableStateOf<androidx.compose.ui.text.TextLayoutResult?>(null) }
                    LaunchedEffect(subCues, subOffsetMs, subScale, state) {
                        if (subCues.isEmpty()) { subText = null; subNear = com.khouch.tv.playback.CueNeighbours(); return@LaunchedEffect }
                        while (true) {
                            val now = vm.absMs(exo.currentPosition)
                            subText = SubtitleCues.activeText(subCues, now, subOffsetMs, subScale)
                            subNear = SubtitleCues.neighbours(subCues, now, subOffsetMs, subScale)
                            delay(200L)
                        }
                    }
                    var statusMsg by remember { mutableStateOf<String?>(null) }
                    LaunchedEffect(subUi.loading, subUi.message) {
                        statusMsg = if (subUi.loading) "Getting subtitles…" else subUi.message
                        if (!subUi.loading && subUi.message != null) { delay(5000L); statusMsg = null }
                    }
                    // Status ("Getting subtitles…", "English subtitles on", errors) is a
                    // small note above the cue, never in place of a live line.
                    val cue = subText.takeIf { !optionsOpen && !episodesOpen }
                    if (statusMsg != null || cue != null) Column(
                        // ~70% of the screen width, centred, bottom per subBottom above.
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .widthIn(max = (config.screenWidthDp * 0.7f).dp)
                            .padding(bottom = subBottom),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        statusMsg?.let {
                            Text(
                                it,
                                color = KhouchColors.Fg,
                                fontSize = 18.sp,
                                maxLines = 2,
                                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                                modifier = Modifier
                                    .padding(bottom = 8.dp)
                                    .background(KhouchColors.Scrim.copy(alpha = 0.72f), RoundedCornerShape(16.dp))
                                    .padding(horizontal = 14.dp, vertical = 6.dp),
                            )
                        }
                        // Size, box and colour from Settings > Subtitles (SubtitleStyle).
                        if (cue != null) Text(
                            cue,
                            color = Color(subStyle.textArgb),
                            fontSize = subStyle.sizeSp.sp,
                            lineHeight = subStyle.lineHeightSp.sp,
                            maxLines = 6,
                            overflow = TextOverflow.Ellipsis,
                            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                            // Offset drop shadow keeps it readable on white/bright scenes with the lighter box.
                            style = androidx.compose.ui.text.TextStyle(
                                shadow = if (subStyle.shadow) androidx.compose.ui.graphics.Shadow(
                                    color = Color.Black,
                                    offset = androidx.compose.ui.geometry.Offset(1.5f, 1.5f),
                                    blurRadius = 4f,
                                ) else null,
                            ),
                            onTextLayout = { cueLayout = it },
                            // Box hugs each line: one rounded black rect (Semi 50% / Solid) per laid-out line.
                            modifier = Modifier
                                .drawBehind {
                                    val tl = cueLayout ?: return@drawBehind
                                    if (subStyle.backgroundArgb == 0L) return@drawBehind
                                    val padX = 7.dp.toPx()
                                    val padY = 2.dp.toPx()
                                    val r = androidx.compose.ui.geometry.CornerRadius(4.dp.toPx())
                                    // Text is inset by (padX, padY): line i occupies y top+padY..bottom+padY.
                                    // Rects tile those spans exactly (no overlap, so 50% blacks never stack);
                                    // only the first/last drawn line gets the extra padY above/below.
                                    val drawn = (0 until tl.lineCount).filter { tl.getLineRight(it) > tl.getLineLeft(it) }
                                    for (i in drawn) {
                                        val l = tl.getLineLeft(i)
                                        val rt = tl.getLineRight(i)
                                        val top = tl.getLineTop(i) + if (i == drawn.first()) 0f else padY
                                        val bottom = tl.getLineBottom(i) + if (i == drawn.last()) 2 * padY else padY
                                        drawRoundRect(
                                            color = Color(subStyle.backgroundArgb),
                                            // Horizontally, line l..rt maps to rect l..rt+2padX.
                                            topLeft = androidx.compose.ui.geometry.Offset(l, top),
                                            size = androidx.compose.ui.geometry.Size(rt - l + 2 * padX, bottom - top),
                                            cornerRadius = r,
                                        )
                                    }
                                }
                                .padding(horizontal = 7.dp, vertical = 2.dp),
                        )
                    }
                }
                // Buffering spinner — ExoPlayer goes to STATE_BUFFERING
                // after a seek while it waits for the next HLS
                // keyframe. Without this the screen looks frozen
                // mid-jump.
                if (isBuffering) {
                    CircularProgressIndicator(
                        modifier = Modifier
                            .align(Alignment.Center)
                            .size(64.dp),
                        color = KhouchColors.Accent,
                    )
                }
                // "Up Next" overlay (#11) — Netflix-style hint that the
                // next series episode is about to begin. Appears during
                // the final ~20 s of an episode and auto-focuses, so a
                // single OK press skips ahead. UP/LEFT/RIGHT defocus
                // back to the player; if the user ignores it entirely,
                // STATE_ENDED auto-progresses to the same destination.
                val ne = nextEpState
                // Skip intro / recap, or the credits countdown (which replaces the Up Next card).
                val sk = skip
                if (episodesOpen) {
                    // The panel covers the skip / Up Next corner.
                } else if (creditsLeft != null && ne != null) {
                    CreditsCountdown(
                        label = ne.label,
                        secondsLeft = creditsLeft,
                        counting = vm.autoplay.next && !endedNoAuto,
                        focused = skipFocused,
                        selected = creditsButton,
                        modifier = Modifier.align(Alignment.BottomEnd).padding(end = 48.dp, bottom = 96.dp),
                    )
                } else if (skipKey != null && sk != null) {
                    SkipButton(
                        label = sk.label,
                        focused = skipFocused,
                        modifier = Modifier.align(Alignment.BottomEnd).padding(end = 48.dp, bottom = 96.dp),
                    )
                }
                if (showNextOverlay && ne != null && creditsLeft == null && !episodesOpen) {
                    val remainingMsNow = remainingMs ?: 0L
                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .padding(end = 48.dp, bottom = 96.dp)
                            .background(
                                if (nextOverlayFocused) KhouchColors.Focus
                                else KhouchColors.Scrim.copy(alpha = 0.9f),
                                shape = RoundedCornerShape(12.dp),
                            )
                            .focusRequester(nextOverlayFocus)
                            .onFocusChanged { focus ->
                                nextOverlayFocused = focus.isFocused
                            }
                            .focusable()
                            .clickable { goNext(ne.id, ne.ext, false) }
                            .padding(horizontal = 20.dp, vertical = 14.dp),
                    ) {
                        Column {
                            Text(
                                if (vm.autoplay.next && !endedNoAuto) "UP NEXT · in ${(remainingMsNow / 1000L).coerceAtLeast(0L)}s" else "UP NEXT",
                                color = if (nextOverlayFocused) KhouchColors.OnFocus
                                        else KhouchColors.FgDim,
                                fontSize = 14.sp,
                            )
                            Spacer(Modifier.height(4.dp))
                            Text(
                                "▸ ${ne.label}",
                                color = if (nextOverlayFocused) KhouchColors.OnFocus
                                        else KhouchColors.Fg,
                                fontSize = 18.sp,
                            )
                            Spacer(Modifier.height(4.dp))
                            Text(
                                if (endedNoAuto) "OK to play" else "OK to skip · UP to keep watching",
                                color = if (nextOverlayFocused) KhouchColors.OnFocus
                                        else KhouchColors.FgDim,
                                fontSize = 14.sp,
                            )
                        }
                    }
                }
                // Real-progress overlay — replaces what would
                // otherwise be PlayerView's misleading "00:00 / 14:00"
                // (the encoded-so-far length) with the actual
                // "<real time> / <full movie duration>". Renders the
                // re-anchor offset (`transcodeAnchorMs`) + the
                // player's current position over the full movie
                // length so the user can see how far into the movie
                // they really are, and that they have room to fast-
                // forward via the burst-RIGHT path even when the
                // encoded playlist ends much earlier.
                //
                // Hidden when fullDurationMs == 0 (live mode, or the
                // panel didn't supply a duration — falls back to the
                // PlayerView default).
                val fullDurMs = vm.fullDurationMs.collectAsState().value
                // Show scrubber for all non-live modes. fullDurMs comes from
                // the panel's duration_secs for movies; series episodes don't
                // have a dedicated duration endpoint so we fall back to
                // exo.duration (accurate for direct MP4/MKV files).
                if (mode != "live") {
                    var playerNowMs by remember { mutableStateOf(0L) }
                    var exoDurMs by remember { mutableStateOf(0L) }
                    // 1 Hz is the lowest cadence the eye can't tell apart
                    // from continuous on a scrubber. Half the recompositions
                    // of the previous 500ms loop. Also gated on
                    // scrubberVisible — no point burning cycles updating
                    // a Row that's currently invisible (which is the
                    // common case once playback is steady).
                    LaunchedEffect(state, transcodeAnchorMs, scrubberVisible) {
                        if (!scrubberVisible) return@LaunchedEffect
                        while (true) {
                            playerNowMs = exo.currentPosition
                            if (fullDurMs == 0L) exoDurMs = exo.duration.coerceAtLeast(0L)
                            delay(1000L)
                        }
                    }
                    val effectiveDurMs = if (fullDurMs > 0L) fullDurMs else exoDurMs
                    if (effectiveDurMs > 0L && scrubberVisible) {
                    val realPosMs = (transcodeAnchorMs + playerNowMs).coerceIn(0L, effectiveDurMs)
                    // Three sources of "what the thumb represents":
                    //  - scrubFocused (D-pad UP, user drives it): scrubPreviewMs
                    //  - pendingSeekDeltaMs != 0 (rapid press-mash): realPos + delta
                    //  - otherwise: actual playback position
                    val previewMs = when {
                        scrubFocused -> scrubPreviewMs.coerceIn(0L, effectiveDurMs)
                        pendingSeekDeltaMs != 0L ->
                            (realPosMs + pendingSeekDeltaMs).coerceIn(0L, effectiveDurMs)
                        else -> realPosMs
                    }
                    val isScrubbing = scrubFocused || pendingSeekDeltaMs != 0L
                    fun fmt(ms: Long): String {
                        val s = (ms / 1000L).toInt()
                        val h = s / 3600
                        val m = (s % 3600) / 60
                        val ss = s % 60
                        return if (h > 0) "%d:%02d:%02d".format(h, m, ss)
                               else "%d:%02d".format(m, ss)
                    }
                    Row(
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .fillMaxWidth()
                            .background(
                                androidx.compose.ui.graphics.Brush.verticalGradient(
                                    0f to Color.Transparent,
                                    0.35f to KhouchColors.Scrim.copy(alpha = 0.75f),
                                    1f to KhouchColors.Scrim.copy(alpha = 0.9f),
                                )
                            )
                            .padding(horizontal = 24.dp, vertical = if (scrubFocused) 18.dp else 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = fmt(if (isScrubbing) previewMs else realPosMs),
                            color = if (isScrubbing) KhouchColors.Accent else KhouchColors.Fg,
                            fontSize = if (scrubFocused) 18.sp else 16.sp,
                            style = androidx.tv.material3.LocalTextStyle.current.copy(fontFeatureSettings = com.khouch.fonts.KhouchFonts.Tabular),
                            modifier = Modifier.width(96.dp),
                        )
                        androidx.compose.material3.LinearProgressIndicator(
                            progress = { (previewMs.toFloat() / effectiveDurMs.toFloat()).coerceIn(0f, 1f) },
                            modifier = Modifier
                                .weight(1f)
                                .padding(horizontal = 16.dp)
                                .height(if (scrubFocused) 6.dp else 4.dp),
                            color = KhouchColors.Accent,
                            trackColor = KhouchColors.Track,
                            strokeCap = androidx.compose.ui.graphics.StrokeCap.Round,
                        )
                        Text(
                            text = fmt(effectiveDurMs),
                            color = KhouchColors.Fg,
                            fontSize = if (scrubFocused) 18.sp else 16.sp,
                            style = androidx.tv.material3.LocalTextStyle.current.copy(fontFeatureSettings = com.khouch.fonts.KhouchFonts.Tabular),
                            modifier = Modifier.width(96.dp),
                            textAlign = androidx.compose.ui.text.style.TextAlign.End,
                        )
                    }
                    // Trick-play frame above the scrub position (only frames near it; none = no preview).
                    val tp = trickplay
                    val frameT = if (isScrubbing && tp != null)
                        com.khouch.tv.playback.Trickplay.frameFor(tp.frames, previewMs / 1000.0, tp.interval) else null
                    LaunchedEffect(frameT) {
                        val t = frameT ?: run { scrubFrame = null; return@LaunchedEffect }
                        vm.cachedTrickplayFrame(t)?.let { scrubFrame = t to it; return@LaunchedEffect }
                        // Debounce: a fast scrub only fetches the frame it settles on.
                        delay(120L)
                        scrubFrame = vm.trickplayFrame(t)?.let { t to it }
                    }
                    // Until the wanted frame arrives the last one stays up, labelled with its
                    // own time (no blink while a held key scrubs).
                    val shownFrame = scrubFrame
                    if (shownFrame != null && frameT != null) {
                        val frame = shownFrame.second
                        TrickplayPreview(
                            frame = frame,
                            timeLabel = fmt((shownFrame.first * 1000).toLong()),
                            fraction = previewMs.toFloat() / effectiveDurMs.toFloat(),
                            // Above the scrub hint pill / the seek row.
                            bottom = if (scrubFocused) 116.dp else 72.dp,
                        )
                    }
                    if (scrubFocused) {
                        // Hint pill above the scrubber — surfaces the new
                        // affordance for users who don't know UP entered
                        // a scrub mode.
                        Box(
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .padding(bottom = 80.dp)
                                .background(KhouchColors.Scrim.copy(alpha = 0.72f), RoundedCornerShape(16.dp))
                                .padding(horizontal = 16.dp, vertical = 6.dp),
                        ) {
                            Text(
                                "◀ ▶ scrub · OK to seek · BACK to cancel",
                                color = KhouchColors.FgDim,
                                fontSize = 14.sp,
                            )
                        }
                    }
                    } // end effectiveDurMs > 0
                } // end mode != "live"
                // Series action bar: rides with the controls, stays while it holds the remote.
                if (hasActionBar && !episodesOpen && !optionsOpen && !scrubFocused && pendingSeekDeltaMs == 0L &&
                    (actionFocused || controlsVisible || scrubberVisible)) {
                    PlayerActionBar(
                        actions = barActions,
                        focused = actionFocused,
                        selected = actionIdx,
                        bottom = if (scrubberVisible) 72.dp else 28.dp,
                    )
                }
                if (episodesOpen) {
                    EpisodesPanel(
                        episodes = panelEpisodes,
                        season = epSeason,
                        highlight = epHighlight,
                        playingId = vm.playingEpisodeId(),
                    )
                }
            }
        }
        if (stillWatching) StillWatchingPrompt(title)
        // "Reconnecting..." / "Switching stream..." while the VM recovers.
        val recoveryNote by vm.recoveryNote.collectAsState()
        recoveryNote?.let { note ->
            Text(
                note,
                color = KhouchColors.Fg,
                fontSize = 16.sp,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 32.dp)
                    .background(KhouchColors.Scrim.copy(alpha = 0.72f), RoundedCornerShape(16.dp))
                    .padding(horizontal = 16.dp, vertical = 6.dp),
            )
        }
        // Channel banner (~3 s) on every channel start and zap press.
        if (mode == "live") {
            val rewindNote by vm.rewindNote.collectAsState()
            // Sent back to live: the panel has nothing left to act on.
            LaunchedEffect(rewindNote) { if (rewindNote != null) rewindOpen = false }
            rewindNote?.let {
                Text(
                    it,
                    color = KhouchColors.Fg,
                    fontSize = 20.sp,
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .padding(top = 48.dp)
                        .background(KhouchColors.Scrim.copy(alpha = 0.9f), RoundedCornerShape(16.dp))
                        .padding(horizontal = 24.dp, vertical = 12.dp),
                )
            }
            if (catchup != null && !rewindOpen && !optionsOpen) BehindLiveBadge(
                positionSec = { watchedSec() },
                modifier = Modifier.align(Alignment.TopEnd).padding(24.dp),
            )
            if (rewindOpen && vm.archiveSecs() > 0L) RewindPanel(
                state = rewind,
                positionSec = { watchedSec() },
                archiveSecs = vm.archiveSecs(),
                behindLive = catchup != null,
                modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 48.dp),
            )
            val banner by vm.banner.collectAsState()
            var bannerVisible by remember { mutableStateOf(false) }
            LaunchedEffect(banner) {
                if (banner == null) return@LaunchedEffect
                bannerVisible = true
                delay(BANNER_MS)
                bannerVisible = false
            }
            val b = banner
            if (bannerVisible && b != null && !optionsOpen) {
                ChannelBanner(
                    name = vm.channelName(b.id),
                    slot = com.khouch.tv.ui.live.favouriteSlot(vm.liveFavourites(), b.id),
                    streamId = b.id,
                    modifier = Modifier.align(Alignment.BottomStart).padding(start = 48.dp, bottom = 48.dp),
                )
            }
            rescueUndo?.let { u ->
                Text(
                    "Switched to ${u.altName.trimEnd('.')}. Press OK to undo",
                    color = KhouchColors.Fg,
                    fontSize = 20.sp,
                    maxLines = 1,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .padding(top = 96.dp)
                        .background(KhouchColors.Scrim.copy(alpha = 0.9f), RoundedCornerShape(16.dp))
                        .padding(horizontal = 24.dp, vertical = 12.dp),
                )
            }
        }
    }
}

private enum class OptionRow { FAVOURITE, REWIND, SPEED }

@Composable
private fun ChannelBanner(name: String, slot: Int?, streamId: Long, modifier: Modifier) {
    val programs by remember(streamId) { GuideEpgCache.flow(streamId.toInt()) }.collectAsState()
    val nn = remember(programs) { com.khouch.tv.ui.live.nowNext(programs, System.currentTimeMillis()) }
    val fmt = remember { java.text.SimpleDateFormat("h:mm", java.util.Locale.getDefault()) }
    Row(
        modifier = modifier
            .width(720.dp)
            .background(KhouchColors.Scrim.copy(alpha = 0.9f), RoundedCornerShape(16.dp))
            .padding(horizontal = 20.dp, vertical = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (slot != null) {
            Box(
                modifier = Modifier
                    .size(56.dp)
                    .background(KhouchColors.Accent, RoundedCornerShape(12.dp)),
                contentAlignment = Alignment.Center,
            ) {
                Text("$slot", color = KhouchColors.Bg, fontSize = 26.sp)
            }
            Spacer(Modifier.width(16.dp))
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                (if (slot != null) "★  " else "") + name,
                color = KhouchColors.Fg, fontSize = 24.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            val now = nn.now
            val nowTitle = now?.title?.takeIf { it.isNotBlank() }
            if (nowTitle != null) {
                Spacer(Modifier.height(6.dp))
                val range = if (now.startTs != null && now.stopTs != null)
                    "  ·  ${fmt.format(java.util.Date(now.startTs * 1000L))}–${fmt.format(java.util.Date(now.stopTs * 1000L))}" else ""
                Text("NOW  $nowTitle$range", color = KhouchColors.Fg, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                nn.progress?.let { f ->
                    Spacer(Modifier.height(6.dp))
                    Box(Modifier.fillMaxWidth().height(4.dp).background(KhouchColors.Track, RoundedCornerShape(2.dp))) {
                        Box(Modifier.fillMaxWidth(f).height(4.dp).background(KhouchColors.Accent, RoundedCornerShape(2.dp)))
                    }
                }
                nn.next?.title?.takeIf { it.isNotBlank() }?.let {
                    Spacer(Modifier.height(6.dp))
                    Text("NEXT  $it", color = KhouchColors.FgDim, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            } else if (programs.isNotEmpty() || GuideEpgCache.hasFetched(streamId.toInt())) {
                Spacer(Modifier.height(6.dp))
                Text("No guide data", color = KhouchColors.FgDim, fontSize = 14.sp)
            }
        }
    }
}

// HTTP status of an InvalidResponseCodeException anywhere in the cause chain
// (0 if the error isn't an HTTP status failure). 410 + Khouch-Displaced means
// another device took the single provider slot.
private fun httpStatusOf(error: Throwable): Int {
    var t: Throwable? = error
    var depth = 0
    while (t != null && depth++ < 8) {
        if (t is androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException) return t.responseCode
        t = t.cause
    }
    return 0
}

/** Subtitles-sheet debug readout (debug builds): owns the 4 Hz polling state so only it recomposes. */
@Composable
private fun SubtitleDebugReadout(
    exo: androidx.media3.exoplayer.ExoPlayer,
    subUi: com.khouch.tv.playback.SubtitleUi,
    cues: List<com.khouch.tv.playback.SubtitleCue>,
    offsetMs: Long,
    scale: Double,
    anchorMs: Long,
    isTranscode: Boolean,
    fetch: com.khouch.tv.playback.SubtitleFetchInfo?,
) {
    var exoMs by remember { mutableStateOf(exo.currentPosition) }
    var wallMs by remember { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            exoMs = exo.currentPosition
            wallMs = System.currentTimeMillis()
            delay(250L)
        }
    }
    val firstMs = remember(cues) { cues.firstOrNull()?.startMs }
    val lastMs = remember(cues) { cues.maxOfOrNull { it.endMs } }
    com.khouch.tv.playback.SubtitleDebug.lines(
        com.khouch.tv.playback.SubtitleDebugInput(
            selected = subUi.selected,
            loading = subUi.loading,
            message = subUi.message,
            cues = cues,
            offsetMs = offsetMs,
            scale = scale,
            exoPosMs = exoMs,
            anchorMs = anchorMs,
            isTranscode = isTranscode,
            overlayHidden = true,
            fetch = fetch,
            nowWallMs = wallMs,
            firstCueStartMs = firstMs,
            lastCueEndMs = lastMs,
        ),
    ).forEach { line ->
        Text(
            line,
            color = KhouchColors.FgDim,
            fontSize = 11.sp,
            fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 16.dp),
        )
    }
}

// Skip intro / recap: holds the remote when it appears (OK skips); white
// fill = focused, a dark outlined pill once the user moved off it.
private fun applyCaptionStyle(sv: androidx.media3.ui.SubtitleView, st: com.khouch.tv.playback.SubtitleStyle) {
    // The user's size and colours win over sizes carried in the stream; embedded
    // styling (italics / bold, positions) stays.
    sv.setApplyEmbeddedFontSizes(false)
    sv.setStyle(
        androidx.media3.ui.CaptionStyleCompat(
            st.textArgb.toInt(),
            st.backgroundArgb.toInt(),
            android.graphics.Color.TRANSPARENT,
            if (st.shadow) androidx.media3.ui.CaptionStyleCompat.EDGE_TYPE_DROP_SHADOW
            else androidx.media3.ui.CaptionStyleCompat.EDGE_TYPE_NONE,
            android.graphics.Color.BLACK,
            null,
        ),
    )
    // Media3's default size (5.33% of the view height, scaled by Accessibility >
    // Captions) times the chosen step, so Medium looks as before.
    val cm = sv.context.getSystemService(android.content.Context.CAPTIONING_SERVICE) as? android.view.accessibility.CaptioningManager
    val scale = cm?.takeIf { it.isEnabled }?.fontScale ?: 1f
    sv.setFractionalTextSize(androidx.media3.ui.SubtitleView.DEFAULT_TEXT_SIZE_FRACTION * st.sizeMultiplier * scale)
}

@Composable
private fun SkipButton(label: String, focused: Boolean, modifier: Modifier = Modifier) {
    Box(
        modifier
            .background(if (focused) KhouchColors.Focus else KhouchColors.Scrim.copy(alpha = 0.72f), RoundedCornerShape(8.dp))
            .then(if (focused) Modifier else Modifier.border(1.dp, Color(0x4DFFFFFF), RoundedCornerShape(8.dp)))
            .padding(horizontal = 22.dp, vertical = 12.dp),
    ) {
        Text(
            if (focused) "$label   OK" else label,
            color = if (focused) KhouchColors.OnFocus else KhouchColors.Fg,
            fontSize = 18.sp,
            fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold,
        )
    }
}

// Credits started on a series with a next episode: counts down, then plays it.
// LEFT / RIGHT pick Watch credits / Next episode, OK applies.
@Composable
private fun CreditsCountdown(
    label: String,
    secondsLeft: Int,
    // false = autoplay off: an Up Next card that never plays on its own.
    counting: Boolean,
    focused: Boolean,
    selected: Int,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier
            .width(360.dp)
            .background(KhouchColors.Scrim.copy(alpha = 0.9f), RoundedCornerShape(12.dp))
            .padding(horizontal = 18.dp, vertical = 14.dp),
    ) {
        Text(if (counting) "Next episode in ${secondsLeft}s" else "Up next", color = KhouchColors.FgDim, fontSize = 14.sp)
        Spacer(Modifier.height(2.dp))
        Text(label, color = KhouchColors.Fg, fontSize = 18.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold)
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            listOf("Watch credits", "Next episode").forEachIndexed { i, text ->
                val hi = focused && i == selected
                Box(
                    Modifier
                        .background(
                            when {
                                hi -> KhouchColors.Focus
                                i == 1 -> KhouchColors.Selected
                                else -> KhouchColors.Glass
                            },
                            RoundedCornerShape(50),
                        )
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                ) {
                    Text(
                        text,
                        color = if (hi) KhouchColors.OnFocus else if (i == 1) KhouchColors.AccentInk else KhouchColors.Fg,
                        fontSize = 15.sp,
                        fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold,
                    )
                }
            }
        }
        if (counting) Spacer(Modifier.height(10.dp))
        if (counting) Box(Modifier.fillMaxWidth().height(4.dp).background(KhouchColors.Track, RoundedCornerShape(2.dp))) {
            Box(
                Modifier
                    .fillMaxWidth(1f - secondsLeft / com.khouch.tv.playback.SkipLogic.CREDITS_COUNTDOWN_SEC.toFloat())
                    .height(4.dp)
                    .background(KhouchColors.Accent, RoundedCornerShape(2.dp)),
            )
        }
    }
}

// Frame preview centred over the scrub position (scrubber bar spans the
// screen minus 136 dp each side: 24 dp padding + 96 dp time + 16 dp gap).
@Composable
private fun BoxScope.TrickplayPreview(
    frame: androidx.compose.ui.graphics.ImageBitmap,
    timeLabel: String,
    fraction: Float,
    bottom: androidx.compose.ui.unit.Dp,
) {
    val screenW = androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp.toFloat()
    val w = 240f
    val h = w * frame.height / frame.width.coerceAtLeast(1)
    val barLeft = 136f
    val left = com.khouch.tv.playback.Trickplay.previewLeft(fraction, barLeft, (screenW - 2 * barLeft).coerceAtLeast(0f), w, screenW)
    Column(
        Modifier
            .align(Alignment.BottomStart)
            .padding(start = left.dp, bottom = bottom)
            .width(w.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        androidx.compose.foundation.Image(
            bitmap = frame,
            contentDescription = null,
            contentScale = androidx.compose.ui.layout.ContentScale.Crop,
            modifier = Modifier
                .width(w.dp)
                .height(h.dp)
                .border(1.dp, Color(0x99FFFFFF), RoundedCornerShape(6.dp))
                .padding(2.dp)
                .background(Color.Black),
        )
        Text(
            timeLabel,
            color = Color.White,
            fontSize = 15.sp,
            style = androidx.tv.material3.LocalTextStyle.current.copy(fontFeatureSettings = com.khouch.fonts.KhouchFonts.Tabular),
            fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold,
            modifier = Modifier
                .padding(top = 4.dp)
                .background(KhouchColors.Scrim.copy(alpha = 0.72f), RoundedCornerShape(4.dp))
                .padding(horizontal = 8.dp, vertical = 2.dp),
        )
    }
}

// The 3rd consecutive auto-played episode waits here (stream not opened yet).
@Composable
private fun StillWatchingPrompt(title: String) {
    Box(
        Modifier.fillMaxSize().background(Color(0xF2000000)),
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(32.dp)) {
            Text("Are you still watching?", color = Color.White, fontSize = 30.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold)
            if (title.isNotBlank()) {
                Spacer(Modifier.height(8.dp))
                Text(title, color = KhouchColors.FgDim, fontSize = 18.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            Spacer(Modifier.height(28.dp))
            Box(
                Modifier
                    .background(KhouchColors.Focus, RoundedCornerShape(50))
                    .padding(horizontal = 36.dp, vertical = 12.dp),
            ) {
                Text("Continue watching", color = KhouchColors.OnFocus, fontSize = 18.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold)
            }
            Spacer(Modifier.height(14.dp))
            Text("Press any button to continue  ·  BACK to stop", color = KhouchColors.FgDim, fontSize = 15.sp)
        }
    }
}
