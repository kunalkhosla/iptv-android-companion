package com.khouch.tv.ui.main

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Search
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Card
import androidx.tv.material3.CardDefaults
import androidx.tv.material3.Icon
import androidx.tv.material3.Surface
import androidx.tv.material3.SurfaceDefaults
import androidx.tv.material3.Text
import androidx.compose.runtime.collectAsState
import com.khouch.tv.data.repo.KhouchRepository
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.produceState
import androidx.compose.ui.draw.clip
import com.khouch.tv.data.model.Profile
import com.khouch.tv.data.profile.Portraits
import com.khouch.tv.ui.home.LibraryHub
import com.khouch.tv.ui.home.MixedHome
import com.khouch.tv.ui.home.HomeRails
import com.khouch.tv.ui.main.NavTab
import com.khouch.tv.ui.theme.KhouchColors
import com.khouch.tv.ui.theme.TvDimens
import org.koin.compose.koinInject

// Top-level scaffold for the browsing UI: Home / Movies / Series / Live / Library tabs,
// search + profile avatar (menu: Switch profile, Settings) on the right.
@Composable
fun MainScreen(
    onPlay: (mode: String, id: Long) -> Unit,
    // A past programme on a catch-up channel (epoch seconds).
    onReplayLive: (id: Long, startSec: Long) -> Unit = { _, _ -> },
    onOpenDetail: (mode: String, id: Long) -> Unit,
    onOpenDiskSeries: (id: Long) -> Unit,
    onSearch: () -> Unit,
    onSettings: () -> Unit,
    onSwitchProfile: () -> Unit,
    onOpenCollection: (id: Long, name: String) -> Unit = { _, _ -> },
    onMovieNight: () -> Unit = {},
) {
    var saved by rememberSaveable { mutableStateOf("home") }
    var libSection by rememberSaveable { mutableStateOf("mylist") }
    val repo: KhouchRepository = koinInject()
    val diskEnabled by repo.diskEnabled.collectAsState()
    val profile by repo.profile.collectAsState()
    val kid = isKidProfile(profile)
    val tabs = remember(kid) { navTabs(kid) }
    val mode = resolveTab(saved, tabs)
    val serverUrl by produceState("") { value = runCatching { repo.currentServerUrl() }.getOrDefault("") }

    // BACK from any tab other than Home goes to Home; from Home the activity exits.
    // Registered first so deeper handlers (scroll-to-top, guide) win.
    BackHandler(enabled = backTarget(mode) != null) { saved = backTarget(mode) ?: "home" }

    Surface(
        modifier = Modifier.fillMaxSize(),
        colors = SurfaceDefaults.colors(
            containerColor = KhouchColors.Bg,
            contentColor = KhouchColors.Fg,
        ),
    ) {
        Column(modifier = Modifier.fillMaxSize()) {

            TopBar(
                tabs = tabs,
                activeMode = mode,
                onModeChange = { saved = it },
                onSearch = onSearch,
                profile = profile,
                serverUrl = serverUrl,
                onSettings = onSettings,
                onSwitchProfile = onSwitchProfile,
                onMovieNight = onMovieNight,
            )

            Box(modifier = Modifier.fillMaxSize()) {
                when (mode) {
                    "home" -> MixedHome(
                        kid = kid,
                        onPlay = { m, id -> onPlay(m, id) },
                        onOpenDetail = { m, id -> onOpenDetail(m, id) },
                        onPlayLive = { id -> onPlay("live", id.toLong()) },
                        onSeeAll = { libSection = "history"; saved = "library" },
                        onOpenCollection = onOpenCollection,
                    )
                    "live" -> com.khouch.tv.ui.live.LiveLanding(
                        onPlay = { id -> onPlay("live", id.toLong()) },
                        onReplay = { id, startSec -> onReplayLive(id.toLong(), startSec) },
                    )
                    "movie", "series" -> HomeRails(
                        mode = mode,
                        onPlay = { id -> onPlay(mode, id) },
                        onOpenDetail = { id -> onOpenDetail(mode, id) },
                        kid = kid,
                        onOpenCollection = onOpenCollection,
                    )
                    "library" -> LibraryHub(
                        tabs = libraryTabs(kid, diskEnabled),
                        kid = kid,
                        section = libSection,
                        onSection = { libSection = it },
                        onPlay = { m, id -> onPlay(m, id) },
                        onOpenDetail = { m, id -> onOpenDetail(m, id) },
                        onOpenDiskSeries = onOpenDiskSeries,
                    )
                }
            }
        }
    }
}

