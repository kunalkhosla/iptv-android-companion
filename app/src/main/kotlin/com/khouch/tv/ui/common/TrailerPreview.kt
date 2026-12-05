package com.khouch.tv.ui.common

import android.graphics.Matrix
import android.view.TextureView
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.annotation.OptIn
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import com.khouch.tv.data.repo.KhouchRepository
import com.khouch.tv.playback.Trailers
import org.koin.compose.koinInject

/**
 * A clip whose preview failed (404 not_cached until the server has the
 * trailer, unavailable, no first frame) is not asked for again for
 * [Trailers.PREVIEW_RETRY_MS]. Keyed per variant ([Trailers.previewFailKey]): the
 * muted clip and the `?audio=1` clip are separate files and fail separately. Kid gating is the server's (a disallowed
 * title answers 404). Main thread only.
 */
object PreviewPolicy {
    private val failedAt = HashMap<String, Long>()

    fun recentlyFailed(key: String, now: Long = android.os.SystemClock.elapsedRealtime()): Boolean =
        failedAt[key]?.let { now - it < Trailers.PREVIEW_RETRY_MS } == true

    fun markFailed(key: String) { failedAt[key] = android.os.SystemClock.elapsedRealtime() }
}

/**
 * Controller-less trailer preview (Home hero, movie / series detail
 * header), cropped to fill [modifier]. Muted unless [sound] (the Home hero
 * with Settings > Preview sound on: the clip WITH the trailer's audio). Starts after
 * [Trailers.PREVIEW_START_DELAY_MS] of [active] (the caller's focus dwell),
 * fades in on the first frame (the art underneath shows until then) and is
 * released as soon as [active] turns false, the app stops, or it leaves
 * composition. Plays once; the art comes back at the end (player released).
 */
@Composable
fun TrailerPreview(
    trailerKey: String?,
    active: Boolean,
    modifier: Modifier = Modifier,
    sound: Boolean = false,
) {
    val key = trailerKey?.takeIf { Trailers.isValidKey(it) } ?: return
    val context = LocalContext.current
    val repo: KhouchRepository = koinInject()
    var url by remember(key) { mutableStateOf<String?>(null) }
    var shown by remember(key) { mutableStateOf(false) }
    var firstFrame by remember(key) { mutableStateOf(false) }
    var started by remember { mutableStateOf(true) }
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val obs = LifecycleEventObserver { _, e ->
            // Paused, not just stopped: the hero clip can play with sound.
            if (e == Lifecycle.Event.ON_PAUSE) started = false
            if (e == Lifecycle.Event.ON_RESUME) started = true
        }
        owner.lifecycle.addObserver(obs)
        started = owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
        onDispose { owner.lifecycle.removeObserver(obs) }
    }
    val run = active && started
    LaunchedEffect(key, run) {
        if (!run) { url = null; shown = false; firstFrame = false; return@LaunchedEffect }
        if (PreviewPolicy.recentlyFailed(Trailers.previewFailKey(key, sound))) return@LaunchedEffect
        kotlinx.coroutines.delay(Trailers.PREVIEW_START_DELAY_MS)
        url = (if (sound) Trailers.previewUrl(repo.currentServerUrl(), key, sound = true) else repo.trailerPreviewUrl(key)) ?: return@LaunchedEffect
        // No first frame in time (slow / stuck): give up like a failure.
        kotlinx.coroutines.delay(PREVIEW_FIRST_FRAME_TIMEOUT_MS)
        if (!firstFrame) { PreviewPolicy.markFailed(Trailers.previewFailKey(key, sound)); url = null }
    }
    val u = url ?: return
    val alpha by animateFloatAsState(if (shown) 1f else 0f, tween(450), label = "preview")
    val withSound = u.endsWith("?audio=1")
    val player = remember(u) { buildPreviewPlayer(context, repo, u, sound = withSound) }
    val textureRef = remember { arrayOfNulls<TextureView>(1) }
    DisposableEffect(player) {
        val l = object : Player.Listener {
            override fun onRenderedFirstFrame() { shown = true; firstFrame = true }
            override fun onVideoSizeChanged(videoSize: VideoSize) { textureRef[0]?.let { cropToFill(it, videoSize) } }
            override fun onPlaybackStateChanged(state: Int) {
                // Played once: release the codec + buffer (the art shows again) until focus
                // leaves and comes back.
                if (state == Player.STATE_ENDED) { shown = false; url = null }
            }
            override fun onPlayerError(error: PlaybackException) {
                PreviewPolicy.markFailed(Trailers.previewFailKey(key, withSound))
                shown = false
                url = null
            }
        }
        player.addListener(l)
        onDispose {
            player.removeListener(l)
            player.release()
        }
    }
    AndroidView(
        factory = { ctx ->
            TextureView(ctx).also { tv ->
                textureRef[0] = tv
                player.setVideoTextureView(tv)
                tv.addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
                    cropToFill(v as TextureView, player.videoSize)
                }
            }
        },
        onRelease = { tv ->
            player.clearVideoTextureView(tv)
            if (textureRef[0] === tv) textureRef[0] = null
        },
        // The crop transform scales the video past the view: clip it to the art's box
        // (else it spills over the rails under the Home hero).
        modifier = modifier.clipToBounds().alpha(alpha),
    )
}

private const val PREVIEW_FIRST_FRAME_TIMEOUT_MS = 12_000L

@OptIn(UnstableApi::class)
private fun buildPreviewPlayer(context: android.content.Context, repo: KhouchRepository, url: String, sound: Boolean): ExoPlayer =
    ExoPlayer.Builder(context)
        .setMediaSourceFactory(
            DefaultMediaSourceFactory(OkHttpDataSource.Factory(repo.trailerHttpClient))
                .setLoadErrorHandlingPolicy(PreviewLoadErrorPolicy),
        )
        .build().apply {
            volume = if (sound) 1f else 0f
            // No audio focus: a preview must not pause anything else.
            setAudioAttributes(androidx.media3.common.AudioAttributes.DEFAULT, false)
            trackSelectionParameters = trackSelectionParameters.buildUpon()
                .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, !sound).build()
            setMediaItem(MediaItem.fromUri(url))
            playWhenReady = true
            prepare()
        }

// 4xx (404 not_cached / trailer_unavailable) is final: no ExoPlayer retries.
@OptIn(UnstableApi::class)
private object PreviewLoadErrorPolicy : DefaultLoadErrorHandlingPolicy() {
    override fun getRetryDelayMsFor(loadErrorInfo: LoadErrorHandlingPolicy.LoadErrorInfo): Long {
        val e = loadErrorInfo.exception
        if (e is HttpDataSource.InvalidResponseCodeException && !Trailers.shouldRetryHttp(e.responseCode)) return C.TIME_UNSET
        return super.getRetryDelayMsFor(loadErrorInfo)
    }
}

// Centre-crop: scale the video so it covers the view (TextureView stretches by default).
internal fun cropToFill(tv: TextureView, size: VideoSize) {
    val vw = tv.width.toFloat()
    val vh = tv.height.toFloat()
    if (vw <= 0f || vh <= 0f || size.width <= 0 || size.height <= 0) return
    val videoW = size.width * size.pixelWidthHeightRatio
    val videoH = size.height.toFloat()
    val scale = maxOf(vw / videoW, vh / videoH)
    val m = Matrix()
    m.setScale(videoW * scale / vw, videoH * scale / vh, vw / 2f, vh / 2f)
    tv.setTransform(m)
}
