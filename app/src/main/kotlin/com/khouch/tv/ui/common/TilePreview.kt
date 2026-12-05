package com.khouch.tv.ui.common

import android.view.TextureView
import androidx.annotation.OptIn
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.foundation.Image
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.util.lerp
import kotlinx.coroutines.flow.first
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import androidx.tv.material3.Text
import com.khouch.tv.data.model.HomeItem
import com.khouch.tv.data.model.PosterResponse
import com.khouch.tv.data.prefs.UserPrefs
import com.khouch.tv.data.repo.KhouchRepository
import com.khouch.tv.playback.PreviewSource
import com.khouch.tv.playback.TilePreviewEffect
import com.khouch.tv.playback.TilePreviewEvent
import com.khouch.tv.playback.TilePreviewFocus
import com.khouch.tv.playback.TilePreviewLogic
import com.khouch.tv.playback.TilePreviewStart
import com.khouch.tv.playback.TilePreviewPlay
import com.khouch.tv.playback.TilePreviewState
import com.khouch.tv.playback.TilePreviewStream
import com.khouch.tv.playback.Trailers
import com.khouch.tv.ui.theme.KhouchColors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.koin.compose.koinInject

/** The app's one tile-preview controller (null = previews unavailable, e.g. in tests). */
val LocalTilePreview = staticCompositionLocalOf<TilePreviewController?> { null }

/**
 * Netflix-style focused-tile previews (rules: [TilePreviewLogic]). One per app, so
 * there is never more than one preview and never more than one ExoPlayer for it
 * (the Chromecast decodes one video at a time). Main thread only.
 *
 * Tiles report focus / blur; after the dwell the focused tile expands and plays the
 * cached trailer clip, else the title stream preview (server-side lowest priority),
 * else the backdrop pans. A blur stops everything at once. The player is reused across
 * a trailer -> stream fallback and released a few seconds after the last preview.
 */
