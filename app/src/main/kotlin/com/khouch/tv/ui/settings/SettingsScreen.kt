package com.khouch.tv.ui.settings

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import com.khouch.tv.ui.common.KeepVisibleScroll
import com.khouch.tv.ui.common.trapHorizontalFocus
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.tv.material3.Card
import androidx.tv.material3.CardDefaults
import androidx.tv.material3.Surface
import androidx.tv.material3.SurfaceDefaults
import androidx.tv.material3.Text
import coil3.SingletonImageLoader
import com.khouch.tv.BuildConfig
import com.khouch.tv.data.api.ApiFactory
import com.khouch.tv.data.repo.KhouchRepository
import com.khouch.tv.ui.theme.KhouchColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koin.androidx.compose.koinViewModel
import org.koin.compose.koinInject

class SettingsViewModel(
    private val repo: KhouchRepository,
    private val userPrefs: com.khouch.tv.data.prefs.UserPrefs,
    private val apiFactory: ApiFactory,
    private val appContext: android.content.Context,
) : ViewModel() {
    val profile = repo.profile
    val audioMode = userPrefs.audioMode
    val tilePreviews = userPrefs.tilePreviews
    val previewSound = userPrefs.previewSound
    val previewDwellMs = userPrefs.tilePreviewDwellMs
    fun setTilePreviews(v: Boolean) { viewModelScope.launch { runCatching { userPrefs.setTilePreviews(v) } } }
    fun setPreviewSound(v: Boolean) { viewModelScope.launch { runCatching { userPrefs.setPreviewSound(v) } } }
    fun setPreviewDwellMs(v: Long) { viewModelScope.launch { runCatching { userPrefs.setTilePreviewDwellMs(v) } } }
    // Per-device subtitle look.
    val subtitleStyle = userPrefs.subtitleStyle
    fun setSubtitleSize(i: Int) { viewModelScope.launch { runCatching { userPrefs.setSubtitleSize(i) } } }
    fun setSubtitleBackground(k: String) { viewModelScope.launch { runCatching { userPrefs.setSubtitleBackground(k) } } }
    fun setSubtitleColor(k: String) { viewModelScope.launch { runCatching { userPrefs.setSubtitleColor(k) } } }
    // Per-profile autoplay (server-stored; the profile flow carries the saved value).
    fun setAutoplay(next: Boolean, stopAfter: Int) {
        viewModelScope.launch {
            runCatching { repo.setAutoplay(next, stopAfter) }
                .onFailure { _toast.value = com.khouch.tv.ui.live.friendlyError(it, "save autoplay") }
        }
    }
    private val _toast = MutableStateFlow<String?>(null)
    val toast = _toast.asStateFlow()
    private val _cacheSize = MutableStateFlow("…")
    val cacheSize = _cacheSize.asStateFlow()
    private val _serverSha = MutableStateFlow<String?>(null)
    val serverSha = _serverSha.asStateFlow()
    private val _serverUrl = MutableStateFlow<String>("")
    val serverUrl = _serverUrl.asStateFlow()

    init {
        viewModelScope.launch {
            _serverUrl.value = userPrefs.serverUrlOnce()
            refreshCacheSize()
            runCatching { repo.probeHealth() }.onSuccess { _serverSha.value = it.sha }
        }
    }

    fun pickAudioMode(mode: String) {
        viewModelScope.launch {
            runCatching { userPrefs.setAudioMode(mode) }
                .onSuccess {
                    _toast.value = if (mode == "surround")
                        "Surround 5.1 (E-AC3) — takes effect on next playback"
                    else
                        "Stereo (AAC) — takes effect on next playback"
                }
                .onFailure { _toast.value = "Couldn't save audio mode" }
        }
    }

    fun clearRecents() {
        viewModelScope.launch {
            runCatching { repo.clearAllRecents() }
                .onSuccess { _toast.value = "Continue Watching cleared" }
                .onFailure { _toast.value = com.khouch.tv.ui.live.friendlyError(it, "clear that") }
        }
    }

    fun refreshCacheSize() {
        viewModelScope.launch {
            _cacheSize.value = withContext(Dispatchers.IO) {
                val coilBytes = runCatching {
                    SingletonImageLoader.get(appContext).diskCache?.size ?: 0L
                }.getOrDefault(0L)
                val okhttpBytes = runCatching { apiFactory.httpCache.size() }.getOrDefault(0L)
                formatBytes(coilBytes + okhttpBytes)
            }
        }
    }

    fun clearCaches() {
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                runCatching { SingletonImageLoader.get(appContext).diskCache?.clear() }
                runCatching { apiFactory.httpCache.evictAll() }
            }
            _toast.value = "Image + HTTP caches cleared"
            refreshCacheSize()
        }
    }

    fun signOut(onDone: () -> Unit) {
        viewModelScope.launch {
            runCatching { repo.logout() }
            onDone()
        }
    }

    companion object {
        fun formatBytes(b: Long): String = when {
            b < 1024 -> "$b B"
            b < 1024 * 1024 -> "${b / 1024} KB"
            b < 1024 * 1024 * 1024 -> "${b / (1024 * 1024)} MB"
            else -> "%.1f GB".format(b / (1024.0 * 1024 * 1024))
        }
    }
}

