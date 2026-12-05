package com.khouch.phone.ui.settings

import com.khouch.fonts.display
import com.khouch.phone.ui.common.formWidth
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Logout
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.request.crossfade
import com.khouch.core.data.profile.Portraits
import com.khouch.core.data.model.Profile
import com.khouch.core.data.repo.KhouchRepository
import com.khouch.core.playback.TrailerPlayMode
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.koin.androidx.compose.koinViewModel

class SettingsViewModel(
    private val repo: KhouchRepository,
    private val downloads: com.khouch.core.data.downloads.DownloadsRepo,
    private val prefs: com.khouch.core.data.prefs.UserPrefs,
) : ViewModel() {
    val fontScaleMultiplier = prefs.fontScaleMultiplier
    fun setFontScaleMultiplier(m: Float) {
        viewModelScope.launch { prefs.setFontScaleMultiplier(m) }
    }

    val backgroundPlay = prefs.backgroundPlay
    fun setBackgroundPlay(on: Boolean) {
        viewModelScope.launch { prefs.setBackgroundPlay(on) }
    }

    val trailerPlayMode = prefs.trailerPlayMode
    fun setTrailerPlayMode(mode: TrailerPlayMode) {
        viewModelScope.launch { prefs.setTrailerPlayMode(mode) }
    }

    val activeProfile = repo.profile

    // Per-profile autoplay (server-stored; activeProfile carries the saved value).
    private val _autoplayError = MutableStateFlow<String?>(null)
    val autoplayError = _autoplayError.asStateFlow()
    fun setAutoplay(next: Boolean, stopAfter: Int) {
        viewModelScope.launch {
            _autoplayError.value = null
            runCatching { repo.setAutoplay(next, stopAfter) }
                .onFailure { _autoplayError.value = "Couldn't save. Check the connection and try again." }
        }
    }
    val downloadCount = downloads.items
    val downloadBytes = downloads.totalBytes

    private val _serverUrl = MutableStateFlow("")
    val serverUrl = _serverUrl.asStateFlow()
    private val _busy = MutableStateFlow(false)
    val busy = _busy.asStateFlow()

    fun load() {
        viewModelScope.launch {
            _serverUrl.value = repo.currentServerUrl()
        }
    }

    fun signOut(onDone: () -> Unit) {
        if (_busy.value) return
        _busy.value = true
        viewModelScope.launch {
            runCatching { repo.logout() }
            _busy.value = false
            onDone()
        }
    }
}

