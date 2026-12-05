package com.khouch.phone.remote

import com.khouch.phone.ui.player.KeepImmersive
import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.khouch.core.data.repo.KhouchRepository
import com.khouch.core.remote.Handoff
import com.khouch.core.remote.HandoffTaken
import com.khouch.core.remote.RemoteDevice
import com.khouch.core.remote.RemotePlayRequest
import com.khouch.core.remote.RemotePlayResult
import com.khouch.core.remote.RemoteTitle
import com.khouch.phone.cast.CastHub
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.koin.compose.koinInject

private const val NO_TV = "No TV is available. Open Khouch on a TV signed in to this account."

@Composable
fun PlayOnTvIcon(modifier: Modifier = Modifier, tint: androidx.compose.ui.graphics.Color = androidx.compose.material3.LocalContentColor.current) {
    Icon(painterResource(com.khouch.fonts.R.drawable.khouch_play_on_tv), contentDescription = "Play on TV", modifier = modifier, tint = tint)
}

@Composable
fun PlayOnTvButton(title: () -> RemoteTitle, modifier: Modifier = Modifier) {
    val remote: PhoneRemote = koinInject()
    OutlinedButton(onClick = { remote.playOnTv(title()) }, modifier = modifier.fillMaxWidth().heightIn(min = 48.dp)) {
        Icon(painterResource(com.khouch.fonts.R.drawable.khouch_play_on_tv), null, Modifier.size(22.dp))
        Spacer(Modifier.width(8.dp))
        Text("Play on TV")
    }
}