@Composable
fun SettingsScreen(
    onSwitchProfile: () -> Unit,
    onSignOut: () -> Unit,
    onBack: () -> Unit,
    // Notify me list: open a title that has landed on Khouch ("movie" / "series", id).
    onOpenTitle: (String, Long) -> Unit = { _, _ -> },
) {
    val vm: SettingsViewModel = koinViewModel()
    val profile by vm.profile.collectAsState()
    val audioMode by vm.audioMode.collectAsState(initial = "stereo")
    val tilePreviews by vm.tilePreviews.collectAsState(initial = true)
    val previewSound by vm.previewSound.collectAsState(initial = true)
    val previewDwellMs by vm.previewDwellMs.collectAsState(initial = com.khouch.tv.playback.TilePreviewLogic.DEFAULT_DWELL_MS)
    val subStyle by vm.subtitleStyle.collectAsState(initial = com.khouch.tv.playback.SubtitleStyle())
    val autoplay = profile?.autoplay ?: com.khouch.tv.data.model.AutoplaySetting()
    val toast by vm.toast.collectAsState()
    val cacheSize by vm.cacheSize.collectAsState()
    val serverSha by vm.serverSha.collectAsState()
    val serverUrl by vm.serverUrl.collectAsState()
    val firstFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { firstFocus.requestFocus() } }
    BackHandler { onBack() }

    Surface(
        modifier = Modifier.fillMaxSize(),
        colors = SurfaceDefaults.colors(
            containerColor = KhouchColors.Bg,
            contentColor = KhouchColors.Fg,
        ),
    ) {
        // Keep-visible: the TV's pivot scrolled the page on every focus move, so the
        // "Settings" title sat half off screen even with focus on the first chip.
        KeepVisibleScroll { _ ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 64.dp, vertical = 48.dp)
                .verticalScroll(rememberScrollState())
                .width(560.dp),
        ) {
            Text("Settings", color = KhouchColors.Fg, fontSize = 28.sp, style = com.khouch.tv.ui.theme.KhouchDisplay)
            Spacer(Modifier.height(8.dp))
            Text(
                "Signed in as ${profile?.nick ?: "—"}",
                color = KhouchColors.FgDim,
                fontSize = 16.sp,
            )

            // ── Playback ──
            Spacer(Modifier.height(32.dp))
            SectionHeader("Playback")
            Text(
                "Stereo works everywhere. Choose Surround 5.1 only if your TV is connected to a home-theatre receiver.",
                color = KhouchColors.FgDim,
                fontSize = 16.sp,
            )
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                AudioChip(
                    label = "Surround 5.1",
                    selected = audioMode == "surround",
                    onClick = { vm.pickAudioMode("surround") },
                )
                AudioChip(
                    label = "Stereo",
                    selected = audioMode == "stereo",
                    onClick = { vm.pickAudioMode("stereo") },
                )
            }

            // ── Previews ──
            Spacer(Modifier.height(32.dp))
            SectionHeader("Previews")
            Text(
                "Rest on a poster in Home, Movies or Series and it opens into a short preview.",
                color = KhouchColors.FgDim,
                fontSize = 16.sp,
            )
            Spacer(Modifier.height(8.dp))
            SettingRow("Tile previews") {
                AudioChip(label = "On", selected = tilePreviews, onClick = { vm.setTilePreviews(true) })
                AudioChip(label = "Off", selected = !tilePreviews, onClick = { vm.setTilePreviews(false) })
            }
            Spacer(Modifier.height(8.dp))
            SettingRow("Preview sound") {
                AudioChip(label = "On", selected = previewSound, onClick = { vm.setPreviewSound(true) })
                AudioChip(label = "Off", selected = !previewSound, onClick = { vm.setPreviewSound(false) })
            }
            Spacer(Modifier.height(8.dp))
            SettingRow("Start after") {
                for (ms in com.khouch.tv.playback.TilePreviewLogic.DWELL_CHOICES_MS) {
                    AudioChip(label = "%.1f s".format(java.util.Locale.US, ms / 1000.0), selected = previewDwellMs == ms, onClick = { vm.setPreviewDwellMs(ms) })
                }
            }

            // ── Phone remote ──
            Spacer(Modifier.height(32.dp))
            SectionHeader("Phone remote")
            Text(
                "\"Play on TV\" in the phone app lists this TV by this name.",
                color = KhouchColors.FgDim,
                fontSize = 16.sp,
            )
            Spacer(Modifier.height(8.dp))
            val remotePrefs: com.khouch.tv.data.prefs.UserPrefs = org.koin.compose.koinInject()
            val remote: com.khouch.tv.remote.TvRemote = org.koin.compose.koinInject()
            val customName by remotePrefs.deviceName.collectAsState(initial = "")
            val tvName = customName.ifBlank { remote.systemName() }
            var nameOpen by remember { mutableStateOf(false) }
            val nameScope = androidx.compose.runtime.rememberCoroutineScope()
            SettingsAction(label = "TV name: $tvName", onClick = { nameOpen = true })
            if (nameOpen) {
                com.khouch.tv.remote.TvNameDialog(
                    initial = tvName,
                    onSave = { n -> nameOpen = false; nameScope.launch { remotePrefs.setDeviceName(n) } },
                    onDismiss = { nameOpen = false },
                )
            }

            // ── Account ──
            Spacer(Modifier.height(32.dp))
            SectionHeader("Account")
            SettingsAction(
                label = "Switch profile",
                focusRequester = firstFocus,
                onClick = onSwitchProfile,
            )
            Spacer(Modifier.height(8.dp))
            SettingsAction(label = "Sign out", onClick = { vm.signOut(onSignOut) })

            // ── Notify me (adult profiles) ──
            if (profile != null && profile?.kidsBirthYear == null) {
                var notifyOpen by remember { mutableStateOf(false) }
                Spacer(Modifier.height(32.dp))
                SectionHeader("Notify me")
                Text(
                    "Titles Khouch doesn't have yet. They show up in Now on Khouch when they land.",
                    color = KhouchColors.FgDim,
                    fontSize = 16.sp,
                )
                Spacer(Modifier.height(8.dp))
                SettingsAction(label = "Notify me list", onClick = { notifyOpen = true })
                if (notifyOpen) {
                    com.khouch.tv.ui.notify.NotifyListDialog(
                        onOpen = { ref -> notifyOpen = false; onOpenTitle(ref.mode, ref.id) },
                        onDismiss = { notifyOpen = false },
                    )
                }
            }

            // ── Match alerts (this profile) ──
            if (profile != null) {
                var matchesOpen by remember { mutableStateOf(false) }
                Spacer(Modifier.height(32.dp))
                SectionHeader("Match alerts")
                Text(
                    "Teams and events to follow. Upcoming matches show on Live.",
                    color = KhouchColors.FgDim,
                    fontSize = 16.sp,
                )
                Spacer(Modifier.height(8.dp))
                SettingsAction(label = "Teams and events", onClick = { matchesOpen = true })
                if (matchesOpen) com.khouch.tv.ui.matches.MatchAlertsDialog(onDismiss = { matchesOpen = false })
            }

            // ── Autoplay (this profile, saved on the server) ──
            if (profile != null) {
                Spacer(Modifier.height(32.dp))
                SectionHeader("Autoplay")
                Text(
                    "For ${profile?.nick ?: "this profile"} on every device. After that many episodes in a row " +
                        "with no button pressed, the next one waits behind \"Still watching?\".",
                    color = KhouchColors.FgDim,
                    fontSize = 16.sp,
                )
                Spacer(Modifier.height(8.dp))
                SettingRow("Next episode") {
                    AudioChip(label = "Autoplay", selected = autoplay.next, onClick = { vm.setAutoplay(true, autoplay.stopAfter) })
                    AudioChip(label = "Off", selected = !autoplay.next, onClick = { vm.setAutoplay(false, autoplay.stopAfter) })
                }
                if (autoplay.next) {
                    Spacer(Modifier.height(8.dp))
                    SettingRow("Stop after") {
                        for (n in AUTOPLAY_STOP_CHOICES) {
                            AudioChip(
                                label = if (n == 0) "Never" else "$n",
                                selected = autoplay.stopAfter == n,
                                onClick = { vm.setAutoplay(true, n) },
                            )
                        }
                    }
                }
            }

            // ── Subtitles (this TV) ──
            Spacer(Modifier.height(32.dp))
            SectionHeader("Subtitles")
            SettingRow("Size") {
                com.khouch.tv.playback.SubtitleStyle.SIZES.forEachIndexed { i, (name, _) ->
                    AudioChip(label = name, selected = subStyle.sizeIdx == i, onClick = { vm.setSubtitleSize(i) })
                }
            }
            Spacer(Modifier.height(8.dp))
            SettingRow("Background") {
                for ((key, name) in com.khouch.tv.playback.SubtitleStyle.BACKGROUNDS) {
                    AudioChip(label = name, selected = subStyle.background == key, onClick = { vm.setSubtitleBackground(key) })
                }
            }
            Spacer(Modifier.height(8.dp))
            SettingRow("Text colour") {
                for ((key, name, _) in com.khouch.tv.playback.SubtitleStyle.COLORS) {
                    AudioChip(label = name, selected = subStyle.color == key, onClick = { vm.setSubtitleColor(key) })
                }
            }
            Spacer(Modifier.height(12.dp))
            SubtitleSample(subStyle)

            // ── Privacy ──
            Spacer(Modifier.height(32.dp))
            SectionHeader("Privacy")
            Text(
                "Wipes Continue Watching (recents + saved positions) " +
                    "for the current profile across all clients (web + TV).",
                color = KhouchColors.FgDim,
                fontSize = 16.sp,
            )
            Spacer(Modifier.height(8.dp))
            SettingsAction(
                label = "Clear Continue Watching",
                onClick = { vm.clearRecents() },
            )

            // ── Storage ──
            Spacer(Modifier.height(32.dp))
            SectionHeader("Storage")
            Text(
                "Saved images and pages. Clearing frees space; they download again when needed.",
                color = KhouchColors.FgDim,
                fontSize = 16.sp,
            )
            Spacer(Modifier.height(8.dp))
            SettingsAction(
                label = "Clear cache · $cacheSize",
                onClick = { vm.clearCaches() },
            )

            // ── About ──
            Spacer(Modifier.height(32.dp))
            SectionHeader("About")
            InfoLine("App version", "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
            InfoLine("Server", serverUrl.ifBlank { "—" })
            InfoLine("Server build", serverSha ?: "—")
            InfoLine("Profile", profile?.nick ?: "—")

            toast?.let {
                Spacer(Modifier.height(16.dp))
                Text(it, color = KhouchColors.Accent, fontSize = 16.sp)
            }
            Spacer(Modifier.height(32.dp))
        }
        }
    }
}

