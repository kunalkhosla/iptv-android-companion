package com.khouch.phone.ui.profile

import com.khouch.core.data.api.ProfileLock
import android.widget.Toast
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.khouch.phone.unlock.ProfileFingerprintDialog
import com.khouch.phone.unlock.ProfileKey
import com.khouch.phone.unlock.UnlockKey
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import com.khouch.fonts.display
import com.khouch.phone.ui.common.isWide
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.request.crossfade
import com.khouch.core.data.model.Profile
import com.khouch.core.data.profile.Portraits
import com.khouch.core.data.repo.KhouchRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.koin.androidx.compose.koinViewModel

class ProfilePickerViewModel(private val repo: KhouchRepository) : ViewModel() {
    private val _profiles = MutableStateFlow<List<Profile>>(emptyList())
    val profiles = _profiles.asStateFlow()
    private val _error = MutableStateFlow<String?>(null)
    val error = _error.asStateFlow()
    private val _picking = MutableStateFlow<String?>(null)
    val picking = _picking.asStateFlow()
    private val _serverUrl = MutableStateFlow("")
    val serverUrl = _serverUrl.asStateFlow()

    // Parental PIN: the profile whose pad is open, and what it last said.
    private val _pinFor = MutableStateFlow<Profile?>(null)
    val pinFor = _pinFor.asStateFlow()
    private val _pinMessage = MutableStateFlow("")
    val pinMessage = _pinMessage.asStateFlow()
    private var pinBusy = false

    // Fingerprint: a challenge waiting for a signature, and the offer to turn
    // it on after a PIN. Turning it on takes the PIN again: whoever holds the
    // phone after an unlock must not be able to add their own way in.
    data class Scan(val profile: Profile, val keyId: String, val challenge: String)
    data class Offer(val profile: Profile, val busy: Boolean = false, val message: String = "")
    private val _scan = MutableStateFlow<Scan?>(null)
    val scan = _scan.asStateFlow()
    private val _offer = MutableStateFlow<Offer?>(null)
    val offer = _offer.asStateFlow()
    // Bumped whenever the user moves on, so a late answer changes nothing.
    private var attempt = 0

    fun cancelPin() {
        // A PIN or signature already at the server finishes first.
        if (pinBusy) return
        attempt++
        _scan.value = null
        _picking.value = null
        _pinFor.value = null
    }

    /** [canOffer] says whether to ask about fingerprint unlock after this PIN. */
    fun submitPin(pin: String, canOffer: (Profile) -> Boolean, onDone: () -> Unit) {
        val profile = _pinFor.value ?: return
        if (pinBusy) return
        pinBusy = true
        // The PIN wins over a fingerprint try still on its way.
        attempt++
        _scan.value = null
        _picking.value = null
        _pinMessage.value = ""
        viewModelScope.launch {
            runCatching { repo.selectProfile(profile.id, pin) }
                .onSuccess {
                    if (canOffer(profile)) _offer.value = Offer(profile)
                    else { _pinFor.value = null; onDone() }
                }
                .onFailure { _pinMessage.value = ProfileLock.refusal(it) ?: com.khouch.core.util.friendlyError(it) }
            pinBusy = false
        }
    }

    fun acceptOffer(enable: suspend (Profile) -> Unit, onEnabled: () -> Unit, onDone: () -> Unit) {
        val o = _offer.value ?: return
        if (o.busy) return
        _offer.value = o.copy(busy = true, message = "")
        viewModelScope.launch {
            runCatching { enable(o.profile) }
                .onSuccess { onEnabled(); closeOffer(onDone) }
                .onFailure { e ->
                    val body = com.khouch.core.data.api.httpRefusal(e)?.second.orEmpty()
                    _offer.value = _offer.value?.copy(
                        busy = false,
                        message = ProfileLock.pinMessage(body) ?: "Couldn't turn on fingerprint unlock",
                    )
                }
        }
    }

