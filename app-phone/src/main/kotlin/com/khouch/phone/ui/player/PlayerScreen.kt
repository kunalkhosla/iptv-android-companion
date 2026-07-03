package com.khouch.phone.ui.player

import android.app.Activity
import android.content.pm.ActivityInfo
import android.os.Handler
import android.os.Looper
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.FullscreenExit
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.HighQuality
import androidx.compose.material.icons.filled.PictureInPicture
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import com.khouch.core.data.model.AudioTrack
import com.khouch.phone.LocalPipController
import com.khouch.phone.MainActivity
import org.koin.androidx.compose.koinViewModel
import org.koin.core.parameter.parametersOf

@Composable
fun PlayerScreen(
    mode: String,
    streamId: Int,
    ext: String,
    onBack: () -> Unit,
    parentId: Int = 0,
    fromStart: Boolean = false,
    onAutoNext: ((nextId: Int, ext: String) -> Unit)? = null,
) {
    val vm: PlayerViewModel = koinViewModel { parametersOf(mode, streamId, ext, parentId, fromStart) }
    val state by vm.state.collectAsState()
    val context = LocalContext.current
    val activity = context as? Activity
    val pip = LocalPipController.current

    // BACK pops the player so the user lands back on the detail
    // screen (where they can switch episodes / pick another title).
    // PiP is still available via the system home-gesture —
    // MainActivity.onUserLeaveHint fires it while `pipEnabled` is
    // true (set in the DisposableEffect below).
    BackHandler { onBack() }

    LaunchedEffect(streamId) { vm.resolve() }

    var buffering by remember { mutableStateOf(true) }
    var fullscreen by remember { mutableStateOf(false) }

    // Tell MainActivity that PiP is meaningful right now so its
    // onUserLeaveHint can fire it. Reset on dispose so closing the
    // player doesn't accidentally PiP the home screen.
    DisposableEffect(Unit) {
        (activity as? MainActivity)?.pipEnabled = true
        onDispose { (activity as? MainActivity)?.pipEnabled = false }
    }

    val exo = remember {
        ExoPlayer.Builder(context).build().apply {
            playWhenReady = true
            setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                    .build(),
                true,
            )
            setWakeMode(C.WAKE_MODE_NETWORK)
            addListener(object : Player.Listener {
                override fun onPlaybackStateChanged(playbackState: Int) {
                    buffering = (playbackState == Player.STATE_BUFFERING)
                    // Auto-play next episode (#11) — when a series episode
                    // reaches its natural end, advance to the next one. Live
                    // is endless and movies have no next, so vm.nextEpisode is
                    // null there and this is a no-op even if STATE_ENDED fires.
                    if (playbackState == Player.STATE_ENDED) {
                        val next = vm.nextEpisode.value
                        if (next != null) onAutoNext?.invoke(next.id, next.ext)
                    }
                }
                override fun onPlayerError(error: PlaybackException) {
                    vm.fallbackToTranscode()
                }
                override fun onTracksChanged(tracks: Tracks) {
                    val audioGroups = tracks.groups.filter { it.type == C.TRACK_TYPE_AUDIO }
                    if (audioGroups.isNotEmpty()) {
                        val anyPlayable = audioGroups.any { g ->
                            (0 until g.length).any { i -> g.isTrackSupported(i) }
                        }
                        if (!anyPlayable && state is PlaybackState.Ready
                            && !(state as PlaybackState.Ready).isTranscode) {
                            vm.fallbackToTranscode()
                        }
                    }
                }
            })
        }
    }

    // Periodic position save while the user is actively watching.
    // Without this, progress only persisted in the DisposableEffect
    // below — which never fires when the OS kills the Activity
    // mid-watch (locked phone, incoming call, task-switcher swipe,
    // OOM background kill). Real-world result: user watched 30 min
    // of Lucy on the phone, came back on the laptop, no resume bar.
    // 30-second cadence matches the TV app; server-side de-dupes via
    // its own debounce so the network cost is minimal.
    LaunchedEffect(state, mode) {
        if (mode == "live" || state !is PlaybackState.Ready) return@LaunchedEffect
        while (true) {
            kotlinx.coroutines.delay(30_000L)
            if (exo.isPlaying) {
                val pos = exo.currentPosition / 1000.0
                val dur = exo.duration.takeIf { it > 0 }?.div(1000.0) ?: 0.0
                vm.recordProgress(pos, dur)
            }
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            val pos = exo.currentPosition / 1000.0
            val dur = exo.duration.takeIf { it > 0 }?.div(1000.0) ?: 0.0
            vm.recordProgress(pos, dur)
            val player = exo
            Handler(Looper.getMainLooper()).post {
                runCatching { player.stop(); player.clearMediaItems(); player.release() }
            }
            // Always restore upright + system bars on leave so the
            // next screen isn't stuck in landscape.
            activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            activity?.window?.let { w ->
                WindowInsetsControllerCompat(w, w.decorView).show(
                    WindowInsetsCompat.Type.systemBars()
                )
            }
        }
    }

    // Cast session glue. When the user picks a Chromecast via the
    // route button: pause local ExoPlayer + hand the current URL to
    // RemoteMediaClient.load() so playback continues on the TV. When
    // the cast session ends: resume local. Cast URLs must be
    // PUBLICLY reachable from the Chromecast — a server fronted by
    // public DNS + HTTPS works (Basic Auth is disabled at the proxy
    // endpoint via HMAC signing). Local dev URLs won't work unless
    // the Chromecast is on the same LAN.
    // True while a Cast session owns playback. Used to hide the local
    // Quality picker — changing quality re-prepares the local ExoPlayer,
    // which would resume audio on the phone while the TV keeps casting.
    var casting by remember { mutableStateOf(false) }
    DisposableEffect(Unit) {
        val castContext = runCatching {
            com.google.android.gms.cast.framework.CastContext.getSharedInstance(context)
        }.getOrNull() ?: return@DisposableEffect onDispose { }
        val listener = object : com.google.android.gms.cast.framework.SessionManagerListener<com.google.android.gms.cast.framework.CastSession> {
            override fun onSessionStarted(session: com.google.android.gms.cast.framework.CastSession, sessionId: String) {
                val s = state
                val url = (s as? PlaybackState.Ready)?.url ?: return
                val info = com.google.android.gms.cast.MediaInfo.Builder(url)
                    .setStreamType(com.google.android.gms.cast.MediaInfo.STREAM_TYPE_BUFFERED)
                    .setContentType(if (url.endsWith(".m3u8")) "application/x-mpegURL" else "video/mp4")
                    .build()
                val req = com.google.android.gms.cast.MediaLoadRequestData.Builder()
                    .setMediaInfo(info)
                    .setCurrentTime(exo.currentPosition)
                    .setAutoplay(true)
                    .build()
                session.remoteMediaClient?.load(req)
                exo.pause()
                casting = true
            }
            override fun onSessionEnded(session: com.google.android.gms.cast.framework.CastSession, error: Int) {
                casting = false
                exo.play()
            }
            override fun onSessionStarting(session: com.google.android.gms.cast.framework.CastSession) {}
            override fun onSessionStartFailed(session: com.google.android.gms.cast.framework.CastSession, error: Int) {}
            override fun onSessionEnding(session: com.google.android.gms.cast.framework.CastSession) {}
            override fun onSessionResuming(session: com.google.android.gms.cast.framework.CastSession, sessionId: String) {}
            override fun onSessionResumed(session: com.google.android.gms.cast.framework.CastSession, wasSuspended: Boolean) {
                onSessionStarted(session, "")
            }
            override fun onSessionResumeFailed(session: com.google.android.gms.cast.framework.CastSession, error: Int) {}
            override fun onSessionSuspended(session: com.google.android.gms.cast.framework.CastSession, reason: Int) {}
        }
        castContext.sessionManager.addSessionManagerListener(listener, com.google.android.gms.cast.framework.CastSession::class.java)
        onDispose {
            castContext.sessionManager.removeSessionManagerListener(listener, com.google.android.gms.cast.framework.CastSession::class.java)
        }
    }

    // Wire fullscreen toggle to activity orientation + system bars.
    LaunchedEffect(fullscreen) {
        val a = activity ?: return@LaunchedEffect
        if (fullscreen) {
            a.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            a.window?.let { w ->
                WindowInsetsControllerCompat(w, w.decorView).apply {
                    systemBarsBehavior = WindowInsetsControllerCompat
                        .BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                    hide(WindowInsetsCompat.Type.systemBars())
                }
            }
        } else {
            a.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            a.window?.let { w ->
                WindowInsetsControllerCompat(w, w.decorView).show(
                    WindowInsetsCompat.Type.systemBars()
                )
            }
        }
    }

    LaunchedEffect(state) {
        val s = state
        if (s is PlaybackState.Ready) {
            exo.setMediaItem(MediaItem.fromUri(s.url))
            exo.prepare()
            val seekTo = vm.consumeResumeMs()
            if (seekTo > 0) exo.seekTo(seekTo)
            exo.play()
        }
    }

    val isPip = pip.isInPip()
    // Holder for PlayerView so a side coroutine can reach into its
    // native scrubber + position/duration text views and overwrite
    // them with "real movie time" (full source duration, not the
    // encoded-HLS edge that ExoPlayer reports).
    val playerViewRef = remember { mutableStateOf<PlayerView?>(null) }

    // "Up Next" card (#11) — mirror of the TV app's near-end affordance.
    // Surfaces a tappable card in the last ~20s of a series episode that
    // skips straight to the next one via the same nav path STATE_ENDED
    // uses (onAutoNext). Hidden for movies/live/no-next/not-near-end.
    val nextEpState by vm.nextEpisode.collectAsState()
    var positionMs by remember { mutableStateOf(0L) }
    var durationMs by remember { mutableStateOf(0L) }
    val showNextCard = mode == "series" &&
        nextEpState != null &&
        durationMs > 0 &&
        (durationMs - positionMs) in 1..20_000L
    LaunchedEffect(state, mode, nextEpState) {
        if (mode != "series" || nextEpState == null) return@LaunchedEffect
        if (state !is PlaybackState.Ready) return@LaunchedEffect
        while (true) {
            positionMs = exo.currentPosition
            durationMs = exo.duration.coerceAtLeast(0L)
            kotlinx.coroutines.delay(1000L)
        }
    }

    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black),
    ) {
        when (val s = state) {
            is PlaybackState.Loading -> CircularProgressIndicator(Modifier.align(Alignment.Center))
            is PlaybackState.Error   -> Text(
                s.message,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.align(Alignment.Center).padding(32.dp),
            )
            is PlaybackState.Ready   -> {
                AndroidView(
                    factory = { ctx ->
                        PlayerView(ctx).apply {
                            player = exo
                            useController = true
                            controllerAutoShow = true
                            controllerHideOnTouch = true
                            controllerShowTimeoutMs = 4000
                            setShowSubtitleButton(true)
                            setShowFastForwardButton(true)
                            setShowRewindButton(true)
                            setBackgroundColor(android.graphics.Color.BLACK)
                            keepScreenOn = true
                            setFullscreenButtonClickListener { isFullScreen ->
                                fullscreen = isFullScreen
                            }
                            playerViewRef.value = this
                        }
                    },
                    update = { view ->
                        view.useController = !isPip
                    },
                    modifier = Modifier.fillMaxSize(),
                )
                // Top-right control row: Quality picker + Cast button.
                // The SessionManagerListener above does the actual cast
                // hand-off; the cast button is just the picker launch
                // surface. Both hidden in PiP (no room for chrome).
                if (!isPip) {
                    Row(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .statusBarsPadding()
                            .displayCutoutPadding()
                            .padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (!casting) {
                            val audioTracks = vm.audioTracks.collectAsState().value
                            if (audioTracks.size > 1) {
                                AudioTrackButton(
                                    tracks = audioTracks,
                                    selectedIndex = vm.audioTrackIndex.collectAsState().value,
                                    onSelect = { vm.setAudioTrack(it, exo.currentPosition) },
                                )
                            }
                            QualityButton(
                                quality = vm.quality.collectAsState().value,
                                onSelect = { vm.setQuality(it, exo.currentPosition) },
                            )
                        }
                        CastButton(modifier = Modifier.size(40.dp))
                    }
                }
                if (buffering) {
                    CircularProgressIndicator(
                        modifier = Modifier.align(Alignment.Center),
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                // "Up Next" card — tap to skip to the next episode. Placed
                // bottom-end and lifted above PlayerView's native control
                // bar so it doesn't overlap the scrubber. Hidden in PiP
                // (no room) and outside the last ~20s of a series episode.
                val ne = nextEpState
                if (!isPip && showNextCard && ne != null) {
                    val remainingSec = ((durationMs - positionMs) / 1000L).coerceAtLeast(0L)
                    Column(
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .padding(end = 16.dp, bottom = 88.dp)
                            .background(
                                Color(0xE6111114),
                                shape = RoundedCornerShape(12.dp),
                            )
                            .clickable { onAutoNext?.invoke(ne.id, ne.ext) }
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                    ) {
                        Text(
                            "UP NEXT · in ${remainingSec}s",
                            color = Color.White.copy(alpha = 0.7f),
                            fontSize = 11.sp,
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            "▸ ${ne.label}",
                            color = Color.White,
                            fontSize = 16.sp,
                        )
                    }
                }
                // PlayerView ships its own scrubber + position /
                // duration text. ExoPlayer's notion of duration is
                // the encoded-HLS edge, which for a transcoded MKV
                // says "14 minutes" while the movie is 2h38m. Reach
                // into the native scrubber views and overwrite them
                // every 500ms with real movie time, sourced from
                // the panel's reported duration. PlayerView's own
                // bottom row (CC / settings / fullscreen) stays in
                // its natural layout slot — no overlay required.
                val fullDurMs = vm.fullDurationMs.collectAsState().value
                val pv = playerViewRef.value
                LaunchedEffect(pv, fullDurMs) {
                    val view = pv ?: return@LaunchedEffect
                    if (fullDurMs <= 0L) return@LaunchedEffect
                    fun fmt(ms: Long): String {
                        val s = (ms / 1000L).toInt().coerceAtLeast(0)
                        val h = s / 3600
                        val m = (s % 3600) / 60
                        val ss = s % 60
                        return if (h > 0) "%d:%02d:%02d".format(h, m, ss)
                               else "%d:%02d".format(m, ss)
                    }
                    val timeBar = view.findViewById<androidx.media3.ui.DefaultTimeBar?>(
                        androidx.media3.ui.R.id.exo_progress
                    )
                    val posText = view.findViewById<android.widget.TextView?>(
                        androidx.media3.ui.R.id.exo_position
                    )
                    val durText = view.findViewById<android.widget.TextView?>(
                        androidx.media3.ui.R.id.exo_duration
                    )

                    // While the user is dragging the scrubber, suspend
                    // the 500 ms override loop — otherwise every tick
                    // re-stamps the bar's position back to the player's
                    // current position and a slow drag feels frozen.
                    var scrubbing = false
                    val scrubListener = object : androidx.media3.ui.TimeBar.OnScrubListener {
                        override fun onScrubStart(bar: androidx.media3.ui.TimeBar, position: Long) {
                            scrubbing = true
                        }
                        override fun onScrubMove(bar: androidx.media3.ui.TimeBar, position: Long) {
                            posText?.text = fmt(position)
                        }
                        override fun onScrubStop(bar: androidx.media3.ui.TimeBar, position: Long, canceled: Boolean) {
                            scrubbing = false
                        }
                    }
                    timeBar?.addListener(scrubListener)

                    // Reserve the PlayerView's bottom band from
                    // Android's gesture nav. In landscape fullscreen
                    // the system bars are hidden but the bottom-edge
                    // gesture zone still belongs to the system, which
                    // is why the scrubber feels dead to touch even
                    // though DefaultTimeBar is wired up correctly.
                    if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
                        val density = view.resources.displayMetrics.density
                        val bandPx = (160 * density).toInt()
                        fun applyExclusion() {
                            if (view.height <= 0 || view.width <= 0) return
                            val top = (view.height - bandPx).coerceAtLeast(0)
                            view.systemGestureExclusionRects = listOf(
                                android.graphics.Rect(0, top, view.width, view.height)
                            )
                        }
                        applyExclusion()
                        val layoutListener = android.view.View.OnLayoutChangeListener {
                            _, _, _, _, _, _, _, _, _ -> applyExclusion()
                        }
                        view.addOnLayoutChangeListener(layoutListener)
                        try {
                            while (true) {
                                if (!scrubbing) {
                                    val realMs = exo.currentPosition.coerceIn(0L, fullDurMs)
                                    timeBar?.setDuration(fullDurMs)
                                    timeBar?.setPosition(realMs)
                                    posText?.text = fmt(realMs)
                                    durText?.text = fmt(fullDurMs)
                                }
                                kotlinx.coroutines.delay(500L)
                            }
                        } finally {
                            view.removeOnLayoutChangeListener(layoutListener)
                            timeBar?.removeListener(scrubListener)
                        }
                    } else {
                        try {
                            while (true) {
                                if (!scrubbing) {
                                    val realMs = exo.currentPosition.coerceIn(0L, fullDurMs)
                                    timeBar?.setDuration(fullDurMs)
                                    timeBar?.setPosition(realMs)
                                    posText?.text = fmt(realMs)
                                    durText?.text = fmt(fullDurMs)
                                }
                                kotlinx.coroutines.delay(500L)
                            }
                        } finally {
                            timeBar?.removeListener(scrubListener)
                        }
                    }
                }
            }
        }
    }
}