@Composable
fun SettingsScreen(
    onSwitchProfile: () -> Unit,
    onChangeServer: () -> Unit,
    onDownloads: () -> Unit,
    onSignedOut: () -> Unit,
    onBack: () -> Unit,
    // Notify me list: open a title that has landed ("movie" / "series", id, title).
    onOpenTitle: (String, Long, String) -> Unit = { _, _, _ -> },
) {
    val vm: SettingsViewModel = koinViewModel()
    val active by vm.activeProfile.collectAsState()
    val serverUrl by vm.serverUrl.collectAsState()
    val busy by vm.busy.collectAsState()
    val downloadCount by vm.downloadCount.collectAsState()
    val downloadBytes by vm.downloadBytes.collectAsState()
    val fontMult by vm.fontScaleMultiplier.collectAsState(initial = 1.0f)
    LaunchedEffect(Unit) { vm.load() }
    BackHandler { onBack() }

    Column(
        Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .verticalScroll(rememberScrollState())
            .formWidth(),
    ) {
        // Header
        Row(
            Modifier.fillMaxWidth().padding(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack) {
                Icon(Icons.Default.ArrowBack, "Back",
                    tint = MaterialTheme.colorScheme.onBackground)
            }
            Text(
                "Settings",
                style = MaterialTheme.typography.titleLarge.display(),
                color = MaterialTheme.colorScheme.primary,
            )
        }

        // Profile section
        active?.let { p ->
            Section("Profile") {
                Row(
                    Modifier.fillMaxWidth().padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        Modifier
                            .size(56.dp)
                            .clip(androidx.compose.foundation.shape.RoundedCornerShape(10.dp))
                            .background(MaterialTheme.colorScheme.surface),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (serverUrl.isNotBlank()) {
                            AsyncImage(
                                model = ImageRequest.Builder(LocalContext.current)
                                    .data(Portraits.urlFor(serverUrl, p))
                                    .crossfade(true)
                                    .build(),
                                contentDescription = p.nick,
                                modifier = Modifier.fillMaxSize(),
                            )
                        } else {
                            Text(
                                p.nick.take(1).uppercase(),
                                style = MaterialTheme.typography.titleLarge,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                    }
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            p.nick,
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onBackground,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            "Active profile",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                ListRow(Icons.Default.Person, "Switch profile", onClick = onSwitchProfile)
            }
        }

        // Fingerprint approval of TV unlocks, when this device has it on.
        run {
            val context = LocalContext.current
            val repo: KhouchRepository = org.koin.compose.koinInject()
            val scope = rememberCoroutineScope()
            var keyId by remember { mutableStateOf(com.khouch.phone.unlock.UnlockKey.keyId(context)) }
            keyId?.let { id ->
                Section("TV unlock") {
                    ListRow(Icons.Default.Lock, "Turn off fingerprint unlock") {
                        com.khouch.phone.unlock.UnlockKey.forget(context)
                        keyId = null
                        scope.launch { repo.unlockRemoveKey(id) }
                    }
                }
            }
        }

        ProfileFingerprintSection(active)

        // Notify me (adult profiles): titles to hear about when they land on Khouch.
        if (active != null && active?.kidsBirthYear == null) {
            var notifyOpen by remember { mutableStateOf(false) }
            Section("Notify me") {
                ListRow(Icons.Default.Notifications, "Notify me list", onClick = { notifyOpen = true })
            }
            if (notifyOpen) {
                com.khouch.phone.ui.notify.NotifyListSheet(
                    onOpen = { ref, title -> notifyOpen = false; onOpenTitle(ref.mode, ref.id, title) },
                    onDismiss = { notifyOpen = false },
                )
            }
        }

        // Match alerts: teams and events to follow (this profile).
        if (active != null) {
            var matchesOpen by remember { mutableStateOf(false) }
            Section("Match alerts") {
                ListRow(Icons.Default.Notifications, "Teams and events", onClick = { matchesOpen = true })
            }
            if (matchesOpen) com.khouch.phone.ui.matches.MatchAlertsSheet(onDismiss = { matchesOpen = false })
        }

        // Downloads section — count + total size live; tap opens
        // the full DownloadsScreen with per-item delete + delete-all.
        Section("Downloads") {
            ListRow(
                icon = Icons.Default.Download,
                label = if (downloadCount.isEmpty()) "No downloads yet"
                        else "${downloadCount.size} items · " +
                             com.khouch.phone.ui.downloads.formatBytes(downloadBytes),
                onClick = onDownloads,
            )
        }

        // Display size — multiplies the system font scale (applied in MainActivity).
        Section("Display") {
            Column(Modifier.padding(16.dp)) {
                Text(
                    "Display size",
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Spacer(Modifier.height(10.dp))
                val opts = listOf("Small" to 0.9f, "Default" to 1.0f, "Large" to 1.15f)
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                    opts.forEachIndexed { i, (label, m) ->
                        SegmentedButton(
                            selected = kotlin.math.abs(fontMult - m) < 0.01f,
                            onClick = { vm.setFontScaleMultiplier(m) },
                            shape = SegmentedButtonDefaults.itemShape(i, opts.size),
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) { Text(label, style = MaterialTheme.typography.labelLarge) }
                    }
                }
            }
        }

        // Background trailer previews (hero / detail header), per device.
        Section("Trailers") {
            Column(Modifier.padding(16.dp)) {
                val trailerMode by vm.trailerPlayMode.collectAsState(initial = null)
                Text(
                    "Play trailers",
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Spacer(Modifier.height(10.dp))
                val opts = TrailerPlayMode.entries
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                    opts.forEachIndexed { i, m ->
                        SegmentedButton(
                            selected = trailerMode == m,
                            onClick = { vm.setTrailerPlayMode(m) },
                            shape = SegmentedButtonDefaults.itemShape(i, opts.size),
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) { Text(m.label, style = MaterialTheme.typography.labelLarge) }
                    }
                }
            }
        }

        // Autoplay: per profile, saved on the server (kids default to stop after 2).
        if (active != null) Section("Autoplay") {
            val ap = active?.autoplay ?: com.khouch.core.data.model.AutoplaySetting()
            val apError by vm.autoplayError.collectAsState()
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        "Autoplay next episode",
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        "For ${active?.nick ?: "this profile"} on every device.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(checked = ap.next, onCheckedChange = { vm.setAutoplay(it, ap.stopAfter) })
            }
            if (ap.next) Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                Text(
                    "Stop after",
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    "Episodes in a row without a tap before \"Still watching?\"",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(10.dp))
                val opts = listOf(0, 1, 2, 3, 5)
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                    opts.forEachIndexed { i, n ->
                        SegmentedButton(
                            selected = ap.stopAfter == n,
                            onClick = { vm.setAutoplay(true, n) },
                            shape = SegmentedButtonDefaults.itemShape(i, opts.size),
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) { Text(if (n == 0) "Never" else "$n", style = MaterialTheme.typography.labelLarge) }
                    }
                }
            }
            apError?.let {
                Text(
                    it,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                )
            }
        }

        // Playback: background audio + lock-screen controls (default off).
        // Not offered on kid profiles (background audio holds the provider slot).
        if (active != null && active?.kidsBirthYear == null) Section("Playback") {
            val bgPlay by vm.backgroundPlay.collectAsState(initial = false)
            val ctx = LocalContext.current
            val notifLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
                androidx.activity.result.contract.ActivityResultContracts.RequestPermission(),
            ) { /* denied still works; only the notification is hidden */ }
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        "Keep playing in background",
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        "Continue audio with the screen off and show lock-screen controls. " +
                            "Holds your provider connection while playing.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(
                    checked = bgPlay,
                    onCheckedChange = { on ->
                        vm.setBackgroundPlay(on)
                        val granted = androidx.core.content.ContextCompat.checkSelfPermission(
                            ctx, android.Manifest.permission.POST_NOTIFICATIONS,
                        ) == android.content.pm.PackageManager.PERMISSION_GRANTED
                        if (com.khouch.core.playback.BackgroundPlayPolicy.shouldRequestPermissionOnEnable(
                                on, android.os.Build.VERSION.SDK_INT, granted)) {
                            notifLauncher.launch(android.Manifest.permission.POST_NOTIFICATIONS)
                        }
                    },
                )
            }
        }

        // Server section
        Section("Server") {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                Text(
                    "URL",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    serverUrl.ifBlank { "(not set)" },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onBackground,
                )
            }
            ListRow(Icons.Default.Settings, "Change server", onClick = onChangeServer)
        }

        // Account section
        val signOutContext = LocalContext.current
        Section("Account") {
            ListRow(
                icon = Icons.Default.Logout,
                label = if (busy) "Signing out…" else "Sign out",
                tint = MaterialTheme.colorScheme.error,
                enabled = !busy,
                onClick = {
                    // The fingerprint key belongs to this sign-in.
                    com.khouch.phone.unlock.UnlockKey.forget(signOutContext)
                    com.khouch.phone.unlock.ProfileKey.forgetAll(signOutContext)
                    vm.signOut(onSignedOut)
                },
            )
        }

        Spacer(Modifier.height(24.dp))
        Text(
            "Khouch · phone client",
            modifier = Modifier.align(Alignment.CenterHorizontally).padding(bottom = 24.dp),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

// Opening locked profiles with this phone's fingerprint (separate from TV unlock).
@Composable
private fun ProfileFingerprintSection(active: com.khouch.core.data.model.Profile?) {
    val context = LocalContext.current
    val repo: KhouchRepository = org.koin.compose.koinInject()
    val scope = rememberCoroutineScope()
    var enabled by remember { mutableStateOf(com.khouch.phone.unlock.ProfileKey.enabled(context)) }
    // The active profile, when it is PIN locked and could be turned on here.
    var offerFor by remember { mutableStateOf<com.khouch.core.data.model.Profile?>(null) }
    LaunchedEffect(active?.id) {
        offerFor = runCatching { repo.listProfiles().profiles }.getOrNull()
            ?.firstOrNull { it.id == active?.id && it.locked && it.kidsBirthYear == null }
    }
    var asking by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    val canEnable = offerFor?.takeIf { p ->
        com.khouch.phone.unlock.UnlockKey.supported(context) && enabled.none { it.first == p.id }
    }
    if (enabled.isEmpty() && canEnable == null) return
    Section("Profile unlock") {
        enabled.forEach { (profileId, nick) ->
            ListRow(Icons.Default.Lock, "Turn off fingerprint for $nick") {
                val keyId = com.khouch.phone.unlock.ProfileKey.keyId(context, profileId)
                com.khouch.phone.unlock.ProfileKey.forget(context, profileId)
                com.khouch.phone.unlock.ProfileKey.decline(context, profileId)
                enabled = com.khouch.phone.unlock.ProfileKey.enabled(context)
                if (keyId != null) scope.launch { repo.unlockRemoveKey(keyId) }
            }
        }
        canEnable?.let { p ->
            ListRow(Icons.Default.Lock, "Unlock ${p.nick} with fingerprint") { message = ""; busy = false; asking = true }
        }
    }
    if (asking) canEnable?.let { p ->
        com.khouch.phone.unlock.ProfileFingerprintDialog(
            nick = p.nick,
            busy = busy,
            message = message,
            onAccept = { pin ->
                busy = true
                scope.launch {
                    try {
                        com.khouch.phone.unlock.ProfileKey.enable(context.applicationContext, repo, p.id, p.nick, pin)
                        enabled = com.khouch.phone.unlock.ProfileKey.enabled(context)
                        asking = false
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        message = com.khouch.core.data.api.httpRefusal(e)
                            ?.let { com.khouch.core.data.api.ProfileLock.pinMessage(it.second) }
                            ?: "Couldn't turn on fingerprint unlock"
                    }
                    busy = false
                }
            },
            onDecline = { asking = false },
        )
    }
}

@Composable
private fun Section(title: String, content: @Composable () -> Unit) {
    Text(
        title.uppercase(),
        style = MaterialTheme.typography.labelMedium.display(),
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 16.dp, top = 16.dp, bottom = 4.dp),
    )
    Surface(
        color = MaterialTheme.colorScheme.surface,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp),
        shape = androidx.compose.foundation.shape.RoundedCornerShape(8.dp),
    ) {
        Column { content() }
    }
}

@Composable
private fun ListRow(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    tint: androidx.compose.ui.graphics.Color = MaterialTheme.colorScheme.onSurface,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(enabled = enabled, onClick = onClick)
            .heightIn(min = 52.dp)
            .padding(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, Modifier.size(24.dp), tint = tint)
        Spacer(Modifier.width(12.dp))
        Text(
            label,
            style = MaterialTheme.typography.bodyLarge,
            color = tint,
        )
    }
}