@Stable
class TilePreviewController(
    private val context: android.content.Context,
    private val repo: KhouchRepository,
    private val scope: CoroutineScope,
) {
    var state: TilePreviewState by mutableStateOf(TilePreviewState.Idle)
        private set
    /** Bound to the expanded card's TextureView while a source plays. */
    var player: ExoPlayer? by mutableStateOf(null)
        private set
    /** Detail (backdrop / logo / meta) of the tile [detailKey], once fetched. */
    var detail: PosterResponse? by mutableStateOf(null)
        private set
    var detailKey: String? by mutableStateOf(null)
        private set
    /** Bumped when the player's video size changes (re-crop the texture). */
    var videoSizeTick by mutableLongStateOf(0L)
        private set

    // Settings (collected from UserPrefs by rememberTilePreviewController).
    var enabled by mutableStateOf(true)
    var sound by mutableStateOf(true)
        private set
    /** Settings > Preview sound; applies to a preview already playing too. */
    fun updateSound(v: Boolean) {
        sound = v
        player?.let { p ->
            p.volume = if (v) 1f else 0f
            p.trackSelectionParameters = p.trackSelectionParameters.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, !v).build()
        }
    }
    var dwellMs by mutableLongStateOf(TilePreviewLogic.DEFAULT_DWELL_MS)
    /** Focused tile + whether the app is resumed (false while paused / stopped: screensaver, Home button). */
    private val focus = TilePreviewFocus()
    private val started get() = focus.started
    fun setStarted(v: Boolean) {
        val refocus = focus.setStarted(v)
        if (!v) { cancel(); releasePlayer() }
        // Back with a tile still focused: no focus event fires, so restart its dwell here.
        refocus?.let { k -> targets[k]?.let { t -> dispatch(TilePreviewEvent.Focus(k, enabled && TilePreviewLogic.eligibleMode(t.mode))) } }
    }

    /** A preview with video/sound is on screen (the Home hero preview pauses meanwhile). */
    val isPlaying: Boolean get() = (state as? TilePreviewState.Expanded)?.let { it.source != PreviewSource.BACKDROP } == true

    private class Target(val item: HomeItem, val mode: String)
    private val targets = HashMap<String, Target>()
    private var dwellJob: Job? = null
    private var sourceJob: Job? = null
    private var detailJob: Job? = null
    private var releaseJob: Job? = null
    private var streamSid: String? = null
    // What the running stream preview plays (the handoff's target), with [streamSid].
    private var streamInfo: TilePreviewStream? = null
    private var streamBusyUntil = 0L
    // The listener of the source playing now; bumping [playGen] silences any older one.
    private var playListener: Player.Listener? = null
    private var playGen = 0

    fun onFocus(key: String, item: HomeItem, mode: String) {
        targets.clear() // only the focused tile is ever needed
        targets[key] = Target(item, mode)
        val user = focus.focus(key)
        dispatch(TilePreviewEvent.Focus(key, user && enabled && started && TilePreviewLogic.eligibleMode(mode)))
    }

    /**
     * Focus restored to [key] (BACK from a detail / player) is not a dwell: that tile stays
     * still until the user moves. Call right before the restore's requestFocus().
     */
    fun restoringFocus(key: String) = focus.armQuiet(key)
    fun restoreDone(key: String) = focus.clearQuiet(key)
    /** Like [restoringFocus] for a fallback whose landing tile isn't known: every focus until [restoreAnyDone]. */
    fun restoringAnyFocus() = focus.holdQuiet()
    fun restoreAnyDone() = focus.releaseHold()
    /** The focused tile got focus from a restore; a row-entry redirect from it inherits that. */
    val focusedQuietly: Boolean get() = focus.focusedQuietly

    fun onBlur(key: String) {
        focus.blur(key)
        dispatch(TilePreviewEvent.Blur(key))
    }

    /** OK on a tile, a detail / player opening, the app stopping: stop now. */
    fun cancel() {
        dwellJob?.cancel(); dwellJob = null
        dispatch(TilePreviewEvent.Cancel)
    }

    // --- Handoff: OK on a tile playing the title stream goes straight into the real player.

    /** Opens the real player for a handoff; false = it can't navigate now (set by the screen that can; null = none). */
    var onHandoff: ((TilePreviewPlay) -> Boolean)? = null
    /** The frame the expanding overlay shows while the real player starts (null = none). */
    var handoff: TileHandoff? by mutableStateOf(null)
        private set
    // The expanded card's video surface and its window bounds (written by [TilePreviewCard]).
    internal var texture: TextureView? = null
    internal var textureBounds: Rect = Rect.Zero
    // The handed-over preview's sid until the real player has surely asked for its stream.
    private var handoffSid: String? = null
    private var handoffStopJob: Job? = null

    /**
     * OK on [key]: when it shows the title stream itself (not a trailer / the pan), hand it
     * over to the real player at the preview's spot and return true; false = do the usual.
     * The preview's last frame is kept for the expand animation and its player stops at once
     * (no second audio). Its server session is left to the real play request (GET
     * /api/stream stops a preview and waits for its ffmpeg to exit before answering), so the
     * provider never sees two connections.
     */
    fun handOff(key: String?): Boolean {
        val go = onHandoff ?: return false
        if (key == null || !TilePreviewLogic.canHandOff(state, key)) return false
        val p = player ?: return false
        val target = streamInfo?.let { TilePreviewLogic.handoffTarget(it, p.currentPosition) } ?: return false
        val frame = texture?.takeIf { it.isAvailable && it.width > 0 }?.let { tv -> runCatching { tv.bitmap }.getOrNull() }
        // Navigation is composed later, so the card (and the state below) are still intact here;
        // a refused navigation leaves everything as it was and OK opens the detail as usual.
        if (!go(target)) return false
        handoff?.let { endHandoff(it) }
        flushHandoffStop()
        handoffSid = streamSid
        streamSid = null
        streamInfo = null
        dwellJob?.cancel(); dwellJob = null
        dispatch(TilePreviewEvent.HandOff(key))
        handoff = TileHandoff(frame?.asImageBitmap(), textureBounds)
        return true
    }

    /** The real player showed its first frame, failed, or closed: the overlay may go. */
    fun handoffPlayerReady() {
        handoff?.ready = true
        // Past its stream request by now: the stop below is a no-op unless it never asked.
        flushHandoffStop()
    }

    internal fun endHandoff(h: TileHandoff) {
        if (handoff !== h) return
        handoff = null
        if (h.ready || handoffSid == null) return
        // The overlay timed out before the player's first frame: its stream request may still
        // be on the way, and it must be the one that stops the preview (it waits for the
        // ffmpeg exit). Stop it here only if the player never shows up.
        handoffStopJob?.cancel()
        handoffStopJob = scope.launch { delay(HANDOFF_STOP_FALLBACK_MS); flushHandoffStop() }
    }

    // Normally the real play already stopped it; this only covers a player that never asked.
    private fun flushHandoffStop() {
        handoffStopJob?.cancel()
        handoffStopJob = null
        handoffSid?.let { repo.stopTilePreviewDetached(it) }
        handoffSid = null
    }

    private fun dispatch(e: TilePreviewEvent) {
        val (s, fx) = TilePreviewLogic.reduce(state, e)
        state = s
        if (s is TilePreviewState.Idle) { detailJob?.cancel(); detail = null; detailKey = null }
        fx.forEach(::run)
    }

    private fun run(fx: TilePreviewEffect) {
        when (fx) {
            is TilePreviewEffect.StartDwell -> {
                dwellJob?.cancel()
                detailJob?.cancel()
                // Only a timer while focus moves: fast scrolling opens nothing.
                dwellJob = scope.launch {
                    delay(dwellMs)
                    val t = targets[fx.key] ?: return@launch
                    // The overlay's backdrop / logo / meta; also a trailer key the tile lacked.
                    detail = null
                    detailKey = fx.key
                    val d = scope.launch {
                        val r = runCatching { repo.poster(t.mode, t.item.id.toInt()) }.getOrNull()
                        if (detailKey == fx.key) detail = r
                    }
                    detailJob = d
                    if (t.item.trailerKey == null) withTimeoutOrNull(1_500L) { d.join() }
                    val key = trailerKeyFor(t)
                    // Captured once: the plan's fail-key check and the clip URL use the same variant.
                    val withSound = sound
                    // Resume progress (read only: a preview never writes progress / history).
                    val prog = if (t.mode == "movie") repo.progressFor("movie", t.item.id) else null
                    val plan = TilePreviewLogic.plan(
                        trailerUsable = key != null && !PreviewPolicy.recentlyFailed(Trailers.previewFailKey(key, withSound)),
                        streamUsable = android.os.SystemClock.elapsedRealtime() >= streamBusyUntil,
                        resume = TilePreviewLogic.hasResume(t.mode, t.item.id, prog?.p, prog?.d, repo.userState.value.lastEpisode.keys),
                    )
                    dispatch(TilePreviewEvent.DwellElapsed(fx.key, plan, withSound))
                }
            }
            TilePreviewEffect.CancelDwell -> { dwellJob?.cancel(); dwellJob = null }
            is TilePreviewEffect.StartSource -> startSource(fx.key, fx.source)
            TilePreviewEffect.StopPlayer -> stopPlayer()
            TilePreviewEffect.StopServerStream -> {
                streamSid?.let { repo.stopTilePreviewDetached(it) }
                streamSid = null
                streamInfo = null
            }
        }
    }

    private fun trailerKeyFor(t: Target): String? =
        (t.item.trailerKey ?: detail?.trailerKey ?: detail?.trailer?.key)?.takeIf { Trailers.isValidKey(it) }

    private fun startSource(key: String, source: PreviewSource) {
        sourceJob?.cancel()
        // The pan needs nothing (and never fails onward).
        if (source == PreviewSource.BACKDROP) return
        val t = targets[key] ?: return dispatch(TilePreviewEvent.SourceFailed(key, source))
        when (source) {
            PreviewSource.BACKDROP -> Unit
            PreviewSource.TRAILER -> sourceJob = scope.launch {
                val tk = trailerKeyFor(t) ?: run { dispatch(TilePreviewEvent.SourceFailed(key, source)); return@launch }
                val withSound = (state as? TilePreviewState.Expanded)?.takeIf { it.key == key }?.sound ?: sound
                val url = Trailers.previewUrl(repo.currentServerUrl(), tk, withSound)
                if (url == null) { dispatch(TilePreviewEvent.SourceFailed(key, source)); return@launch }
                // Failures are per clip variant (the muted hero / detail clip is a different file).
                play(key, source, MediaItem.fromUri(url), onFail = { PreviewPolicy.markFailed(Trailers.previewFailKey(tk, withSound)) })
            }
            PreviewSource.STREAM -> sourceJob = scope.launch {
                // The call runs in this job: a blur or the timeout cancels it, OkHttp closes the
                // socket and the server drops the request before spawning ffmpeg. A sid already
                // on its way at that moment is stopped by the repo.
                val r = withTimeoutOrNull(TilePreviewLogic.STREAM_REQUEST_TIMEOUT_MS) {
                    try { repo.tilePreview(t.mode, t.item.id) } catch (e: CancellationException) { throw e } catch (e: Exception) { null }
                }
                if (r == null) { dispatch(TilePreviewEvent.SourceFailed(key, source)); return@launch }
                val stillWanted = isActive && (state as? TilePreviewState.Expanded)?.let { it.key == key && it.source == source } == true
                if (r is TilePreviewStart.Ok && !stillWanted) { repo.stopTilePreviewDetached(r.sid); return@launch }
                if (!stillWanted) return@launch
                if (r !is TilePreviewStart.Ok) {
                    if (r is TilePreviewStart.Refused && TilePreviewLogic.backOffOn(r.code, r.reason)) {
                        streamBusyUntil = android.os.SystemClock.elapsedRealtime() + TilePreviewLogic.STREAM_BUSY_BACKOFF_MS
                    }
                    dispatch(TilePreviewEvent.SourceFailed(key, source))
                    return@launch
                }
                streamSid = r.sid
                streamInfo = r.stream
                // No end tag until the clip is fully encoded, so ExoPlayer treats it as
                // live: never speed it up to chase the "live edge" (audible with sound).
                val item = MediaItem.Builder().setUri(r.url).setMimeType(MimeTypes.APPLICATION_M3U8)
                    .setLiveConfiguration(MediaItem.LiveConfiguration.Builder().setMinPlaybackSpeed(1f).setMaxPlaybackSpeed(1f).build())
                    .build()
                play(key, source, item, onFail = {})
            }
        }
    }

    private suspend fun play(key: String, source: PreviewSource, item: MediaItem, onFail: () -> Unit) {
        val p = ensurePlayer()
        playListener?.let(p::removeListener)
        val gen = ++playGen
        val listener = object : Player.Listener {
            override fun onRenderedFirstFrame() { if (gen == playGen) dispatch(TilePreviewEvent.FirstFrame(key, source)) }
            override fun onVideoSizeChanged(videoSize: VideoSize) { if (gen == playGen) videoSizeTick++ }
            override fun onPlaybackStateChanged(st: Int) {
                if (gen == playGen && st == Player.STATE_ENDED) dispatch(TilePreviewEvent.Ended(key, source))
            }
            override fun onPlayerError(error: PlaybackException) {
                if (gen != playGen) return
                onFail()
                dispatch(TilePreviewEvent.SourceFailed(key, source))
            }
        }
        playListener = listener
        p.addListener(listener)
        try {
            p.volume = if (sound) 1f else 0f
            p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
                .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, !sound).build()
            // Start of the clip (an HLS preview without an end tag yet would otherwise
            // start at its live edge).
            p.setMediaItem(item, 0L)
            p.playWhenReady = true
            p.prepare()
            delay(TilePreviewLogic.FIRST_FRAME_TIMEOUT_MS)
            val s = state as? TilePreviewState.Expanded
            if (gen == playGen && s != null && s.key == key && s.source == source && !s.playing) {
                onFail()
                dispatch(TilePreviewEvent.SourceFailed(key, source))
            }
            kotlinx.coroutines.awaitCancellation()
        } finally {
            p.removeListener(listener)
            if (playListener === listener) playListener = null
        }
    }

    @OptIn(UnstableApi::class)
    private fun ensurePlayer(): ExoPlayer {
        releaseJob?.cancel()
        player?.let { return it }
        val p = ExoPlayer.Builder(context)
            .setMediaSourceFactory(
                DefaultMediaSourceFactory(OkHttpDataSource.Factory(repo.trailerHttpClient))
                    .setLoadErrorHandlingPolicy(TilePreviewLoadErrorPolicy),
            )
            // Small buffers: a preview on a 2 GB Chromecast must stay light.
            .setLoadControl(DefaultLoadControl.Builder().setBufferDurationsMs(3_000, 15_000, 1_000, 2_000).build())
            .build()
        // No audio focus: a preview never pauses anything else.
        p.setAudioAttributes(
            AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(),
            false,
        )
        player = p
        return p
    }

    private fun stopPlayer() {
        sourceJob?.cancel()
        sourceJob = null
        playGen++
        val p = player ?: run { playListener = null; return }
        // Detach now (not in play()'s finally, which runs later): the next play() on this
        // shared player must never see the old source's callbacks.
        playListener?.let(p::removeListener)
        playListener = null
        // stop() frees the decoders now; the instance is kept briefly for the next tile.
        p.stop()
        p.clearMediaItems()
        releaseJob?.cancel()
        releaseJob = scope.launch {
            delay(PLAYER_LINGER_MS)
            // Not while a fallback source is still being fetched for an expanded card.
            val s = state as? TilePreviewState.Expanded
            if (s == null || s.source == PreviewSource.BACKDROP) releasePlayer()
        }
    }

    fun releasePlayer() {
        releaseJob?.cancel()
        releaseJob = null
        playGen++
        playListener = null
        player?.release()
        player = null
    }

    private companion object {
        const val PLAYER_LINGER_MS = 4_000L
        const val HANDOFF_STOP_FALLBACK_MS = 30_000L
    }
}

