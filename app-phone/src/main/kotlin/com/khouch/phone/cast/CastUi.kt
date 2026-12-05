package com.khouch.phone.cast

import com.khouch.fonts.tabular
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Audiotrack
import androidx.compose.material.icons.filled.Cast
import androidx.compose.material.icons.filled.CastConnected
import androidx.compose.material.icons.filled.Forward10
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Replay10
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import coil3.compose.AsyncImage
import com.khouch.core.data.model.AudioTrack
import com.khouch.core.data.prefs.UserPrefs
import com.khouch.core.data.repo.KhouchRepository
import com.khouch.core.playback.CastConn
import com.khouch.core.playback.CastHubState
import com.khouch.core.playback.CastItem
import com.khouch.core.playback.CastPhase
import com.khouch.core.playback.CastRouting
import kotlinx.coroutines.launch
import org.koin.compose.koinInject

/**
 * Google Cast picker (the standard MediaRouteButton). Shown whenever Play
 * Services is present, the profile is not a kids profile and the configured
 * server is reachable from a Chromecast, even before any device is found:
 * the SDK only scans actively while a button is registered, and tapping it
 * opens the chooser, which scans (alwaysVisible). The one builder for every
 * Cast button (home, category, detail, player, cast controller).
 *
 * MediaRouteButton's constructor computes icon contrast against the theme's
 * colorPrimary; it is wrapped in Theme.KhouchMediaRoute so that math never
 * runs against a translucent / zero primary (a past crash). The whole
 * construction is guarded: without Play Services setUpMediaRouteButton
 * throws, which must never crash the screen.
 */
@Composable
fun CastButton(modifier: Modifier = Modifier) {
    val hub: CastHub = koinInject()
    if (!hub.available) return
    val repo: KhouchRepository = koinInject()
    val prefs: UserPrefs = koinInject()
    val profile by repo.profile.collectAsState()
    val server by prefs.serverUrl.collectAsState(initial = "")
    val p = profile ?: return
    if (!CastRouting.buttonVisible(hub.available, p.kidsBirthYear, server)) return
    AndroidView(
        modifier = modifier.size(48.dp),
        factory = { ctx ->
            runCatching {
                val themed = android.view.ContextThemeWrapper(ctx, com.khouch.phone.R.style.Theme_KhouchMediaRoute)
                androidx.mediarouter.app.MediaRouteButton(themed).also { btn ->
                    // Visible (and tappable) with no route discovered yet.
                    btn.setAlwaysVisible(true)
                    runCatching {
                        com.google.android.gms.cast.framework.CastButtonFactory
                            .setUpMediaRouteButton(ctx.applicationContext, btn)
                    }
                }
            }.getOrElse { android.view.View(ctx) }
        },
    )
}

/** True while this profile has something on the receiver for the controllers to show. */
fun CastHubState.showsController(profileId: String?): Boolean =
    com.khouch.core.playback.CastSessionModel.showsController(this, profileId)

/**
 * Persistent "casting to <device>" bar (Compose equivalent of the Cast SDK's
 * MiniControllerFragment). Tap opens the expanded controller.
 */
@Composable
fun CastMiniController(onOpen: () -> Unit, modifier: Modifier = Modifier) {
    val hub: CastHub = koinInject()
    val repo: KhouchRepository = koinInject()
    val st by hub.state.collectAsState()
    val profile by repo.profile.collectAsState()
    val item = st.item ?: return
    if (!st.showsController(profile?.id)) return
    Surface(color = MaterialTheme.colorScheme.surface, tonalElevation = 3.dp, modifier = modifier.fillMaxWidth()) {
        Column(Modifier.navigationBarsPadding()) {
            val dur = item.durationMs
            if (dur > 0L) {
                LinearProgressIndicator(
                    progress = { (st.positionAbsMs.toFloat() / dur).coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth().height(2.dp),
                    color = MaterialTheme.colorScheme.primary,
                    trackColor = Color.Transparent,
                )
            }
            Row(
                Modifier.fillMaxWidth().clickable(onClick = onOpen).padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Poster(item.poster, Modifier.width(36.dp).aspectRatio(2f / 3f))
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        item.title.ifBlank { "Casting" },
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        statusLine(st),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                }
                PlayPauseIcon(st, onToggle = { hub.togglePlay() }, size = 40)
            }
        }
    }
}

private fun deviceLabel(st: CastHubState): String = st.device?.takeIf { it.isNotBlank() } ?: "Chromecast"

