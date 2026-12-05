package com.khouch.phone.ui.home

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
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
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import coil3.compose.AsyncImage
import com.khouch.core.data.model.HomeItem
import com.khouch.core.data.model.HomeRail
import com.khouch.core.data.repo.KhouchRepository
import com.khouch.core.home.buildMixedHome
import com.khouch.core.home.isContinueRail
import com.khouch.core.home.homeRecency
import com.khouch.core.home.onNowRail
import com.khouch.core.home.liveNowPicks
import com.khouch.core.playback.isTrailerRail
import com.khouch.core.playback.playableTrailerKey
import com.khouch.phone.ui.guide.TvGuideViewModel
import kotlinx.coroutines.delay
import org.koin.androidx.compose.koinViewModel
import org.koin.compose.koinInject

// The phone's mixed Home tab: movie + series /api/home payloads merged into
// one landing (core HomeMix, same rules as the TV's MixedHome). Each tile is
// tagged with its source mode so it opens the right detail screen.

private fun openTile(item: HomeItem, onAction: (HomeAction) -> Unit) {
    if (item.isSeriesGroup) onAction(HomeAction.OpenDiskSeries(item.id, item.name))
    else onAction(HomeAction.OpenDetail(item.srcMode ?: "movie", item.id, item.name))
}