/** The TV picker, and the "replace what's playing?" question. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlayOnTvHost(onStarted: (String) -> Unit) {
    val remote: PhoneRemote = koinInject()
    val repo: KhouchRepository = koinInject()
    val hub: CastHub = koinInject()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val request by remote.request.collectAsState()
    val title = request ?: return

    var devices by remember(title) { mutableStateOf<List<RemoteDevice>?>(null) }
    var unreachable by remember(title) { mutableStateOf(false) }
    var sending by remember(title) { mutableStateOf(false) }
    // The question being asked: ending our own cast, or replacing what's playing.
    var confirm by remember(title) { mutableStateOf<Triple<RemoteDevice, String, Boolean>?>(null) }

    LaunchedEffect(title) {
        while (true) {
            runCatching { repo.remoteDevices() }
                .onSuccess { devices = it; unreachable = false }
                .onFailure { unreachable = true }
            delay(3_000)
        }
    }

    fun send(device: RemoteDevice, replace: Boolean, endCast: Boolean = false) {
        if (sending) return
        // Our own cast is ended only once the user has agreed to it.
        if (!endCast && hub.state.value.connected && hub.state.value.item != null) {
            confirm = Triple(device, "This phone is casting, and casting will stop.", true)
            return
        }
        sending = true
        scope.launch {
            // One provider connection: a cast of ours ends before the TV starts.
            if (endCast && hub.state.value.connected) hub.stopRemoteMedia()
            val result = repo.remotePlay(
                RemotePlayRequest(device.deviceId, title.mode, title.id, title.ext, title.seriesId, title.fromStart, replace),
            )
            sending = false
            when (result) {
                is RemotePlayResult.Started -> {
                    remote.controlling.value = ControlledTv(device.deviceId, device.name, title)
                    remote.request.value = null
                    onStarted(device.deviceId)
                }
                is RemotePlayResult.Busy -> confirm = Triple(device, result.message, false)
                is RemotePlayResult.Failed -> Toast.makeText(context, result.message, Toast.LENGTH_LONG).show()
            }
        }
    }

    ModalBottomSheet(onDismissRequest = { remote.request.value = null }) {
        KeepImmersive()
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 24.dp)) {
            Text("Play on TV", style = MaterialTheme.typography.titleLarge)
            if (title.title.isNotBlank()) {
                Text(title.title, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Spacer(Modifier.height(12.dp))
            val list = devices
            when {
                list == null && unreachable -> Text("Couldn't reach the server.")
                list == null -> CircularProgressIndicator()
                list.isEmpty() -> Text(NO_TV)
                else -> list.forEach { d ->
                    Row(
                        Modifier.fillMaxWidth().clickable(enabled = !sending) { send(d, false) }.padding(vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        PlayOnTvIcon(Modifier.size(26.dp))
                        Spacer(Modifier.width(14.dp))
                        Column(Modifier.weight(1f)) {
                            Text(d.name, fontWeight = FontWeight.SemiBold)
                            d.playing?.let {
                                Text(
                                    "Playing ${it.title.ifBlank { "something" }}", fontSize = 13.sp, maxLines = 1,
                                    overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        if (d.playing != null) {
                            TextButton(onClick = {
                                remote.controlling.value = ControlledTv(d.deviceId, d.name)
                                remote.request.value = null
                                onStarted(d.deviceId)
                            }) { Text("Remote") }
                        }
                    }
                }
            }
        }
    }

    confirm?.let { (device, message, castQuestion) ->
        AlertDialog(
            onDismissRequest = { confirm = null },
            title = { Text(if (castQuestion) "Stop casting?" else "Replace what's playing?") },
            text = { Text("$message Play on ${device.name}?") },
            confirmButton = {
                KeepImmersive()
                TextButton(onClick = {
                    confirm = null
                    // Agreeing to end our cast is not agreeing to replace someone else.
                    send(device, replace = !castQuestion, endCast = true)
                }) { Text(if (castQuestion) "Stop casting" else "Replace") }
            },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text("Cancel") } },
        )
    }
}

private fun clock(ms: Long): String {
    val s = (ms / 1000).coerceAtLeast(0)
    return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
}

/** Now playing on the TV, driven from the phone. The phone opens no stream. */
@Composable
fun RemoteControlScreen(deviceId: String, onBack: () -> Unit) {
    val remote: PhoneRemote = koinInject()
    val repo: KhouchRepository = koinInject()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val controlled by remote.controlling.collectAsState()
    var device by remember { mutableStateOf<RemoteDevice?>(null) }
    var loaded by remember { mutableStateOf(false) }
    var starting by remember { mutableStateOf(controlled?.wanted != null) }
    var drag by remember { mutableStateOf<Float?>(null) }
    var refresh by remember { mutableStateOf(0) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle

    LaunchedEffect(deviceId, refresh) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                runCatching { repo.remoteDevices() }.onSuccess { list ->
                    device = list.firstOrNull { it.deviceId == deviceId }
                    loaded = true
                    if (device?.playing?.id == controlled?.wanted?.id) starting = false
                }
                delay(1_000)
            }
        }
    }
    LaunchedEffect(Unit) { delay(20_000); starting = false }

    fun send(type: String, positionMs: Long? = null, deltaMs: Long? = null) {
        scope.launch {
            if (!repo.remoteCommand(deviceId, type, positionMs, deltaMs)) {
                Toast.makeText(context, "The TV didn't take that", Toast.LENGTH_SHORT).show()
            }
            delay(300)
            refresh++
        }
    }

    Surface(Modifier.fillMaxSize()) {
        Column(
            Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().verticalScroll(rememberScrollState()),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
                Text(device?.name ?: controlled?.name ?: "TV", style = MaterialTheme.typography.titleLarge)
            }
            Spacer(Modifier.height(32.dp))
            PlayOnTvIcon(Modifier.size(96.dp))
            Spacer(Modifier.height(24.dp))
            val p = device?.playing
            val message = when {
                !loaded -> "Connecting..."
                device == null -> "${controlled?.name ?: "That TV"} is no longer available."
                starting -> "Starting on ${device?.name}..."
                p == null -> "Nothing is playing on ${device?.name}."
                else -> null
            }
            if (message != null || p == null) {
                Text(message.orEmpty(), textAlign = TextAlign.Center, modifier = Modifier.padding(horizontal = 24.dp))
                return@Column
            }
            Column(Modifier.widthIn(max = 520.dp).fillMaxWidth().padding(horizontal = 24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    p.title, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center,
                    maxLines = 3, overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(20.dp))
                val seekable = p.mode != "live" && p.durationMs > 0 && !p.hidden
                if (seekable) {
                    Slider(
                        value = drag ?: (p.positionMs.toFloat() / p.durationMs).coerceIn(0f, 1f),
                        onValueChange = { drag = it },
                        onValueChangeFinished = {
                            drag?.let { send("seek", positionMs = (it * p.durationMs).toLong()) }
                            scope.launch { delay(1_500); drag = null }
                        },
                    )
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(clock(drag?.let { (it * p.durationMs).toLong() } ?: p.positionMs), fontSize = 13.sp)
                        Text(clock(p.durationMs), fontSize = 13.sp)
                    }
                } else if (p.mode == "live") {
                    Text("Live", color = MaterialTheme.colorScheme.primary)
                }
                Spacer(Modifier.height(16.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (p.mode != "live") IconButton(onClick = { send("skip", deltaMs = -10_000) }, modifier = Modifier.size(56.dp)) {
                        Icon(painterResource(com.khouch.phone.R.drawable.ic_seek_back_10), "Back 10 seconds", Modifier.size(36.dp))
                    }
                    FilledIconButton(onClick = { send(if (p.paused) "resume" else "pause") }, modifier = Modifier.size(72.dp)) {
                        Icon(if (p.paused) Icons.Default.PlayArrow else Icons.Default.Pause, if (p.paused) "Play" else "Pause", Modifier.size(40.dp))
                    }
                    if (p.mode != "live") IconButton(onClick = { send("skip", deltaMs = 10_000) }, modifier = Modifier.size(56.dp)) {
                        Icon(painterResource(com.khouch.phone.R.drawable.ic_seek_fwd_10), "Forward 10 seconds", Modifier.size(36.dp))
                    }
                }
                Spacer(Modifier.height(24.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (p.canNext) OutlinedButton(onClick = { send("next") }) {
                        Icon(Icons.Default.SkipNext, null)
                        Spacer(Modifier.width(6.dp))
                        Text("Next episode")
                    }
                    OutlinedButton(onClick = { send("stop") }) {
                        Icon(Icons.Default.Stop, null)
                        Spacer(Modifier.width(6.dp))
                        Text("Stop")
                    }
                }
            }
        }
    }
}