// 4xx (404 not_cached, 409, 410 stopped) is final: no ExoPlayer retries.
@OptIn(UnstableApi::class)
private object TilePreviewLoadErrorPolicy : DefaultLoadErrorHandlingPolicy() {
    override fun getRetryDelayMsFor(loadErrorInfo: LoadErrorHandlingPolicy.LoadErrorInfo): Long {
        val e = loadErrorInfo.exception
        if (e is HttpDataSource.InvalidResponseCodeException && !Trailers.shouldRetryHttp(e.responseCode)) return C.TIME_UNSET
        return super.getRetryDelayMsFor(loadErrorInfo)
    }
}

/** Root provider: one controller for the whole app, settings from [UserPrefs]. */
@Composable
fun ProvideTilePreviews(content: @Composable () -> Unit) {
    val context = LocalContext.current
    val repo: KhouchRepository = koinInject()
    val prefs: UserPrefs = koinInject()
    val scope = rememberCoroutineScope()
    val ctl = remember { TilePreviewController(context.applicationContext, repo, scope) }
    LaunchedEffect(Unit) { prefs.tilePreviews.collect { ctl.enabled = it; if (!it) ctl.cancel() } }
    LaunchedEffect(Unit) { prefs.previewSound.collect { ctl.updateSound(it) } }
    LaunchedEffect(Unit) { prefs.tilePreviewDwellMs.collect { ctl.dwellMs = it } }
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val obs = LifecycleEventObserver { _, e ->
            // Paused (an overlay / screensaver starting) already cancels a pending dwell.
            if (e == Lifecycle.Event.ON_PAUSE) ctl.setStarted(false)
            if (e == Lifecycle.Event.ON_RESUME) ctl.setStarted(true)
        }
        owner.lifecycle.addObserver(obs)
        onDispose {
            owner.lifecycle.removeObserver(obs)
            ctl.cancel()
            ctl.releasePlayer()
        }
    }
    CompositionLocalProvider(LocalTilePreview provides ctl) {
        Box(Modifier.fillMaxSize()) {
            content()
            ctl.handoff?.let { TileHandoffOverlay(ctl, it) }
        }
    }
}

