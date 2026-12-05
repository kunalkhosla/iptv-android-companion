package com.khouch.phone.ui.common

import android.content.Context
import android.graphics.Matrix
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.view.TextureView
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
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
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import com.khouch.core.data.prefs.UserPrefs
import com.khouch.core.data.repo.KhouchRepository
import com.khouch.core.playback.TrailerNetwork
import com.khouch.core.playback.TrailerNetworkPolicy
import com.khouch.core.playback.TrailerPlayMode
import com.khouch.core.playback.Trailers
import org.koin.compose.koinInject

/**
 * Muted trailer previews (hero / detail header). When they play is Settings
 * "Play trailers" ([TrailerNetworkPolicy]); kid gating is the server's (a
 * disallowed title answers 404). A key that failed (not cached yet,
 * unavailable) is not asked again for [Trailers.PREVIEW_RETRY_MS].
 */
object PreviewPolicy {
    private val failedAt = HashMap<String, Long>()

    fun networkAllows(context: Context, mode: TrailerPlayMode): Boolean = runCatching {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val dataSaver = cm.restrictBackgroundStatus == ConnectivityManager.RESTRICT_BACKGROUND_STATUS_ENABLED
        var active = cm.activeNetwork?.let { describe(cm, it) }
        // The platform's own verdict for a plain network (older releases leave a metered
        // hotspot out of the capability); under a VPN it only describes the VPN.
        if (active != null && !active.vpn) active = active.copy(metered = cm.isActiveNetworkMetered)
        // allNetworks is deprecated, but it is the only synchronous way to see under a VPN.
        @Suppress("DEPRECATION")
        val all = if (active?.vpn == true) cm.allNetworks.mapNotNull { describe(cm, it) } else emptyList()
        TrailerNetworkPolicy.allows(mode, dataSaver, active, all)
    }.getOrDefault(false)

    private fun describe(cm: ConnectivityManager, network: Network): TrailerNetwork? {
        val c = cm.getNetworkCapabilities(network) ?: return null
        return TrailerNetwork(
            vpn = c.hasTransport(NetworkCapabilities.TRANSPORT_VPN),
            wifi = c.hasTransport(NetworkCapabilities.TRANSPORT_WIFI),
            ethernet = c.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET),
            cellular = c.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR),
            metered = !c.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED),
            internet = c.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET),
            validated = c.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED),
        )
    }

    fun recentlyFailed(key: String, now: Long = android.os.SystemClock.elapsedRealtime()): Boolean =
        failedAt[key]?.let { now - it < Trailers.PREVIEW_RETRY_MS } == true

    fun markFailed(key: String) { failedAt[key] = android.os.SystemClock.elapsedRealtime() }
}

/**
 * A muted, controller-less preview of [trailerKey] cropped to fill
 * [modifier]. Starts loading after [Trailers.PREVIEW_START_DELAY_MS] while
 * [active] ([onStarted]); fades in on the first frame (the art underneath
 * shows until then). Released when [active] turns false, the screen pauses,
 * or it leaves composition. [onEnded] = the clip played to its end;
 * [onStopped] = torn down / failed / no first frame within 12 s.
 */
