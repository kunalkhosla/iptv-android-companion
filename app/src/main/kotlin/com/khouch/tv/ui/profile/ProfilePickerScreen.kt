package com.khouch.tv.ui.profile

import com.khouch.tv.data.api.ProfileLock
import com.khouch.tv.data.api.UnlockTicket
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import com.khouch.tv.ui.common.KhouchCardBorder
import com.khouch.tv.ui.common.trapHorizontalFocus
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.layout.ContentScale
import androidx.tv.material3.Card
import androidx.tv.material3.CardDefaults
import androidx.tv.material3.Surface
import androidx.tv.material3.Text
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import com.khouch.tv.data.profile.Portraits
import com.khouch.tv.data.model.Profile
import com.khouch.tv.data.repo.KhouchRepository
import com.khouch.tv.ui.theme.KhouchColors
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.koin.androidx.compose.koinViewModel

class ProfilePickerViewModel(private val repo: KhouchRepository) : ViewModel() {
    private val _profiles = MutableStateFlow<List<Profile>>(emptyList())
    val profiles = _profiles.asStateFlow()
    private val _error = MutableStateFlow<String?>(null)
    val error = _error.asStateFlow()
    private val _serverUrl = MutableStateFlow("")
    val serverUrl = _serverUrl.asStateFlow()

    // Parental PIN: the profile whose pad is open, and what it last said.
    private val _pinFor = MutableStateFlow<Profile?>(null)
    val pinFor = _pinFor.asStateFlow()
    private val _pinMessage = MutableStateFlow("")
    val pinMessage = _pinMessage.asStateFlow()

    // Unlock from a phone: the request behind the QR code, while the pad is up.
    private val _ticket = MutableStateFlow<UnlockTicket?>(null)
    val ticket = _ticket.asStateFlow()

    private var watch: Job? = null
    private var pinSelect: Job? = null
    // Key presses on the pad: a TV left alone stops asking after a few codes.
    private val pokes = MutableStateFlow(0)
    fun poke() { pokes.value++ }

    fun cancelPin() {
        _pinFor.value = null
        // An approval may have landed as Cancel was pressed: stop both first,
        // so the lock is the last word.
        viewModelScope.launch {
            watch?.cancelAndJoin()
            pinSelect?.cancelAndJoin()
            repo.lockProfile()
        }
    }

    /** Ask for an unlock and wait for a phone to approve it. Cancelled with the pad. */
    suspend fun watchUnlock(profile: Profile, tvName: String, onDone: () -> Unit) {
        watch = currentCoroutineContext()[Job]
        var seen = pokes.value
        var unanswered = 0
        while (true) {
            if (pokes.value != seen) { seen = pokes.value; unanswered = 0 }
            if (unanswered >= 3) {
                pokes.first { it != seen }
                continue
            }
            unanswered++
            val t = try {
                repo.unlockRequest(profile.id, tvName)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                delay(30_000)
                continue
            }
            var approved = false
            try {
                _ticket.value = t
                while (!approved) {
                    delay(1_500)
                    try {
                        // Not cancellable midway: the answer sets the cookie, and
                        // Cancel must lock after that, not before.
                        approved = withContext(NonCancellable) { repo.unlockPoll(t).status == "approved" }
                        currentCoroutineContext().ensureActive()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: retrofit2.HttpException) {
                        if (e.code() == 410) break // expired: show a fresh code
                    } catch (e: Exception) {
                        // Network blip: try again.
                    }
                }
            } finally {
                _ticket.value = null
                if (!approved) withContext(NonCancellable) { repo.unlockCancel(t) }
            }
            if (approved) {
                // Not in the caller's scope: closing the pad cancels that.
                // The approval wins over a typed PIN still in flight; one job at
                // a time, so Cancel reaches everything.
                val typed = pinSelect
                typed?.cancel()
                pinSelect = viewModelScope.launch {
                    try {
                        typed?.join()
                        repo.selectProfile(profile.id)
                        // Its bootstrap swallows cancellation: re-check for Cancel.
                        currentCoroutineContext().ensureActive()
                        _pinFor.value = null
                        onDone()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        _pinMessage.value = com.khouch.tv.ui.live.friendlyError(e, "select that profile")
                    }
                }
                return
            }
            delay(1_000)
        }
    }