private fun statusLine(st: CastHubState): String {
    st.message?.let { return it }
    val dev = deviceLabel(st)
    return when (st.phase) {
        CastPhase.LOADING -> "Starting on $dev..."
        CastPhase.BUFFERING -> "Buffering on $dev"
        CastPhase.PAUSED -> "Paused on $dev"
        CastPhase.ENDED -> "Finished on $dev"
        CastPhase.ERROR -> "Cast playback failed"
        else -> "Casting to $dev"
    }
}

@Composable
private fun PlayPauseIcon(st: CastHubState, onToggle: () -> Unit, size: Int) {
    when (st.phase) {
        CastPhase.LOADING, CastPhase.BUFFERING ->
            Box(Modifier.size(size.dp), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(Modifier.size((size * 0.6f).dp), strokeWidth = 2.dp)
            }
        CastPhase.PLAYING, CastPhase.PAUSED -> IconButton(onClick = onToggle, modifier = Modifier.size(size.dp)) {
            Icon(
                if (st.phase == CastPhase.PLAYING) Icons.Default.Pause else Icons.Default.PlayArrow,
                contentDescription = if (st.phase == CastPhase.PLAYING) "Pause" else "Play",
                tint = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.size((size * 0.75f).dp),
            )
        }
        else -> Spacer(Modifier.size(size.dp))
    }
}

@Composable
private fun Poster(url: String?, modifier: Modifier) {
    Box(modifier.clip(RoundedCornerShape(4.dp)).background(Color(0xFF242A48))) {
        if (!url.isNullOrBlank()) {
            AsyncImage(model = url, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        }
    }
}

/**
 * Full-screen cast controller: artwork, "Casting to <device>", absolute-time
 * scrubber, -10 / play-pause / +10, volume, audio track, stop casting.
 *
 * [starting] is true while the caller's load request is in flight (nothing on
 * the receiver yet); [startError] is that request's failure. [onPlayOnPhone]
 * (when non-null) offers local playback once the session is gone, or as an
 * explicit "play here instead" while connected.
 */
@Composable
fun CastExpandedScreen(
    onBack: () -> Unit,
    starting: Boolean = false,
    startError: String? = null,
    onPlayOnPhone: (() -> Unit)? = null,
) {
    val hub: CastHub = koinInject()
    val repo: KhouchRepository = koinInject()
    val st by hub.state.collectAsState()
    val profile by repo.profile.collectAsState()
    val scope = rememberCoroutineScope()
    BackHandler { onBack() }
    val item: CastItem? = st.item ?: st.lastItem
    val live = st.showsController(profile?.id)

    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        // Blurred-feel backdrop: the poster dimmed behind everything.
        if (!item?.poster.isNullOrBlank()) {
            AsyncImage(
                model = item?.poster, contentDescription = null, contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(), alpha = 0.18f,
            )
        }
        Column(
            Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().verticalScroll(rememberScrollState()),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Row(Modifier.fillMaxWidth().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = MaterialTheme.colorScheme.onBackground)
                }
                Spacer(Modifier.weight(1f))
                CastButton()
            }
            Spacer(Modifier.height(8.dp))
            Poster(item?.poster, Modifier.width(180.dp).aspectRatio(2f / 3f))
            Spacer(Modifier.height(16.dp))
            Text(
                item?.title?.takeIf { it.isNotBlank() } ?: "Chromecast",
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onBackground,
                maxLines = 2, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 24.dp),
            )
            Spacer(Modifier.height(6.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    if (st.connected) Icons.Default.CastConnected else Icons.Default.Cast,
                    contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    when {
                        startError != null -> startError
                        starting && st.item == null -> "Starting on ${deviceLabel(st)}..."
                        live -> statusLine(st)
                        st.connected -> st.message ?: "Connected to ${deviceLabel(st)}"
                        else -> st.message ?: "Not casting"
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.height(24.dp))

            if (live && st.item != null) {
                Controls(st, st.item!!, hub)
                Spacer(Modifier.height(24.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (onPlayOnPhone != null) {
                        OutlinedButton(onClick = {
                            scope.launch { hub.stopRemoteMedia(); onPlayOnPhone() }
                        }) { Text("Play on this phone") }
                    }
                    Button(onClick = { hub.stopCasting() }) { Text("Stop casting") }
                }
            } else if (starting && startError == null && st.connected) {
                CircularProgressIndicator()
            } else {
                // Session gone (or the request failed): clear next steps.
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (onPlayOnPhone != null) {
                        Button(onClick = onPlayOnPhone) { Text("Play on this phone") }
                    }
                    OutlinedButton(onClick = onBack) { Text("Back") }
                }
            }
        }
    }
}

