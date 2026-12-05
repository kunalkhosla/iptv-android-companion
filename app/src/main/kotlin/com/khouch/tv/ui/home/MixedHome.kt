package com.khouch.tv.ui.home

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.withFrameNanos
import com.khouch.tv.ui.live.LiveNowRow
import kotlinx.coroutines.delay
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.foundation.focusGroup
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewModelScope
import androidx.tv.material3.Card
import androidx.tv.material3.CardDefaults
import androidx.tv.material3.Text
import com.khouch.tv.data.model.HomeItem
import com.khouch.tv.data.model.HomeRail
import com.khouch.tv.data.model.HomeResponse
import com.khouch.tv.data.repo.KhouchRepository
import com.khouch.tv.ui.common.KeepVisibleScroll
import com.khouch.tv.ui.common.KhouchCardBorder
import com.khouch.tv.ui.common.trapHorizontalFocus
import com.khouch.tv.ui.main.NavTab
import com.khouch.tv.ui.theme.KhouchColors
import com.khouch.tv.ui.theme.TvDimens
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.koin.androidx.compose.koinViewModel

// Holds both the movie and the series /api/home payloads for the mixed Home
// landing and the Library hub. repo.home() is cache-backed (5 min TTL).
class MixedHomeViewModel(internal val repo: KhouchRepository) : ViewModel() {
    val userState = repo.userState
    private val _movie = MutableStateFlow<HomeResponse?>(null)
    val movie = _movie.asStateFlow()
    private val _series = MutableStateFlow<HomeResponse?>(null)
    val series = _series.asStateFlow()
    private val _loading = MutableStateFlow(true)
    val loading = _loading.asStateFlow()
    private val _error = MutableStateFlow<String?>(null)
    val error = _error.asStateFlow()

    fun load() {
        viewModelScope.launch {
            val m = async { runCatching { repo.home("movie") } }
            val s = async { runCatching { repo.home("series") } }
            val mr = m.await(); val sr = s.await()
            mr.getOrNull()?.let { _movie.value = it }
            sr.getOrNull()?.let { _series.value = it }
            _error.value = if (_movie.value == null && _series.value == null)
                com.khouch.tv.ui.live.friendlyError(mr.exceptionOrNull() ?: sr.exceptionOrNull(), "load this") else null
            _loading.value = false
        }
    }

    // Full lists for Library > History (movie, series); null until loaded or on failure.
    private val _history = MutableStateFlow<Pair<HomeResponse?, HomeResponse?>>(null to null)
    val history = _history.asStateFlow()

    suspend fun loadHistory() {
        val old = _history.value
        _history.value = (runCatching { repo.homeHistory("movie") }.getOrNull() ?: old.first) to
            (runCatching { repo.homeHistory("series") }.getOrNull() ?: old.second)
    }

    fun recency(item: HomeItem): Long = homeRecency(repo.userState.value)(item)

    /** Remove [item] from Continue Watching: the rail updates at once, the server call follows. */
    fun removeContinue(item: HomeItem) {
        val mode = item.srcMode ?: return
        when (mode) {
            "movie" -> _movie.value = _movie.value?.withoutContinue(item.id)
            "series" -> _series.value = _series.value?.withoutContinue(item.id)
            else -> return
        }
        viewModelScope.launch {
            runCatching { repo.removeRecent(mode, item.id) }
            // A fetch that started before the removal may have landed meanwhile: refetch.
            load()
        }
    }
}

private fun routeClick(item: HomeItem, onOpenDetail: (String, Long) -> Unit, onSeeAll: () -> Unit) {
    if (item.srcMode == MORE_MODE) onSeeAll() else onOpenDetail(item.srcMode ?: "movie", item.id)
}

/** Opens a title's detail, a TMDB collection, or See all. */
private fun routeHomeClick(
    item: HomeItem,
    onOpenDetail: (String, Long) -> Unit,
    onOpenCollection: (Long, String) -> Unit,
    onSeeAll: () -> Unit,
) {
    if (item.srcMode == COLLECTION_MODE) onOpenCollection(item.id, item.name)
    else routeClick(item, onOpenDetail, onSeeAll)
}

@Composable
private fun ReloadOnResume(vm: MixedHomeViewModel): Int {
    val owner = LocalLifecycleOwner.current
    var tick by remember { mutableIntStateOf(0) }
    LaunchedEffect(owner) {
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) { vm.load(); tick++ }
    }
    return tick
}