    fun submitPin(pin: String, onDone: () -> Unit) {
        val profile = _pinFor.value ?: return
        if (pinSelect?.isActive == true) return
        _pinMessage.value = ""
        pinSelect = viewModelScope.launch {
            try {
                repo.selectProfile(profile.id, pin)
                // Its bootstrap swallows cancellation: re-check for Cancel.
                currentCoroutineContext().ensureActive()
                _pinFor.value = null
                onDone()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _pinMessage.value = ProfileLock.refusal(e) ?: com.khouch.tv.ui.live.friendlyError(e, "select that profile")
            }
        }
    }

    private fun openPad(profile: Profile) { _pinMessage.value = ""; _pinFor.value = profile }

    fun load() {
        _pinFor.value = null
        viewModelScope.launch {
            // Coming here is "switch profile": lock again.
            repo.lockProfile()
            _serverUrl.value = repo.currentServerUrl()
            runCatching { repo.listProfiles() }
                .onSuccess { _profiles.value = it.profiles; _error.value = null }
                .onFailure { _error.value = com.khouch.tv.ui.live.friendlyError(it, "load profiles") }
        }
    }

    fun pick(profile: Profile, onDone: () -> Unit) {
        if (profile.locked) { openPad(profile); return }
        viewModelScope.launch {
            runCatching { repo.selectProfile(profile.id) }
                .onSuccess { onDone() }
                .onFailure {
                    if (ProfileLock.refusal(it) != null) openPad(profile)
                    else _error.value = com.khouch.tv.ui.live.friendlyError(it, "select that profile")
                }
        }
    }
}

@Composable
fun ProfilePickerScreen(onPicked: () -> Unit) {
    val vm: ProfilePickerViewModel = koinViewModel()
    val profiles by vm.profiles.collectAsState()
    val error by vm.error.collectAsState()
    val serverUrl by vm.serverUrl.collectAsState()
    LaunchedEffect(Unit) { vm.load() }
    val pinFor by vm.pinFor.collectAsState()
    val pinMessage by vm.pinMessage.collectAsState()
    pinFor?.let { p ->
        val ticket by vm.ticket.collectAsState()
        val remote: com.khouch.tv.remote.TvRemote = org.koin.compose.koinInject()
        val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
        val picked by androidx.compose.runtime.rememberUpdatedState(onPicked)
        LaunchedEffect(p.id, lifecycle) {
            lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.STARTED) {
                vm.watchUnlock(p, remote.name()) { picked() }
            }
        }
        PinPad(p, pinMessage, ticket, onKey = vm::poke, onSubmit = { vm.submitPin(it, onPicked) }, onCancel = vm::cancelPin)
        return
    }
    // Land on the first profile once they're in: the picker used to open with nothing
    // focused, so OK did nothing and the first RIGHT only woke focus up.
    val firstFocus = remember { FocusRequester() }
    // Back from the PIN pad: focus the first tile again.
    LaunchedEffect(profiles.isNotEmpty()) {
        if (profiles.isEmpty()) return@LaunchedEffect
        for (attempt in 0 until 10) {
            withFrameNanos {}
            if (runCatching { firstFocus.requestFocus() }.isSuccess) break
        }
    }

    Surface(
        modifier = Modifier.fillMaxSize(),
        colors = androidx.tv.material3.SurfaceDefaults.colors(
            containerColor = KhouchColors.Bg,
            contentColor = KhouchColors.Fg,
        ),
    ) {
        // Vertical padding only: the profile row runs the full width (contentPadding) so a
        // long row scrolls off the screen edge instead of being cut 64dp in.
        Box(modifier = Modifier.fillMaxSize().padding(vertical = 64.dp), contentAlignment = Alignment.Center) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(32.dp),
            ) {
                Text("Who's watching?", color = KhouchColors.Fg, fontSize = 36.sp, style = com.khouch.tv.ui.theme.KhouchDisplay, modifier = Modifier.padding(horizontal = 64.dp))
                Spacer(Modifier.height(16.dp))
                LazyRow(
                    horizontalArrangement = Arrangement.spacedBy(24.dp),
                    contentPadding = PaddingValues(horizontal = 32.dp, vertical = 12.dp),
                    modifier = Modifier.trapHorizontalFocus(),
                ) {
                    itemsIndexed(profiles, key = { _, it -> it.id }) { i, p ->
                        ProfileTile(
                            profile = p, serverUrl = serverUrl,
                            modifier = if (i == 0) Modifier.focusRequester(firstFocus) else Modifier,
                            onClick = { vm.pick(p, onPicked) },
                        )
                    }
                }
                error?.let { Text(it, color = KhouchColors.Accent, fontSize = 14.sp, modifier = Modifier.padding(horizontal = 64.dp)) }
                if (profiles.isEmpty() && error == null) {
                    Text("Loading profiles…", color = KhouchColors.FgDim)
                }
            }
        }
    }
}

