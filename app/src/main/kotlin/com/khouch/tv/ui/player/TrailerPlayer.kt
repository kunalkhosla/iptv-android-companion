package com.khouch.tv.ui.player

import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import android.view.ViewGroup
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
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
import androidx.compose.foundation.layout.width
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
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
import androidx.tv.material3.Text
import com.khouch.tv.data.repo.KhouchRepository
import com.khouch.tv.playback.Trailers
import com.khouch.tv.ui.theme.KhouchColors
import com.khouch.tv.ui.theme.TvDimens
import kotlinx.coroutines.delay
import org.koin.compose.koinInject

/**
 * Fullscreen native trailer player (GET /api/trailer/{key}.mp4).
 *
 * D-pad: OK / play-pause toggles, LEFT/RIGHT seek 10s, DOWN (or INFO/MENU)
 * opens the title's detail page when [onMoreInfo] is set, BACK closes.
 * Closes itself when the trailer ends. Any failure (404 trailer_unavailable,
 * network error, or a load/buffer stall past [Trailers.STALL_TIMEOUT_MS])
 * falls back to the YouTube intent, or shows "Trailer unavailable" when
 * nothing can handle it — it never sits on a spinner forever.
 *
 * Trailers are not IPTV: the URL is the server's trailer proxy, not
 * /api/stream, so the live admission slot is never touched.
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
    Dialog(
        onDismissRequest = onClose,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        TrailerSurface(trailerKey, title, kid, onClose, onMoreInfo)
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
    // Loading covers both the first fetch (server may be downloading) and
    // any later rebuffer.
    var loading by remember { mutableStateOf(true) }
    // Mirrors playWhenReady: the stall watchdog only runs while the user wants playback.
    var wantPlay by remember { mutableStateOf(true) }
    var elapsed by remember { mutableLongStateOf(0L) }
    var playing by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var unavailable by remember { mutableStateOf(false) }
    var finished by remember { mutableStateOf(false) }
    var hintTick by remember { mutableIntStateOf(0) }
    var hintsVisible by remember { mutableStateOf(true) }
    val focus = remember { FocusRequester() }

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
                // Take audio focus so a trailer ducks/pauses other media on the TV
                // (and we pause if something else grabs focus).
                /* handleAudioFocus = */ true,
            )
            .build()
    }
    // Parental PIN: a playing trailer is not interrupted either.
    androidx.compose.runtime.DisposableEffect(player) {
        val playing = { player.playWhenReady && player.playbackState != androidx.media3.common.Player.STATE_IDLE &&
            player.playbackState != androidx.media3.common.Player.STATE_ENDED }
        com.khouch.tv.data.api.ProfileLock.register(playing)
        onDispose { com.khouch.tv.data.api.ProfileLock.unregister(playing) }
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
    // Stall watchdog: never a spinner past STALL_TIMEOUT_MS.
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
    // Failure: hand off to YouTube like the pre-native button did; if no app
    // can take it, stay up with a clear message until BACK.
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
    LaunchedEffect(hintTick) {
        hintsVisible = true
        delay(4_000)
        hintsVisible = false
    }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .focusRequester(focus)
            .onPreviewKeyEvent { e ->
                val up = e.type == KeyEventType.KeyUp
                val down = e.type == KeyEventType.KeyDown
                when (e.key) {
                    Key.Back, Key.Escape -> { if (up) close(); true }
                    Key.DirectionCenter, Key.Enter, Key.NumPadEnter, Key.MediaPlayPause -> {
                        if (up && !failed) {
                            player.playWhenReady = !player.playWhenReady
                            hintTick++
                        }
                        true
                    }
                    Key.MediaPlay -> { if (up) player.playWhenReady = true; true }
                    Key.MediaPause -> { if (up) player.playWhenReady = false; true }
                    Key.DirectionDown, Key.Info, Key.Menu -> {
                        if (up) { if (onMoreInfo != null) moreInfo() else hintTick++ }
                        true
                    }
                    Key.DirectionLeft, Key.MediaRewind -> {
                        if (down && !loading) player.seekTo((player.currentPosition - SEEK_MS).coerceAtLeast(0))
                        if (up) hintTick++
                        true
                    }
                    Key.DirectionRight, Key.MediaFastForward -> {
                        if (down && !loading) {
                            val dur = player.duration
                            val target = player.currentPosition + SEEK_MS
                            player.seekTo(if (dur > 0) target.coerceAtMost(dur - 500) else target)
                        }
                        if (up) hintTick++
                        true
                    }
                    Key.DirectionUp -> { if (up) hintTick++; true }
                    else -> false
                }
            }
            .focusable(),
    ) {
        AndroidView(
            factory = { ctx ->
                PlayerView(ctx).apply {
                    layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                    useController = false
                    resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                    keepScreenOn = true
                    isFocusable = false
                    descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
                    setShutterBackgroundColor(android.graphics.Color.BLACK)
                    this.player = player
                }
            },
            modifier = Modifier.fillMaxSize(),
        )

        when {
            unavailable -> Column(
                modifier = Modifier.align(Alignment.Center),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text("Trailer unavailable", color = KhouchColors.Fg, fontSize = 22.sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(8.dp))
                Text("Press BACK to close", color = KhouchColors.FgDim, fontSize = 16.sp)
            }
            loading && !failed -> Column(
                modifier = Modifier.align(Alignment.Center).width(520.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                CircularProgressIndicator(color = KhouchColors.Accent, modifier = Modifier.size(44.dp))
                Spacer(Modifier.height(16.dp))
                Text(
                    Trailers.loadingMessage(elapsed),
                    color = KhouchColors.Fg,
                    fontSize = 16.sp,
                    textAlign = TextAlign.Center,
                )
            }
        }

        val showChrome = !unavailable && (hintsVisible || loading || !playing)
        if (showChrome) {
            if (!title.isNullOrBlank()) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .fillMaxWidth()
                        .background(Brush.verticalGradient(listOf(Color(0xCC000000), Color.Transparent)))
                        .padding(horizontal = TvDimens.SafeH, vertical = TvDimens.SafeV),
                ) {
                    Text(
                        "Trailer · $title",
                        color = Color.White,
                        fontSize = 20.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Row(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .background(Brush.verticalGradient(listOf(Color.Transparent, Color(0xCC000000))))
                    .padding(horizontal = TvDimens.SafeH, vertical = TvDimens.SafeV),
                horizontalArrangement = Arrangement.spacedBy(28.dp, Alignment.CenterHorizontally),
            ) {
                Hint("OK", if (playing) "Pause" else "Play")
                Hint("◀ ▶", "Seek 10s")
                if (onMoreInfo != null) Hint("▼", "More info")
                Hint("BACK", "Close")
            }
        }
    }
}

@Composable
private fun Hint(key: String, label: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            key,
            color = KhouchColors.OnAccent,
            fontSize = 13.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier
                .background(KhouchColors.Fg, androidx.compose.foundation.shape.RoundedCornerShape(4.dp))
                .padding(horizontal = 7.dp, vertical = 2.dp),
        )
        Spacer(Modifier.width(8.dp))
        Text(label, color = Color.White, fontSize = 15.sp)
    }
}

private const val SEEK_MS = 10_000L

// 4xx (404 trailer_unavailable, 400, 401) is final: fail at once to the
// fallback instead of ExoPlayer's default ~3 retries (each a full request;
// a retried 401 would also churn the re-login).
@OptIn(UnstableApi::class)
private object TrailerLoadErrorPolicy : DefaultLoadErrorHandlingPolicy() {
    override fun getRetryDelayMsFor(loadErrorInfo: LoadErrorHandlingPolicy.LoadErrorInfo): Long {
        val e = loadErrorInfo.exception
        if (e is HttpDataSource.InvalidResponseCodeException && !Trailers.shouldRetryHttp(e.responseCode)) return C.TIME_UNSET
        return super.getRetryDelayMsFor(loadErrorInfo)
    }
}