/** A stream preview handed over to the real player: the frame the overlay grows from. */
@Stable
class TileHandoff(val frame: ImageBitmap?, val from: Rect) {
    /** The real player has its first frame (or failed / closed). */
    var ready by mutableStateOf(false)
}

/**
 * The preview's last frame growing from the tile to full screen (over the player screen,
 * which starts underneath at the same moment), held until the real player has its first
 * frame (capped), then faded out.
 */
@Composable
private fun TileHandoffOverlay(ctl: TilePreviewController, h: TileHandoff) {
    val grow = remember(h) { Animatable(if (h.from.isEmpty) 1f else 0f) }
    val fade = remember(h) { Animatable(1f) }
    LaunchedEffect(h) {
        if (h.frame != null) {
            grow.animateTo(1f, tween(TilePreviewLogic.HANDOFF_EXPAND_MS, easing = FastOutSlowInEasing))
            withTimeoutOrNull(TilePreviewLogic.HANDOFF_HOLD_MAX_MS) { snapshotFlow { h.ready }.first { it } }
            fade.animateTo(0f, tween(TilePreviewLogic.HANDOFF_FADE_MS))
        }
        ctl.endHandoff(h)
    }
    val frame = h.frame ?: return
    Image(
        bitmap = frame,
        contentDescription = null,
        contentScale = ContentScale.Crop,
        modifier = Modifier.fillMaxSize().graphicsLayer {
            val t = grow.value
            val f = h.from
            transformOrigin = TransformOrigin(0f, 0f)
            if (!f.isEmpty && size.width > 0f && size.height > 0f) {
                scaleX = lerp(f.width / size.width, 1f, t)
                scaleY = lerp(f.height / size.height, 1f, t)
                translationX = lerp(f.left, 0f, t)
                translationY = lerp(f.top, 0f, t)
            }
            alpha = fade.value
        },
    )
}

