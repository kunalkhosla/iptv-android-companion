package com.khouch.phone.ui.player

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.khouch.core.data.downloads.DownloadEntry
import com.khouch.core.data.downloads.DownloadsRepo
import com.khouch.core.data.model.AudioTrack
import com.khouch.core.data.repo.KhouchRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File

sealed class PlaybackState {
    object Loading : PlaybackState()
    data class Ready(val url: String, val isTranscode: Boolean) : PlaybackState()
    data class Error(val message: String) : PlaybackState()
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
    val mode: String,
    val streamId: Int,
    private val ext: String,
    private val parentId: Int = 0,
    private val fromStart: Boolean = false,
) : ViewModel() {

    private val _state = MutableStateFlow<PlaybackState>(PlaybackState.Loading)
    val state = _state.asStateFlow()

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
    private val _nextEpisode = MutableStateFlow<NextEpisode?>(null)
    val nextEpisode = _nextEpisode.asStateFlow()

    private suspend fun computeNextEpisode() {
        if (mode != "series" || parentId <= 0) return
        val info = runCatching { repo.seriesInfo(parentId) }.getOrNull() ?: return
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
                if (ep.id.toIntOrNull() == streamId) found = true
            }
        }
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

    private val _audioTrackIndex = MutableStateFlow(0)
    val audioTrackIndex = _audioTrackIndex.asStateFlow()

    private fun fetchTracks() {
        if (mode == "live") return
        viewModelScope.launch {
            runCatching { repo.tracks(mode, streamId, ext) }
                .onSuccess { _audioTracks.value = it.audioTracks }
        }
    }

    // Build the suffix appended to the signed transcode URL, combining a
    // non-default audio track (&at=<index>) with a non-auto quality preset
    // (&q=<key>). Both are outside the HMAC signature, so safe to append
    // after ?s=…. Picking a non-default audio track forces transcode.
    private fun transcodeSuffix(): String = buildString {
        val at = _audioTrackIndex.value
        if (at > 0) append("&at=$at")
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

    fun resolve() {
        // Reset per-title audio state so a new episode/movie doesn't
        // inherit the previous one's track selection or list, then fetch
        // this title's tracks fire-and-forget.
        _audioTracks.value = emptyList()
        _audioTrackIndex.value = 0
        fetchTracks()
        viewModelScope.launch {
            if (mode != "live") {
                // fromStart=true (an auto-advanced next episode) starts
                // fresh, ignoring any saved position.
                if (fromStart) {
                    resumeApplied = true
                } else {
                    val p = repo.progressFor(mode, streamId)
                    if (p != null && p.p > 30 && p.p < (p.d - 10).coerceAtLeast(0.0)) {
                        _resumeMs.value = (p.p * 1000.0).toLong()
                    }
                }
                if (mode == "movie") {
                    repo.movieDurationSecs(streamId)?.let { secs ->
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
                    if (parentId > 0) repo.setLastEpisodeDetached(parentId, streamId)
                }
            }
            runCatching { repo.pushRecent(mode, streamId) }
            runCatching { repo.playEvent(mode, streamId) }

            // If this item is already on disk, play the local file — no
            // panel hop, works offline, doesn't burn the panel's
            // max_connections=1 slot. Only for completed downloads with
            // a non-empty file (DownloadManager occasionally reports
            // "SUCCESSFUL" on a 0-byte response — see DownloadsRepo).
            val local = downloads.entryFor(mode, streamId)
            if (local != null && local.status == DownloadEntry.Status.COMPLETED) {
                val f = File(local.localPath)
                if (f.exists() && f.length() > 0) {
                    _state.value = PlaybackState.Ready(
                        "file://${f.absolutePath}", isTranscode = false
                    )
                    return@launch
                }
            }

            runCatching { repo.streamUrls(mode, streamId, ext) }
                .onSuccess { urls ->
                    val url = urls.direct?.takeIf { it.isNotBlank() }
                        ?: urls.transcode?.takeIf { it.isNotBlank() }
                    if (url != null) {
                        _state.value = PlaybackState.Ready(url, isTranscode = urls.direct.isNullOrBlank())
                    } else {
                        _state.value = PlaybackState.Error("No playable URL returned")
                    }
                }
                .onFailure { _state.value = PlaybackState.Error("Couldn't get stream URL — ${it.message}") }
        }
    }

    fun fallbackToTranscode() {
        if (triedTranscode) {
            _state.value = PlaybackState.Error("Playback failed — try another stream")
            return
        }
        triedTranscode = true
        viewModelScope.launch {
            runCatching { repo.streamUrls(mode, streamId, ext) }
                .onSuccess { urls ->
                    val t = urls.transcode
                    if (!t.isNullOrBlank()) _state.value = PlaybackState.Ready(t, isTranscode = true)
                    else _state.value = PlaybackState.Error("No transcode URL available")
                }
                .onFailure { _state.value = PlaybackState.Error("Transcode fallback failed — ${it.message}") }
        }
    }

    // Switch the active quality preset mid-playback, re-resolving the
    // stream and re-anchoring at the current position so the switch
    // doesn't restart at 0:00. "auto" goes back to panel-direct (and
    // re-arms the codec/error auto-fallback); a preset forces the
    // transcoder at that resolution via &q=<key> appended to the signed
    // transcode URL. Mirrors setQuality() in the web client's app.js.
    fun setQuality(q: Quality, currentPositionMs: Long) {
        if (q == _quality.value) return
        _quality.value = q
        viewModelScope.launch {
            runCatching { repo.streamUrls(mode, streamId, ext) }
                .onSuccess { urls ->
                    // Only go panel-direct when BOTH quality is Auto AND no
                    // non-default audio track is selected — otherwise an
                    // active &at= track would be silently dropped (direct
                    // play can't pick a track). transcodeSuffix() carries &at.
                    val ready = if (q == Quality.AUTO && _audioTrackIndex.value == 0) {
                        triedTranscode = false
                        val direct = urls.direct?.takeIf { it.isNotBlank() }
                        if (direct != null) PlaybackState.Ready(direct, isTranscode = false)
                        else urls.transcode?.takeIf { it.isNotBlank() }
                            ?.let { PlaybackState.Ready(it, isTranscode = true) }
                    } else {
                        urls.transcode?.takeIf { it.isNotBlank() }
                            ?.let { PlaybackState.Ready("$it${transcodeSuffix()}", isTranscode = true) }
                    }
                    if (ready != null) {
                        reanchor(currentPositionMs)
                        _state.value = ready
                    } else {
                        _state.value = PlaybackState.Error("No playable URL for ${q.label}")
                    }
                }
                .onFailure { _state.value = PlaybackState.Error("Couldn't switch quality — ${it.message}") }
        }
    }

    // Switch the active audio track mid-playback. A non-default track
    // forces the server transcoder via &at=<index> appended to the signed
    // transcode URL (combined with &q=<key> when a quality preset is
    // active). Re-resolves and re-anchors at the current position so the
    // switch doesn't restart at 0:00. Selecting track 0 (the default)
    // with quality on Auto returns to panel-direct. Mirrors setQuality().
    fun setAudioTrack(index: Int, currentPositionMs: Long) {
        if (index == _audioTrackIndex.value) return
        _audioTrackIndex.value = index
        viewModelScope.launch {
            runCatching { repo.streamUrls(mode, streamId, ext) }
                .onSuccess { urls ->
                    val suffix = transcodeSuffix()
                    val ready = if (suffix.isEmpty()) {
                        triedTranscode = false
                        val direct = urls.direct?.takeIf { it.isNotBlank() }
                        if (direct != null) PlaybackState.Ready(direct, isTranscode = false)
                        else urls.transcode?.takeIf { it.isNotBlank() }
                            ?.let { PlaybackState.Ready(it, isTranscode = true) }
                    } else {
                        urls.transcode?.takeIf { it.isNotBlank() }
                            ?.let { PlaybackState.Ready("$it$suffix", isTranscode = true) }
                    }
                    if (ready != null) {
                        reanchor(currentPositionMs)
                        _state.value = ready
                    } else {
                        _state.value = PlaybackState.Error("No playable URL for selected audio")
                    }
                }
                .onFailure { _state.value = PlaybackState.Error("Couldn't switch audio — ${it.message}") }
        }
    }

    // Re-arm the resume mechanism so the next Ready seeks to `positionMs`
    // instead of restarting. consumeResumeMs() is one-shot; this resets
    // it for the upcoming quality re-resolve.
    private fun reanchor(positionMs: Long) {
        _resumeMs.value = positionMs.coerceAtLeast(0L)
        resumeApplied = false
    }

    fun recordProgress(positionSec: Double, durationSec: Double) {
        repo.postProgressDetached(mode, streamId, positionSec, durationSec)
    }
}
