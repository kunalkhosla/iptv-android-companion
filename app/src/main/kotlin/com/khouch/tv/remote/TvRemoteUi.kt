package com.khouch.tv.remote

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.navigation.NavHostController
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.tv.material3.Card
import androidx.tv.material3.CardDefaults
import androidx.tv.material3.Text
import com.khouch.tv.data.prefs.UserPrefs
import com.khouch.tv.data.repo.KhouchRepository
import com.khouch.tv.nav.Routes
import com.khouch.tv.ui.theme.KhouchColors
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.koin.compose.koinInject

private val OUTSIDE = setOf(Routes.Splash, Routes.ServerUrl, Routes.Login)

/** Play requests from a phone, "stopped" messages, and the continue-here offer. */
@Composable
fun RemoteHostForNav(navController: NavHostController) {
    val remote: TvRemote = koinInject()
    val repo: KhouchRepository = koinInject()
    val prefs: UserPrefs = koinInject()
    val context = LocalContext.current
    val entry by navController.currentBackStackEntryAsState()
    val route = entry?.destination?.route
    val profile by repo.profile.collectAsState()
    val scope = rememberCoroutineScope()
    // True from a play request until its player is on screen.
    var starting by remember { mutableStateOf(false) }
    var offer by remember { mutableStateOf<Handoff?>(null) }

    fun toast(text: String) = Toast.makeText(context, text, Toast.LENGTH_LONG).show()

    // The old player releases its stream and posts its progress (under the
    // profile that watched it) before anything else happens.
    suspend fun leavePlayer() {
        if (navController.currentBackStackEntry?.destination?.route == Routes.Player) {
            navController.popBackStack()
            delay(1_200)
        }
    }

    fun open(mode: String, id: Long, ext: String, seriesId: String?, startMs: Long, fromStart: Boolean) {
        val cur = navController.currentBackStackEntry?.destination?.route
        if (cur == Routes.Profile || cur in OUTSIDE) navController.navigate(Routes.Main) { popUpTo(0) }
        navController.navigate(
            Routes.player(mode, id, ext, parentId = seriesId?.toIntOrNull() ?: 0, fromStart = fromStart, startAtMs = startMs),
        )
    }

    // One profile switch / navigation at a time; a newer request supersedes.
    val switching = remember { Mutex() }
    val playJob = remember { arrayOfNulls<Job>(1) }

    DisposableEffect(navController) {
        remote.agent.onMessage = { toast(it) }
        remote.agent.onCancel = { playJob[0]?.cancel() }
        remote.agent.onPlay = play@{ c ->
            val id = c.id?.toLongOrNull() ?: return@play
            val mode = c.mode ?: return@play
            playJob[0]?.cancel()
            playJob[0] = scope.launch {
                switching.withLock {
                    if (navController.currentBackStackEntry?.destination?.route in OUTSIDE) return@withLock
                    starting = true
                    try {
                        leavePlayer()
                        // The title plays under the sender's profile; ours comes back on exit.
                        // Ours must be known first, or it could not be restored.
                        if (repo.profile.value == null) runCatching { repo.bootstrap() }
                        val mine = repo.profile.value?.id ?: run {
                            toast("Couldn't take the phone's request. Try again.")
                            return@withLock
                        }
                        val theirs = c.profileId
                        if (theirs != null && theirs != mine) {
                            // Remembered before switching, so it survives anything.
                            val restore = prefs.remoteRestoreProfile() ?: mine
                            prefs.setRemoteRestoreProfile(restore.takeIf { it != theirs })
                            val failed = runCatching { repo.selectProfile(theirs) }.exceptionOrNull()
                            if (failed != null) {
                                // Refused outright: nothing changed, nothing to restore.
                                if ((failed as? retrofit2.HttpException)?.code() in listOf(403, 404)) prefs.setRemoteRestoreProfile(null)
                                toast("Couldn't switch profile for the phone's request")
                                return@withLock
                            }
                        }
                        // Locked since the phone asked: stay on the PIN picker.
                        if (theirs == mine && repo.profileLocked()) {
                            toast("Enter your PIN on this TV, then send it again")
                            if (navController.currentBackStackEntry?.destination?.route != Routes.Profile) {
                                navController.navigate(Routes.Profile) { popUpTo(0) }
                            }
                            return@withLock
                        }
                        offer = null
                        open(mode, id, c.ext ?: "mp4", c.seriesId, if (mode == "live") -1L else c.startMs ?: -1L, c.fromStart)
                        delay(500)
                    } finally {
                        starting = false
                    }
                }
            }
        }
        onDispose {
            remote.agent.onPlay = null
            remote.agent.onCancel = null
            remote.agent.onMessage = null
        }
    }

    // Left the player after a phone-sent title: back to this TV's own profile.
    // Nothing is usable under the other profile meanwhile.
    var restoring by remember { mutableStateOf(false) }
    LaunchedEffect(route, starting) {
        if (starting || route == null || route == Routes.Player || route in OUTSIDE) {
            restoring = false
            return@LaunchedEffect
        }
        val restore = prefs.remoteRestoreProfile() ?: return@LaunchedEffect
        if (route == Routes.Profile) { // someone is picking a profile themselves
            prefs.setRemoteRestoreProfile(null)
            return@LaunchedEffect
        }
        restoring = true
        delay(1_200) // the player posts its progress under the profile that watched
        var gone = false
        switching.withLock {
            while (true) {
                val error = runCatching { repo.selectProfile(restore) }.exceptionOrNull() ?: break
                // The remembered profile was deleted (or isn't ours): pick again.
                if ((error as? retrofit2.HttpException)?.code() in listOf(403, 404)) {
                    gone = true
                    break
                }
                delay(3_000)
            }
            prefs.setRemoteRestoreProfile(null)
        }
        restoring = false
        navController.navigate(if (gone) Routes.Profile else Routes.Main) { popUpTo(0) }
    }
    if (restoring) {
        Dialog(onDismissRequest = {}) {
            Panel { Text("Switching back to your profile...", color = KhouchColors.Fg, fontSize = 18.sp) }
        }
    }

    // The offer names a title: it never stays over another screen (the PIN picker).
    LaunchedEffect(route) { if (route != Routes.Main) offer = null }

    // Continue here: looked up when the app comes on screen on the home page.
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val atHome = route == Routes.Main
    LaunchedEffect(lifecycle, atHome, profile?.id) {
        if (!atHome || profile == null) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            val h = repo.handoff(prefs.deviceId()) ?: return@repeatOnLifecycle
            if (remote.offered.add("${profile?.id}:${h.key}")) offer = h
        }
    }

    offer?.let { h ->
        val first = remember { FocusRequester() }
        LaunchedEffect(Unit) { runCatching { first.requestFocus() } }
        Dialog(onDismissRequest = { offer = null }) {
            Panel {
                Text(h.prompt, color = KhouchColors.Fg, fontSize = 18.sp)
                Spacer(Modifier.height(20.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Choice("Continue here", Modifier.focusRequester(first)) {
                        offer = null
                        scope.launch {
                            val at = repo.handoffTake(prefs.deviceId(), h.deviceId, remote.name())
                            val id = at?.id?.toLongOrNull()
                            if (at == null || id == null) toast("Couldn't continue here. Stop playback on the other device first.")
                            else switching.withLock {
                                leavePlayer()
                                open(at.mode, id, at.ext, at.seriesId, if (at.mode == "live") -1L else at.positionMs, false)
                            }
                        }
                    }
                    Choice("Not now") { offer = null }
                }
            }
        }
    }
}