@Composable
private fun Controls(st: CastHubState, item: CastItem, hub: CastHub) {
    val scope = rememberCoroutineScope()
    // Scrubber in absolute movie time; seeks on release only (one reload per drag).
    var dragging by remember { mutableStateOf<Float?>(null) }
    val dur = item.durationMs
    Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp)) {
        if (dur > 0L) {
            Slider(
                value = dragging ?: (st.positionAbsMs.toFloat() / dur).coerceIn(0f, 1f),
                onValueChange = { dragging = it },
                onValueChangeFinished = {
                    dragging?.let { f -> hub.seekTo((f * dur).toLong()) }
                    dragging = null
                },
            )
        }
        Row(Modifier.fillMaxWidth()) {
            val shown = dragging?.let { (it * dur).toLong() } ?: st.positionAbsMs
            Text(clock(shown), style = MaterialTheme.typography.labelMedium.tabular(), color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.weight(1f))
            if (dur > 0L) {
                Text(clock(dur), style = MaterialTheme.typography.labelMedium.tabular(), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
    Spacer(Modifier.height(12.dp))
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(24.dp)) {
        IconButton(onClick = { hub.seekBy(-10_000L) }, modifier = Modifier.size(56.dp)) {
            Icon(Icons.Default.Replay10, contentDescription = "Back 10 seconds", tint = MaterialTheme.colorScheme.onBackground, modifier = Modifier.size(36.dp))
        }
        Box(
            Modifier.size(72.dp).clip(RoundedCornerShape(36.dp)).background(MaterialTheme.colorScheme.primary),
            contentAlignment = Alignment.Center,
        ) {
            when (st.phase) {
                CastPhase.LOADING, CastPhase.BUFFERING ->
                    CircularProgressIndicator(Modifier.size(36.dp), color = MaterialTheme.colorScheme.onPrimary, strokeWidth = 3.dp)
                else -> IconButton(onClick = { hub.togglePlay() }, modifier = Modifier.fillMaxSize()) {
                    Icon(
                        if (st.phase == CastPhase.PLAYING) Icons.Default.Pause else Icons.Default.PlayArrow,
                        contentDescription = if (st.phase == CastPhase.PLAYING) "Pause" else "Play",
                        tint = MaterialTheme.colorScheme.onPrimary, modifier = Modifier.size(44.dp),
                    )
                }
            }
        }
        IconButton(onClick = { hub.seekBy(10_000L) }, modifier = Modifier.size(56.dp)) {
            Icon(Icons.Default.Forward10, contentDescription = "Forward 10 seconds", tint = MaterialTheme.colorScheme.onBackground, modifier = Modifier.size(36.dp))
        }
    }
    Spacer(Modifier.height(16.dp))
    // Receiver volume.
    var vol by remember { mutableStateOf<Float?>(null) }
    Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.Default.VolumeUp, contentDescription = "Volume", tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.width(8.dp))
        Slider(
            value = vol ?: st.volume.toFloat(),
            onValueChange = { vol = it; hub.setVolume(it.toDouble()) },
            onValueChangeFinished = { vol = null },
            modifier = Modifier.weight(1f),
        )
    }
    // Audio tracks (only when the title has more than one).
    var tracks by remember(item.streamId) { mutableStateOf<List<AudioTrack>>(emptyList()) }
    // Re-run per loaded URL (a re-anchor reload is a new transcode); while the
    // server hasn't named the track of a cold first play, ask twice more.
    LaunchedEffect(item.streamId, item.mode, item.url) {
        tracks = hub.audioTracks()
        repeat(2) {
            if (!hub.currentTrackPending) return@LaunchedEffect
            kotlinx.coroutines.delay(3_000L)
            tracks = hub.audioTracks()
        }
    }
    if (tracks.size > 1) {
        var open by remember { mutableStateOf(false) }
        Box {
            TextButton(onClick = { open = true }) {
                Icon(Icons.Default.Audiotrack, contentDescription = null)
                Spacer(Modifier.width(6.dp))
                val cur = tracks.firstOrNull { it.index == item.audioTrack }
                Text("Audio: " + (cur?.label ?: cur?.lang ?: "Track ${item.audioTrack + 1}"))
            }
            DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                tracks.forEach { t ->
                    DropdownMenuItem(
                        text = {
                            Text(
                                (t.label ?: t.lang ?: "Track ${t.index + 1}") + if (t.index == item.audioTrack) "  (current)" else "",
                                fontWeight = if (t.index == item.audioTrack) FontWeight.Bold else FontWeight.Normal,
                            )
                        },
                        onClick = { open = false; scope.launch { hub.setAudioTrack(t.index) } },
                    )
                }
            }
        }
    }
}

private fun clock(ms: Long): String {
    val total = (ms / 1000).coerceAtLeast(0)
    val h = total / 3600
    val m = (total % 3600) / 60
    val s = total % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
}