// Remote-friendly number pad: arrows + OK, or the remote's own number keys.
@Composable
private fun PinPad(
    profile: Profile,
    message: String,
    ticket: UnlockTicket?,
    onKey: () -> Unit,
    onSubmit: (String) -> Unit,
    onCancel: () -> Unit,
) {
    var pin by remember { mutableStateOf("") }
    val first = remember { FocusRequester() }
    fun press(key: String) {
        if (key == "Delete") { pin = pin.dropLast(1); return }
        if (pin.length >= 4) return
        pin += key
        if (pin.length == 4) { val entered = pin; pin = ""; onSubmit(entered) }
    }
    androidx.activity.compose.BackHandler(onBack = onCancel)
    LaunchedEffect(Unit) {
        for (attempt in 0 until 10) {
            withFrameNanos {}
            if (runCatching { first.requestFocus() }.isSuccess) break
        }
    }
    Box(
        Modifier.fillMaxSize().background(KhouchColors.Bg).onPreviewKeyEvent { e ->
            val code = e.nativeKeyEvent.keyCode
            if (e.type == KeyEventType.KeyDown) onKey()
            val digit = when (code) {
                in android.view.KeyEvent.KEYCODE_0..android.view.KeyEvent.KEYCODE_9 -> code - android.view.KeyEvent.KEYCODE_0
                in android.view.KeyEvent.KEYCODE_NUMPAD_0..android.view.KeyEvent.KEYCODE_NUMPAD_9 -> code - android.view.KeyEvent.KEYCODE_NUMPAD_0
                else -> null
            }
            if (digit != null && e.type == KeyEventType.KeyDown) press(digit.toString())
            digit != null
        },
        contentAlignment = Alignment.Center,
    ) {
        androidx.compose.foundation.layout.Row(
            horizontalArrangement = Arrangement.spacedBy(64.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(
                if (profile.hasPin) "PIN for ${profile.nick}" else "Adult PIN for ${profile.nick}",
                color = KhouchColors.Fg, fontSize = 28.sp, style = com.khouch.tv.ui.theme.KhouchDisplay,
            )
            androidx.compose.foundation.layout.Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                repeat(4) { i ->
                    Box(Modifier.size(16.dp).clip(CircleShape).background(if (i < pin.length) KhouchColors.Accent else KhouchColors.Bg3))
                }
            }
            Text(message.ifEmpty { " " }, color = KhouchColors.Accent, fontSize = 14.sp)
            listOf(listOf("1", "2", "3"), listOf("4", "5", "6"), listOf("7", "8", "9"), listOf("Cancel", "0", "Delete")).forEach { row ->
                androidx.compose.foundation.layout.Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    row.forEach { key ->
                        Card(
                            onClick = { if (key == "Cancel") onCancel() else press(key) },
                            colors = CardDefaults.colors(
                                containerColor = KhouchColors.Bg2,
                                contentColor = KhouchColors.Fg,
                                focusedContainerColor = KhouchColors.Bg3,
                            ),
                            border = KhouchCardBorder(),
                            modifier = Modifier.size(width = 92.dp, height = 56.dp)
                                .then(if (key == "1") Modifier.focusRequester(first) else Modifier),
                        ) {
                            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                Text(key, fontSize = if (key.length > 1) 14.sp else 22.sp)
                            }
                        }
                    }
                }
            }
        }
        ticket?.let { UnlockPanel(it) }
        }
    }
}