// Quality picker. An icon button overlaid on the player (matching the
// cast button's chrome) that opens a dropdown of Auto / 480p / 720p /
// 1080p, highlighting the active value. Mirrors the web client's
// quality menu. A non-auto pick forces the server transcoder at that
// resolution; Auto plays panel-direct with the codec/error fallback.
@Composable
private fun QualityButton(quality: Quality, onSelect: (Quality) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { expanded = true }, modifier = Modifier.size(40.dp)) {
            Icon(
                imageVector = Icons.Filled.HighQuality,
                contentDescription = "Quality (${quality.label})",
                tint = if (quality == Quality.AUTO) Color.White
                       else MaterialTheme.colorScheme.primary,
            )
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            Quality.entries.forEach { q ->
                DropdownMenuItem(
                    text = { Text(q.label) },
                    onClick = { expanded = false; onSelect(q) },
                    trailingIcon = {
                        if (q == quality) {
                            Icon(Icons.Filled.Check, contentDescription = null)
                        }
                    },
                )
            }
        }
    }
}

// Audio-track picker. An icon button (matching the quality/cast chrome)
// that opens a dropdown of the title's audio tracks ("English · 5.1"),
// highlighting the active one. Only mounted when there's >1 track.
// Selecting a non-default track forces the server transcoder via
// &at=<index> (combined with &q= when a quality preset is active).
@Composable
private fun AudioTrackButton(
    tracks: List<AudioTrack>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { expanded = true }, modifier = Modifier.size(40.dp)) {
            Icon(
                imageVector = Icons.Filled.GraphicEq,
                contentDescription = "Audio track",
                tint = if (selectedIndex == 0) Color.White
                       else MaterialTheme.colorScheme.primary,
            )
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            tracks.forEach { track ->
                DropdownMenuItem(
                    text = { Text(audioTrackLabel(track)) },
                    onClick = { expanded = false; onSelect(track.index) },
                    trailingIcon = {
                        if (track.index == selectedIndex) {
                            Icon(Icons.Filled.Check, contentDescription = null)
                        }
                    },
                )
            }
        }
    }
}