/**
 * Content of an expanded tile card: backdrop (slow pan until video shows), the preview
 * video, and a bottom scrim with the title logo / title and one meta line.
 */
@Composable
fun BoxScope.TilePreviewCard(ctl: TilePreviewController, key: String, item: HomeItem, mode: String) {
    val st = ctl.state as? TilePreviewState.Expanded
    val mine = st != null && st.key == key
    val playing = mine && st!!.playing && st.source != PreviewSource.BACKDROP
    val d = ctl.detail?.takeIf { ctl.detailKey == key }
    val art = (d?.backdrop ?: item.poster ?: item.icon).tmdbSize("w780")
    // One slow pan over the art (16 s of visible backdrop in total), then it holds still.
    // It pauses while video shows and resumes from where it was (no jump); never infinite.
    val pan = remember(key) { Animatable(-1f) }
    LaunchedEffect(key, mine, playing) {
        if (!mine || playing) return@LaunchedEffect
        val left = TilePreviewLogic.panRemainingMs(pan.value)
        if (left > 0) pan.animateTo(1f, tween(left, easing = LinearEasing))
    }
    // No art at all (or it fails): the generated title card, never a blank card.
    PosterImage(
        url = art,
        title = item.name,
        modifier = Modifier.fillMaxSize().graphicsLayer {
            val v = pan.value
            scaleX = 1.14f; scaleY = 1.14f
            translationX = v * size.width * 0.06f
        },
    )
    val p = ctl.player
    if (mine && p != null && st!!.source != PreviewSource.BACKDROP) {
        val alpha by animateFloatAsState(if (playing) 1f else 0f, tween(350), label = "tpv")
        val texture = remember { arrayOfNulls<TextureView>(1) }
        LaunchedEffect(ctl.videoSizeTick) { texture[0]?.let { cropToFill(it, p.videoSize) } }
        // Keyed on the player: a new instance gets a fresh TextureView binding.
        androidx.compose.runtime.key(p) { AndroidView(
            factory = { c ->
                TextureView(c).also { tv ->
                    texture[0] = tv
                    ctl.texture = tv
                    p.setVideoTextureView(tv)
                    tv.addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ -> cropToFill(v as TextureView, p.videoSize) }
                }
            },
            onRelease = { tv ->
                p.clearVideoTextureView(tv)
                if (texture[0] === tv) texture[0] = null
                if (ctl.texture === tv) { ctl.texture = null; ctl.textureBounds = Rect.Zero }
            },
            modifier = Modifier.fillMaxSize().clipToBounds().alpha(alpha)
                .onGloballyPositioned { ctl.textureBounds = it.boundsInWindow() },
        ) }
    }
    Column(
        modifier = Modifier
            .align(Alignment.BottomStart)
            .fillMaxWidth()
            .background(Brush.verticalGradient(listOf(Color.Transparent, Color(0xE6000000))))
            .padding(start = 12.dp, end = 12.dp, top = 28.dp, bottom = 10.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        TitleLogo(
            logoUrl = TitleLogoLogic.pick(d?.logo),
            title = item.name,
            height = 40.dp,
            maxWidth = 220.dp,
        ) {
            Text(item.name, color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        val meta = TilePreviewMeta.line(
            year = d?.year ?: item.year,
            rating = d?.rating,
            cert = d?.usCert ?: item.usCert,
            runtimeMin = d?.runtime,
            series = mode == "series",
        )
        if (meta.isNotEmpty()) {
            Row { Text(meta, color = Color(0xFFDDDDDD), fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis) }
        }
    }
}

/** The one meta line under an expanded tile's title (pure, tested). */
object TilePreviewMeta {
    fun line(year: String?, rating: Double?, cert: String?, runtimeMin: Int?, series: Boolean): String = buildList {
        year?.trim()?.takeIf { it.isNotEmpty() }?.let { add(it.take(4)) }
        rating?.takeIf { it > 0.0 }?.let { add("★ %.1f".format(java.util.Locale.US, it)) }
        cert?.trim()?.takeIf { it.isNotEmpty() && it.length <= 8 }?.let { add(it) }
        if (!series) runtimeMin?.takeIf { it > 0 }?.let { add(if (it >= 60) "${it / 60}h ${it % 60}m" else "${it}m") }
    }.joinToString("  ·  ")
}