@Composable
private fun Panel(content: @Composable () -> Unit) {
    Column(
        Modifier
            .width(520.dp)
            .background(KhouchColors.Bg, RoundedCornerShape(16.dp))
            .border(1.dp, KhouchColors.FgDim.copy(alpha = 0.3f), RoundedCornerShape(16.dp))
            .padding(28.dp),
    ) { content() }
}

@Composable
private fun Choice(label: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Card(
        onClick = onClick,
        modifier = modifier,
        colors = com.khouch.tv.ui.common.chipColors(),
        shape = CardDefaults.shape(RoundedCornerShape(12.dp)),
        border = com.khouch.tv.ui.common.KhouchChipBorder(),
    ) {
        Text(label, fontSize = 16.sp, modifier = Modifier.padding(horizontal = 18.dp, vertical = 12.dp))
    }
}

/** Settings: the name this TV shows in the phone's "Play on TV" list. */
@Composable
fun TvNameDialog(initial: String, onSave: (String) -> Unit, onDismiss: () -> Unit) {
    // Selected, so typing replaces the old name and delete clears it.
    var name by remember { mutableStateOf(TextFieldValue(initial, TextRange(0, initial.length))) }
    val field = remember { FocusRequester() }
    val save = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { field.requestFocus() } }
    Dialog(onDismissRequest = onDismiss) {
        Panel {
            Text("TV name", color = KhouchColors.Fg, fontSize = 20.sp)
            Spacer(Modifier.height(16.dp))
            BasicTextField(
                value = name,
                onValueChange = { if (it.text.length <= 40) name = it },
                singleLine = true,
                textStyle = TextStyle(color = KhouchColors.Fg, fontSize = 18.sp),
                cursorBrush = SolidColor(KhouchColors.Accent),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { onSave(name.text) }),
                modifier = Modifier
                    .fillMaxWidth()
                    .focusRequester(field)
                    .border(1.dp, KhouchColors.FgDim, RoundedCornerShape(10.dp))
                    .padding(14.dp),
            )
            Spacer(Modifier.height(16.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Choice("Save", Modifier.focusRequester(save)) { onSave(name.text) }
                Choice("Cancel", onClick = onDismiss)
            }
        }
    }
}