/** Way back to the remote while the TV plays what we sent. */
@Composable
fun RemoteMiniBar(onOpen: (String) -> Unit) {
    val remote: PhoneRemote = koinInject()
    val repo: KhouchRepository = koinInject()
    val controlled by remote.controlling.collectAsState()
    val tv = controlled ?: return
    var title by remember(tv.deviceId) { mutableStateOf<String?>(null) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(tv) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            var idle = 0
            while (true) {
                runCatching { repo.remoteDevices() }.onSuccess { list ->
                    val p = list.firstOrNull { it.deviceId == tv.deviceId }?.playing
                    title = p?.title
                    idle = if (p == null) idle + 1 else 0
                    if (idle >= 5) remote.controlling.value = null
                }
                delay(4_000)
            }
        }
    }
    val t = title ?: return
    Surface(tonalElevation = 6.dp, modifier = Modifier.fillMaxWidth().clickable { onOpen(tv.deviceId) }) {
        Row(Modifier.navigationBarsPadding().padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            PlayOnTvIcon(Modifier.size(24.dp))
            Spacer(Modifier.width(12.dp))
            Text("${tv.name}: $t", maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        }
    }
}

/** "Watching on <device>: <title>. Continue here?" Once per session per title. */
@Composable
fun HandoffHost(atHome: Boolean, onContinue: (HandoffTaken) -> Unit) {
    val remote: PhoneRemote = koinInject()
    val repo: KhouchRepository = koinInject()
    val prefs: com.khouch.core.data.prefs.UserPrefs = koinInject()
    val hub: CastHub = koinInject()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val profile by repo.profile.collectAsState()
    var offer by remember(profile?.id) { mutableStateOf<Handoff?>(null) }
    // The offer names a title: it never stays over another screen (the PIN picker).
    LaunchedEffect(atHome) { if (!atHome) offer = null }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(lifecycle, atHome, profile?.id) {
        if (!atHome || profile == null) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            // Casting or driving a TV from here: this phone already knows.
            if (hub.state.value.connected || remote.controlling.value != null) return@repeatOnLifecycle
            val h = repo.handoff(prefs.deviceId()) ?: return@repeatOnLifecycle
            if (remote.offered.add("${profile?.id}:${h.key}")) offer = h
        }
    }
    val h = offer ?: return
    AlertDialog(
        onDismissRequest = { offer = null },
        text = { Text(h.prompt) },
        confirmButton = {
            KeepImmersive()
            TextButton(onClick = {
                offer = null
                scope.launch {
                    val at = repo.handoffTake(prefs.deviceId(), h.deviceId, remote.name())
                    if (at == null) Toast.makeText(context, "Couldn't continue here. Stop playback on the other device first.", Toast.LENGTH_LONG).show()
                    else onContinue(at)
                }
            }) { Text("Continue here") }
        },
        dismissButton = { TextButton(onClick = { offer = null }) { Text("Not now") } },
    )
}

/** Long-press menu with "Play on TV" (and one optional other action). */
@Composable
fun TvMenu(open: androidx.compose.runtime.MutableState<Boolean>, title: RemoteTitle, otherLabel: String? = null, other: () -> Unit = {}) {
    val remote: PhoneRemote = koinInject()
    androidx.compose.material3.DropdownMenu(expanded = open.value, onDismissRequest = { open.value = false }) {
        androidx.compose.material3.DropdownMenuItem(
            text = { Text("Play on TV") },
            leadingIcon = { PlayOnTvIcon(Modifier.size(20.dp)) },
            onClick = { open.value = false; remote.playOnTv(title) },
        )
        if (otherLabel != null) androidx.compose.material3.DropdownMenuItem(
            text = { Text(otherLabel) },
            onClick = { open.value = false; other() },
        )
    }
}

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun HoldForTv(title: RemoteTitle, onClick: () -> Unit, content: @Composable (Modifier) -> Unit) {
    val open = remember { mutableStateOf(false) }
    androidx.compose.foundation.layout.Box {
        content(Modifier.combinedClickable(onClick = onClick, onLongClick = { open.value = true }))
        TvMenu(open, title)
    }
}
