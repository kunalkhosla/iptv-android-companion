package com.khouch.phone.ui.player

import androidx.activity.compose.BackHandler
import androidx.compose.runtime.rememberCompositionContext
import androidx.compose.ui.platform.ComposeView
import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import android.view.ViewGroup
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.khouch.core.data.repo.KhouchRepository
import com.khouch.core.playback.Trailers
import kotlinx.coroutines.delay
import org.koin.compose.koinInject

/**
 * Fullscreen native trailer player (GET /api/trailer/{key}.mp4).
 *
 * Tap toggles play/pause, X or Back closes, "More info" (when
 * [onMoreInfo] is set) opens the title's detail page. Closes itself when
 * the trailer ends. Any failure (404 trailer_unavailable, network error,
 * or a load/buffer stall past [Trailers.STALL_TIMEOUT_MS]) falls back to
 * the YouTube intent, or shows "Trailer unavailable" when nothing can
 * handle it — never an endless spinner.
 *
 * Not IPTV: the server's trailer proxy, not /api/stream — the live
 * admission slot is never touched.
 */
@Composable
fun TrailerPlayer(
    trailerKey: String,
    title: String?,
    onClose: () -> Unit,
    // Kid profile: never hand off to YouTube on failure (adults only).
    kid: Boolean,
    onMoreInfo: (() -> Unit)? = null,
) {
    ImmersivePlayer()
    BackHandler(onBack = onClose)
    // Not a Compose Dialog: its content is capped to the screen size minus the
    // system bars, so it can't fill an immersive screen. A view over the
    // activity's own content shares its immersive window, in both orientations.
    val activity = LocalContext.current as? android.app.Activity ?: return
    val parent = rememberCompositionContext()
    val content by rememberUpdatedState<@Composable () -> Unit> {
        TrailerSurface(trailerKey, title, kid, onClose, onMoreInfo)
    }
    DisposableEffect(activity) {
        val host = ComposeView(activity).apply {
            setParentCompositionContext(parent)
            setContent { content() }
        }
        activity.addContentView(host, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        onDispose {
            (host.parent as? ViewGroup)?.removeView(host)
            host.disposeComposition()
        }
    }
}

@OptIn(UnstableApi::class)
@Composable
private fun TrailerSurface(
    trailerKey: String,
    title: String?,
    kid: Boolean,
    onClose: () -> Unit,
    onMoreInfo: (() -> Unit)?,
) {
    val context = LocalContext.current
    val repo: KhouchRepository = koinInject()
    var loading by remember { mutableStateOf(true) }
    // Mirrors playWhenReady: the stall watchdog only runs while the user wants playback.
    var wantPlay by remember { mutableStateOf(true) }
    var elapsed by remember { mutableLongStateOf(0L) }
    var playing by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var unavailable by remember { mutableStateOf(false) }
    var finished by remember { mutableStateOf(false) }
    var chromeTick by remember { mutableIntStateOf(0) }
    var chromeVisible by remember { mutableStateOf(true) }

    // The player listener outlives recompositions; always call the latest lambdas.
    val latestOnClose by rememberUpdatedState(onClose)
    val latestOnMoreInfo by rememberUpdatedState(onMoreInfo)
    fun close() { if (!finished) { finished = true; latestOnClose() } }
    fun moreInfo() { val f = latestOnMoreInfo; if (!finished && f != null) { finished = true; f() } }

    val player = remember {
        ExoPlayer.Builder(context)
            .setMediaSourceFactory(
                DefaultMediaSourceFactory(OkHttpDataSource.Factory(repo.trailerHttpClient))
                    .setLoadErrorHandlingPolicy(TrailerLoadErrorPolicy),
            )
            .setAudioAttributes(
                AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(),
                /* handleAudioFocus = */ true,
            )
            // Pause when headphones are unplugged instead of blasting the speaker.
            .setHandleAudioBecomingNoisy(true)
            .build()
    }
    // Parental PIN: a playing trailer is not interrupted either.
    androidx.compose.runtime.DisposableEffect(player) {
        val playing = { player.playWhenReady && player.playbackState != androidx.media3.common.Player.STATE_IDLE &&
            player.playbackState != androidx.media3.common.Player.STATE_ENDED }
        com.khouch.core.data.api.ProfileLock.register(playing)
        onDispose { com.khouch.core.data.api.ProfileLock.unregister(playing) }
    }
    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) {
                when (state) {
                    Player.STATE_BUFFERING -> loading = true
                    Player.STATE_READY -> loading = false
                    Player.STATE_ENDED -> close()
                    else -> Unit
                }
            }
            override fun onIsPlayingChanged(isPlaying: Boolean) { playing = isPlaying }
            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) { wantPlay = playWhenReady }
            override fun onPlayerError(error: PlaybackException) {
                android.util.Log.w("KhouchTrailer", "trailer $trailerKey failed: ${error.errorCodeName}", error)
                failed = true
            }
        }
        player.addListener(listener)
        onDispose {
            player.removeListener(listener)
            player.release()
        }
    }
    LaunchedEffect(trailerKey) {
        val url = runCatching { repo.trailerUrl(trailerKey) }.getOrNull()
        if (url == null) { failed = true; return@LaunchedEffect }
        player.setMediaItem(MediaItem.fromUri(url))
        player.prepare()
        player.playWhenReady = true
    }
    // Counts only while loading AND the user wants playback; pausing (or
    // resuming) restarts the clock, so a paused rebuffer never times out.
    LaunchedEffect(loading, failed, wantPlay) {
        if (!loading || failed || !wantPlay) return@LaunchedEffect
        val stallStart = SystemClock.elapsedRealtime()
        while (true) {
            elapsed = SystemClock.elapsedRealtime() - stallStart
            if (Trailers.stalledOut(elapsed)) { failed = true; break }
            delay(500)
        }
    }
    // Leaving the app (Home, screen off, another activity) closes the trailer.
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val obs = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) {
                player.playWhenReady = false
                close()
            }
        }
        lifecycleOwner.lifecycle.addObserver(obs)
        onDispose { lifecycleOwner.lifecycle.removeObserver(obs) }
    }
    val profile by repo.profile.collectAsState()
    // Failure: adults get the YouTube hand-off the pre-native button did (only
    // while the app is in the foreground); kids, or no app to take it, get a
    // clear "Trailer unavailable" until they close it.
    LaunchedEffect(failed) {
        if (!failed) return@LaunchedEffect
        player.stop()
        val allowed = Trailers.youtubeFallbackAllowed(
            kid = kid,
            profileKnown = profile != null,
            profileIsKid = profile?.kidsBirthYear != null,
        )
        if (!allowed) { unavailable = true; return@LaunchedEffect }
        if (!lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) { close(); return@LaunchedEffect }
        val opened = runCatching {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(Trailers.youtubeUrl(trailerKey))))
        }.isSuccess
        if (opened) close() else unavailable = true
    }
    LaunchedEffect(chromeTick) {
        chromeVisible = true
        delay(3_500)
        chromeVisible = false
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
            ) {
                if (!failed) {
                    // First tap on hidden chrome just reveals it; a tap with chrome up toggles.
                    if (chromeVisible) player.playWhenReady = !player.playWhenReady
                    chromeTick++
                }
            },
    ) {
        AndroidView(
            factory = { ctx ->
                PlayerView(ctx).apply {
                    layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                    useController = false
                    resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                    keepScreenOn = true
                    isClickable = false
                    setShutterBackgroundColor(android.graphics.Color.BLACK)
                    this.player = player
                }
            },
            modifier = Modifier.fillMaxSize(),
        )

        when {
            unavailable -> Text(
                "Trailer unavailable",
                color = Color.White,
                fontSize = 18.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.align(Alignment.Center),
            )
            loading && !failed -> Column(
                modifier = Modifier.align(Alignment.Center).padding(horizontal = 32.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                CircularProgressIndicator(color = MaterialTheme.colorScheme.primary, modifier = Modifier.size(40.dp))
                Spacer(Modifier.height(14.dp))
                Text(
                    Trailers.loadingMessage(elapsed),
                    color = Color.White,
                    fontSize = 15.sp,
                    textAlign = TextAlign.Center,
                )
            }
            !playing && !failed -> Box(
                modifier = Modifier
                    .align(Alignment.Center)
                    .size(64.dp)
                    .background(Color(0x99000000), androidx.compose.foundation.shape.CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Default.PlayArrow, contentDescription = "Play", tint = Color.White, modifier = Modifier.size(40.dp))
            }
            chromeVisible && playing -> Box(
                modifier = Modifier
                    .align(Alignment.Center)
                    .size(64.dp)
                    .background(Color(0x66000000), androidx.compose.foundation.shape.CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Default.Pause, contentDescription = "Pause", tint = Color.White, modifier = Modifier.size(40.dp))
            }
        }

        // Close + title are always reachable; More info shows with the chrome.
        Row(
            modifier = Modifier
                .align(Alignment.TopStart)
                .fillMaxWidth()
                .background(Brush.verticalGradient(listOf(Color(0xAA000000), Color.Transparent)))
                .windowInsetsPadding(playerSafeInsets.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
                .padding(horizontal = 4.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = { close() }) {
                Icon(Icons.Default.Close, contentDescription = "Close", tint = Color.White)
            }
            if (!title.isNullOrBlank()) {
                Text(
                    title,
                    color = Color.White,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
            }
        }
        if (onMoreInfo != null && !unavailable && (chromeVisible || !playing)) {
            Row(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .windowInsetsPadding(playerSafeInsets)
                    .padding(bottom = 24.dp),
                horizontalArrangement = Arrangement.Center,
            ) {
                FilledTonalButton(onClick = { moreInfo() }) {
                    Icon(Icons.Default.Info, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("More info")
                }
            }
        }
    }
}

// 4xx (404 trailer_unavailable, 400, 401) is final: fail at once to the
// fallback instead of ExoPlayer's default ~3 retries (each a full request;
// a retried 401 would also churn the re-login).
@OptIn(UnstableApi::class)
internal object TrailerLoadErrorPolicy : DefaultLoadErrorHandlingPolicy() {
    override fun getRetryDelayMsFor(loadErrorInfo: LoadErrorHandlingPolicy.LoadErrorInfo): Long {
        val e = loadErrorInfo.exception
        if (e is HttpDataSource.InvalidResponseCodeException && !Trailers.shouldRetryHttp(e.responseCode)) return C.TIME_UNSET
        return super.getRetryDelayMsFor(loadErrorInfo)
    }
}