@Composable
private fun LoadState(loading: Boolean, error: String?, empty: Boolean, vm: MixedHomeViewModel): Boolean {
    if (empty && loading) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text("Loading…", color = KhouchColors.FgDim, fontSize = 16.sp)
        }
        return true
    }
    if (empty && error != null) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(error, color = KhouchColors.Fg, fontSize = 18.sp)
                Spacer(Modifier.height(16.dp))
                androidx.tv.material3.Button(onClick = { vm.load() }, colors = com.khouch.tv.ui.common.secondaryButtonColors()) {
                    Text("Retry", fontSize = 16.sp, modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp))
                }
            }
        }
        return true
    }
    return false
}

/** Mixed landing: hero, Continue Watching, Live now (adults), For You, New trailers, a few mood / buzz rails. */
@Composable
fun MixedHome(
    kid: Boolean,
    onPlay: (String, Long) -> Unit,
    onOpenDetail: (String, Long) -> Unit,
    onPlayLive: (Int) -> Unit,
    onSeeAll: () -> Unit,
    onOpenCollection: (Long, String) -> Unit = { _, _ -> },
) {
    val vm: MixedHomeViewModel = koinViewModel()
    val movie by vm.movie.collectAsState()
    val series by vm.series.collectAsState()
    val loading by vm.loading.collectAsState()
    val error by vm.error.collectAsState()
    val userState by vm.userState.collectAsState()
    val tick = ReloadOnResume(vm)
    if (LoadState(loading, error, movie == null && series == null, vm)) return

    val mixed = remember(movie, series, userState) { buildMixedHome(movie, series, vm::recency) }
    val heroFocus = remember { FocusRequester() }
    val listState = rememberLazyListState()
    // Rail + tile the user was on, kept across a detail / player round trip (RailFocusMemory).
    val focusMemory = rememberRailFocusMemory(Unit)
    val scope = rememberCoroutineScope()
    val liveNowFocus = remember { FocusRequester() }
    var liveNowHasFocus by remember { mutableStateOf(false) }
    var listHasFocus by remember { mutableStateOf(false) }
    var restoreTarget by remember { mutableStateOf<RailRestore?>(null, androidx.compose.runtime.referentialEqualityPolicy()) }
    val rails = remember(mixed) { mixed.rails() }
    val rowKeys = remember(rails) { rails.rowKeys() }
    val currentRails by rememberUpdatedState(rails)
    val currentHasHero by rememberUpdatedState(mixed.hero != null)
    val tilePreview = com.khouch.tv.ui.common.LocalTilePreview.current
    // Without a hero, rail 0 holds the top requester: the tile it lands on is a restore, not
    // a dwell (and so is rail 0's row-entry redirect from it, see RailView).
    suspend fun focusTop() {
        focusMemory.onHeroFocused()
        runCatching { listState.scrollToItem(0) }
        tilePreview?.restoringAnyFocus()
        try {
            runCatching { heroFocus.requestFocus() }
            withFrameNanos {}
        } finally {
            tilePreview?.restoreAnyDone()
        }
    }
    // A remembered tile: keep the saved scroll, bring its rail on screen only if needed and
    // let RailView focus that exact tile. Otherwise (first entry, hero had focus, rail gone):
    // top + hero, scroll first so the hero is composed.
    suspend fun restoreFocus(force: Boolean = false) {
        // Focus already in the list (a refresh re-ran this after the restore landed, or the
        // user is browsing): never move it. [force]: a tile was just removed under it.
        if (listHasFocus && !force) return
        val rs = currentRails
        if (focusMemory.memo?.rowKey == LIVE_NOW_KEY && !kid) {
            withFrameNanos {}
            if (listState.layoutInfo.visibleItemsInfo.none { it.key == LIVE_NOW_ITEM }) {
                runCatching { listState.scrollToItem((if (currentHasHero) 1 else 0) + (if (rs.isEmpty()) 0 else 1)) }
            }
            // The row's tiles can arrive a little later (guide index); retry for ~1.5s.
            for (attempt in 0 until 90) {
                withFrameNanos {}
                // The user moved on, or something else in the list took focus: stop.
                if (focusMemory.memo?.rowKey != LIVE_NOW_KEY || (listHasFocus && !liveNowHasFocus)) return
                runCatching { liveNowFocus.requestFocus() }
                if (liveNowHasFocus) return
            }
            if (!listHasFocus) focusTop()
            return
        }
        val target = resolveRailRestore(focusMemory.memo, rs.restoreRows())
        if (target == null) { focusTop(); return }
        withFrameNanos {}
        listState.revealRow(target.rowKey, mixedRailLazyIndex(target.row, currentHasHero, kid))
        restoreTarget = target
        // Don't leave a restore armed (also when this run is cancelled): a row composed much
        // later must not steal focus.
        var timedOut = false
        try {
            delay(RESTORE_TIMEOUT_MS)
            timedOut = restoreTarget === target
        } finally {
            if (restoreTarget === target) restoreTarget = null
        }
        if (timedOut && !listHasFocus) focusTop()
    }
    // Entry + every RESUMED re-entry (BACK from a detail / the player recomposes this
    // screen; tick covers it). Not keyed on the payload: the refresh that lands just after
    // a return (new hero, reshuffled tiles) must not run a second restore.
    LaunchedEffect(tick) { restoreFocus() }
    // Rows refreshed under the user and the focused one went away: put focus back.
    RefocusIfDropped(rowKeys, listHasFocus) { restoreFocus() }
    // Rows reordered under focus: LazyColumn keeps its first visible row, which can push the
    // focused rail off screen. Bring it back.
    LaunchedEffect(rowKeys) {
        val k = focusMemory.memo?.rowKey?.takeIf { it != LIVE_NOW_KEY } ?: return@LaunchedEffect
        if (!listHasFocus) return@LaunchedEffect
        withFrameNanos {}
        val i = rowKeys.indexOf(k)
        if (i >= 0) listState.revealRow(k, mixedRailLazyIndex(i, currentHasHero, kid))
    }
    // BACK while scrolled down: back to the top + hero; BACK at the top exits as before.
    val scrolled by remember(listState) {
        derivedStateOf { listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 0 }
    }
    BackHandler(enabled = scrolled) { scope.launch { focusTop() } }
    val heroHasProgress = remember(userState, mixed.hero, mixed.heroMode) {
        val h = mixed.hero
        h != null && (vm.repo.progressFor(mixed.heroMode, h.id)?.p ?: 0.0) > 5.0
    }
    // "New trailers" tile whose trailer is playing (null = none).
    var trailerItem by remember { mutableStateOf<HomeItem?>(null) }
    // Long-press OK on a Continue Watching tile: its menu (null = closed).
    var continueMenu by remember { mutableStateOf<HomeItem?>(null) }
    var removedTick by remember { mutableIntStateOf(0) }
    continueMenu?.let { item ->
        com.khouch.tv.ui.notify.ContinueTileMenu(
            title = item.name,
            onRemove = {
                continueMenu = null
                // Focus the neighbouring tile, else the next rail, else (adults) Live now, else the top.
                val row = rails.indexOfFirst { it.isContinueRail() }
                val rows = rails.restoreRows()
                val target = focusAfterRemoval(rows, row, item.tileKey())
                focusMemory.memo = when {
                    target != null -> RailFocusMemo(target.first, target.second, 0)
                    !kid -> RailFocusMemo(LIVE_NOW_KEY, "", 0)
                    else -> null
                }
                vm.removeContinue(item)
                removedTick++
            },
            onDismiss = { continueMenu = null },
        )
    }
    LaunchedEffect(removedTick) {
        if (removedTick == 0) return@LaunchedEffect
        withFrameNanos {}
        withFrameNanos {}
        restoreFocus(force = true)
    }
    trailerItem?.let { item ->
        com.khouch.tv.ui.player.TrailerPlayer(
            trailerKey = item.playableTrailerKey() ?: return@let,
            title = item.name,
            kid = kid,
            onClose = { trailerItem = null },
            onMoreInfo = { trailerItem = null; routeClick(item, onOpenDetail, onSeeAll) },
        )
    }

    // "Live now" isn't a HomeRail: remember the row itself, BACK from the player lands on it.
    val liveNow: @Composable () -> Unit = {
        Box(
            Modifier
                .onFocusChanged {
                    liveNowHasFocus = it.hasFocus
                    if (it.hasFocus) focusMemory.memo = RailFocusMemo(LIVE_NOW_KEY, "", 0)
                }
                .focusRequester(liveNowFocus)
                .focusGroup(),
        ) { LiveNowRow(onPlayLive) }
    }

    // A visible hero / rail never scrolls on focus (TV's default pivots it
    // to ~30% and pushes the hero under the nav); rails keep the default.
    KeepVisibleScroll { restore ->
        LazyColumn(
            state = listState,
            contentPadding = PaddingValues(bottom = TvDimens.SafeV),
            verticalArrangement = Arrangement.spacedBy(4.dp),
            modifier = Modifier.fillMaxSize().onFocusChanged { listHasFocus = it.hasFocus },
        ) {
            mixed.hero?.let { h ->
                item("hero") {
                    HeroBillboard(
                        listOf(h), mode = mixed.heroMode, hasProgress = heroHasProgress,
                        onPlay = { onPlay(mixed.heroMode, it) },
                        onOpenDetail = { onOpenDetail(mixed.heroMode, it) },
                        focusRequester = heroFocus,
                        kid = kid,
                        onFocused = focusMemory::onHeroFocused,
                    )
                }
            }
            rails.forEachIndexed { i, rail ->
                val rowKey = rowKeys[i]
                item(rowKey) {
                    restore {
                        RailView(
                            rail = rail,
                            focusRequester = if (i == 0 && mixed.hero == null) heroFocus else null,
                            tileWidth = posterTileWidthDp(kid).dp,
                            onTileFocused = { idx, k -> focusMemory.onTileFocused(rowKey, k, idx) },
                            // Tiles carry srcMode (movie / series / collection / "See all").
                            previewRailKey = rowKey,
                            restoreKey = restoreTarget?.takeIf { it.rowKey == rowKey }?.tileKey,
                            onRestored = { landed ->
                                restoreTarget = null
                                // Tile never attached: don't strand focus (dpad would jump to the nav).
                                if (!landed) scope.launch { focusTop() }
                            },
                            onClick = {
                                val key = if (rail.isTrailerRail()) it.playableTrailerKey() else null
                                if (key != null) trailerItem = it else routeHomeClick(it, onOpenDetail, onOpenCollection, onSeeAll)
                            },
                            onLongClick = if (rail.isContinueRail()) { it -> continueMenu = it } else null,
                        )
                    }
                }
                // Live now sits right under Continue Watching (or first, if there is none).
                if (!kid && i == 0) item(LIVE_NOW_ITEM) { restore { liveNow() } }
            }
            if (!kid && rails.isEmpty()) item(LIVE_NOW_ITEM) { restore { liveNow() } }
        }
    }
}