@Composable
fun TrailerPreview(
    trailerKey: String,
    active: Boolean,
    modifier: Modifier = Modifier,
    onStarted: () -> Unit = {},
    onEnded: () -> Unit = {},
    // Torn down mid-play (inactive / paused / left composition) without ending.
    onStopped: () -> Unit = {},
) {
    val started by androidx.compose.runtime.rememberUpdatedState(onStarted)
    val ended by androidx.compose.runtime.rememberUpdatedState(onEnded)
    val stopped by androidx.compose.runtime.rememberUpdatedState(onStopped)
    val context = LocalContext.current
    val repo: KhouchRepository = koinInject()
    val prefs: UserPrefs = koinInject()
    // null until read: nothing starts before the setting is known.
    val mode by prefs.trailerPlayMode.collectAsState(initial = null)
    var url by remember(trailerKey) { mutableStateOf<String?>(null) }
    var shown by remember(trailerKey) { mutableStateOf(false) }
    // A frame was rendered at least once (shown drops back at the clip end).
    var firstFrame by remember(trailerKey) { mutableStateOf(false) }
    var resumed by remember { mutableStateOf(true) }
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val obs = LifecycleEventObserver { _, e ->
            if (e == Lifecycle.Event.ON_PAUSE) resumed = false
            if (e == Lifecycle.Event.ON_RESUME) resumed = true
        }
        owner.lifecycle.addObserver(obs)
        resumed = owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
        onDispose { owner.lifecycle.removeObserver(obs) }
    }
    val run = active && resumed && mode != null && mode != TrailerPlayMode.OFF
    LaunchedEffect(trailerKey, run, mode) {
        if (!run) { url = null; shown = false; firstFrame = false; return@LaunchedEffect }
        if (PreviewPolicy.recentlyFailed(trailerKey) ||
            !PreviewPolicy.networkAllows(context, mode ?: return@LaunchedEffect)
        ) {
            url = null
            return@LaunchedEffect
        }
        kotlinx.coroutines.delay(Trailers.PREVIEW_START_DELAY_MS)
        url = repo.trailerPreviewUrl(trailerKey) ?: return@LaunchedEffect
        // Loading counts as playing for the caller (the hero pager holds its page).
        started()
        // No first frame in time (slow / stuck): give up like a failure.
        kotlinx.coroutines.delay(PREVIEW_FIRST_FRAME_TIMEOUT_MS)
        if (!firstFrame) { PreviewPolicy.markFailed(trailerKey); url = null }
    }
    val u = url ?: return
    val alpha by animateFloatAsState(if (shown) 1f else 0f, tween(450), label = "preview")
    val player = remember(u) {
        ExoPlayer.Builder(context)
            .setMediaSourceFactory(
                DefaultMediaSourceFactory(OkHttpDataSource.Factory(repo.trailerHttpClient))
                    .setLoadErrorHandlingPolicy(com.khouch.phone.ui.player.TrailerLoadErrorPolicy),
            )
            .build().apply {
                volume = 0f
                // No audio focus: a muted preview must not pause the user's music.
                setAudioAttributes(androidx.media3.common.AudioAttributes.DEFAULT, false)
                trackSelectionParameters = trackSelectionParameters.buildUpon()
                    .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, true).build()
                setMediaItem(MediaItem.fromUri(u))
                playWhenReady = true
                prepare()
            }
    }
    val textureRef = remember { arrayOfNulls<TextureView>(1) }
    DisposableEffect(player) {
        var finished = false
        val l = object : Player.Listener {
            override fun onRenderedFirstFrame() { shown = true; firstFrame = true }
            override fun onVideoSizeChanged(videoSize: VideoSize) { textureRef[0]?.let { cropToFill(it, videoSize) } }
            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_ENDED) { shown = false; finished = true; ended() }
            }
            override fun onPlayerError(error: PlaybackException) {
                PreviewPolicy.markFailed(trailerKey)
                shown = false
                finished = true
                url = null
                stopped()
            }
        }
        player.addListener(l)
        onDispose {
            player.removeListener(l)
            player.release()
            if (!finished) stopped()
        }
    }
    AndroidView(
        factory = { ctx ->
            TextureView(ctx).also { tv ->
                textureRef[0] = tv
                player.setVideoTextureView(tv)
                tv.addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
                    // The crop transform scales the video past the view (a 16:9 clip
                    // in a wide tablet hero overflows ~165 dp above and below); with
                    // no clip on the parent it painted over the page under the hero.
                    // The view clips itself, whatever its caller does.
                    v.clipBounds = android.graphics.Rect(0, 0, v.width, v.height)
                    cropToFill(v as TextureView, player.videoSize)
                }
            }
        },
        onRelease = { tv ->
            player.clearVideoTextureView(tv)
            if (textureRef[0] === tv) textureRef[0] = null
        },
        modifier = modifier.alpha(alpha),
    )
}

private const val PREVIEW_FIRST_FRAME_TIMEOUT_MS = 12_000L

// Centre-crop: scale the video so it covers the view (TextureView stretches by default).
private fun cropToFill(tv: TextureView, size: VideoSize) {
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