@Composable
internal fun MixedHomeTab(vm: HomeViewModel, onAction: (HomeAction) -> Unit) {
    val repo: KhouchRepository = koinInject()
    val homeData by vm.home.collectAsState()
    val errors by vm.errors.collectAsState()
    val userState by repo.userState.collectAsState()
    val profile by repo.profile.collectAsState()
    // Fail closed: no profile yet (bootstrap failed, mid-switch) counts as a kid.
    val adult = profile != null && profile?.kidsBirthYear == null
    val modes = if (adult) listOf("movie", "series", "live") else listOf("movie", "series")

    // Entering the tab and every resume re-fetch (throttled in the VM, forced
    // after returning from a detail / the player) so Continue Watching is fresh.
    val owner = LocalLifecycleOwner.current
    LaunchedEffect(owner, adult) {
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) { vm.refreshHome(modes) }
    }

    val movie = homeData["movie"]
    val series = homeData["series"]
    if (movie == null && series == null) {
        Box(Modifier.fillMaxSize()) {
            val err = errors["movie"]?.takeIf { errors["series"] != null }
            if (err != null) {
                com.khouch.phone.ui.common.ErrorState(
                    err,
                    onRetry = { vm.load("movie"); vm.load("series") },
                    modifier = Modifier.align(Alignment.Center),
                )
            } else {
                CircularProgressIndicator(Modifier.align(Alignment.Center), color = MaterialTheme.colorScheme.primary)
            }
        }
        return
    }

    val mixed = remember(movie, series, userState) { buildMixedHome(movie, series, homeRecency(userState)) }
    val rails = mixed.rails
    val keys = mixed.railKeys

    // "New trailers" tile whose trailer is playing (null = none).
    var trailerItem by remember { mutableStateOf<HomeItem?>(null) }
    trailerItem?.let { item ->
        com.khouch.phone.ui.player.TrailerPlayer(
            trailerKey = item.playableTrailerKey() ?: return@let,
            title = item.name,
            kid = !adult,
            onClose = { trailerItem = null },
            onMoreInfo = { trailerItem = null; openTile(item, onAction) },
        )
    }

    val collections = movie?.collections?.items.orEmpty()
    val listState = androidx.compose.foundation.lazy.rememberLazyListState()
    val heroInView by remember { androidx.compose.runtime.derivedStateOf { heroPreviewAllowed(listState) } }
    // The movie and series payloads land separately: a rail that arrives above the first
    // one shown (Continue Watching above New episodes) must not open the page scrolled
    // past it. Until the user scrolls, keep the list at the top.
    // Saveable: coming back from a detail / the player (or a rotation) restores the list
    // position, which must not be reset.
    var userScrolled by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(listState) {
        listState.interactionSource.interactions.collect {
            if (it is androidx.compose.foundation.interaction.DragInteraction.Start) userScrolled = true
        }
    }
    // Back at the very top (and settled): anchoring applies again.
    LaunchedEffect(listState) {
        androidx.compose.runtime.snapshotFlow {
            listState.firstVisibleItemIndex == 0 && listState.firstVisibleItemScrollOffset == 0 && !listState.isScrollInProgress
        }.collect { if (it) userScrolled = false }
    }
    // The LazyColumn's actual first item.
    val firstKey = when {
        mixed.heroes.isNotEmpty() -> "hero"
        adult && mixed.liveNowSlot == 0 -> "live-now"
        keys.isNotEmpty() -> keys[0]
        collections.isNotEmpty() -> "collections"
        else -> "empty"
    }
    // Only a CHANGE of the first rail scrolls (never the first run after a restore).
    var lastFirstKey by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(firstKey) }
    LaunchedEffect(firstKey) {
        if (firstKey == lastFirstKey) return@LaunchedEffect
        lastFirstKey = firstKey
        if (!userScrolled) listState.scrollToItem(0)
    }
    LazyColumn(state = listState, contentPadding = PaddingValues(bottom = 16.dp), modifier = Modifier.fillMaxSize()) {
        if (mixed.heroes.isNotEmpty()) {
            item("hero") {
                HeroPager(
                    hero = mixed.heroes.map { it.item },
                    mode = mixed.heroes.first().mode,
                    onAction = onAction,
                    modeAt = { mixed.heroes[it].mode },
                    previewAllowed = heroInView,
                )
            }
        }
        rails.forEachIndexed { i, rail ->
            if (i == COLLECTIONS_SLOT && collections.isNotEmpty()) item("collections") { CollectionsRail(collections, onAction) }
            // Live now (adult profiles only; kids never get live) sits under Continue Watching.
            if (adult && i == mixed.liveNowSlot) item("live-now") { LiveNowRow(vm, onAction) }
            item(keys[i]) {
                MixedRail(rail, onAction, onPlayTrailer = { trailerItem = it }, onRemoveContinue = { vm.removeContinue(it.srcMode ?: "movie", it.id) })
            }
        }
        if (adult && rails.size <= mixed.liveNowSlot) item("live-now") { LiveNowRow(vm, onAction) }
        if (rails.size <= COLLECTIONS_SLOT && collections.isNotEmpty()) item("collections") { CollectionsRail(collections, onAction) }
        if (rails.isEmpty() && mixed.heroes.isEmpty()) {
            item("empty") {
                Text(
                    "Nothing to show",
                    modifier = Modifier.fillMaxWidth().padding(32.dp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun MixedRail(
    rail: HomeRail,
    onAction: (HomeAction) -> Unit,
    onPlayTrailer: (HomeItem) -> Unit,
    onRemoveContinue: (HomeItem) -> Unit,
) {
    Column {
        Spacer(Modifier.height(8.dp))
        // Single-mode curated rails (mood / buzz / "Because you watched") keep
        // their server category id, so "See all" works; merged rails have none.
        val mode = rail.items.firstOrNull()?.srcMode
        val singleMode = mode != null && rail.items.all { it.srcMode == mode }
        val canSeeAll = singleMode && rail.categoryId != null && !rail.isTrailerRail() && rail.total > rail.items.size
        // Without "See all" the count would promise titles the rail can't reach.
        RailHeader(if (canSeeAll) rail else rail.copy(total = 0), onSeeAll = if (canSeeAll) {
            { onAction(HomeAction.SeeAll(mode!!, rail.categoryId!!, rail.title)) }
        } else null)
        val trailerRail = rail.isTrailerRail()
        LazyRow(
            contentPadding = PaddingValues(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            // (srcMode, id) is unique per rail: core dedupes every rail.
            items(rail.items, key = { "${it.srcMode}:${it.id}" }) { item ->
                if (rail.numbered && item.rank != null) {
                    RankedCard(item, item.rank!!) { openTile(item, onAction) }
                } else if (trailerRail && item.playableTrailerKey() != null) {
                    // Trailer-first: tap plays, long-press opens the title.
                    StreamCard(item, playBadge = true, onLongClick = { openTile(item, onAction) }) { onPlayTrailer(item) }
                } else if (rail.isContinueRail()) {
                    ContinueCard(item, onClick = { openTile(item, onAction) }) { onRemoveContinue(item) }
                } else {
                    StreamCard(item, onClick = { openTile(item, onAction) })
                }
            }
        }
    }
}

/**
 * Live now: the server's "On now" rail from the small /api/home/live payload
 * (what's airing, favourites first). Only when the server sends none does it
 * fall back to the full live index (shared with the Live tab's guide).
 * Reserves its height with placeholder tiles while loading, so the page
 * doesn't jump when it fills in; hides when there is nothing on.
 */
@Composable
private fun LiveNowRow(vm: HomeViewModel, onAction: (HomeAction) -> Unit) {
    val homeData by vm.home.collectAsState()
    val errors by vm.errors.collectAsState()
    val live = homeData["live"]
    val onNow = remember(live) { onNowRail(live) }
    when {
        live == null && errors["live"] == null -> LiveNowFrame(null, onAction)
        onNow.isNotEmpty() -> LiveNowFrame(onNow, onAction)
        else -> LiveNowFromIndex(onAction)
    }
}

@Composable
private fun LiveNowFromIndex(onAction: (HomeAction) -> Unit) {
    // Same instance as the Live tab's guide (scoped to the Home back-stack
    // entry): the index is loaded once and the EPG cache is shared.
    val guide: TvGuideViewModel = koinViewModel()
    val channels by guide.channels.collectAsState()
    val loading by guide.loading.collectAsState()
    val epg by guide.epg.collectAsState()
    val userState by guide.favorites.collectAsState()
    var requested by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { guide.load(); requested = true }
    // Re-tick "now" every minute so the programme line rolls over.
    val nowSec by androidx.compose.runtime.produceState(System.currentTimeMillis() / 1000) {
        while (true) { delay(60_000L); value = System.currentTimeMillis() / 1000 }
    }
    val favs = remember(userState.favorites) { userState.favorites["live"].orEmpty().toSet() }
    val picks = remember(channels, favs, userState.filter) { liveNowPicks(channels, favs, userState.filter) }
    if (picks.isEmpty()) {
        if (!requested || loading) LiveNowFrame(null, onAction)
        return
    }
    LaunchedEffect(picks) { picks.forEach { guide.fetchEpg(it.id.toInt()) } }
    val tiles = picks.map { ch ->
        val title = epg[ch.id.toInt()]?.programs?.firstOrNull { p ->
            (p.startTs ?: Long.MAX_VALUE) <= nowSec && (p.stopTs ?: 0L) > nowSec
        }?.title
        streamToHomeItem(ch).copy(pickReason = title)
    }
    LiveNowFrame(tiles, onAction)
}

/** Header + tile row; null [tiles] = placeholders of the same size. */
@Composable
private fun LiveNowFrame(tiles: List<HomeItem>?, onAction: (HomeAction) -> Unit) {
    Column {
        Spacer(Modifier.height(8.dp))
        RailHeader(HomeRail(title = "Live now"), onSeeAll = null)
        LazyRow(
            contentPadding = PaddingValues(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            userScrollEnabled = tiles != null,
        ) {
            if (tiles == null) {
                items(3) { LiveTile(null) {} }
            } else {
                items(tiles, key = { it.id }) { t -> LiveTile(t) { onAction(HomeAction.PlayLive(t)) } }
            }
        }
    }
}

@Composable
private fun LiveTile(ch: HomeItem?, onClick: () -> Unit) {
    Column(Modifier.width(168.dp).then(if (ch != null) Modifier.clickable(onClick = onClick) else Modifier)) {
        Box(
            Modifier
                .fillMaxWidth()
                .aspectRatio(16f / 9f)
                .clip(RoundedCornerShape(6.dp))
                .background(MaterialTheme.colorScheme.surface),
            contentAlignment = Alignment.Center,
        ) {
            if (ch != null) {
                // Name underneath the logo: shows when there is no logo or it fails to load.
                Text(
                    ch.name,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                    modifier = Modifier.padding(horizontal = 10.dp),
                )
                val logo = ch.icon ?: ch.poster
                if (!logo.isNullOrBlank()) {
                    AsyncImage(
                        model = logo,
                        contentDescription = ch.name,
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.fillMaxSize().padding(14.dp),
                    )
                }
                Text(
                    "LIVE",
                    color = androidx.compose.ui.graphics.Color.White,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(4.dp)
                        .background(androidx.compose.ui.graphics.Color(0xFFD32F2F), RoundedCornerShape(3.dp))
                        .padding(horizontal = 4.dp, vertical = 1.dp),
                )
            }
        }
        Spacer(Modifier.height(4.dp))
        // Both lines always take their height (placeholders too): no jump when they fill in.
        Text(
            ch?.name.orEmpty(),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurface,
            minLines = 1,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            ch?.pickReason.orEmpty(),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            minLines = 1,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