    fun closeOffer(onDone: () -> Unit) {
        if (_offer.value == null) return
        _offer.value = null
        _pinFor.value = null
        onDone()
    }

    fun openPad(profile: Profile, message: String = "") {
        attempt++
        _scan.value = null
        _picking.value = null
        _pinMessage.value = message
        _pinFor.value = profile
    }

    /** Ask the server for a challenge; [onDeadKey] when it no longer knows this key. */
    fun fingerprint(profile: Profile, keyId: String, onDeadKey: () -> Unit) {
        if (_picking.value != null || _scan.value != null) return
        _picking.value = profile.id
        _error.value = null
        val mine = ++attempt
        viewModelScope.launch {
            runCatching { repo.profileChallenge(profile.id, keyId) }
                .onSuccess { if (mine == attempt) _scan.value = Scan(profile, keyId, it) }
                .onFailure {
                    if (mine == attempt) {
                        val body = com.khouch.core.data.api.httpRefusal(it)?.second.orEmpty()
                        if (body.contains("unknown_key")) {
                            onDeadKey()
                            openPad(profile, "Fingerprint unlock was turned off. Enter the PIN.")
                        } else openPad(profile, ProfileLock.pinMessage(body).orEmpty())
                    }
                }
        }
    }

    fun signed(scan: Scan, signature: String, onDone: () -> Unit) {
        if (_scan.value != scan) return
        _scan.value = null
        if (pinBusy) return
        pinBusy = true
        viewModelScope.launch {
            runCatching {
                repo.selectProfileByFingerprint(
                    com.khouch.core.data.api.ProfileFingerprintUnlock(scan.profile.id, scan.keyId, scan.challenge, signature),
                )
            }
                .onSuccess { _picking.value = null; _pinFor.value = null; onDone() }
                .onFailure {
                    val body = com.khouch.core.data.api.httpRefusal(it)?.second.orEmpty()
                    openPad(scan.profile, ProfileLock.pinMessage(body) ?: "Fingerprint didn't work. Enter the PIN.")
                }
            pinBusy = false
        }
    }

    fun load() {
        attempt++
        _pinFor.value = null
        _scan.value = null
        _offer.value = null
        _picking.value = null
        viewModelScope.launch {
            // Coming here is "switch profile": lock again.
            repo.lockProfile()
            _serverUrl.value = repo.currentServerUrl()
            runCatching { repo.listProfiles() }
                .onSuccess { _profiles.value = it.profiles; _error.value = null }
                .onFailure { _error.value = com.khouch.core.util.friendlyError(it) }
        }
    }

    /** [keyId]: this phone's fingerprint key for a locked profile, if it has one. */
    fun pick(profile: Profile, keyId: String?, onDeadKey: () -> Unit, onDone: () -> Unit) {
        if (_picking.value != null) return
        if (profile.locked) {
            if (keyId != null) fingerprint(profile, keyId, onDeadKey) else openPad(profile)
            return
        }
        _picking.value = profile.id
        _error.value = null
        viewModelScope.launch {
            runCatching { repo.selectProfile(profile.id) }
                .onSuccess { _picking.value = null; onDone() }
                .onFailure {
                    _picking.value = null
                    if (ProfileLock.refusal(it) != null) openPad(profile) else _error.value = com.khouch.core.util.friendlyError(it)
                }
        }
    }
}

