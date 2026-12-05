package com.khouch.phone.nav

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import com.khouch.core.data.repo.KhouchRepository
import com.khouch.core.playback.CastRouting
import com.khouch.core.playback.PlayRoute
import com.khouch.phone.cast.CastExpandedScreen
import com.khouch.phone.cast.CastHub
import com.khouch.phone.ui.player.ImmersivePlayer
import com.khouch.phone.ui.player.PlayerScreen
import kotlinx.coroutines.launch
import org.koin.compose.koinInject

private const val DECIDING = 0
private const val CAST = 1
private const val LOCAL = 2

/**
 * The Play destination. Decides once per entry where the title plays:
 *  - a Cast session is connected and the title may be cast: load it straight
 *    on the receiver (no local ExoPlayer, no second provider stream) and show
 *    the expanded cast controller;
 *  - otherwise the local player. If the receiver is still playing one of our
 *    titles (e.g. a live channel was picked while a movie casts), that stream
 *    is stopped first: the provider allows one connection.
 * A session that connects during local playback hands off to the receiver
 * (PlayerScreen.onCastHandoff) and this entry flips to the cast controller.
 */
@Composable
fun PlayerRoute(
    mode: String,
    streamId: Long,
    ext: String,
    parentId: Int,
    fromStart: Boolean,
    forceLocal: Boolean,
    onBack: () -> Unit,
    onAutoNext: ((nextId: Int, ext: String, fromStart: Boolean) -> Unit)?,
    // "Play on this phone" when the receiver has moved on to another title
    // (e.g. auto-next episode): open that title locally instead.
    onPlayOtherLocally: (com.khouch.core.playback.CastItem) -> Unit,
    onSwitchChannel: ((newId: Long) -> Unit)? = null,
    // Live replay from the guide (epoch seconds); always plays on the phone.
    startAtSec: Long = 0L,
    // Continue-here: the exact spot the other device stopped at (-1 = none).
    startAtMs: Long = -1L,
) {
    val hub: CastHub = koinInject()
    val repo: KhouchRepository = koinInject()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var decision by rememberSaveable { mutableStateOf(if (forceLocal) LOCAL else DECIDING) }
    // The load request completed for this entry (do not re-send on recreation).
    // Set only once hub.cast() returns, so a process death mid-request re-sends
    // it; CastHub drops a duplicate while one is in flight.
    var castRequested by rememberSaveable { mutableStateOf(false) }
    var castError by rememberSaveable { mutableStateOf<String?>(null) }
    var handoffAbs by rememberSaveable { mutableStateOf(startAtMs) }
    var handoffAudio by rememberSaveable { mutableStateOf(-1) }
    // afterCast: the provider slot may still be held by a receiver (resolve with
    // the post-cast retry). castHandoff: this title itself came back from the
    // receiver, so its position (not fromStart) decides where it starts. A
    // remote stopped for a different title is afterCast but not a hand-off.
    var afterCast by rememberSaveable { mutableStateOf(forceLocal) }
    var castHandoff by rememberSaveable { mutableStateOf(forceLocal) }

    // Held from DECIDING on, so the player count never drops to zero between
    // episodes (with animations off the old player can leave first), which
    // would release the fullscreen button's landscape lock.
    if (decision != CAST) ImmersivePlayer()

    when (decision) {
        DECIDING -> {
            LaunchedEffect(Unit) {
                // A replay can't be cast: stop the receiver and play here.
                val route = hub.route(mode).let { if (startAtSec > 0L && it == PlayRoute.CAST) PlayRoute.LOCAL_STOP_REMOTE else it }
                if (route != PlayRoute.CAST && hub.state.value.connected) {
                    val reason = CastRouting.localReason(mode, repo.profile.value?.kidsBirthYear)
                    Toast.makeText(context, reason, Toast.LENGTH_SHORT).show()
                }
                if (route == PlayRoute.LOCAL_STOP_REMOTE) {
                    hub.stopRemoteMedia()
                    afterCast = true
                }
                decision = if (route == PlayRoute.CAST) CAST else LOCAL
            }
            Box(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }
        }
        CAST -> {
            LaunchedEffect(Unit) {
                com.khouch.core.playback.StillWatching.cancelPendingAutoStart()
                if (castRequested) return@LaunchedEffect
                val onReceiver = hub.state.value.item
                if (onReceiver != null && onReceiver.mode == mode && onReceiver.streamId == streamId) {
                    castRequested = true
                    return@LaunchedEffect
                }
                val result = hub.cast(
                    CastHub.Request(
                        mode = mode, streamId = streamId, ext = ext, parentId = parentId,
                        fromStart = fromStart,
                        startAbsMs = handoffAbs.takeIf { it >= 0L },
                        // -1 = no explicit choice (server default); 0 is an explicit pick.
                        audioTrack = handoffAudio.takeIf { it >= 0 },
                    ),
                )
                // A duplicate of a request still in flight (screen recreated):
                // that request owns the outcome; this entry is not "requested".
                if (result == hub.ALREADY_IN_FLIGHT) return@LaunchedEffect
                castError = result
                castRequested = true
            }
            CastExpandedScreen(
                onBack = onBack,
                starting = !castRequested && castError == null,
                startError = castError,
                onPlayOnPhone = {
                    scope.launch {
                        val st = hub.state.value
                        val current = st.item ?: st.lastItem
                        if (current != null && (current.mode != mode || current.streamId != streamId)) {
                            hub.releaseServerStream(current.mode, current.streamId)
                            onPlayOtherLocally(current)
                            return@launch
                        }
                        // The receiver's transcoder may still hold the provider slot.
                        hub.releaseServerStream(mode, streamId)
                        afterCast = true
                        castHandoff = true
                        decision = LOCAL
                    }
                },
            )
        }
        else -> PlayerScreen(
            mode = mode,
            streamId = streamId,
            ext = ext,
            parentId = parentId,
            fromStart = fromStart && !castHandoff,
            onBack = onBack,
            startAtMs = startAtMs,
            onAutoNext = onAutoNext,
            afterCast = afterCast,
            onSwitchChannel = onSwitchChannel,
            startAtSec = startAtSec,
            onCastHandoff = { startAbs, audioTrack ->
                handoffAbs = startAbs ?: -1L
                handoffAudio = audioTrack ?: -1
                castRequested = false
                castError = null
                decision = CAST
            },
        )
    }
}
