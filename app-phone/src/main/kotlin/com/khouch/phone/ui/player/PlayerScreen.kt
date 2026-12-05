package com.khouch.phone.ui.player

import com.khouch.core.data.api.ProfileLock
import android.app.Activity
import android.content.res.Configuration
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.offset
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.first
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import com.khouch.core.data.model.AudioTrack
import com.khouch.core.playback.PlaybackAnchor
import com.khouch.phone.LocalPipController
import com.khouch.phone.playback.LivePlayback
import com.khouch.phone.MainActivity
import org.koin.androidx.compose.koinViewModel
import org.koin.core.parameter.parametersOf

@Composable
fun PlayerScreen(
    mode: String,
    streamId: Long,
    ext: String,
    onBack: () -> Unit,
    parentId: Int = 0,
    fromStart: Boolean = false,
    onAutoNext: ((nextId: Int, ext: String, fromStart: Boolean) -> Unit)? = null,
    // A Cast session connected mid-playback: local playback is already
    // stopped; the caller loads the title on the receiver at startAbsMs
    // (null = the saved resume point) with this audio track.
    // audioTrack null = the user never picked one (server default).
    onCastHandoff: ((startAbsMs: Long?, audioTrack: Int?) -> Unit)? = null,
    // Playing on the phone right after a cast of this title ended.
    afterCast: Boolean = false,
    // Live buffering rescue / its undo: open another copy of the channel.
    // This player is already stopped when it's called (one-stream account).
    onSwitchChannel: ((newId: Long) -> Unit)? = null,
    // Live only: replay from this time (epoch seconds, 0 = live).
    startAtSec: Long = 0L,
    startAtMs: Long = -1L,
) {
    // The exact spot is used once; a screen restored after process death resumes
    // from the saved progress instead.
    var spotUsed by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    val spot = remember { if (spotUsed) -1L else startAtMs }
    androidx.compose.runtime.SideEffect { spotUsed = true }
    val vm: PlayerViewModel = koinViewModel { parametersOf(mode, streamId, ext, parentId, fromStart, startAtSec, spot) }
    val speed by vm.speed.collectAsState()
    val catchup by vm.catchup.collectAsState()
    val archiveSecs by vm.archiveSecs.collectAsState()
    var speedMenuOpen by remember { mutableStateOf(false) }
    var rewindOpen by remember { mutableStateOf(false) }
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
    ImmersivePlayer()
    val safe = playerSafeInsets

    // "Still watching?": the profile's autoplay stopAfter-th (default 3, kids 2)
    // consecutive auto-advance opens behind a prompt, without opening the stream (the provider allows one connection) until
    // someone answers. Saveable: a recreated screen keeps asking.
    var stillWatching by androidx.compose.runtime.saveable.rememberSaveable {
        mutableStateOf(com.khouch.core.playback.StillWatching.onPlayerStart(vm.autoplay.stopAfter))
    }
    // Autoplay off (or the Episodes sheet open at the end): the episode ended and
    // waits on the Up Next card.
    var endedNoAuto by remember { mutableStateOf(false) }
    // Read by the ExoPlayer listener (not Compose): the Episodes sheet is open.
    val sheetOpenRef = remember { booleanArrayOf(false) }
    // Read by the (non-Compose) state collector below.
    val stillWatchingRef = remember { booleanArrayOf(false) }
    stillWatchingRef[0] = stillWatching

    LaunchedEffect(streamId, stillWatching) {
        if (stillWatching) return@LaunchedEffect
        if (afterCast) vm.resumeAfterCast() else vm.resolve()
    }
    // Auto-advance (end of episode / credits countdown) as opposed to a tap.
    // One-shot: the credits countdown and STATE_ENDED can both fire (e.g. the
    // credits run out during the nav transition); count and navigate once.
    val advanced = remember { booleanArrayOf(false) }
    // A tap (Play now / Up Next card): same one-shot, not counted as an auto-play.
    // The Episodes sheet passes fromStart = false so a half-watched pick resumes.
    val manualEpisode: (Int, String, Boolean) -> Unit = { id, e, fromStartPick ->
        if (!advanced[0] && onAutoNext != null) {
            advanced[0] = true
            com.khouch.core.playback.SpeedCarry.put(parentId, vm.speed.value)
            onAutoNext.invoke(id, e, fromStartPick)
        }
    }
    val manualNext: (Int, String) -> Unit = { id, e -> manualEpisode(id, e, true) }
    val autoAdvance: (Int, String) -> Unit = { id, e ->
        if (!advanced[0] && onAutoNext != null) {
            advanced[0] = true
            com.khouch.core.playback.StillWatching.noteAutoAdvance()
            com.khouch.core.playback.SpeedCarry.put(parentId, vm.speed.value)
            onAutoNext.invoke(id, e, true)
        }
    }

    var buffering by remember { mutableStateOf(true) }
    // Mirrors PlayerView's native controller visibility (polled from
    // isControllerFullyVisible inside the position-polling loop below —
    // setControllerVisibilityListener never invoked its callback in
    // testing despite registering successfully, so this reads the
    // native state directly instead) so the Compose-side title/HD/
    // audio/cast overlay fades with the native controls instead of
    // sitting on screen permanently. qualityMenuOpen/audioMenuOpen
    // additionally hold it visible while one of those dropdowns is open
    // — the native 4s auto-hide timer only tracks touches on PlayerView
    // itself and has no idea a Compose dropdown above it is mid-interaction.
    var controlsVisible by remember { mutableStateOf(true) }
    var qualityMenuOpen by remember { mutableStateOf(false) }
    var audioMenuOpen by remember { mutableStateOf(false) }
    var subtitleMenuOpen by remember { mutableStateOf(false) }
    // Series: Episodes sheet (top-row button) + Next episode button.
    var episodesSheetOpen by remember { mutableStateOf(false) }
    sheetOpenRef[0] = episodesSheetOpen
    val panelEpisodes by vm.panelEpisodes.collectAsState()
    LaunchedEffect(Unit) { vm.loadEpisodesPanel() }

    // Tell MainActivity that PiP is meaningful right now so its
    // onUserLeaveHint can fire it. Reset on dispose so closing the
    // player doesn't accidentally PiP the home screen.
    DisposableEffect(Unit) {
        (activity as? MainActivity)?.pipEnabled = true
        onDispose { (activity as? MainActivity)?.pipEnabled = false }
    }

    // Stopped from another device: nothing more is prepared or saved.
    val remoteClosed = remember { booleanArrayOf(false) }
    var behindLiveRetries = 0
    // Live rescue gate inputs, kept outside Compose (paused while stopped):
    // [0] activity started, [1] handed to a Cast receiver.
    val liveGateRef = remember { booleanArrayOf(true, false) }
    // [bufferingNow]: the player is in BUFFERING at this moment. A stall that
    // began while the gate was closed (paused / stopped) sent no state change,
    // so re-announce it once the gate opens (counted after the resume grace).
    fun pushLiveGate(playWhenReady: Boolean, bufferingNow: Boolean) {
        if (mode != "live") return
        val open = playWhenReady && !liveGateRef[1]
        vm.setLiveGate(liveGateRef[0], open)
        if (liveGateRef[0] && open && bufferingNow) vm.onLiveBuffering(true)
    }
    val exo = remember {
        // Deep buffer — the default (~50s max) lets a brief Wi-Fi/panel stall
        // drain and stall, where apps that buffer minutes ahead ride through.
        // Buffer up to 2 min ahead + a back buffer for instant rebuffer/seek.
        val loadControl = androidx.media3.exoplayer.DefaultLoadControl.Builder()
            .setBufferDurationsMs(
                /* minBufferMs = */ 30_000,
                /* maxBufferMs = */ 120_000,
                /* bufferForPlaybackMs = */ 2_500,
                /* bufferForPlaybackAfterRebufferMs = */ 5_000,
            )
            .setBackBuffer(/* backBufferDurationMs = */ 30_000, /* retainBackBufferFromKeyframe = */ true)
            .build()
        ExoPlayer.Builder(context).setLoadControl(loadControl)
            // Native rewind/forward buttons and double-tap seek agree: 10 s.
            .setSeekBackIncrementMs(com.khouch.core.playback.BackgroundPlayPolicy.SEEK_STEP_MS)
            .setSeekForwardIncrementMs(com.khouch.core.playback.BackgroundPlayPolicy.SEEK_STEP_MS)
            .build().apply {
            playWhenReady = true
            setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                    .build(),
                true,
            )
            setWakeMode(C.WAKE_MODE_NETWORK)
            // Headphones unplugged / Bluetooth dropped: pause, don't blast the speaker.
            setHandleAudioBecomingNoisy(true)
            addListener(object : Player.Listener {
                override fun onPlaybackStateChanged(playbackState: Int) {
                    buffering = (playbackState == Player.STATE_BUFFERING)
                    // Stopped (error / reload / cast): nothing paused to keep.
                    if (playbackState == Player.STATE_IDLE) vm.stopPauseKeepalive("idle")
                    // Any way out of BUFFERING (READY, IDLE on stop, ENDED) closes the stall.
                    if (mode == "live") vm.onLiveBuffering(playbackState == Player.STATE_BUFFERING && playWhenReady)
                    if (playbackState == Player.STATE_READY) {
                        behindLiveRetries = 0
                        endedNoAuto = false
                        vm.onPlaybackReady()
                    }
                    // Auto-play next episode (#11) — when a series episode
                    // reaches its natural end, advance to the next one. Live
                    // is endless and movies have no next, so vm.nextEpisode is
                    // null there and this is a no-op even if STATE_ENDED fires.
                    // Known limit: navigation is Compose-driven and Compose is
                    // paused while backgrounded, so with background play a
                    // series pauses cleanly at STATE_ENDED and advances only
                    // once the app is resumed.
                    if (playbackState == Player.STATE_ENDED) {
                        vm.stopPauseKeepalive("ended")
                        if (mode == "live" && vm.catchup.value != null) {
                            vm.onCatchupEnded(currentPosition)
                            return
                        }
                        val next = vm.nextEpisode.value
                        if (next != null && onAutoNext != null) {
                            if (vm.autoplay.next && !sheetOpenRef[0]) autoAdvance(next.id, next.ext) else endedNoAuto = true
                        }
                    }
                }
                override fun onRenderedFirstFrame() {
                    if (mode == "live") vm.onLiveFirstFrame()
                }
                override fun onIsPlayingChanged(isPlaying: Boolean) {
                    if (mode == "live") vm.onLivePlaying(isPlaying)
                }
                override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                    if (mode != "live") {
                        // Pause keep-alive: only a pause in the foreground (liveGateRef[0] =
                        // started; ON_STOP's own pause must not start it), never after a
                        // cast hand-off (liveGateRef[1]) or at the end of the title.
                        if (!playWhenReady && liveGateRef[0] && !liveGateRef[1] &&
                            playbackState != Player.STATE_ENDED && playbackState != Player.STATE_IDLE) vm.onVodPaused()
                        else vm.stopPauseKeepalive(if (playWhenReady) "play" else "not-eligible")
                        return
                    }
                    // Pausing closes an open stall through the gate (setActive(false)),
                    // which also remembers it so the resume re-announce isn't a new one.
                    if (playWhenReady) vm.onLiveUserAction()
                    pushLiveGate(playWhenReady, playbackState == Player.STATE_BUFFERING)
                }
                override fun onPositionDiscontinuity(
                    oldPosition: Player.PositionInfo,
                    newPosition: Player.PositionInfo,
                    reason: Int,
                ) {
                    if (mode == "live" && reason == Player.DISCONTINUITY_REASON_SEEK) vm.onLiveUserAction()
                }
                override fun onPlayerError(error: PlaybackException) {
                    // BehindLiveWindow: the HLS window moved past us. Jump back
                    // into the current window (bounded; reset on READY).
                    if (error.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW &&
                        behindLiveRetries < 3) {
                        behindLiveRetries++
                        vm.onLiveReconnect()
                        vm.onLiveUserAction()
                        seekToDefaultPosition()
                        prepare()
                        return
                    }
                    // Resume near the last good position (bounded backoff,
                    // then transcode fallback) instead of restarting at 0:00.
                    vm.onPlayerError(error.errorCode, httpStatusOf(error), currentPosition)
                }
                override fun onTracksChanged(tracks: Tracks) {
                    val audioGroups = tracks.groups.filter { it.type == C.TRACK_TYPE_AUDIO }
                    // Transcode: learn its current track; direct play: highlight the track ExoPlayer chose.
                    vm.onPlayerAudioTracks(
                        com.khouch.core.playback.AudioSelection.selectedOrdinal(audioGroups.map { it.isSelected }),
                        audioGroups.size,
                    )
                    if (audioGroups.isNotEmpty()) {
                        val anyPlayable = audioGroups.any { g ->
                            (0 until g.length).any { i -> g.isTrackSupported(i) }
                        }
                        if (!anyPlayable && state is PlaybackState.Ready
                            && !(state as PlaybackState.Ready).isTranscode) {
                            vm.fallbackToTranscode(currentPosition)
                        }
                    }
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

    // Live rescue picked another copy: stop this stream first (the account
    // allows one), then open the new copy. Collected off the flow (not a
    // recomposition), and claimed against the current state: a target
    // published just before the app went to the background, or the viewer
    // paused, is dropped instead of navigating on return.
    LaunchedEffect(Unit) {
        if (onSwitchChannel == null) return@LaunchedEffect
        vm.rescueTarget.collect { t ->
            if (t == null) return@collect
            if (!vm.claimRescue(t, exo.playWhenReady && liveGateRef[0] && !liveGateRef[1])) return@collect
            exo.stop()
            exo.clearMediaItems()
            onSwitchChannel(t.id)
        }
    }
    // Attached: evaluate; detached (left the screen, VM kept on the back stack): don't.
    DisposableEffect(Unit) {
        pushLiveGate(exo.playWhenReady, exo.playbackState == Player.STATE_BUFFERING)
        onDispose { if (mode == "live") vm.setLiveGate(false, false) }
    }

    // Prefer the full source duration (movie/episode info from the panel)
    // over exo.duration. exo.duration on a transcoded HLS playlist
    // reflects only the encoded-so-far length, which otherwise persists a
    // bogus "you watched 1:23 of a 5-min movie" duration that used to
    // fail the resume gate (see PlayerViewModel.resolve()). Mirrors TV's
    // bestDurationSec().
    fun bestDurationSec(): Double = PlaybackAnchor.progressDurationSec(
        fullDurationMs = vm.fullDurationMs.value,
        exoDurationMs = exo.duration,
        isTranscode = (state as? PlaybackState.Ready)?.isTranscode == true,
    )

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
                vm.recordProgress(exo.currentPosition, bestDurationSec())
            }
        }
    }

    // Position heartbeat for the recovery logic (last good position, retry
    // budget reset) -- only while actually playing.
    LaunchedEffect(state) {
        if (state !is PlaybackState.Ready) return@LaunchedEffect
        while (true) {
            if (exo.isPlaying) vm.reportPosition(exo.currentPosition)
            kotlinx.coroutines.delay(500L)
        }
    }

    // Background / PiP dismissed / screen locked: the activity stops but
    // ExoPlayer would keep playing (no service, no notification, holding the
    // provider's single slot). Pause and save. Entering PiP does not stop
    // the activity, so PiP playback is unaffected.
    // Late-bound (cast block below). onLeave(): true once playback was handed
    // to the receiver (the local position is stale then; nothing to save).
    val castHooks = remember { object { var onLeave: () -> Boolean = { false }; var isCasting: () -> Boolean = { false } } }
    DisposableEffect(Unit) {
        val lifecycle = (context as? androidx.lifecycle.LifecycleOwner)?.lifecycle
        val obs = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_START) {
                liveGateRef[0] = true
                pushLiveGate(exo.playWhenReady, exo.playbackState == Player.STATE_BUFFERING)
                vm.onPauseKeepaliveForeground(
                    stillPaused = mode != "live" && !exo.playWhenReady && !castHooks.isCasting() &&
                        exo.playbackState != Player.STATE_ENDED && exo.playbackState != Player.STATE_IDLE,
                )
            }
            if (event == androidx.lifecycle.Lifecycle.Event.ON_STOP) {
                // Live: the session (and its health report) ends here.
                liveGateRef[0] = false
                pushLiveGate(exo.playWhenReady, exo.playbackState == Player.STATE_BUFFERING)
                // Default: pause (frees the provider slot). With "Keep playing
                // in background" on, audio continues behind the notification.
                if (com.khouch.core.playback.BackgroundPlayPolicy.pauseOnStop(vm.backgroundPlay.value)) {
                    exo.pause()
                }
                // Backgrounded / screen off: no pause keep-alive (normal reaping applies).
                vm.onPauseKeepaliveBackground()
                // After a cast hand-off exo is stopped (stale position): CastHub posts the receiver's.
                if (mode != "live" && state is PlaybackState.Ready && !castHooks.isCasting() && !remoteClosed[0]) {
                    vm.recordProgress(exo.currentPosition, bestDurationSec())
                }
            }
        }
        lifecycle?.addObserver(obs)
        onDispose { lifecycle?.removeObserver(obs) }
    }

    DisposableEffect(Unit) {
        onDispose {
            // After a cast hand-off exo is stopped: its progress was saved then.
            if (!castHooks.onLeave() && !remoteClosed[0]) vm.recordProgress(exo.currentPosition, bestDurationSec())
            vm.stopPauseKeepalive("close")
            val player = exo
            // Stop now (closes the provider connection immediately); only the
            // release is posted.
            runCatching { player.stop(); player.clearMediaItems() }
            Handler(Looper.getMainLooper()).post { runCatching { player.release() } }
        }
    }

    // Cast hand-off. Casting itself lives in CastHub (process-wide, survives
    // leaving this screen; the mini / expanded controllers are its UI). When a
    // Cast session connects while this local player is up (the in-player Cast
    // button, or the SDK resuming a session), the local ExoPlayer is stopped
    // FIRST (the provider allows one connection) and the title is handed to
    // the receiver at the current absolute position. A title opened while a
    // session is already connected never gets here: the nav route sends it
    // straight to the receiver without a local player.
    val castHub: com.khouch.phone.cast.CastHub = org.koin.compose.koinInject()
    val castAllowed by vm.castAllowed.collectAsState()
    // True once playback was handed to the receiver (exo stopped for good).
    var casting by remember { mutableStateOf(false) }
    // Late-bound (defined below): session-controls refresh.
    val sessionHooks = remember { object { var gate: () -> Boolean = { true }; var apply: () -> Unit = {} } }
    // Only a session that starts AFTER this player opened hands off: one that
    // is already up (e.g. "Play on this phone" while still connected, or a
    // title the receiver cannot take) must not bounce playback back to it.
    val entryEpoch = remember { castHub.state.value.sessionEpoch }
    LaunchedEffect(castAllowed) {
        val handoff = onCastHandoff ?: return@LaunchedEffect
        if (!castAllowed || !castHub.available) return@LaunchedEffect
        castHub.state.first { com.khouch.core.playback.CastSessionModel.shouldHandOff(entryEpoch, it, castAllowed) }
        if (casting) return@LaunchedEffect
        val startAbs = vm.castStartAbsMs(exo.currentPosition)
        if (state is PlaybackState.Ready) vm.recordProgress(exo.currentPosition, bestDurationSec())
        casting = true
        liveGateRef[1] = true
        vm.onCastHandoff()
        pushLiveGate(false, false)
        exo.stop()
        sessionHooks.apply()
        handoff(startAbs.takeIf { it > 0L }, vm.audioTrackIndex.value.takeIf { vm.audioTrackChosen.value })
    }
    castHooks.isCasting = { casting }
    // Progress was saved at the hand-off; the receiver's is posted by CastHub.
    castHooks.onLeave = { casting }

    // True while the activity is started (updated from lifecycle, not
    // Compose: recomposition is paused while stopped).
    val startedRef = remember { booleanArrayOf(true) }
    fun playGate(): Boolean = com.khouch.core.playback.BackgroundPlayPolicy.playAllowed(
        vm.backgroundPlay.value, pip.isInPip(), startedRef[0], casting,
    )
    // First attach of this composition's ExoPlayer: if the screen was
    // recreated mid-playback the VM kept its position, so resume there
    // rather than from 0.
    var attached by remember { mutableStateOf(false) }
    // The resume chip is offered once per screen, on the first Ready.
    var resumeChipShown by remember { mutableStateOf(false) }
    DisposableEffect(exo) {
        vm.releasePlayer = {
            exo.stop()
            exo.clearMediaItems()
        }
        onDispose { vm.releasePlayer = {} }
    }
    // Pitch is preserved; 1x at the live edge.
    LaunchedEffect(speed, catchup, state) {
        exo.setPlaybackSpeed(if (mode == "live" && catchup == null) 1f else speed)
    }
    fun watchedSec(): Long = catchup?.let { it + exo.currentPosition / 1000 }
        ?: (System.currentTimeMillis() - (exo.currentLiveOffset.takeIf { it != C.TIME_UNSET && it > 0 } ?: 0L)) / 1000
    fun rewindSeek(target: Long) {
        val now = System.currentTimeMillis() / 1000
        val start = vm.catchup.value
        val delta = (target - watchedSec()) * 1000
        val local = exo.currentPosition + delta
        when {
            // Within what the player already holds.
            start != null && target >= start && local < exo.bufferedPosition - 2_000 -> exo.seekTo(local.coerceAtLeast(0L))
            start == null && delta < 0 && delta >= -30_000 && local >= 0 -> exo.seekTo(local)
            start == null && delta > 0 ->
                if (com.khouch.core.playback.RewindRules.isLive(target, now) || local >= exo.bufferedPosition) exo.seekToDefaultPosition()
                else exo.seekTo(local)
            start != null && com.khouch.core.playback.RewindRules.isLive(target, now) -> vm.goLive()
            start == null && delta < 0 -> vm.rewindTo(minOf(target, now - 30))
            start != null -> vm.rewindTo(target)
        }
    }
    // Collector (not a state-keyed effect): Compose stops recomposing while the
    // activity is stopped, and recovery / re-anchor / quality switches must
    // still reach ExoPlayer during background play.
    LaunchedEffect(Unit) {
      vm.state.collect { s ->
        if (casting) {
            // Cast owns playback; local prepare happens when the session ends.
        } else if (s is PlaybackState.Ready && !remoteClosed[0]) {
            when {
                // The archive playlist grows from 0: start there, not at its end.
                mode == "live" && vm.catchup.value != null ->
                    exo.setMediaSource(LivePlayback.catchupMediaSource(s.url), 0L)
                mode == "live" -> exo.setMediaSource(LivePlayback.mediaSource(context, s.url))
                s.isTranscode -> exo.setMediaItem(LivePlayback.vodTranscodeMediaItem(s.url))
                else -> exo.setMediaItem(MediaItem.fromUri(s.url))
            }
            exo.prepare()
            val seekTo = if (attached) vm.consumeResumeMs() else vm.attachSeekMs()
            attached = true
            if (seekTo > 0) exo.seekTo(seekTo)
            // Headset/media-key gating: never resume behind the user's back.
            exo.playWhenReady = playGate() && !stillWatchingRef[0]
        } else {
            // Loading / Error: the PlayerView is gone; make sure nothing
            // keeps playing (or holding the provider connection) behind it.
            exo.stop()
        }
      }
    }

    // Everything the controller shows and seeks in is absolute movie time
    // (see AbsolutePlayer); transcode windows are handled there.
    val seekPlayer = remember {
        AbsolutePlayer(
            exo,
            anchorMs = { vm.anchorMs.value },
            fullDurationMs = { vm.fullDurationMs.value },
            isTranscode = { (vm.state.value as? PlaybackState.Ready)?.isTranscode == true && mode != "live" },
            // Not while a resolve is in flight or an error-retry backoff is pending.
            isReady = { vm.state.value is PlaybackState.Ready && !vm.retryPending },
            onReanchor = { vm.seekReanchor(it) },
            onNativeSeek = { vm.cancelPendingSeek() },
        )
    }

    val isPip = pip.isInPip()

    // --- Media session: lock-screen / notification controls, media keys.
    // Lightweight design: one process-wide session (PlaybackSessionHolder) is
    // pointed at this screen's player (absolute time via seekPlayer); the
    // foreground service only hosts the notification and runs for the whole
    // screen lifetime while "Keep playing in background" is on.
    val sessionPlayer = remember { com.khouch.phone.playback.SessionPlayer(seekPlayer) }
    remember { com.khouch.phone.playback.PlaybackSessionHolder.attach(context, sessionPlayer) }
    val bgPlay by vm.backgroundPlay.collectAsState()
    val title by vm.title.collectAsState()
    val poster by vm.poster.collectAsState()
    // Flow collector, not a recomposition-keyed effect: Compose is paused while
    // the activity is stopped but the lock screen must still update.
    LaunchedEffect(Unit) {
        kotlinx.coroutines.flow.combine(vm.title, vm.poster) { t, p -> t to p }
            .collect { (t, p) -> sessionPlayer.setDisplay(t, p) }
    }
    fun applyControls() {
        val p = playGate()
        val seek = com.khouch.core.playback.BackgroundPlayPolicy.seekAllowed(p, mode == "live")
        sessionPlayer.setControls(p, seek)
        com.khouch.phone.playback.PlaybackSessionHolder.setSeekButtons(seek)
    }
    sessionHooks.gate = ::playGate
    sessionHooks.apply = ::applyControls
    LaunchedEffect(bgPlay, isPip, casting) { applyControls() }
    val sessionScope = rememberCoroutineScope()
    val svcIntent = remember {
        android.content.Intent(context, com.khouch.phone.playback.PlaybackSessionService::class.java)
    }
    // No app media notification while casting: the Cast SDK's notification owns
    // the lock screen (its scrubber is playlist-relative, i.e. anchor-relative).
    val serviceWanted = com.khouch.core.playback.BackgroundPlayPolicy.serviceWanted(bgPlay) && !casting
    DisposableEffect(serviceWanted) {
        if (serviceWanted) runCatching { context.startService(svcIntent) } else context.stopService(svcIntent)
        onDispose { }
    }
    DisposableEffect(Unit) {
        val lifecycle = (context as? androidx.lifecycle.LifecycleOwner)?.lifecycle
        var autoStop: kotlinx.coroutines.Job? = null
        fun videoDisabled(off: Boolean) {
            runCatching {
                exo.trackSelectionParameters = exo.trackSelectionParameters.buildUpon()
                    .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, off).build()
            }
        }
        val obs = androidx.lifecycle.LifecycleEventObserver { _, event ->
            when (event) {
                androidx.lifecycle.Lifecycle.Event.ON_START -> {
                    startedRef[0] = true
                    autoStop?.cancel()
                    videoDisabled(false)
                    applyControls()
                    if (vm.backgroundPlay.value && !castHooks.isCasting()) runCatching { context.startService(svcIntent) }
                }
                androidx.lifecycle.Lifecycle.Event.ON_STOP -> {
                    startedRef[0] = false
                    applyControls()
                    if (vm.backgroundPlay.value) {
                        // Audio only behind the notification: stop decoding video.
                        videoDisabled(true)
                        // Don't hold a paused session forever.
                        autoStop?.cancel()
                        autoStop = sessionScope.launch {
                            var pausedMs = 0L
                            while (true) {
                                kotlinx.coroutines.delay(30_000L)
                                pausedMs = if (exo.isPlaying) 0L else pausedMs + 30_000L
                                if (com.khouch.core.playback.BackgroundPlayPolicy.shouldAutoStop(pausedMs)) {
                                    exo.pause()
                                    context.stopService(svcIntent)
                                    break
                                }
                            }
                        }
                    }
                }
                else -> {}
            }
        }
        lifecycle?.addObserver(obs)
        onDispose {
            lifecycle?.removeObserver(obs)
            autoStop?.cancel()
            // Only the current owner tears down: with auto-next the next
            // screen has already re-pointed the session and started the service.
            if (com.khouch.phone.playback.PlaybackSessionHolder.release(sessionPlayer)) {
                context.stopService(svcIntent)
            }
        }
    }

    // --- Subtitles: cues are keyed on ABSOLUTE movie time (vm.absMs), so an
    // anchored transcode / re-anchor never desyncs them.
    val subtitleUi by vm.subtitleUi.collectAsState()
    val cues by vm.cues.collectAsState()
    val subtitleOffsetMs by vm.subtitleOffsetMs.collectAsState()
    val subtitleSizeIdx by vm.subtitleSizeIdx.collectAsState()
    var subtitleText by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(cues, subtitleOffsetMs, state) {
        if (cues.isEmpty() || state !is PlaybackState.Ready) { subtitleText = null; return@LaunchedEffect }
        while (true) {
            subtitleText = com.khouch.core.playback.SubtitleCues.activeText(
                cues, vm.absMs(exo.currentPosition), subtitleOffsetMs,
            )
            kotlinx.coroutines.delay(150L)
        }
    }

    // --- Gestures: double-tap seek, brightness / volume swipes.
    var seekFeedback by remember { mutableStateOf<SeekFeedback?>(null) }
    var seekBaseMs by remember { mutableStateOf(0L) }
    var seekTotalSecs by remember { mutableStateOf(0) }
    var seekToken by remember { mutableStateOf(0) }
    LaunchedEffect(seekFeedback?.token) {
        if (seekFeedback == null) return@LaunchedEffect
        kotlinx.coroutines.delay(800L)
        seekFeedback = null
    }
    var hud by remember { mutableStateOf<GestureHud?>(null) }
    var hudToken by remember { mutableStateOf(0) }
    LaunchedEffect(hudToken) {
        if (hud == null) return@LaunchedEffect
        kotlinx.coroutines.delay(900L)
        hud = null
    }
    val audioManager = remember { context.getSystemService(android.content.Context.AUDIO_SERVICE) as android.media.AudioManager }
    var brightnessTouched by remember { mutableStateOf(false) }
    DisposableEffect(Unit) {
        onDispose {
            // Hand brightness back to the system setting.
            if (brightnessTouched) activity?.window?.let { w ->
                w.attributes = w.attributes.also { it.screenBrightness = android.view.WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE }
            }
        }
    }
    val gestureCallbacks = remember {
        PlayerGestureCallbacks(
            canSeek = { mode != "live" && state is PlaybackState.Ready },
            onSeekTap = { dir, newChain ->
                if (newChain) { seekBaseMs = seekPlayer.currentPosition; seekTotalSecs = 0 }
                val dur = seekPlayer.duration.takeIf { it != C.TIME_UNSET } ?: 0L
                val target = com.khouch.core.playback.PlayerGestureMath.seekTarget(seekBaseMs, dir, dur)
                seekTotalSecs += dir * (com.khouch.core.playback.PlayerGestureMath.SEEK_STEP_MS / 1000).toInt()
                seekBaseMs = target
                seekPlayer.seekTo(target)
                seekToken++
                seekFeedback = SeekFeedback(dir, seekTotalSecs, seekToken)
            },
            onAdjustStart = { half ->
                if (half == com.khouch.core.playback.PlayerGestureMath.Zone.LEFT) {
                    val w = activity?.window
                    val b = w?.attributes?.screenBrightness ?: -1f
                    // Window override if set; else the system value only in manual
                    // mode (adaptive brightness has no meaningful number); else 0.5.
                    if (b >= 0f) b else runCatching {
                        val cr = context.contentResolver
                        val manual = android.provider.Settings.System.getInt(
                            cr, android.provider.Settings.System.SCREEN_BRIGHTNESS_MODE,
                        ) == android.provider.Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL
                        if (manual) android.provider.Settings.System.getInt(
                            cr, android.provider.Settings.System.SCREEN_BRIGHTNESS,
                        ) / 255f else 0.5f
                    }.getOrDefault(0.5f)
                } else {
                    val max = audioManager.getStreamMaxVolume(android.media.AudioManager.STREAM_MUSIC).coerceAtLeast(1)
                    audioManager.getStreamVolume(android.media.AudioManager.STREAM_MUSIC).toFloat() / max
                }
            },
            onAdjust = { half, level ->
                if (half == com.khouch.core.playback.PlayerGestureMath.Zone.LEFT) {
                    activity?.window?.let { w ->
                        w.attributes = w.attributes.also { it.screenBrightness = level.coerceAtLeast(0.02f) }
                        brightnessTouched = true
                    }
                    hud = GestureHud(HudKind.BRIGHTNESS, level)
                } else {
                    val max = audioManager.getStreamMaxVolume(android.media.AudioManager.STREAM_MUSIC).coerceAtLeast(1)
                    val idx = com.khouch.core.playback.PlayerGestureMath.volumeIndex(level, max)
                    audioManager.setStreamVolume(android.media.AudioManager.STREAM_MUSIC, idx, 0)
                    hud = GestureHud(HudKind.VOLUME, idx.toFloat() / max)
                }
                hudToken++
            },
            onAdjustEnd = { hudToken++ },
        )
    }

    // Resume / start-over chip, shown for a few seconds after a saved-position
    // resume. seekTo(0) re-anchors a transcode like any other seek.
    val savedResume by vm.savedResumeMs.collectAsState()
    var resumeChipVisible by remember { mutableStateOf(false) }
    LaunchedEffect(state) {
        if (state is PlaybackState.Ready && savedResume != null && !resumeChipShown) {
            resumeChipShown = true
            resumeChipVisible = true
        }
    }
    // Own timer: a later Ready (re-anchor/retry) cancels the effect above, which
    // used to leave the chip stuck on screen.
    LaunchedEffect(resumeChipVisible) {
        if (!resumeChipVisible) return@LaunchedEffect
        kotlinx.coroutines.delay(6000L)
        resumeChipVisible = false
    }
    // Holder for PlayerView so a side coroutine can reach into its
    // native scrubber + position/duration text views and overwrite
    // them with "real movie time" (full source duration, not the
    // encoded-HLS edge that ExoPlayer reports).
    val playerViewRef = remember { mutableStateOf<PlayerView?>(null) }
    // The ended Up Next card (autoplay off) lets the screen sleep.
    LaunchedEffect(endedNoAuto, playerViewRef.value) { playerViewRef.value?.keepScreenOn = !endedNoAuto }

    // "Up Next" card (#11) — mirror of the TV app's near-end affordance.
    // Surfaces a tappable card in the last ~20s of a series episode that
    // skips straight to the next one via the same nav path STATE_ENDED
    // uses (onAutoNext). Hidden for movies/live/no-next/not-near-end.
    val nextEpState by vm.nextEpisode.collectAsState()
    // Remaining time from the TRUE duration and absolute position: on a
    // growing transcode exo.duration is the encoded-so-far length, which made
    // the card pop mid-episode.
    var remainingMs by remember { mutableStateOf<Long?>(null) }
    val showNextCard = mode == "series" &&
        nextEpState != null &&
        (endedNoAuto || (remainingMs ?: Long.MAX_VALUE) in 1..20_000L)
    LaunchedEffect(state, mode, nextEpState) {
        if (mode != "series" || nextEpState == null) return@LaunchedEffect
        if (state !is PlaybackState.Ready) { remainingMs = null; return@LaunchedEffect }
        while (true) {
            remainingMs = PlaybackAnchor.remainingMs(
                fullDurationMs = vm.fullDurationMs.value,
                exoDurationMs = exo.duration,
                absPositionMs = vm.absMs(exo.currentPosition),
                isTranscode = (state as? PlaybackState.Ready)?.isTranscode == true,
            )
            kotlinx.coroutines.delay(1000L)
        }
    }

    // This player as continue-on-another-device sees it (core RemoteAgent).
    val phoneRemote: com.khouch.phone.remote.PhoneRemote = org.koin.compose.koinInject()
    val remoteSource = remember {
        object : com.khouch.core.remote.RemoteSource {
            var onSnapshot: () -> com.khouch.core.remote.RemotePlaying? = { null }
            var onCommand: (com.khouch.core.remote.RemoteCommand) -> Unit = {}
            var onClose: () -> Unit = {}
            override fun snapshot() = onSnapshot()
            override fun command(c: com.khouch.core.remote.RemoteCommand) = onCommand(c)
            override fun close() = onClose()
        }
    }
    // Re-bound every composition. Read from vm / exo, so it stays right while
    // Compose is paused in the background.
    remoteSource.onSnapshot = snapshot@{
        val s = vm.state.value
        // Casting (the receiver owns it), an error, or a downloaded file: no stream of ours.
        if (remoteClosed[0] || castHooks.isCasting() || s is PlaybackState.Error) return@snapshot null
        if (s is PlaybackState.Ready && s.url.startsWith("file:")) return@snapshot null
        val live = mode == "live"
        com.khouch.core.remote.RemotePlaying(
            mode = mode,
            id = streamId.toString(),
            ext = ext,
            seriesId = parentId.takeIf { mode == "series" && it > 0 }?.toString(),
            title = vm.title.value,
            positionMs = if (live) 0L else vm.castStartAbsMs(if (s is PlaybackState.Ready) exo.currentPosition else 0L),
            durationMs = if (live) 0L else (bestDurationSec() * 1000).toLong().coerceAtLeast(0L),
            paused = s is PlaybackState.Ready && !exo.playWhenReady,
            canNext = vm.nextEpisode.value != null && onAutoNext != null,
        )
    }
    remoteSource.onCommand = { c ->
        when (c.type) {
            "pause" -> exo.pause()
            "resume" -> exo.play()
            "seek" -> c.positionMs?.let { seekPlayer.seekTo(it) }
            "skip" -> seekPlayer.seekTo((seekPlayer.currentPosition + (c.deltaMs ?: 0L)).coerceAtLeast(0L))
            "next" -> vm.nextEpisode.value?.let { manualNext(it.id, it.ext) }
        }
    }
    remoteSource.onClose = {
        if (mode != "live" && vm.state.value is PlaybackState.Ready) vm.recordProgress(exo.currentPosition, bestDurationSec())
        vm.stopPauseKeepalive("remote")
        // Release and detach now: the screen only leaves once Compose runs again.
        remoteClosed[0] = true
        vm.cancelPendingSeek()
        vm.closeForRemote()
        exo.stop()
        exo.clearMediaItems()
        exo.pause()
        phoneRemote.agent.detach(remoteSource)
        // Don't leave the app's other screens floating in a PiP window.
        if (pip.isInPip()) activity?.moveTaskToBack(true)
        onBack()
    }
    DisposableEffect(Unit) {
        phoneRemote.agent.attach(remoteSource)
        onDispose { phoneRemote.agent.detach(remoteSource) }
    }

    // --- Skip intro / credits (server markers; null = no button) and the
    // credits auto-next countdown (series with a next episode).
    val markers by vm.markers.collectAsState()
    var skip by remember { mutableStateOf<com.khouch.core.playback.SkipAction?>(null) }
    // Credits played so far while the countdown runs; null = not in the credits.
    var creditsPlayedMs by remember { mutableStateOf<Long?>(null) }
    // "Watch credits": no countdown for the rest of this episode.
    var creditsDismissed by remember { mutableStateOf(false) }
    LaunchedEffect(state, markers, nextEpState) {
        val m = markers
        if (state !is PlaybackState.Ready || m == null) { skip = null; creditsPlayedMs = null; return@LaunchedEffect }
        while (true) {
            val posSec = vm.absMs(exo.currentPosition) / 1000.0
            // Absolute duration (AbsolutePlayer), same time base as posSec.
            val durSec = (seekPlayer.duration.takeIf { it != C.TIME_UNSET && it > 0 } ?: 0L) / 1000.0
            val hasNext = nextEpState != null && onAutoNext != null
            skip = com.khouch.core.playback.SkipLogic.action(m, posSec, durSec, hasNext)
            val inCredits = hasNext && !creditsDismissed && com.khouch.core.playback.SkipLogic.inCredits(m, posSec, durSec)
            creditsPlayedMs = if (!inCredits) null
                // Counts only while playing in the foreground (no blind advance from the
                // background); autoplay off shows the card without counting.
                // (paused while the Episodes sheet is open).
                else (creditsPlayedMs ?: 0L) + if (vm.autoplay.next && exo.isPlaying && startedRef[0] && !sheetOpenRef[0]) 500L else 0L
            val left = creditsPlayedMs?.let { com.khouch.core.playback.SkipLogic.countdownLeft(it) }
            if (vm.autoplay.next && left == 0 && !stillWatching && !sheetOpenRef[0]) {
                val ne = nextEpState ?: break
                creditsPlayedMs = null
                exo.pause()
                vm.stopPauseKeepalive("next")
                autoAdvance(ne.id, ne.ext)
                break
            }
            kotlinx.coroutines.delay(500L)
        }
    }

    // --- Trick-play: preview frame over the native seek bar while scrubbing.
    val trickplay by vm.trickplay.collectAsState()
    var scrubMs by remember { mutableStateOf<Long?>(null) }
    // Bar geometry in PlayerView px, captured when a scrub starts: left, width, top.
    var barGeom by remember { mutableStateOf(floatArrayOf(0f, 0f, 0f)) }
    var scrubFrame by remember { mutableStateOf<androidx.compose.ui.graphics.ImageBitmap?>(null) }
    val scrubFrameT = scrubMs?.let { ms ->
        trickplay?.let { com.khouch.core.playback.Trickplay.frameFor(it.frames, ms / 1000.0, it.interval) }
    }
    LaunchedEffect(scrubFrameT) {
        // No frame near this position (a gap nothing encoded): hide, never a far-off frame.
        val t = scrubFrameT ?: run { scrubFrame = null; return@LaunchedEffect }
        vm.cachedTrickplayFrame(t)?.let { scrubFrame = it; return@LaunchedEffect }
        // Debounce: a fast scrub only fetches the frame it settles on.
        kotlinx.coroutines.delay(100L)
        scrubFrame = vm.trickplayFrame(t)
    }
    LaunchedEffect(scrubMs == null) { if (scrubMs == null) scrubFrame = null }

    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black)
            // Any touch is user input: resets the "Still watching?" run (observed, never consumed).
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) {
                        val e = awaitPointerEvent(androidx.compose.ui.input.pointer.PointerEventPass.Initial)
                        if (e.type == androidx.compose.ui.input.pointer.PointerEventType.Press) {
                            com.khouch.core.playback.StillWatching.onUserInteraction()
                        }
                    }
                }
            },
    ) {
        when (val s = state) {
            is PlaybackState.Loading -> CircularProgressIndicator(Modifier.align(Alignment.Center))
            is PlaybackState.Error   -> Column(
                modifier = Modifier.align(Alignment.Center).padding(32.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    s.message,
                    color = if (s.displaced) Color.White else MaterialTheme.colorScheme.error,
                    fontSize = 16.sp,
                )
                Spacer(Modifier.height(20.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Button(onClick = { vm.retry() }) { Text("Retry") }
                    OutlinedButton(onClick = onBack) { Text("Back") }
                }
            }
            is PlaybackState.Ready   -> {
                val density = androidx.compose.ui.platform.LocalDensity.current
                val direction = androidx.compose.ui.platform.LocalLayoutDirection.current
                Box(
                    Modifier
                        .fillMaxSize()
                        .playerGestures(
                            enabled = !isPip && !casting,
                            topExcludePx = with(density) { 72.dp.toPx() } + safe.getTop(density),
                            // Same 160dp band as the system-gesture exclusion below.
                            bottomExcludePx = with(density) { 160.dp.toPx() } + safe.getBottom(density),
                            cb = gestureCallbacks,
                        ),
                ) {
                AndroidView(
                    factory = { ctx ->
                        PlayerView(ctx).apply {
                            player = seekPlayer
                            useController = true
                            controllerAutoShow = true
                            // Speed has its own control (top row), with its rules.
                            findViewById<android.view.View>(androidx.media3.ui.R.id.exo_settings)?.let { v ->
                                v.layoutParams = v.layoutParams.apply { width = 0; height = 0 }
                                v.alpha = 0f
                                v.isEnabled = false
                            }
                            controllerHideOnTouch = true
                            controllerShowTimeoutMs = 4000
                            // Single item: prev/next would bypass the seek translation.
                            setShowPreviousButton(false)
                            setShowNextButton(false)
                            setShowSubtitleButton(true)
                            setShowFastForwardButton(true)
                            setShowRewindButton(true)
                            setBackgroundColor(android.graphics.Color.BLACK)
                            keepScreenOn = true
                            setFullscreenButtonClickListener { isFullScreen ->
                                (activity as? MainActivity)?.setLandscapeLock(isFullScreen)
                            }
                            // A new view starts as "not fullscreen"; bring its
                            // button in line with a lock that is already on.
                            if ((activity as? MainActivity)?.landscapeLock == true) {
                                findViewById<android.view.View>(androidx.media3.ui.R.id.exo_fullscreen)?.performClick()
                            }
                            // The native controller's position / duration labels: Manrope,
                            // tabular figures so the ticking time doesn't jitter.
                            val body = androidx.core.content.res.ResourcesCompat.getFont(ctx, com.khouch.fonts.R.font.manrope_medium)
                            listOf(androidx.media3.ui.R.id.exo_position, androidx.media3.ui.R.id.exo_duration).forEach { id ->
                                findViewById<android.widget.TextView>(id)?.apply {
                                    typeface = body
                                    fontFeatureSettings = com.khouch.fonts.KhouchFonts.Tabular
                                }
                            }
                            // The controller is padded in by the safe insets (update
                            // below); its dim scrim still covers the whole screen.
                            findViewById<android.view.ViewGroup>(androidx.media3.ui.R.id.exo_controller)?.clipToPadding = false
                            findViewById<android.view.View>(androidx.media3.ui.R.id.exo_controls_background)
                                ?.addOnLayoutChangeListener { v, l, t, r, b, _, _, _, _ ->
                                    val p = v.parent as android.view.View
                                    if (l != 0 || t != 0 || r != p.width || b != p.height) v.layout(0, 0, p.width, p.height)
                                }
                            playerViewRef.value = this
                        }
                    },
                    update = { view ->
                        view.useController = !isPip
                        // Controls clear of the cutout and gesture edges; the video
                        // and the controller's scrim stay full-bleed.
                        view.findViewById<android.view.View>(androidx.media3.ui.R.id.exo_controller)?.let { c ->
                            val l = if (isPip) 0 else safe.getLeft(density, direction)
                            val t = if (isPip) 0 else safe.getTop(density)
                            val r = if (isPip) 0 else safe.getRight(density, direction)
                            val b = if (isPip) 0 else safe.getBottom(density)
                            if (c.paddingLeft != l || c.paddingTop != t || c.paddingRight != r || c.paddingBottom != b) {
                                c.setPadding(l, t, r, b)
                            }
                        }
                    },
                    // Each Loading cycle removes and later recreates the view;
                    // detach the shared player so the old view isn't leaked.
                    onRelease = { view ->
                        view.player = null
                        if (playerViewRef.value === view) playerViewRef.value = null
                    },
                    modifier = Modifier.fillMaxSize(),
                )
                }
                // Title (top-start) + Quality/Audio/Cast controls
                // (top-end) share ONE full-width Row so Compose's own
                // layout resolves the split instead of two independently-
                // positioned absolute boxes with hand-guessed max widths —
                // review caught that the old two-box version could
                // overlap on ~360dp phones when a long title AND the
                // audio-track button were both showing (3 icons ≈ 120dp
                // eating into the title's naive 220dp cap). weight(1f,
                // fill=false) on the title means it only ever claims
                // whatever space the (unweighted, natural-size) icon row
                // didn't take — structurally can't overlap regardless of
                // screen width or icon count. Both hidden in PiP (no room
                // for chrome; that row doesn't fade with the native
                // controller either, matching the old behavior).
                val playerTitle = vm.title.collectAsState().value
                if (!isPip) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .align(Alignment.TopStart)
                            .windowInsetsPadding(safe.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
                            .padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        // The whole row — title AND HD/audio-track/cast
                        // controls — fades with the native controller as one
                        // unit (previously only the controls row did; the
                        // title text checked nothing but its own non-blank
                        // string, so it sat on screen permanently even after
                        // the controls faded out). Held visible while a menu
                        // is open so it can't vanish out from under an open
                        // dropdown after the native 4s timeout.
                        if (controlsVisible || qualityMenuOpen || audioMenuOpen || subtitleMenuOpen || episodesSheetOpen || speedMenuOpen) {
                            if (playerTitle.isNotBlank()) {
                                Text(
                                    playerTitle,
                                    color = Color.White,
                                    fontSize = 16.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier
                                        .weight(1f, fill = false)
                                        .background(Color(0x99000000), RoundedCornerShape(8.dp))
                                        .padding(horizontal = 10.dp, vertical = 6.dp),
                                )
                            } else {
                                Spacer(Modifier.weight(1f))
                            }
                            Spacer(Modifier.width(8.dp))
                            if (!casting) {
                                if (mode == "series" && onAutoNext != null) {
                                    SeriesPlayerButtons(
                                        hasEpisodes = vm.episodesSupported && panelEpisodes.isNotEmpty(),
                                        hasNext = nextEpState != null,
                                        onEpisodes = { vm.loadEpisodesPanel(); episodesSheetOpen = true },
                                        onNext = { nextEpState?.let { manualNext(it.id, it.ext) } },
                                    )
                                }
                                if (subtitleUi.supported) {
                                    SubtitleButton(
                                        ui = subtitleUi,
                                        offsetMs = subtitleOffsetMs,
                                        sizeIdx = subtitleSizeIdx,
                                        onOpen = { vm.onSubtitlePickerOpened() },
                                        onSelect = { vm.selectSubtitle(it) },
                                        onNudge = { vm.nudgeSubtitleOffset(it) },
                                        onResetOffset = { vm.resetSubtitleOffset() },
                                        onSize = { vm.setSubtitleSizeIdx(it) },
                                        expanded = subtitleMenuOpen,
                                        onExpandedChange = { subtitleMenuOpen = it },
                                    )
                                }
                                val audioTracks = vm.audioTracks.collectAsState().value
                                if (audioTracks.size > 1) {
                                    AudioTrackButton(
                                        tracks = audioTracks,
                                        selectedIndex = vm.audioTrackIndex.collectAsState().value,
                                        chosen = vm.audioTrackChosen.collectAsState().value,
                                        onSelect = { vm.setAudioTrack(it, vm.absMs(exo.currentPosition)) },
                                        expanded = audioMenuOpen,
                                        onExpandedChange = { audioMenuOpen = it },
                                    )
                                }
                                if (mode != "live" || catchup != null) SpeedButton(
                                    speed = speed,
                                    onSelect = { vm.setSpeed(it) },
                                    expanded = speedMenuOpen,
                                    onExpandedChange = { speedMenuOpen = it },
                                )
                                if (archiveSecs > 0L) androidx.compose.material3.TextButton(onClick = { rewindOpen = true }) {
                                    Text("Rewind", color = Color.White, fontSize = 14.sp)
                                }
                                if (catchup == null) QualityButton(
                                    quality = vm.quality.collectAsState().value,
                                    onSelect = { vm.setQuality(it, vm.absMs(exo.currentPosition)) },
                                    expanded = qualityMenuOpen,
                                    onExpandedChange = { qualityMenuOpen = it },
                                )
                            }
                            if (castAllowed && castHub.available) com.khouch.phone.cast.CastButton(modifier = Modifier.size(48.dp))
                        }
                    }
                }
                val rewindNote = vm.rewindNote.collectAsState().value
                if (!isPip && !casting && (catchup != null || rewindNote != null)) {
                    Row(
                        modifier = Modifier.align(Alignment.TopCenter).windowInsetsPadding(safe).padding(top = 72.dp)
                            .background(Color(0xCC000000), RoundedCornerShape(12.dp))
                            .padding(horizontal = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(rewindNote ?: "Behind live", color = Color.White, fontSize = 13.sp, modifier = Modifier.padding(vertical = 6.dp))
                        if (catchup != null) androidx.compose.material3.TextButton(onClick = { vm.goLive() }) { Text("Go live") }
                    }
                }
                if (rewindOpen && !isPip && !casting) RewindSheet(
                    archiveSecs = archiveSecs,
                    behindLive = catchup != null,
                    positionSec = { watchedSec() },
                    programmes = { vm.programmes() },
                    onJump = { rewindSeek(watchedSec() + it) },
                    onSeek = { rewindSeek(it); rewindOpen = false },
                    onReplay = { vm.rewindTo(it); rewindOpen = false },
                    onGoLive = {
                        if (catchup != null) vm.goLive() else exo.seekToDefaultPosition()
                        rewindOpen = false
                    },
                    onDismiss = { rewindOpen = false },
                )
                subtitleText?.let { t ->
                    SubtitleOverlay(
                        text = t,
                        sizeMult = SUBTITLE_SIZES[subtitleSizeIdx.coerceIn(0, SUBTITLE_SIZES.size - 1)].second,
                        liftForControls = controlsVisible,
                        isPip = isPip,
                    )
                }
                if (!isPip) {
                    seekFeedback?.let { fb ->
                        SeekFeedbackView(
                            fb,
                            Modifier
                                .align(if (fb.direction < 0) Alignment.CenterStart else Alignment.CenterEnd)
                                .fillMaxWidth(0.35f),
                        )
                    }
                    hud?.let { h ->
                        GestureHudView(
                            h,
                            Modifier.align(if (h.kind == HudKind.BRIGHTNESS) Alignment.CenterStart else Alignment.CenterEnd)
                                .windowInsetsPadding(safe)
                                .padding(horizontal = 32.dp),
                        )
                    }
                    val saved = savedResume
                    if (resumeChipVisible && saved != null) {
                        Row(
                            modifier = Modifier
                                .align(Alignment.BottomStart)
                                .windowInsetsPadding(safe)
                                .padding(start = 16.dp, bottom = 96.dp)
                                .background(Color(0xE6111114), RoundedCornerShape(12.dp))
                                .padding(start = 14.dp, top = 4.dp, bottom = 4.dp, end = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text("Resumed at ${formatClock(saved)}", color = Color.White, fontSize = 14.sp)
                            androidx.compose.material3.TextButton(onClick = {
                                resumeChipVisible = false
                                seekPlayer.seekTo(0L)
                            }) { Text("Start over") }
                        }
                    }
                }
                val recoveryNote = vm.recoveryNote.collectAsState().value
                if (recoveryNote != null && !isPip) {
                    Text(
                        recoveryNote,
                        color = Color.White,
                        fontSize = 14.sp,
                        modifier = Modifier
                            .align(Alignment.Center)
                            .padding(top = 72.dp)
                            .background(Color(0x99000000), RoundedCornerShape(8.dp))
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                    )
                }
                if (buffering || recoveryNote != null) {
                    CircularProgressIndicator(
                        modifier = Modifier.align(Alignment.Center),
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                // "Up Next" card — tap to skip to the next episode. Placed
                // bottom-end and lifted above PlayerView's native control
                // bar so it doesn't overlap the scrubber. Hidden in PiP
                // (no room) and outside the last ~20s of a series episode.
                val sk = skip
                val countdownLeft = creditsPlayedMs?.let { com.khouch.core.playback.SkipLogic.countdownLeft(it) }
                val ne = nextEpState
                if (!isPip && countdownLeft != null && ne != null) {
                    CreditsCountdown(
                        label = ne.label,
                        secondsLeft = countdownLeft,
                        counting = vm.autoplay.next && !endedNoAuto,
                        onPlayNow = { creditsPlayedMs = null; manualNext(ne.id, ne.ext) },
                        onWatchCredits = { creditsDismissed = true; creditsPlayedMs = null },
                        modifier = Modifier.align(Alignment.BottomEnd).windowInsetsPadding(safe).padding(end = 16.dp, bottom = 88.dp),
                    )
                } else if (!isPip && sk != null && sk.kind != com.khouch.core.playback.SkipKind.CREDITS) {
                    SkipButton(
                        label = sk.label,
                        onClick = { sk.targetSec?.let { seekPlayer.seekTo((it * 1000).toLong()) } },
                        modifier = Modifier.align(Alignment.BottomEnd).windowInsetsPadding(safe).padding(end = 16.dp, bottom = 88.dp),
                    )
                }
                if (!isPip && showNextCard && countdownLeft == null && ne != null) {
                    val remainingSec = ((remainingMs ?: 0L) / 1000L).coerceAtLeast(0L)
                    Column(
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .windowInsetsPadding(safe)
                            .padding(end = 16.dp, bottom = 88.dp)
                            .background(
                                Color(0xE6111114),
                                shape = RoundedCornerShape(12.dp),
                            )
                            .clickable { manualNext(ne.id, ne.ext) }
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                    ) {
                        Text(
                            if (vm.autoplay.next && !endedNoAuto) "UP NEXT · in ${remainingSec}s" else "UP NEXT",
                            color = Color.White.copy(alpha = 0.7f),
                            fontSize = 12.sp,
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            "▸ ${ne.label}",
                            color = Color.White,
                            fontSize = 16.sp,
                        )
                    }
                }
                // The native scrubber / position / duration text read the
                // player's getters, which AbsolutePlayer (the wrapper handed
                // to PlayerView) reports in absolute movie time; no view
                // poking needed.
                val pv = playerViewRef.value
                LaunchedEffect(pv) {
                    val view = pv ?: return@LaunchedEffect
                    while (true) {
                        controlsVisible = view.isControllerFullyVisible
                        kotlinx.coroutines.delay(500L)
                    }
                }
                // Scrub listener on the native time bar (absolute ms via AbsolutePlayer).
                DisposableEffect(pv) {
                    val view = pv
                    val bar = view?.findViewById<androidx.media3.ui.DefaultTimeBar>(androidx.media3.ui.R.id.exo_progress)
                    val l = object : androidx.media3.ui.TimeBar.OnScrubListener {
                        override fun onScrubStart(timeBar: androidx.media3.ui.TimeBar, position: Long) {
                            val v = view ?: return
                            val a = IntArray(2); val b = IntArray(2)
                            bar?.getLocationInWindow(a); v.getLocationInWindow(b)
                            barGeom = floatArrayOf((a[0] - b[0]).toFloat(), (bar?.width ?: 0).toFloat(), (a[1] - b[1]).toFloat())
                            scrubFrame = null
                            scrubMs = position
                        }
                        override fun onScrubMove(timeBar: androidx.media3.ui.TimeBar, position: Long) { scrubMs = position }
                        override fun onScrubStop(timeBar: androidx.media3.ui.TimeBar, position: Long, canceled: Boolean) { scrubMs = null }
                    }
                    bar?.addListener(l)
                    onDispose { bar?.removeListener(l); scrubMs = null }
                }
                val frame = scrubFrame
                val sMs = scrubMs
                if (!isPip && frame != null && sMs != null && pv != null) {
                    val durMs = seekPlayer.duration.takeIf { it != C.TIME_UNSET && it > 0 } ?: 0L
                    TrickplayPreview(
                        frame = frame,
                        timeLabel = formatClock(sMs),
                        fraction = if (durMs > 0) sMs.toFloat() / durMs else 0f,
                        barLeft = barGeom[0], barWidth = barGeom[1], barTop = barGeom[2],
                        containerWidth = pv.width.toFloat(),
                    )
                }
                // Reserve the PlayerView's bottom band from Android's gesture
                // nav (in landscape fullscreen the bottom-edge zone still
                // belongs to the system, so the scrubber feels dead). Keyed
                // on density/font scale so a config change (no recreation any
                // more) recomputes the band.
                val cfg = LocalConfiguration.current
                LaunchedEffect(pv, cfg.densityDpi, cfg.fontScale) {
                    val view = pv ?: return@LaunchedEffect
                    if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.Q) return@LaunchedEffect
                    val bandPx = (160 * view.resources.displayMetrics.density).toInt()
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
                        kotlinx.coroutines.awaitCancellation()
                    } finally {
                        view.removeOnLayoutChangeListener(layoutListener)
                    }
                }
            }
        }
        if (mode == "live" && onSwitchChannel != null) {
            RescueUndoToast(vm, onUndo = { originalId ->
                exo.stop()
                exo.clearMediaItems()
                onSwitchChannel(originalId)
            }, modifier = Modifier.align(Alignment.TopCenter).windowInsetsPadding(playerSafeInsets).padding(top = 56.dp))
        }
        if (episodesSheetOpen) {
            EpisodesSheet(
                episodes = panelEpisodes,
                playingId = vm.streamId,
                onPick = { e ->
                    episodesSheetOpen = false
                    // A watched pick starts over (its saved position is at the end).
                    if (e.id != vm.streamId) manualEpisode(e.id.toInt(), e.ext, e.watched)
                },
                onDismiss = { episodesSheetOpen = false },
            )
        }
        if (stillWatching) {
            StillWatchingPrompt(
                title = title,
                onContinue = {
                    com.khouch.core.playback.StillWatching.onUserInteraction()
                    stillWatching = false
                },
                onBack = onBack,
            )
        }
    }
}

// Quality picker. An icon button overlaid on the player (matching the
// cast button's chrome) that opens a dropdown of Auto / 480p / 720p /
// 1080p, highlighting the active value. Mirrors the web client's
// quality menu. A non-auto pick forces the server transcoder at that
// resolution; Auto plays panel-direct with the codec/error fallback.
@Composable
private fun QualityButton(
    quality: Quality,
    onSelect: (Quality) -> Unit,
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
) {
    // expanded is hoisted so the parent Row can stay visible past the
    // native controller's auto-hide while this menu is open — but that
    // means this composable can be REMOVED from composition (entering
    // PiP, a cast session starting) without ever calling
    // onExpandedChange(false) itself. Without this reset the flag gets
    // stuck true: the parent Row never fades again, and if this button
    // remounts later (exiting PiP) its menu pops open with no tap.
    DisposableEffect(Unit) { onDispose { onExpandedChange(false) } }
    Box {
        IconButton(onClick = { onExpandedChange(true) }, modifier = Modifier.size(48.dp)) {
            Icon(
                imageVector = Icons.Filled.HighQuality,
                contentDescription = "Quality (${quality.label})",
                tint = if (quality == Quality.AUTO) Color.White
                       else MaterialTheme.colorScheme.primary,
            )
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { onExpandedChange(false) }) {
            KeepImmersive()
            Quality.entries.forEach { q ->
                DropdownMenuItem(
                    text = { Text(q.label) },
                    onClick = { onExpandedChange(false); onSelect(q) },
                    trailingIcon = {
                        if (q == quality) {
                            Icon(Icons.Filled.Check, contentDescription = "Selected")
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
    chosen: Boolean,
    onSelect: (Int) -> Unit,
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
) {
    // See the identical comment in QualityButton — this composable can
    // be removed from composition (PiP, casting, or the track list
    // dropping to <=1) without calling onExpandedChange(false) itself.
    DisposableEffect(Unit) { onDispose { onExpandedChange(false) } }
    Box {
        IconButton(onClick = { onExpandedChange(true) }, modifier = Modifier.size(48.dp)) {
            Icon(
                imageVector = Icons.Filled.GraphicEq,
                contentDescription = "Audio track",
                // Accent only for the user's own pick; the server's default
                // (often not track 0 now) stays white.
                tint = if (!chosen) Color.White
                       else MaterialTheme.colorScheme.primary,
            )
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { onExpandedChange(false) }) {
            KeepImmersive()
            tracks.forEach { track ->
                DropdownMenuItem(
                    text = { Text(audioTrackLabel(track)) },
                    onClick = { onExpandedChange(false); onSelect(track.index) },
                    trailingIcon = {
                        if (track.index == selectedIndex) {
                            Icon(Icons.Filled.Check, contentDescription = "Selected")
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

private fun formatClock(ms: Long): String {
    val total = ms / 1000
    val h = total / 3600
    val m = (total % 3600) / 60
    val sec = total % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, sec) else "%d:%02d".format(m, sec)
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

@Composable
private fun SkipButton(label: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    OutlinedButton(
        onClick = onClick,
        modifier = modifier.height(48.dp),
        border = androidx.compose.foundation.BorderStroke(1.5.dp, Color.White),
        colors = androidx.compose.material3.ButtonDefaults.outlinedButtonColors(
            containerColor = Color(0xCC111114),
            contentColor = Color.White,
        ),
        shape = RoundedCornerShape(6.dp),
    ) {
        Text(label, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
    }
}

// Credits started on a series with a next episode: counts down, then plays it.
@Composable
private fun CreditsCountdown(
    label: String,
    secondsLeft: Int,
    // false = autoplay off: an Up Next card that never plays on its own.
    counting: Boolean,
    onPlayNow: () -> Unit,
    onWatchCredits: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier
            .background(Color(0xE6111114), RoundedCornerShape(12.dp))
            .padding(horizontal = 14.dp, vertical = 10.dp),
        horizontalAlignment = Alignment.End,
    ) {
        Text(if (counting) "Next episode in ${secondsLeft}s" else "Up next", color = Color.White.copy(alpha = 0.75f), fontSize = 12.sp)
        Spacer(Modifier.height(2.dp))
        Text(label, color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            androidx.compose.material3.TextButton(onClick = onWatchCredits) {
                Text("Watch credits", color = Color.White)
            }
            Button(
                onClick = onPlayNow,
                colors = androidx.compose.material3.ButtonDefaults.buttonColors(
                    containerColor = Color.White,
                    contentColor = Color(0xFF0D1124),
                ),
            ) {
                Text("Play now", fontWeight = FontWeight.Bold)
            }
        }
        if (counting) Spacer(Modifier.height(6.dp))
        if (counting) androidx.compose.material3.LinearProgressIndicator(
            progress = { 1f - secondsLeft / com.khouch.core.playback.SkipLogic.CREDITS_COUNTDOWN_SEC.toFloat() },
            modifier = Modifier.width(180.dp),
            color = Color.White,
            trackColor = Color(0x55FFFFFF),
        )
    }
}

// Frame preview above the seek bar while scrubbing (positions in PlayerView px).
@Composable
private fun TrickplayPreview(
    frame: androidx.compose.ui.graphics.ImageBitmap,
    timeLabel: String,
    fraction: Float,
    barLeft: Float,
    barWidth: Float,
    barTop: Float,
    containerWidth: Float,
) {
    val density = androidx.compose.ui.platform.LocalDensity.current
    val wDp = 168.dp
    val hDp = wDp * (frame.height.toFloat() / frame.width.coerceAtLeast(1))
    val wPx = with(density) { wDp.toPx() }
    val totalHPx = with(density) { (hDp + 28.dp).toPx() }
    val left = com.khouch.core.playback.Trickplay.previewLeft(fraction, barLeft, barWidth, wPx, containerWidth)
    val top = (barTop - totalHPx).coerceAtLeast(0f)
    Column(
        Modifier.offset { androidx.compose.ui.unit.IntOffset(left.toInt(), top.toInt()) }.width(wDp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        androidx.compose.foundation.Image(
            bitmap = frame,
            contentDescription = null,
            contentScale = androidx.compose.ui.layout.ContentScale.Crop,
            modifier = Modifier
                .width(wDp)
                .height(hDp)
                .clip(RoundedCornerShape(6.dp))
                .background(Color.Black),
        )
        Text(
            timeLabel,
            color = Color.White,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier
                .padding(top = 4.dp)
                .background(Color(0xB3000000), RoundedCornerShape(4.dp))
                .padding(horizontal = 6.dp, vertical = 2.dp),
        )
    }
}

@Composable
private fun StillWatchingPrompt(title: String, onContinue: () -> Unit, onBack: () -> Unit) {
    Box(
        Modifier
            .fillMaxSize()
            .background(Color(0xE6000000))
            .clickable(onClick = onContinue),
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(32.dp)) {
            Text("Are you still watching?", color = Color.White, fontSize = 24.sp, fontWeight = FontWeight.Bold)
            if (title.isNotBlank()) {
                Spacer(Modifier.height(6.dp))
                Text(
                    title, color = Color.White.copy(alpha = 0.75f), fontSize = 16.sp,
                    maxLines = 2, overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.height(24.dp))
            Button(
                onClick = onContinue,
                colors = androidx.compose.material3.ButtonDefaults.buttonColors(
                    containerColor = Color.White,
                    contentColor = Color(0xFF0D1124),
                ),
                modifier = Modifier.width(240.dp).height(48.dp),
            ) { Text("Continue watching", fontSize = 16.sp, fontWeight = FontWeight.Bold) }
            Spacer(Modifier.height(10.dp))
            OutlinedButton(
                onClick = onBack,
                border = androidx.compose.foundation.BorderStroke(1.dp, Color(0xCCFFFFFF)),
                colors = androidx.compose.material3.ButtonDefaults.outlinedButtonColors(contentColor = Color.White),
                modifier = Modifier.width(240.dp).height(48.dp),
            ) { Text("Back", fontSize = 16.sp) }
        }
    }
}

// "Switched to <copy>" after an automatic live rescue, with a 10 s undo.
@Composable
private fun RescueUndoToast(vm: PlayerViewModel, onUndo: (Long) -> Unit, modifier: Modifier = Modifier) {
    var undo by remember { mutableStateOf(vm.pendingUndo()) }
    val u = undo ?: return
    LaunchedEffect(u) {
        kotlinx.coroutines.delay((u.expiresAt - android.os.SystemClock.elapsedRealtime()).coerceAtLeast(0L))
        undo = null
    }
    Row(
        modifier = modifier
            .background(Color(0xE6111114), RoundedCornerShape(12.dp))
            .padding(start = 14.dp, top = 4.dp, bottom = 4.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            "Switched to ${u.altName.trimEnd('.')}",
            color = Color.White,
            fontSize = 14.sp,
            maxLines = 1,
            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false),
        )
        androidx.compose.material3.TextButton(onClick = {
            undo = null
            vm.undoRescue()?.let(onUndo)
        }) { Text("OK to undo") }
    }
}