@Composable
fun ProfilePickerScreen(onPicked: () -> Unit, onBack: (() -> Unit)? = null) {
    val vm: ProfilePickerViewModel = koinViewModel()
    val profiles by vm.profiles.collectAsState()
    val error by vm.error.collectAsState()
    val picking by vm.picking.collectAsState()
    val serverUrl by vm.serverUrl.collectAsState()

    LaunchedEffect(Unit) { vm.load() }
    // Reachable both at first login (no profile yet — nothing sensible
    // for Back to do, onBack stays null there) and via Settings ->
    // Switch profile (a profile IS already active — Back should cancel
    // back to it, not fall through to exit-app). The nav host wires
    // onBack only for the switch-profile case; see PhoneNavHost.
    if (onBack != null) BackHandler(onBack = onBack)
    val pinFor by vm.pinFor.collectAsState()
    val pinMessage by vm.pinMessage.collectAsState()
    val context = LocalContext.current
    val repo: KhouchRepository = org.koin.compose.koinInject()
    val scope = rememberCoroutineScope()
    val scan by vm.scan.collectAsState()
    val offer by vm.offer.collectAsState()
    fun deadKey(profileId: String) {
        ProfileKey.forget(context, profileId)
    }
    // Leaving the app ends the offer (and drops the PIN it holds).
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) vm.closeOffer(onPicked)
        }
        lifecycle.lifecycle.addObserver(observer)
        onDispose { lifecycle.lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(scan) {
        val s = scan ?: return@LaunchedEffect
        // Off screen the system sheet would silently not appear.
        if (!lifecycle.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
            vm.openPad(s.profile)
            return@LaunchedEffect
        }
        val shown = ProfileKey.prompt(
            context, s.profile.id, s.profile.nick, s.keyId, s.challenge,
            onSigned = { vm.signed(s, it, onPicked) },
            onPin = { if (vm.scan.value == s) vm.openPad(s.profile) },
        )
        if (!shown) {
            deadKey(s.profile.id)
            scope.launch { repo.unlockRemoveKey(s.keyId) }
            vm.openPad(s.profile, "Fingerprints on this device changed. Enter the PIN.")
        }
    }
    offer?.let { o ->
        LaunchedEffect(o.profile.id) { kotlinx.coroutines.delay(60_000); vm.closeOffer(onPicked) }
        ProfileFingerprintDialog(
            nick = o.profile.nick,
            busy = o.busy,
            message = o.message,
            onAccept = { pin ->
                val app = context.applicationContext
                vm.acceptOffer(
                    enable = { ProfileKey.enable(app, repo, it.id, it.nick, pin) },
                    onEnabled = { Toast.makeText(app, "Fingerprint unlock is on", Toast.LENGTH_SHORT).show() },
                    onDone = onPicked,
                )
            },
            onDecline = { ProfileKey.decline(context, o.profile.id); vm.closeOffer(onPicked) },
        )
    }
    pinFor?.let { p ->
        // Read per attempt: a dead key is forgotten along the way.
        val keyId = remember(p, pinMessage, scan) { ProfileKey.keyId(context, p.id)?.takeIf { UnlockKey.supported(context) } }
        PinPad(
            p, pinMessage,
            onSubmit = { pin ->
                vm.submitPin(
                    pin,
                    canOffer = {
                        UnlockKey.supported(context) && it.kidsBirthYear == null &&
                            ProfileKey.keyId(context, it.id) == null && !ProfileKey.declined(context, it.id)
                    },
                    onDone = onPicked,
                )
            },
            onCancel = vm::cancelPin,
            onFingerprint = keyId?.let { id -> { vm.fingerprint(p, id) { deadKey(p.id) } } },
        )
        return
    }
    // Tablet: bigger avatars so the picker doesn't float tiny in the middle.
    val wide = com.khouch.phone.ui.common.LocalWidthClass.current.isWide

    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background),
        contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text("Who's watching?",
                style = MaterialTheme.typography.headlineMedium.display(),
                color = MaterialTheme.colorScheme.onBackground)
            Spacer(Modifier.height(48.dp))
            when {
                profiles.isEmpty() && error == null -> CircularProgressIndicator(
                    color = MaterialTheme.colorScheme.primary)
                else -> {
                    // Two-column grid wrapping vertically. Avoids the
                    // horizontal-scroll trap where 4+ profiles got cut
                    // off on the right edge. Up to 8 profiles fit
                    // without any scroll; more than that scrolls
                    // vertically along with the rest of the page.
                    androidx.compose.foundation.layout.FlowRow(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 24.dp),
                        horizontalArrangement = Arrangement.spacedBy(20.dp, Alignment.CenterHorizontally),
                        verticalArrangement = Arrangement.spacedBy(20.dp),
                    ) {
                        for (p in profiles) {
                            ProfileAvatar(p, serverUrl, picking == p.id, large = wide) {
                                val key = ProfileKey.keyId(context, p.id)?.takeIf { UnlockKey.supported(context) }
                                vm.pick(p, key, { deadKey(p.id) }, onPicked)
                            }
                        }
                    }
                }
            }
            error?.let {
                Spacer(Modifier.height(16.dp))
                Text(it, color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

// Phone / tablet keypad.
@Composable
private fun PinPad(
    profile: Profile,
    message: String,
    onSubmit: (String) -> Unit,
    onCancel: () -> Unit,
    onFingerprint: (() -> Unit)?,
) {
    var pin by remember { mutableStateOf("") }
    fun press(key: String) {
        if (key == "Delete") { pin = pin.dropLast(1); return }
        if (pin.length >= 4) return
        pin += key
        if (pin.length == 4) { val entered = pin; pin = ""; onSubmit(entered) }
    }
    BackHandler(onBack = onCancel)
    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background), contentAlignment = Alignment.Center) {
        Column(
            Modifier.verticalScroll(rememberScrollState()).padding(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                if (profile.hasPin) "PIN for ${profile.nick}" else "Adult PIN for ${profile.nick}",
                style = MaterialTheme.typography.headlineSmall.display(),
                color = MaterialTheme.colorScheme.onBackground,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                repeat(4) { i ->
                    Box(Modifier.size(14.dp).clip(CircleShape).background(
                        if (i < pin.length) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant))
                }
            }
            Text(message.ifEmpty { " " }, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            listOf(listOf("1", "2", "3"), listOf("4", "5", "6"), listOf("7", "8", "9"), listOf("Cancel", "0", "Delete")).forEach { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    row.forEach { key ->
                        FilledTonalButton(
                            onClick = { if (key == "Cancel") onCancel() else press(key) },
                            modifier = Modifier.size(width = 92.dp, height = 60.dp),
                            contentPadding = PaddingValues(0.dp),
                        ) {
                            Text(key, fontSize = if (key.length > 1) 13.sp else 24.sp)
                        }
                    }
                }
            }
            if (onFingerprint != null) TextButton(onClick = onFingerprint) { Text("Use fingerprint") }
        }
    }
}