// Scan with the parent's phone, or answer the prompt in the phone app.
@Composable
private fun UnlockPanel(ticket: UnlockTicket) {
    val qr = remember(ticket.url) {
        com.google.zxing.qrcode.QRCodeWriter().encode(
            ticket.url, com.google.zxing.BarcodeFormat.QR_CODE, 0, 0,
            mapOf(com.google.zxing.EncodeHintType.MARGIN to 2),
        )
    }
    Column(
        Modifier.width(240.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text("Or unlock with your phone", color = KhouchColors.FgDim, fontSize = 14.sp)
        androidx.compose.foundation.Canvas(Modifier.size(180.dp).background(androidx.compose.ui.graphics.Color.White)) {
            val cell = size.width / qr.width
            for (x in 0 until qr.width) for (y in 0 until qr.height) {
                if (qr.get(x, y)) drawRect(
                    androidx.compose.ui.graphics.Color.Black,
                    topLeft = androidx.compose.ui.geometry.Offset(x * cell, y * cell),
                    // A hair over one cell: no seams between neighbours.
                    size = androidx.compose.ui.geometry.Size(cell + 0.5f, cell + 0.5f),
                )
            }
        }
        Text("Code", color = KhouchColors.FgDim, fontSize = 13.sp)
        Text(ticket.code, color = KhouchColors.Accent, fontSize = 40.sp, letterSpacing = 8.sp, style = com.khouch.tv.ui.theme.KhouchDisplay)
    }
}

@Composable
private fun ProfileTile(profile: Profile, serverUrl: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val thisYear = remember { java.util.Calendar.getInstance().get(java.util.Calendar.YEAR) }
    val kidAge = profile.kidsBirthYear?.let { thisYear - it }?.takeIf { it in 0..17 }
    // The TV repo has its own Profile model (separate from core's),
    // so we can't pass it to Portraits.resolve(profile) directly.
    // Do the equivalent resolve here: honor the chosen portrait id
    // if it's valid, otherwise hash the nick deterministically.
    val portraitId = remember(profile.id, profile.avatar, profile.nick) {
        profile.avatar?.takeIf { it in Portraits.IDS }
            ?: Portraits.pickForNick(profile.nick)
    }
    Card(
        onClick = onClick,
        colors = CardDefaults.colors(
            containerColor = KhouchColors.Bg2,
            contentColor = KhouchColors.Fg,
            focusedContainerColor = KhouchColors.Bg3,
        ),
        border = KhouchCardBorder(),
        glow = com.khouch.tv.ui.common.KhouchCardGlow(),
        modifier = modifier.width(160.dp),
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 24.dp),
        ) {
            // Outer Box for the photo + kid badge overlay. Identical
            // size for every profile — earlier the "Kid · 12" text
            // sat below the photo and shifted the vertical rhythm so
            // kid tiles looked visually larger. Now the kid marker
            // is a small badge overlaid on the photo's top-right
            // corner; tile heights are uniform across the row.
            Box(modifier = Modifier.size(112.dp), contentAlignment = Alignment.Center) {
                Box(
                    modifier = Modifier
                        .size(108.dp)
                        .clip(CircleShape)
                        .background(KhouchColors.Bg3),
                    contentAlignment = Alignment.Center,
                ) {
                    if (serverUrl.isNotBlank()) {
                        AsyncImage(
                            model = ImageRequest.Builder(LocalContext.current)
                                .data("${serverUrl.trimEnd('/')}/portraits/$portraitId.svg")
                                .build(),
                            contentDescription = profile.nick,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize(),
                        )
                    } else {
                        Text(profile.nick.take(1).uppercase(), fontSize = 48.sp)
                    }
                }
                if (kidAge != null) {
                    // Pill in the bottom-right of the photo. Two
                    // lines would make it grow vertically — kept the
                    // age compact ("Kid 12") so it reads at-a-glance
                    // without dominating the portrait.
                    androidx.compose.foundation.layout.Box(
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .background(KhouchColors.Accent, androidx.compose.foundation.shape.RoundedCornerShape(10.dp))
                            .padding(horizontal = 8.dp, vertical = 3.dp),
                    ) {
                        Text(
                            "Kid $kidAge",
                            color = KhouchColors.Bg,
                            fontSize = 10.sp,
                            fontWeight = androidx.compose.ui.text.font.FontWeight.Bold,
                        )
                    }
                }
            }
            Text(profile.nick, color = KhouchColors.Fg, fontSize = 16.sp)
            // Same line on every tile so the row stays level.
            Text(if (profile.locked) "PIN" else " ", color = KhouchColors.Accent, fontSize = 11.sp)
        }
    }
}
