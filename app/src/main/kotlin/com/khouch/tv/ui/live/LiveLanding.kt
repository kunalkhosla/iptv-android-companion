package com.khouch.tv.ui.live

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Card
import androidx.tv.material3.CardDefaults
import androidx.tv.material3.Text
import com.khouch.tv.data.model.Stream
import com.khouch.tv.ui.common.KhouchCardBorder
import com.khouch.tv.ui.common.PanelImage
import com.khouch.tv.ui.common.trapHorizontalFocus
import com.khouch.tv.ui.guide.GuideEpgCache
import com.khouch.tv.ui.guide.TvGuideScreen
import com.khouch.tv.ui.guide.TvGuideViewModel
import com.khouch.tv.ui.theme.KhouchColors
import kotlinx.coroutines.delay
import org.koin.androidx.compose.koinViewModel

/**
 * Live tab: the full time-grid guide is the landing view (its chip strip has
 * "★ Favorites"; hold OK on a channel to star it). Browsing never opens
 * streams; EPG calls are tiny JSON lookups.
 */
@Composable
fun LiveLanding(onPlay: (Int) -> Unit, onReplay: (Int, Long) -> Unit) {
    Column(Modifier.fillMaxSize()) {
        com.khouch.tv.ui.matches.UpcomingMatchesRow(onPlay)
        Box(Modifier.weight(1f).fillMaxWidth()) { TvGuideScreen(onPlay = onPlay, onReplay = onReplay) }
    }
}

@Composable
private fun TileRow(
    list: List<Stream>, favs: Set<Long>, vm: TvGuideViewModel,
    onPlay: (Int) -> Unit, toggle: (Stream) -> Unit, onFocus: (Boolean) -> Unit,
    lastPlayed: Int?, restoreFocus: androidx.compose.ui.focus.FocusRequester,
) {
    LazyRow(
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        contentPadding = PaddingValues(horizontal = com.khouch.tv.ui.theme.TvDimens.SafeH, vertical = 8.dp),
        modifier = Modifier.trapHorizontalFocus(),
    ) {
        items(list, key = { it.id }) { s ->
            Box(Modifier.width(232.dp)) {
                ChannelTile(s, s.id in favs, vm, { onPlay(s.id.toInt()) }, { toggle(s) }, onFocus,
                    if (s.id.toInt() == lastPlayed) restoreFocus else null)
            }
        }
    }
}

@Composable
private fun ChannelTile(
    stream: Stream, isFav: Boolean, vm: TvGuideViewModel,
    onPlay: () -> Unit, onToggleFav: () -> Unit, onFocus: (Boolean) -> Unit,
    focusReq: androidx.compose.ui.focus.FocusRequester? = null,
) {
    val id = stream.id.toInt()
    val hasEpg = !stream.epgChannelId.isNullOrBlank()
    val programs by remember(id) { GuideEpgCache.flow(id) }.collectAsState()
    var gaveUp by remember(id) { mutableStateOf(false) }
    LaunchedEffect(id) {
        if (hasEpg) {
            if (!GuideEpgCache.hasFetched(id)) { delay(150); GuideEpgCache.fetch(vm.repository, id) }
            delay(3000)
        }
        gaveUp = true
    }
    val nn = remember(programs) { nowNext(programs, System.currentTimeMillis()) }

    var longFired by remember(id) { mutableStateOf(false) }
    Card(
        onClick = onPlay,
        colors = CardDefaults.colors(
            containerColor = KhouchColors.Bg2, contentColor = KhouchColors.Fg,
            focusedContainerColor = KhouchColors.Bg3,
        ),
        border = KhouchCardBorder(),
        glow = com.khouch.tv.ui.common.KhouchCardGlow(),
        scale = com.khouch.tv.ui.common.KhouchCardScale(1.04f),
        modifier = Modifier
            .fillMaxWidth()
            .let { if (focusReq != null) it.focusRequester(focusReq) else it }
            .onFocusChanged { onFocus(it.isFocused) }
            .onPreviewKeyEvent { e ->
                if (e.key != Key.DirectionCenter && e.key != Key.Enter) return@onPreviewKeyEvent false
                when (e.type) {
                    KeyEventType.KeyDown -> when {
                        e.nativeKeyEvent.repeatCount == 0 -> { longFired = false; false }
                        e.nativeKeyEvent.repeatCount == 1 -> { onToggleFav(); longFired = true; true }
                        else -> longFired
                    }
                    KeyEventType.KeyUp -> if (longFired) { longFired = false; true } else false
                    else -> false
                }
            },
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.width(56.dp).height(56.dp).clip(RoundedCornerShape(8.dp))) {
                    PanelImage(
                        url = stream.icon,
                        fallbackText = normalizeChannelName(stream.name).take(2).uppercase(),
                        modifier = Modifier.fillMaxSize(),
                    )
                }
                Spacer(Modifier.width(10.dp))
                Text(
                    normalizeChannelName(stream.name), color = KhouchColors.Fg, fontSize = 16.sp,
                    maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
                )
                if (isFav) Text("★", color = KhouchColors.Accent, fontSize = 18.sp)
            }
            Spacer(Modifier.height(8.dp))
            val nowTitle = nn.now?.title?.takeIf { it.isNotBlank() }
            when {
                nowTitle != null -> {
                    Text(nowTitle, color = KhouchColors.Fg, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Spacer(Modifier.height(6.dp))
                    Box(Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp)).background(KhouchColors.Track)) {
                        Box(Modifier.fillMaxWidth(nn.progress ?: 0f).height(4.dp).background(KhouchColors.Accent))
                    }
                }
                gaveUp || programs.isNotEmpty() ->
                    Text("No guide data", color = KhouchColors.FgDim, fontSize = 14.sp, maxLines = 1)
                else -> Text(" ", fontSize = 14.sp, maxLines = 1)
            }
        }
    }
}

/** Home "Live now": 3-6 channel tiles (favourites first, then channels with guide data). Adults only. */
@Composable
fun LiveNowRow(onPlay: (Int) -> Unit) {
    val vm: TvGuideViewModel = koinViewModel()
    val streams by vm.streamsByMode.collectAsState()
    val userState by vm.userState.collectAsState()
    // The guide index is heavy on this hardware: let Home paint first.
    LaunchedEffect(Unit) { delay(1500); vm.load() }
    val allLive = streams["live"].orEmpty()
    val favs = remember(userState.favorites) { userState.favorites["live"].orEmpty().toSet() }
    val picks = remember(allLive, favs, userState.filter) {
        val onboarded = userState.filter?.onboarded == true
        val groups = userState.filter?.groups?.get("live").orEmpty().toSet()
        val pool = if (!onboarded || groups.isEmpty()) allLive
        else allLive.filter { s -> s.tags.any { it in groups } }
        liveNowPicks(pool.ifEmpty { allLive }, favs)
    }
    if (picks.isEmpty()) return
    val toggle: (Stream) -> Unit = { s -> vm.toggleFavorite(s.id.toInt()) }
    // Full-width row (padding as contentPadding): tiles scroll off the screen edge instead
    // of being cut at the safe-area inset.
    Column(Modifier.fillMaxWidth()) {
        Text("Live now", color = KhouchColors.Fg, fontSize = 19.sp, style = com.khouch.tv.ui.theme.KhouchDisplay,
            modifier = Modifier.padding(start = com.khouch.tv.ui.theme.TvDimens.SafeH, bottom = 2.dp))
        TileRow(picks, favs, vm, onPlay, toggle, {}, null, remember { androidx.compose.ui.focus.FocusRequester() })
    }
}