@Composable
private fun ProfileAvatar(
    profile: Profile,
    serverUrl: String,
    loading: Boolean,
    large: Boolean = false,
    onClick: () -> Unit,
) {
    val portraitUrl = remember(profile, serverUrl) {
        if (serverUrl.isBlank()) null else Portraits.urlFor(serverUrl, profile)
    }
    Column(
        Modifier.width(if (large) 168.dp else 112.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Card(
            onClick = onClick,
            enabled = !loading,
            shape = RoundedCornerShape(8.dp),
            modifier = Modifier.size(if (large) 144.dp else 96.dp),
        ) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                if (loading) {
                    CircularProgressIndicator(Modifier.size(36.dp))
                } else if (portraitUrl != null) {
                    AsyncImage(
                        model = ImageRequest.Builder(androidx.compose.ui.platform.LocalContext.current)
                            .data(portraitUrl)
                            .crossfade(true)
                            .build(),
                        contentDescription = profile.nick,
                        modifier = Modifier.fillMaxSize(),
                    )
                } else {
                    Text(profile.nick.take(1), fontSize = 44.sp)
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        Text(profile.nick,
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onBackground,
            textAlign = TextAlign.Center,
            maxLines = 1)
        if (profile.locked) {
            Text("PIN", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
        }
    }
}