// Human label for an audio track. Prefer the server's pre-built label;
// otherwise compose "<language> · <channels>" (e.g. "English · 5.1"),
// falling back to "Track N" when nothing is known.
private fun audioTrackLabel(track: AudioTrack): String {
    track.label?.takeIf { it.isNotBlank() }?.let { return it }
    val lang = track.lang?.takeIf { it.isNotBlank() }
    val chans = when (track.channels) {
        1 -> "Mono"
        2 -> "Stereo"
        6 -> "5.1"
        8 -> "7.1"
        null -> null
        else -> "${track.channels}ch"
    }
    return listOfNotNull(lang, chans).joinToString(" · ")
        .ifBlank { "Track ${track.index + 1}" }
}

// Google Cast picker button. MediaRouteButton's constructor computes
// icon contrast against the host theme's colorPrimary; the app's
// `Theme.KhouchPhone` already sets an opaque primary, and we further
// wrap the button in `Theme.KhouchMediaRoute` so the contrast math
// can never run against a translucent/zero primary (the crash that
// previously kept this button out of the UI). CastButtonFactory binds
// it to the shared CastContext so it shows the route chooser and
// reflects the current cast state.
@Composable
private fun CastButton(modifier: Modifier = Modifier) {
    AndroidView(
        modifier = modifier,
        factory = { ctx ->
            // The WHOLE construction is guarded: MediaRouteButton's
            // constructor itself can throw (contrast math on the theme's
            // colorPrimary), and setUpMediaRouteButton calls
            // CastContext.getSharedInstance which throws without Google
            // Play Services. Either failure must NOT crash the player —
            // fall back to an empty View so the cast button is simply
            // absent. See cast_themes.xml for the colorPrimary the button
            // requires.
            runCatching {
                val themed = android.view.ContextThemeWrapper(
                    ctx, com.khouch.phone.R.style.Theme_KhouchMediaRoute
                )
                androidx.mediarouter.app.MediaRouteButton(themed).also { btn ->
                    runCatching {
                        com.google.android.gms.cast.framework.CastButtonFactory
                            .setUpMediaRouteButton(ctx.applicationContext, btn)
                    }
                }
            }.getOrElse { android.view.View(ctx) }
        },
    )
}