/** Same choices as the web profile editor (iptv-webui lib/autoplay.js). */
private val AUTOPLAY_STOP_CHOICES = listOf(0, 1, 2, 3, 5)

// A live sample of the chosen subtitle look on a mid-grey "picture".
@Composable
private fun SubtitleSample(st: com.khouch.tv.playback.SubtitleStyle) {
    androidx.compose.foundation.layout.Box(
        modifier = Modifier
            .width(560.dp)
            .height(96.dp)
            .background(
                androidx.compose.ui.graphics.Brush.horizontalGradient(
                    listOf(androidx.compose.ui.graphics.Color(0xFF5A6B7A), androidx.compose.ui.graphics.Color(0xFFC9B79C)),
                ),
                androidx.compose.foundation.shape.RoundedCornerShape(12.dp),
            ),
        contentAlignment = androidx.compose.ui.Alignment.Center,
    ) {
        Text(
            "The quick brown fox",
            color = androidx.compose.ui.graphics.Color(st.textArgb),
            fontSize = st.sizeSp.sp,
            style = androidx.compose.ui.text.TextStyle(
                shadow = if (st.shadow) androidx.compose.ui.graphics.Shadow(
                    color = androidx.compose.ui.graphics.Color.Black,
                    offset = androidx.compose.ui.geometry.Offset(1.5f, 1.5f),
                    blurRadius = 4f,
                ) else null,
            ),
            modifier = Modifier
                .background(androidx.compose.ui.graphics.Color(st.backgroundArgb), androidx.compose.foundation.shape.RoundedCornerShape(4.dp))
                .padding(horizontal = 7.dp, vertical = 2.dp),
        )
    }
}