@Composable
private fun SubTab(label: String, selected: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Card(
        modifier = modifier,
        onClick = onClick,
        colors = com.khouch.tv.ui.common.chipColors(selected),
        border = com.khouch.tv.ui.common.KhouchChipBorder(),
    ) {
        Text(label, fontSize = 16.sp, maxLines = 1, modifier = Modifier.padding(horizontal = 18.dp, vertical = 6.dp))
    }
}

private fun rowKey(section: String, title: String) = "$section|$title"

/** Library hub: My List (Watch Later + Favourites), Downloads (on disk), History. */
@Composable
fun LibraryHub(
    tabs: List<NavTab>,
    section: String,
    onSection: (String) -> Unit,
    onPlay: (String, Long) -> Unit,
    onOpenDetail: (String, Long) -> Unit,
    onOpenDiskSeries: (Long) -> Unit,
    kid: Boolean = false,
) {
    val vm: MixedHomeViewModel = koinViewModel()
    val movie by vm.movie.collectAsState()
    val series by vm.series.collectAsState()
    val loading by vm.loading.collectAsState()
    val error by vm.error.collectAsState()
    val userState by vm.userState.collectAsState()
    val history by vm.history.collectAsState()
    val tick = ReloadOnResume(vm)
    val sel = if (tabs.any { it.id == section }) section else tabs.first().id
    // Refetched whenever Home is (resume), so it follows what was just watched.
    LaunchedEffect(sel, movie, series) { if (sel == "history") vm.loadHistory() }
    // Focus memory across detail/player round trips: the tile last focused (survives
    // the composition being dropped while the detail screen is on top).
    var lastRow by rememberSaveable { mutableStateOf<String?>(null) }
    var lastTile by rememberSaveable { mutableStateOf<String?>(null) }
    var lastIdx by rememberSaveable { mutableIntStateOf(0) }
    var pendingRestore by remember { mutableStateOf(false) }
    val selectedTabFocus = remember { FocusRequester() }
    val libScope = rememberCoroutineScope()

    Column(Modifier.fillMaxSize()) {
        LazyRow(
            contentPadding = PaddingValues(horizontal = TvDimens.SafeH, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            // Moving UP into the sub-tabs lands on the selected one, not the first.
            modifier = Modifier.focusProperties { enter = { selectedTabFocus } }.trapHorizontalFocus(),
        ) {
            items(tabs, key = { it.id }) { t ->
                SubTab(
                    t.label, t.id == sel,
                    modifier = if (t.id == sel) Modifier.focusRequester(selectedTabFocus) else Modifier,
                ) { onSection(t.id) }
            }
        }
        Box(Modifier.fillMaxSize()) {
            when (sel) {
                "downloads" -> HomeRails(
                    mode = "disk",
                    onPlay = { id -> onPlay("disk", id) },
                    onOpenDetail = { id -> onPlay("disk", id) },
                    onOpenDiskSeries = onOpenDiskSeries,
                )
                else -> {
                    if (LoadState(loading, error, movie == null && series == null, vm)) return@Box
                    val rails = remember(movie, series, history, userState, sel) {
                        if (sel == "history") libraryHistory(history.first ?: movie, history.second ?: series, vm::recency)
                        else libraryMyList(movie, series)
                    }
                    if (rails.isEmpty()) {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Text(
                                if (sel == "history") "Nothing watched yet." else "Your list is empty. Add titles from their detail screen.",
                                color = KhouchColors.FgDim, fontSize = 16.sp,
                            )
                        }
                    } else {
                        val colState = rememberLazyListState()
                        // Back from a detail/player: bring the row of the last tile on screen and
                        // arm its restore (the row composes, then focuses that tile once).
                        LaunchedEffect(tick, sel) {
                            if (tick == 0) return@LaunchedEffect
                            val row = rails.indexOfFirst { rowKey(sel, it.title) == lastRow }
                            if (row >= 0) {
                                // Keep the saved scroll; only bring the row on screen if it's off.
                                withFrameNanos {}
                                if (colState.layoutInfo.visibleItemsInfo.none { it.index == row }) {
                                    runCatching { colState.scrollToItem(row) }
                                }
                                pendingRestore = true
                            }
                        }
                        // Same keep-visible rule as Home: the platform pivot scrolled the
                        // first rail's tiles half under the sub-tabs.
                        KeepVisibleScroll { restore ->
                        LazyColumn(
                            state = colState,
                            contentPadding = PaddingValues(bottom = TvDimens.SafeV),
                            modifier = Modifier.fillMaxSize(),
                        ) {
                            items(rails.size, key = { rails[it].title }) { i ->
                                val key = rowKey(sel, rails[i].title)
                                restore {
                                RailView(
                                    rail = rails[i], focusRequester = null,
                                    onClick = { routeClick(it, onOpenDetail) {} },
                                    tileWidth = posterTileWidthDp(kid).dp,
                                    onTileFocused = { idx, k -> lastRow = key; lastIdx = idx; lastTile = k },
                                    restoreKey = if (pendingRestore) restoreTileKey(lastRow, lastTile, lastIdx, key, rails[i].items.map { it.tileKey() }) else null,
                                    onRestored = { landed ->
                                        pendingRestore = false
                                        // Tile never attached: top of the list + the selected sub-tab.
                                        if (!landed) libScope.launch {
                                            runCatching { colState.scrollToItem(0) }
                                            runCatching { selectedTabFocus.requestFocus() }
                                        }
                                    },
                                )
                                }
                            }
                        }
                        }
                    }
                }
            }
        }
    }
}

/** How long an armed tile restore may wait for its row before it's dropped. */
internal const val RESTORE_TIMEOUT_MS = 1500L

// Row keys always end in "#<n>" (occurrenceKeys), so neither of these can collide with one.
private const val LIVE_NOW_ITEM = "live-now"
// Not a rail key the server can produce (rail keys are category ids / titles).
private const val LIVE_NOW_KEY = "#live-now"