@Composable
private fun TopBar(
    tabs: List<NavTab>,
    activeMode: String,
    onModeChange: (String) -> Unit,
    onSearch: () -> Unit,
    profile: Profile?,
    serverUrl: String,
    onSettings: () -> Unit,
    onSwitchProfile: () -> Unit,
    onMovieNight: () -> Unit,
) {
    var menu by remember { mutableStateOf(false) }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(KhouchColors.Bg)
            .padding(horizontal = TvDimens.SafeH, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // Brand lockup: the couch + play tile and the KHOUCH wordmark.
        Row(verticalAlignment = Alignment.CenterVertically) {
            androidx.compose.foundation.Image(
                painter = androidx.compose.ui.res.painterResource(
                    id = com.khouch.tv.R.drawable.brand_mark,
                ),
                contentDescription = null,
                modifier = Modifier.size(30.dp),
            )
            Spacer(Modifier.width(10.dp))
            Text("KHOUCH", color = KhouchColors.Fg, fontSize = 24.sp, style = com.khouch.tv.ui.theme.KhouchDisplay)
        }
        Spacer(Modifier.width(28.dp))

        // UP from the content lands on the active tab, not the tab that happens to sit
        // above the focused element.
        val activeTab = remember { FocusRequester() }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .focusProperties {
                    enter = { dir -> if (dir == FocusDirection.Up || dir == FocusDirection.Down) activeTab else FocusRequester.Default }
                }
                .focusGroup(),
        ) {
            tabs.forEach { t ->
                ModeChip(
                    t.id, t.label, activeMode, onModeChange,
                    modifier = if (t.id == activeMode) Modifier.focusRequester(activeTab) else Modifier,
                )
            }
        }

        Spacer(Modifier.weight(1f))

        IconChip(onClick = onMovieNight, content = {
            Text("Movie night", fontSize = 15.sp, maxLines = 1, modifier = Modifier.padding(horizontal = 8.dp))
        })
        Spacer(Modifier.width(12.dp))
        IconChip(onClick = onSearch, content = {
            Icon(
                imageVector = Icons.Outlined.Search,
                contentDescription = "Search",
                tint = androidx.tv.material3.LocalContentColor.current,
                modifier = Modifier.size(24.dp),
            )
        })
        Spacer(Modifier.width(12.dp))
        IconChip(onClick = { menu = true }, content = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                ProfileAvatar(profile, serverUrl, 28.dp)
                profile?.nick?.let {
                    Spacer(Modifier.width(8.dp))
                    Text(it, fontSize = 15.sp, maxLines = 1, modifier = Modifier.padding(end = 6.dp))
                }
            }
        })
    }
    if (menu) {
        androidx.compose.ui.window.Dialog(onDismissRequest = { menu = false }) {
            Column(
                modifier = Modifier
                    .background(KhouchColors.Bg2, androidx.compose.foundation.shape.RoundedCornerShape(16.dp))
                    .border(1.dp, KhouchColors.Line, androidx.compose.foundation.shape.RoundedCornerShape(16.dp))
                    .padding(20.dp)
                    .width(320.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(profile?.nick ?: "Profile", color = KhouchColors.Fg, fontSize = 20.sp)
                val first = remember { androidx.compose.ui.focus.FocusRequester() }
                MenuItem("Switch profile", Modifier.focusRequester(first)) { menu = false; onSwitchProfile() }
                MenuItem("Settings") { menu = false; onSettings() }
                LaunchedEffect(Unit) { runCatching { first.requestFocus() } }
            }
        }
    }
}

@Composable
private fun MenuItem(label: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Card(
        onClick = onClick,
        colors = com.khouch.tv.ui.common.chipColors(idle = Color.Transparent),
        border = com.khouch.tv.ui.common.KhouchChipBorder(),
        modifier = modifier.fillMaxWidth(),
    ) {
        Text(label, fontSize = 17.sp, modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp))
    }
}

@Composable
private fun ProfileAvatar(profile: Profile?, serverUrl: String, size: androidx.compose.ui.unit.Dp) {
    val portraitId = remember(profile?.id, profile?.avatar, profile?.nick) {
        profile?.avatar?.takeIf { it in Portraits.IDS } ?: Portraits.pickForNick(profile?.nick)
    }
    Box(
        modifier = Modifier.size(size).clip(androidx.compose.foundation.shape.CircleShape).background(KhouchColors.Bg3),
        contentAlignment = Alignment.Center,
    ) {
        if (serverUrl.isNotBlank()) {
            coil3.compose.AsyncImage(
                model = coil3.request.ImageRequest.Builder(androidx.compose.ui.platform.LocalContext.current)
                    .data("${serverUrl.trimEnd('/')}/portraits/$portraitId.svg").build(),
                contentDescription = profile?.nick,
                contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            Text((profile?.nick ?: "?").take(1).uppercase(), fontSize = 14.sp)
        }
    }
}

@Composable
private fun ModeChip(
    id: String,
    label: String,
    activeMode: String,
    onModeChange: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val isActive = id == activeMode
    Card(
        onClick = { onModeChange(id) },
        // Active tab = accent tint; focus = the solid focus fill, so only one tab is ever filled.
        colors = com.khouch.tv.ui.common.chipColors(selected = isActive, idle = Color.Transparent, idleContent = KhouchColors.FgDim),
        border = com.khouch.tv.ui.common.KhouchChipBorder(),
        modifier = modifier.padding(horizontal = 5.dp),
    ) {
        Text(
            label,
            fontSize = 16.sp,
            fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 3.dp),
        )
    }
}

@Composable
private fun IconChip(onClick: () -> Unit, content: @Composable () -> Unit) {
    Card(
        onClick = onClick,
        colors = com.khouch.tv.ui.common.chipColors(idle = Color.Transparent),
        border = com.khouch.tv.ui.common.KhouchChipBorder(),
    ) {
        Box(
            modifier = Modifier.padding(5.dp),
            contentAlignment = Alignment.Center,
        ) { content() }
    }
}