@Composable
private fun InfoLine(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
    ) {
        Text(label, color = KhouchColors.FgDim, fontSize = 16.sp, modifier = Modifier.width(120.dp))
        Text(value, color = KhouchColors.Fg, fontSize = 16.sp)
    }
}

// A labelled row of choice chips (one horizontal focus row).
@Composable
private fun SettingRow(label: String, chips: @Composable () -> Unit) {
    Row(
        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier.trapHorizontalFocus(),
    ) {
        Text(label, color = KhouchColors.Fg, fontSize = 16.sp, modifier = Modifier.width(140.dp))
        chips()
    }
}

@Composable
private fun SectionHeader(label: String) {
    Text(
        label.uppercase(),
        color = KhouchColors.FgDim,
        fontSize = 16.sp,
        style = com.khouch.tv.ui.theme.KhouchDisplay,
        modifier = Modifier.padding(bottom = 8.dp),
    )
}

@Composable
private fun SettingsAction(
    label: String,
    focusRequester: FocusRequester? = null,
    onClick: () -> Unit,
) {
    Card(
        onClick = onClick,
        colors = com.khouch.tv.ui.common.chipColors(),
        shape = CardDefaults.shape(androidx.compose.foundation.shape.RoundedCornerShape(12.dp)),
        border = com.khouch.tv.ui.common.KhouchChipBorder(),
        modifier = Modifier
            .width(360.dp)
            .let { if (focusRequester != null) it.focusRequester(focusRequester) else it },
    ) {
        Text(
            label,
            fontSize = 14.sp,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
        )
    }
}

@Composable
private fun AudioChip(label: String, selected: Boolean, onClick: () -> Unit) {
    Card(
        onClick = onClick,
        shape = CardDefaults.shape(androidx.compose.foundation.shape.RoundedCornerShape(12.dp)),
        border = com.khouch.tv.ui.common.KhouchChipBorder(),
        colors = com.khouch.tv.ui.common.chipColors(selected),
    ) {
        Text(
            label,
            fontSize = 16.sp,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
        )
    }
}

