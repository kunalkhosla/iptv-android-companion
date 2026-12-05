package com.khouch.tv.ui.home

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.unit.em
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.withFrameNanos
import com.khouch.tv.ui.common.KeepVisibleScroll
import com.khouch.tv.ui.common.trapHorizontalFocus
import com.khouch.tv.ui.common.TitleLogo
import com.khouch.tv.ui.common.TilePreviewCard
import com.khouch.tv.ui.common.TitleLogoLogic
import androidx.compose.ui.text.font.FontWeight
import com.khouch.tv.ui.common.TV_BACKDROP_SIZE
import com.khouch.tv.ui.common.TV_POSTER_SIZE
import com.khouch.tv.ui.common.heroReveal
import com.khouch.tv.ui.common.progressFraction
import com.khouch.tv.ui.common.rememberHeroReveal
import com.khouch.tv.ui.common.tmdbSize
import com.khouch.tv.ui.theme.TvDimens
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewModelScope
import androidx.tv.material3.Card
import androidx.tv.material3.CardDefaults
import androidx.tv.material3.Text
import coil3.compose.AsyncImage
import coil3.request.crossfade
import com.khouch.tv.data.model.HeroItem
import com.khouch.tv.data.model.HomeItem
import com.khouch.tv.data.model.HomeRail
import com.khouch.tv.data.model.HomeResponse
import com.khouch.tv.data.repo.KhouchRepository
import com.khouch.tv.ui.theme.KhouchColors
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.koin.androidx.compose.koinViewModel

class HomeRailsViewModel(internal val repo: KhouchRepository) : ViewModel() {
    val userState = repo.userState
    val filterConfig = repo.filterConfig
    private val _home = MutableStateFlow<HomeResponse?>(null)
    val home = _home.asStateFlow()
    private val _loading = MutableStateFlow(true)
    val loading = _loading.asStateFlow()
    private val _error = MutableStateFlow<String?>(null)
    val error = _error.asStateFlow()

    // Multi-select chip filter. Same semantics as the TV Guide: empty
    // set = "All", multi-select narrows with AND across chips. Reset on
    // mode switch so toggling Movies→Series doesn't carry stale picks.
    private val _activeFilters = MutableStateFlow<Set<String>>(emptySet())
    val activeFilters = _activeFilters.asStateFlow()
    fun toggleFilter(key: String) {
        if (key == "all") { _activeFilters.value = emptySet(); return }
        val cur = _activeFilters.value
        _activeFilters.value = if (key in cur) cur - key else cur + key
    }
    fun clearFilters() { _activeFilters.value = emptySet() }
    /** Language tile: make [key] the only active filter (or clear it when it already is). */
    fun pickOnly(key: String) {
        _activeFilters.value = if (_activeFilters.value == setOf(key)) emptySet() else setOf(key)
    }

    /** Remove [item] from this mode's Continue Watching: the rail updates at once, the server call follows. */
    fun removeContinue(mode: String, item: HomeItem) {
        _home.value = _home.value?.withoutContinue(item.id)
        viewModelScope.launch {
            runCatching { repo.removeRecent(mode, item.id) }
            // A fetch that started before the removal may have landed meanwhile: refetch.
            load(mode)
        }
    }

    fun load(mode: String) {
        viewModelScope.launch {
            _loading.value = true
            runCatching { repo.home(mode) }
                .onSuccess { _home.value = it; _error.value = null }
                .onFailure { _error.value = com.khouch.tv.ui.live.friendlyError(it, "load this") }
            _loading.value = false
            // Prewarm /api/home for the OTHER non-live modes after the
            // visible mode lands. Repo's homeCache is 5 min TTL, so by
            // the time the user switches tab the data is already in
            // memory and the first paint skips the network round trip.
            // Measured before this: switching to Series first-visit had
            // a 1050 ms 90th-percentile frame time (the tab-switch
            // hitch the user complained about). With cache warm, that
            // collapses to ~65 ms — same as steady-state.
            val others = listOf("movie", "series").filter { it != mode }
            for (other in others) {
                launch { runCatching { repo.home(other) } }
            }
        }
    }
}

// item.dubLang (a full language key, e.g. "malayalam") -> a short badge
// code. The full word at badge scale ("MALAYALAM"/"GUJARATI") would crowd
// or overlap the MKV/audio-channel badges already in the poster's other
// corners. ISO 639-1, same codes the server uses for TMDB matching.
private fun langBadgeCode(lang: String): String = when (lang) {
    "english" -> "EN"; "hindi" -> "HI"; "tamil" -> "TA"; "telugu" -> "TE"
    "malayalam" -> "ML"; "kannada" -> "KN"; "marathi" -> "MR"; "gujarati" -> "GU"
    "bengali" -> "BN"; "urdu" -> "UR"; "punjabi" -> "PA"; "arabic" -> "AR"; "turkish" -> "TR"
    else -> lang.take(2).uppercase()
}

@Composable
fun HomeRails(
    mode: String,
    onPlay: (Long) -> Unit,
    onOpenDetail: (Long) -> Unit,
    // Disk mode only: a tapped tile grouping Save-to-Disk episodes under
    // one series (HomeItem.isSeriesGroup) opens the episode picker here
    // instead of onOpenDetail. No-op default so movie/series callers
    // don't need to pass anything.
    onOpenDiskSeries: (Long) -> Unit = {},
    kid: Boolean = false,
    // Movies: a Collections row tile (TMDB collection) was picked.
    onOpenCollection: (Long, String) -> Unit = { _, _ -> },
) {
    val vm: HomeRailsViewModel = koinViewModel()
    val home by vm.home.collectAsState()
    val loading by vm.loading.collectAsState()
    val error by vm.error.collectAsState()
    val userState by vm.userState.collectAsState()
    val filterConfig by vm.filterConfig.collectAsState()
    val activeFilters by vm.activeFilters.collectAsState()
    // Clear filters on mode change (Movies → Series shouldn't carry
    // stale chip picks). Reload on every RESUME so navigating back
    // from the player picks up the updated Recently Played rail.
    // repo.home() is cache-backed — if nothing changed it returns
    // immediately without a network round-trip.
    val lifecycleOwner = LocalLifecycleOwner.current
    val railFocus = remember { FocusRequester() }
    // Where focus was (rail + tile), kept across a detail / player round trip; see
    // RailFocusMemory. Keyed by mode so Movies <-> Series starts at the top.
    val focusMemory = rememberRailFocusMemory(mode)
    // Clear the chips on a real mode change only: coming back from a detail recomposes
    // this screen from scratch, and clearing then would also reshuffle the rails the
    // user was in. Saveable, so it survives the push and resets on a tab change.
    var filtersMode by rememberSaveable { mutableStateOf<String?>(null) }
    LaunchedEffect(mode) {
        if (filtersMode != mode) {
            vm.clearFilters()
            filtersMode = mode
        }
    }
    // Tracks RESUMED transitions so the focus-restore effect below can
    // tell "just returned from a detail screen" apart from "still on the
    // very first composition" (see its comment for why that distinction
    // matters).
    var resumedTick by remember { mutableIntStateOf(0) }
    LaunchedEffect(mode, lifecycleOwner) {
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            vm.load(mode)
            resumedTick++
        }
    }

    if (home == null && loading) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text("Loading ${mode}s…", color = KhouchColors.FgDim, fontSize = 16.sp)
        }
        return
    }
    if (error != null && home == null) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(error.orEmpty(), color = KhouchColors.Fg, fontSize = 18.sp)
                Spacer(Modifier.height(16.dp))
                androidx.tv.material3.Button(onClick = { vm.load(mode) }, colors = com.khouch.tv.ui.common.secondaryButtonColors()) {
                    Text("Retry", fontSize = 16.sp, modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp))
                }
            }
        }
        return
    }

    val rawPayload = home ?: return
    // "New trailers" tile whose trailer is playing (null = none).
    var trailerItem by remember { mutableStateOf<HomeItem?>(null) }

    // Chip strip: 4K + Movies + a curated language set drawn from the
    // user's onboarded filter so the strip stays specific to what they
    // care about (no surprise Telugu chip on a US-only profile).
    // "Movies" and "Series" chips don't make sense here (we're already
    // in those sections) — they're TV-Guide only.
    val chips: List<Pair<String, String>> = remember(userState.filter, mode, filterConfig) {
        // Surround (>= 5.1 audio, server tag "surround"): Movies / Disk, where
        // the server has the data (docs/SURROUND.md in iptv-webui).
        val genreChips = listOf(
            "all" to "All",
            "4k" to "4K",
        ) + (if (mode == "movie" || mode == "disk") listOf("surround" to "Surround") else emptyList())
        val onboarded = userState.filter?.onboarded == true
        val onboardedGroups = userState.filter?.groups?.get(mode).orEmpty().toSet()
        val groupChips: List<Pair<String, String>> = if (onboarded) {
            com.khouch.tv.ui.common.chipCatalog(filterConfig)
                .filter { it.key in onboardedGroups }
                .map { it.key to it.label }
        } else emptyList()
        genreChips + groupChips
    }

    val langTiles = remember(userState.filter, mode, filterConfig) {
        languageTiles(
            onboarded = userState.filter?.onboarded == true,
            onboardedGroups = userState.filter?.groups?.get(mode).orEmpty().toSet(),
            serverKeys = filterConfig?.groups?.map { it.key }?.toSet(),
        )
    }

    // Filter rails by active chips — AND across chips. Drop any rail
    // that ends up empty after filtering so the user doesn't see
    // labeled gaps. Keep the rail order from the server.
    val payload = remember(rawPayload, activeFilters) {
        // Trailer rail: unplayable tiles dropped, rail hidden when empty.
        val playable = rawPayload.copy(rails = rawPayload.rails.withPlayableTrailers())
        // Collections (movie payload) sit before the 5th rail; not under a filter
        // (collection tiles carry no tags).
        if (activeFilters.isEmpty()) playable.copy(rails = withCollections(playable.rails, collectionsRail(rawPayload)))
        else playable.copy(
            rails = playable.rails.mapNotNull { rail ->
                val items = rail.items.filter { item ->
                    activeFilters.all { key -> item.tags.contains(key) }
                }
                if (items.isEmpty()) null else rail.copy(items = items)
            },
        )
    }

    // Progressive rail reveal — show only the first 5 rails on first
    // paint so the LazyColumn measure+layout pass is cheap, then
    // expand to the full set 250ms later when the user's eye has
    // already started focusing on the top of the screen. On a slow
    // Chromecast this turns a 3-second mode-switch freeze into two
    // smaller bursts that fit between vsync windows.
    // Coming back to a remembered rail: reveal everything at once so the saved scroll
    // position (and the rail it points at) exists on the first frame.
    var revealedRails by remember(payload) {
        mutableIntStateOf(if (focusMemory.memo != null) payload.rails.size else 5)
    }
    LaunchedEffect(payload) {
        delay(250)
        revealedRails = payload.rails.size
    }
    val visibleRails = remember(payload, revealedRails) {
        payload.rails.take(revealedRails)
    }

    // Partially watched hero -> route to detail (Resume / Start over).
    val heroHasProgress = remember(userState, rawPayload) {
        val h = pickHero(rawPayload.hero)
        h != null && (vm.repo.progressFor(mode, h.id)?.p ?: 0.0) > 5.0
    }
    val listState = androidx.compose.foundation.lazy.rememberLazyListState()
    val backScope = androidx.compose.runtime.rememberCoroutineScope()
    // BACK while scrolled down → snap to top of the rails. Same UX as
    // the TV Guide — first BACK resets the view, a second BACK at the
    // top falls through to the activity which exits to the launcher.
    // PERF: Reading firstVisibleItemScrollOffset directly in composable
    // scope makes the WHOLE home screen recompose on every scroll frame
    // (the offset changes pixel-by-pixel). Wrap in derivedStateOf so we
    // only invalidate when the BOOLEAN flips, not on every pixel.
    // Confirmed via gfxinfo: this single change cut Movies-home scroll
    // 50th percentile from ~900ms to ~80ms on Chromecast hardware.
    val scrolled by remember(listState) {
        androidx.compose.runtime.derivedStateOf {
            listState.firstVisibleItemIndex > 0 ||
                listState.firstVisibleItemScrollOffset > 0
        }
    }
    // Focus placement on entry and on every RESUMED re-entry (BACK from a detail / the
    // player recomposes this screen from scratch; resumedTick covers it, since
    // rails.size alone is unchanged). Without a request nothing has focus and the next
    // dpad press teleports to the top nav bar.
    //
    // - A remembered rail tile (the one the detail was opened from): leave the saved
    //   LazyListState scroll alone, scroll only if that rail is off screen, and let
    //   RailView focus the exact tile (restoreTarget). Never snap back to the hero.
    // - Nothing remembered (first entry, mode switch, the hero had focus) or the rail
    //   is gone: scrollToItem(0) BEFORE requestFocus() on the hero (or rail 0) — the
    //   target may be scrolled out of the composed window and requestFocus() would
    //   silently no-op.
    //
    // Keyed on rawPayload (pre-filter), NOT payload: a chip toggle changes
    // payload.rails.size and must not steal focus from the chip strip. A re-run while the
    // list already has focus (a refresh landing after the restore) leaves focus alone.
    // No focusRestorer() here — it crashes on mode switch (see the LazyColumn note).
    var restoreTarget by remember { mutableStateOf<RailRestore?>(null, androidx.compose.runtime.referentialEqualityPolicy()) }
    var listHasFocus by remember { mutableStateOf(false) }
    var chipsHaveFocus by remember { mutableStateOf(false) }
    var langsHaveFocus by remember { mutableStateOf(false) }
    val currentPayload by rememberUpdatedState(payload)
    val hasLangRow = langTiles.isNotEmpty() && (mode == "movie" || mode == "series")
    val currentHasLangRow by rememberUpdatedState(hasLangRow)
    val tilePreview = com.khouch.tv.ui.common.LocalTilePreview.current
    // Without a hero, rail 0 holds the top requester: the tile it lands on is a restore, not
    // a dwell (and so is rail 0's row-entry redirect from it, see RailView).
    suspend fun focusTop() {
        focusMemory.onHeroFocused()
        runCatching { listState.scrollToItem(0) }
        tilePreview?.restoringAnyFocus()
        try {
            runCatching { railFocus.requestFocus() }
            withFrameNanos {}
        } finally {
            tilePreview?.restoreAnyDone()
        }
    }
    BackHandler(enabled = scrolled) { backScope.launch { focusTop() } }
    suspend fun restoreFocus(force: Boolean = false) {
        if (listHasFocus && !force) return
        val p = currentPayload
        val target = resolveRailRestore(focusMemory.memo, p.rails.restoreRows())
        if (target == null) { focusTop(); return }
        revealedRails = p.rails.size
        withFrameNanos {}
        listState.revealRow(target.rowKey, homeRailLazyIndex(target.row, p.hero.isNotEmpty(), currentHasLangRow))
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
    LaunchedEffect(mode, rawPayload.rails.size, resumedTick) {
        if (rawPayload.rails.isEmpty() && rawPayload.hero.isEmpty()) return@LaunchedEffect
        restoreFocus()
    }
    // Rows refreshed under the user and the focused one went away: put focus back.
    val rowKeys = remember(visibleRails) { visibleRails.rowKeys() }
    RefocusIfDropped(rowKeys, listHasFocus) { restoreFocus() }
    // Long-press OK on a Continue Watching tile: its menu (null = closed). After a removal
    // focus goes to the neighbouring tile, else the next rail.
    var continueMenu by remember { mutableStateOf<HomeItem?>(null) }
    var removedTick by remember { mutableIntStateOf(0) }
    continueMenu?.let { item ->
        com.khouch.tv.ui.notify.ContinueTileMenu(
            title = item.name,
            onRemove = {
                continueMenu = null
                val row = visibleRails.indexOfFirst { it.isContinueRail() }
                focusMemory.memo = focusAfterRemoval(visibleRails.restoreRows(), row, item.tileKey())
                    ?.let { (r, t) -> RailFocusMemo(r, t, 0) }
                vm.removeContinue(mode, item)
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
    // Rows reordered under focus: LazyColumn keeps its first visible row, which can push the
    // focused rail off screen. Bring it back.
    LaunchedEffect(rowKeys) {
        val k = focusMemory.memo?.rowKey ?: return@LaunchedEffect
        // Not while a chip / language tile has focus (a filter toggle reshapes the rails).
        if (!listHasFocus || chipsHaveFocus || langsHaveFocus) return@LaunchedEffect
        withFrameNanos {}
        val i = rowKeys.indexOf(k)
        if (i >= 0) listState.revealRow(k, homeRailLazyIndex(i, currentPayload.hero.isNotEmpty(), currentHasLangRow))
    }
    // A visible hero / rail never scrolls on focus (TV's default pivots it
    // to ~30% and pushed the hero under the nav); rails keep the default.
    KeepVisibleScroll { restore ->
        LazyColumn(
            state = listState,
            contentPadding = PaddingValues(bottom = TvDimens.SafeV),
            verticalArrangement = Arrangement.spacedBy(4.dp),
            // No focusRestorer here — Compose Foundation 1.7 throws
            // "Release should only be called once" on LazyLayoutPinnableItem
            // when the parent LazyColumn is detached during a mode switch
            // (Movies → Series). Lose nothing by dropping it; focus
            // naturally lands on the first item on re-entry.
            modifier = Modifier.fillMaxSize().onFocusChanged { listHasFocus = it.hasFocus },
        ) {
            if (payload.hero.isNotEmpty()) {
                item("hero") { HeroBillboard(payload.hero, mode = mode, hasProgress = heroHasProgress, onPlay = onPlay, onOpenDetail = onOpenDetail, onOpenDiskSeries = onOpenDiskSeries, focusRequester = railFocus, kid = kid, onFocused = focusMemory::onHeroFocused) }
            }
            if (langTiles.isNotEmpty() && (mode == "movie" || mode == "series")) {
                item("langs") {
                    restore {
                        Box(Modifier.onFocusChanged { langsHaveFocus = it.hasFocus }) {
                            LanguageTilesRow(tiles = langTiles, active = activeFilters, onPick = { vm.pickOnly(it) })
                        }
                    }
                }
            }
            item("chips") {
                restore {
                    Box(Modifier.onFocusChanged { chipsHaveFocus = it.hasFocus }) {
                        FilterChipStrip(
                            chips = chips,
                            active = activeFilters,
                            onToggle = { vm.toggleFilter(it) },
                        )
                    }
                }
            }
            if (visibleRails.isEmpty()) {
                item("empty") {
                    Box(
                        modifier = Modifier.fillMaxWidth().padding(48.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            "No ${mode}s match this filter.",
                            color = KhouchColors.FgDim,
                            fontSize = 16.sp,
                        )
                    }
                }
            } else {
                railItems(visibleRails, rowKeys) { idx, rail ->
                    restore {
                        RailView(
                            rail = rail,
                            focusRequester = if (idx == 0 && payload.hero.isEmpty()) railFocus else null,
                            tileWidth = posterTileWidthDp(kid).dp,
                            onTileFocused = { i, k -> focusMemory.onTileFocused(rowKeys[idx], k, i) },
                            previewRailKey = if (mode == "movie" || mode == "series") rowKeys[idx] else null,
                            previewMode = mode,
                            restoreKey = restoreTarget?.takeIf { it.rowKey == rowKeys[idx] }?.tileKey,
                            onRestored = { landed ->
                                restoreTarget = null
                                // Tile never attached: don't strand focus (dpad would jump to the nav).
                                if (!landed) backScope.launch { focusTop() }
                            },
                            onClick = {
                                val key = if (rail.isTrailerRail()) it.playableTrailerKey() else null
                                when {
                                    key != null -> trailerItem = it
                                    it.srcMode == COLLECTION_MODE -> onOpenCollection(it.id, it.name)
                                    it.isSeriesGroup -> onOpenDiskSeries(it.id)
                                    else -> onOpenDetail(it.id)
                                }
                            },
                            onLongClick = if (rail.isContinueRail()) { it -> continueMenu = it } else null,
                        )
                    }
                }
            }
        }
    }
    trailerItem?.let { item ->
        com.khouch.tv.ui.player.TrailerPlayer(
            trailerKey = item.playableTrailerKey() ?: return@let,
            title = item.name,
            kid = kid,
            onClose = { trailerItem = null },
            onMoreInfo = {
                trailerItem = null
                if (item.isSeriesGroup) onOpenDiskSeries(item.id) else onOpenDetail(item.id)
            },
        )
    }
}

// Internal (not private) so HindiCollection can reuse the same rail
// renderer instead of replicating it. Rails are server-driven: any title,
// nullable category_id — nothing here keys off the title. Items carrying
// `progress` (Continue Watching) get a resume bar on the tile.
@Composable
internal fun RailView(
    rail: HomeRail,
    focusRequester: FocusRequester?,
    onClick: (HomeItem) -> Unit,
    tileWidth: Dp = TvDimens.PosterTileWidth,
    // Focus memory (Home, Movies/Series, Library): reports the focused tile, and when
    // [restoreKey] (a tile key, see tileKey()) is set moves focus to that tile once, then
    // calls [onRestored] with whether focus actually landed there.
    onTileFocused: (idx: Int, tileKey: String) -> Unit = { _, _ -> },
    restoreKey: String? = null,
    onRestored: (Boolean) -> Unit = {},
    // Focused-tile previews (Home / Movies / Series): the rail's unique key (so the same
    // title in two rails previews separately) and the mode of tiles without a srcMode.
    // null = no previews in this rail.
    previewRailKey: String? = null,
    previewMode: String? = null,
    // Long-press OK on a tile (Continue Watching: remove menu). null = none.
    onLongClick: ((HomeItem) -> Unit)? = null,
) {
    // Scroll position: rememberLazyListState is saveable and LazyColumn
    // item state is kept (keyed per rail) while the rail is scrolled off.
    val rowState = androidx.compose.foundation.lazy.rememberLazyListState()
    val trailerRail = remember(rail.categoryId, rail.title) { rail.isTrailerRail() }
    // Manual focus memory (focusRestorer on a row pins the LazyColumn item
    // and crashes on mode switch, see HomeRails note). Tracked by tile KEY: a refresh
    // (Continue Watching after playback, the server's per-visit shuffle) reorders the
    // tiles under a focused row, and an index would then name a different tile.
    // `currentKey` follows the focused tile; when focus leaves the row it is committed
    // and when focus re-enters we move it back to that tile.
    val tileKeys = remember(rail.items) { rail.items.map { it.tileKey() } }
    val currentKeys by rememberUpdatedState(tileKeys)
    var committedKey by rememberSaveable { mutableStateOf<String?>(null) }
    var committed by rememberSaveable { mutableIntStateOf(0) }
    var current by remember { mutableIntStateOf(0) }
    var currentKey by remember { mutableStateOf<String?>(null) }
    var rowHadFocus by remember { mutableStateOf(false) }
    val requesters = remember { HashMap<String, FocusRequester>() }
    // Tiles changed under the row (a refresh): keep the focused tile where it was on screen
    // (else the row keeps its index position), applied by the very next measure. If the
    // focused tile left the row, the tile now in its slot takes focus (below).
    val lastKeys = remember { arrayOf(tileKeys) }
    val refocusKey = remember { arrayOfNulls<String>(1) }
    if (lastKeys[0] != tileKeys) {
        androidx.compose.runtime.snapshots.Snapshot.withoutReadObservation {
            keepRowPosition(lastKeys[0], tileKeys, currentKey.takeIf { rowHadFocus }, rowState.firstVisibleItemIndex)?.let { a ->
                rowState.requestScrollToItem(a.first, if (a.keepOffset) rowState.firstVisibleItemScrollOffset else 0)
                // A refocus still pending from a change one frame ago survives this one, by slot
                // (that tile was never focused, the user isn't attached to it).
                refocusKey[0] = a.refocus ?: refocusKey[0]?.let { k ->
                    val slot = lastKeys[0].indexOf(k)
                    if (slot >= 0) tileKeys.getOrNull(slot.coerceAtMost(tileKeys.size - 1)) else null
                }
            }
        }
    }
    androidx.compose.runtime.SideEffect {
        if (lastKeys[0] != tileKeys) {
            lastKeys[0] = tileKeys
            val live = tileKeys.toHashSet()
            requesters.keys.retainAll(live)
        }
    }
    val scope = rememberCoroutineScope()
    val tilePreview = com.khouch.tv.ui.common.LocalTilePreview.current
    // One stable lambda per row (not a new one per tile per recomposition).
    val scrollRowBy: ((Float) -> Unit)? = remember(rowState, previewRailKey, scope) {
        if (previewRailKey != null) { px -> scope.launch { runCatching { rowState.animateScrollBy(px) } } } else null
    }
    // Moves focus to [target] as a restore: quiet for tile previews (no dwell until the user moves).
    suspend fun quietFocus(target: String) {
        val pk = previewRailKey?.let { "$it|$target" }
        if (pk != null) tilePreview?.restoringFocus(pk)
        try {
            runCatching { requesters[target]?.requestFocus() }
            withFrameNanos {}
        } finally {
            if (pk != null) tilePreview?.restoreDone(pk)
        }
    }
    LaunchedEffect(tileKeys) {
        val k = refocusKey[0] ?: return@LaunchedEffect
        withFrameNanos {}
        refocusKey[0] = null
        // The row-entry redirect must land on this tile, not a stale committed index.
        committedKey = k
        val idx = currentKeys.indexOf(k)
        committed = idx.coerceAtLeast(0)
        if (currentKey == k) return@LaunchedEffect
        if (idx >= 0 && rowState.layoutInfo.visibleItemsInfo.none { it.index == idx }) {
            runCatching { rowState.scrollToItem(idx) }
        }
        quietFocus(k)
    }
    LaunchedEffect(restoreKey) {
        var key = restoreKey ?: return@LaunchedEffect
        // The row-entry redirect below must not bounce focus to an older tile.
        committedKey = key
        // Let the row lay out with its saved scroll first; only scroll when the tile is
        // off screen, so coming back keeps the row exactly where it was.
        withFrameNanos {}
        var landed = false
        var scrolls = 0
        // The tile's FocusRequester attaches once it is composed + placed; retry a few frames.
        // Already focused (a refresh re-ran the restore): nothing to move, no focus event.
        for (attempt in 0 until 12) {
            if (rowHadFocus && currentKey == key) { landed = true; break }
            var idx = currentKeys.indexOf(key)
            // A refresh mid-restore dropped the tile: the one now in its slot.
            if (idx < 0) {
                idx = resolveTileIndex(currentKeys, null, committed) ?: break
                key = currentKeys[idx]
                committedKey = key
            }
            committed = idx
            // Checked every attempt: a refresh can reshuffle the row while this runs.
            if (scrolls < 3 && rowState.layoutInfo.visibleItemsInfo.none { it.index == idx }) {
                scrolls++
                runCatching { rowState.scrollToItem(idx) }
            }
            quietFocus(key)
        }
        if (!landed) landed = rowHadFocus && currentKey == key
        onRestored(landed)
    }
    Column(modifier = Modifier.fillMaxWidth().focusGroup()) {
        Row(
            modifier = Modifier.padding(start = TvDimens.SafeH, bottom = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                rail.title,
                color = KhouchColors.Fg,
                fontSize = 19.sp,
                style = com.khouch.tv.ui.theme.KhouchDisplay,
            )
            if (rail.total > rail.items.size) {
                Spacer(Modifier.width(12.dp))
                Text("${rail.total}", color = KhouchColors.FgDim, fontSize = 14.sp)
            }
        }
        LazyRow(
            state = rowState,
            // Vertical padding leaves room for the focused tile's scale
            // so it isn't clipped by the row bounds.
            contentPadding = PaddingValues(horizontal = TvDimens.SafeH, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(TvDimens.RailGap),
            modifier = Modifier
                .fillMaxWidth()
                .onFocusChanged { st ->
                    if (st.hasFocus && !rowHadFocus) {
                        val keys = currentKeys
                        val target = resolveTileIndex(keys, committedKey, committed)
                        val targetKey = target?.let { keys[it] }
                        if (target != null && targetKey != null && targetKey != currentKey) {
                            scope.launch {
                                // Entered by a restore / top fallback (quiet focus): the redirect
                                // is part of it, not a dwell.
                                val pk = previewRailKey?.let { "$it|$targetKey" }?.takeIf { tilePreview?.focusedQuietly == true }
                                if (pk != null) tilePreview?.restoringFocus(pk)
                                try {
                                    runCatching {
                                        if (rowState.layoutInfo.visibleItemsInfo.none { it.index == target }) {
                                            rowState.scrollToItem(target)
                                            delay(32)
                                        }
                                        requesters[targetKey]?.requestFocus()
                                    }
                                    if (pk != null) withFrameNanos {}
                                } finally {
                                    if (pk != null) tilePreview?.restoreDone(pk)
                                }
                            }
                        }
                    } else if (!st.hasFocus && rowHadFocus) {
                        committed = current
                        committedKey = currentKey
                    }
                    rowHadFocus = st.hasFocus
                }
                .let { if (focusRequester != null) it.focusRequester(focusRequester) else it }
                .trapHorizontalFocus(),
        ) {
            itemsIndexed(rail.items, key = { _, it -> it.tileKey() }) { idx, item ->
                val tileKey = item.tileKey()
                val req = remember(tileKey) { requesters.getOrPut(tileKey) { FocusRequester() } }
                // Top 10: the place as a large numeral beside the poster.
                Row(verticalAlignment = Alignment.Bottom) {
                if (rail.numbered && item.rank != null) RankNumeral(item.rank)
                PosterTile(
                    item = item,
                    onClick = { onClick(item) },
                    onLongClick = onLongClick?.takeIf { item.srcMode != MORE_MODE }?.let { f -> { f(item) } },
                    width = tileWidth,
                    playBadge = trailerRail && item.playableTrailerKey() != null,
                    previewKey = previewRailKey?.let { "$it|${item.srcMode}:${item.id}" },
                    previewMode = item.srcMode ?: previewMode,
                    scrollRowBy = scrollRowBy,
                    modifier = Modifier
                        .focusRequester(req)
                        .onFocusChanged {
                            if (it.isFocused) {
                                current = idx
                                currentKey = tileKey
                                onTileFocused(idx, tileKey)
                                // Focus bring-into-view aligns to the viewport edge and
                                // ignores contentPadding, which leaves the first tile
                                // clipped at x=0; re-pin to the padded start.
                                if (idx == 0 && (rowState.firstVisibleItemIndex != 0 || rowState.firstVisibleItemScrollOffset != 0)) {
                                    scope.launch { runCatching { rowState.animateScrollToItem(0) } }
                                }
                            }
                        },
                )
                }
            }
        }
    }
}

@Composable
private fun RankNumeral(rank: Int) {
    Text(
        "$rank",
        color = KhouchColors.FgDim,
        style = com.khouch.tv.ui.theme.KhouchDisplay,
        fontSize = 104.sp,
        lineHeight = 104.sp,
        maxLines = 1,
        softWrap = false,
        modifier = Modifier.padding(end = 6.dp),
    )
}

// Internal (not private) so MoreLikeThisSection on the detail screen
// can reuse the same focusable poster tile instead of duplicating it.
@Composable
internal fun PosterTile(
    item: HomeItem,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    width: Dp = TvDimens.PosterTileWidth,
    // "New trailers" tiles: OK plays the trailer, so mark them with a play badge.
    playBadge: Boolean = false,
    // Focused-tile preview (TilePreviewController): unique tile key + the title's mode.
    previewKey: String? = null,
    previewMode: String? = null,
    // Scrolls the tile's row by px (keeps an expanded card on screen).
    scrollRowBy: ((Float) -> Unit)? = null,
    onLongClick: (() -> Unit)? = null,
) {
    var focused by remember { mutableStateOf(false) }
    val preview = com.khouch.tv.ui.common.LocalTilePreview.current
        ?.takeIf { previewKey != null && com.khouch.tv.playback.TilePreviewLogic.eligibleMode(previewMode) && item.srcMode != MORE_MODE && !item.isSeriesGroup }
    // Only this tile's own expansion recomposes it (not every focus move in the row).
    val expanded by remember(preview, previewKey) {
        androidx.compose.runtime.derivedStateOf {
            preview != null && (preview.state as? com.khouch.tv.playback.TilePreviewState.Expanded)?.key == previewKey
        }
    }
    val cardWidth by androidx.compose.animation.core.animateDpAsState(
        if (expanded) com.khouch.tv.playback.TilePreviewLogic.expandedWidthDp(width.value).dp else width,
        androidx.compose.animation.core.tween(280, easing = androidx.compose.animation.core.FastOutSlowInEasing),
        label = "tileW",
    )
    if (preview != null && previewKey != null) {
        androidx.compose.runtime.DisposableEffect(preview, previewKey) {
            onDispose { preview.onBlur(previewKey) }
        }
    }
    // Keep the whole wide card (plus its focus ring) on screen once it has grown:
    // scroll the row by exactly the overflow past the right safe inset (a
    // bringIntoView request would pivot the row on Android TV even when it fits).
    val density = androidx.compose.ui.platform.LocalDensity.current
    val screenWpx = with(density) { androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp.dp.toPx() }
    // Plain holder (not state), written only while expanded: no per-frame writes while rows scroll.
    val cardBounds = remember { arrayOf(androidx.compose.ui.geometry.Rect.Zero) }
    LaunchedEffect(expanded) {
        if (!expanded || scrollRowBy == null) return@LaunchedEffect
        delay(300)
        val b = cardBounds[0]
        // The safe inset, plus what the 1.08x focus scale adds on the right.
        val limit = screenWpx - with(density) { TvDimens.SafeH.toPx() } - b.width * 0.04f
        if (b.right > limit) scrollRowBy(b.right - limit)
    }
    Card(
        // A tile playing the title stream itself goes straight into the player (handoff);
        // a trailer / the pan (or no preview) opens the detail as before.
        onClick = { if (preview?.handOff(previewKey) != true) { preview?.cancel(); onClick() } },
        onLongClick = onLongClick?.let { f -> { preview?.cancel(); f() } },
        colors = CardDefaults.colors(
            containerColor = KhouchColors.Bg2,
            contentColor = KhouchColors.Fg,
            focusedContainerColor = KhouchColors.Bg3,
        ),
        border = com.khouch.tv.ui.common.KhouchCardBorder(corner = 10.dp),
        glow = com.khouch.tv.ui.common.KhouchCardGlow(),
        scale = com.khouch.tv.ui.common.KhouchCardScale(),
        modifier = modifier
            .onFocusChanged {
                focused = it.isFocused
                if (preview != null && previewKey != null && previewMode != null) {
                    if (it.isFocused) preview.onFocus(previewKey, item, previewMode) else preview.onBlur(previewKey)
                }
            }
            .then(if (preview != null && expanded) Modifier.onGloballyPositioned { cardBounds[0] = it.boundsInWindow() } else Modifier)
            .width(cardWidth),
    ) {
        Column {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    // Poster height (2:3 of the idle width) also when the card is wide.
                    .height(width * 1.5f)
                    .clip(RoundedCornerShape(topStart = 8.dp, topEnd = 8.dp)),
            ) {
                if (expanded && preview != null && previewKey != null && previewMode != null) {
                    TilePreviewCard(preview, previewKey, item, previewMode)
                } else {
                // TMDB poster pre-included in the response — no per-tile
                // fetch fan-out. Rewritten to w342 (sharp at ~176dp on a
                // 1080p panel without decoding the full-size original).
                if (item.srcMode == MORE_MODE) {
                    Box(Modifier.fillMaxSize().background(KhouchColors.Bg3), contentAlignment = Alignment.Center) {
                        Text("See all \u203A", color = KhouchColors.Fg, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                    }
                } else com.khouch.tv.ui.common.PosterImage(
                    url = (item.poster ?: item.icon).tmdbSize(TV_POSTER_SIZE),
                    title = item.name,
                    modifier = Modifier.fillMaxSize(),
                )
                // Technical badges (MKV, rating) are intentionally not shown on tiles:
                // they live on the detail screen. Exception: the surround badge
                // ("5.1" / "7.1" / "Atmos"), small and translucent, top-left.
                if (item.srcMode != MORE_MODE && (item.newEpisodes ?: 0) <= 0) {
                    com.khouch.tv.ui.common.SurroundBadge.of(item.audioBadge, item.audioChannels)?.let { b ->
                        TileBadge(b, Color(0x99000000), Color(0xE6FFFFFF), Modifier.align(Alignment.TopStart))
                    }
                }
                // Language badge — distinguishes same-poster dub variants
                // in search. Top-center; Accent2 (brass) so it never
                // reads as the same kind of badge as 5.1/7.1.
                item.dubLang?.takeIf { (item.newEpisodes ?: 0) <= 0 }?.let { lang ->
                    TileBadge(langBadgeCode(lang), KhouchColors.Accent2.copy(alpha = 0.95f), KhouchColors.OnAccent, Modifier.align(Alignment.TopCenter))
                }
                // Followed series with episodes added since this profile last opened it.
                com.khouch.tv.ui.notify.NotifyLogic.newEpisodesBadge(item.newEpisodes)?.let { b ->
                    TileBadge(b, KhouchColors.Accent, KhouchColors.OnAccent, Modifier.align(Alignment.TopEnd))
                }
                if (playBadge) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.Center)
                            .size(46.dp)
                            .background(Color(0xB3000000), androidx.compose.foundation.shape.CircleShape),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text("\u25B6", color = Color.White, fontSize = 20.sp, modifier = Modifier.padding(start = 3.dp))
                    }
                }
                // Netflix-style: no caption under idle tiles; the focused
                // tile shows its title on a bottom scrim (1 line).
                if (focused && item.srcMode != MORE_MODE) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomStart)
                            .fillMaxWidth()
                            .background(Brush.verticalGradient(listOf(Color.Transparent, Color(0xE6000000))))
                            .padding(start = 8.dp, end = 8.dp, top = 22.dp, bottom = 10.dp),
                    ) {
                        Text(
                            item.name,
                            color = Color.White,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                }
                // Resume bar (Continue Watching).
                val frac = progressFraction(item.progress?.p, item.progress?.d)
                if (frac != null) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomStart)
                            .fillMaxWidth()
                            .height(3.dp)
                            .background(Color(0x99000000)),
                    ) {
                        Box(
                            Modifier
                                .fillMaxWidth(frac)
                                .height(3.dp)
                                .background(KhouchColors.Accent),
                        )
                    }
                }
            }
        }
    }
}

// Small corner chip (10sp): the language chip and the surround badge.
@Composable
private fun TileBadge(text: String, bg: Color, fg: Color, modifier: Modifier) {
    Text(
        text,
        color = fg,
        fontSize = 10.sp,
        fontWeight = FontWeight.Bold,
        letterSpacing = 0.04.em,
        modifier = modifier
            .padding(5.dp)
            .background(bg, RoundedCornerShape(3.dp))
            .padding(horizontal = 5.dp, vertical = 2.dp),
    )
}

// Netflix-style billboard: full-bleed backdrop (w1280), left scrim,
// title / meta / short synopsis, Play + More Info. Static (no rotation
// timer — it burned CPU on Chromecast hardware). First hero item only.
@Composable
internal fun HeroBillboard(
    heroItems: List<HeroItem>,
    mode: String,
    hasProgress: Boolean,
    onPlay: (Long) -> Unit,
    onOpenDetail: (Long) -> Unit,
    onOpenDiskSeries: (Long) -> Unit = {},
    focusRequester: FocusRequester? = null,
    kid: Boolean = false,
    // Focus entered the hero (rail screens forget their remembered tile).
    onFocused: () -> Unit = {},
) {
    val pick = remember(heroItems) { pickHero(heroItems) } ?: return
    val backdrop = (pick.backdrop ?: pick.poster ?: pick.icon).tmdbSize(TV_BACKDROP_SIZE)
    val screenH = androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp
    val heroH = (screenH * 0.44f).coerceIn(210f, 250f).dp

    // Defer the backdrop image fetch until 200ms after first paint so the
    // Coil init isn't on the critical path of the first frame.
    var showBackdrop by remember(pick.id) { mutableStateOf(false) }
    LaunchedEffect(pick.id) {
        delay(200)
        showBackdrop = true
    }

    val canPlayDirect = mode != "series" && !pick.isSeriesGroup && !hasProgress
    val openDetail = { if (pick.isSeriesGroup) onOpenDiskSeries(pick.id) else onOpenDetail(pick.id) }

    // Focus coming back UP to the hero buttons reveals the whole hero, not
    // just the button row (keep-visible would stop at the buttons).
    val heroReveal = rememberHeroReveal()
    val heroScope = rememberCoroutineScope()
    // Muted trailer preview after a focus dwell on the hero buttons; stops when
    // focus leaves the hero (or Play / More Info navigates away).
    var heroFocused by remember { mutableStateOf(false) }
    var leaving by remember(pick.id) { mutableStateOf(false) }
    Box(
        modifier = Modifier
            .heroReveal(heroReveal)
            .onFocusChanged {
                heroFocused = it.hasFocus
                if (it.hasFocus) { onFocused(); heroScope.launch { heroReveal.reveal() } }
            }
            .fillMaxWidth()
            .height(heroH),
    ) {
        if (showBackdrop && !backdrop.isNullOrBlank()) {
            AsyncImage(
                model = coil3.request.ImageRequest.Builder(androidx.compose.ui.platform.LocalContext.current)
                    .data(backdrop)
                    .crossfade(400)
                    .build(),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
            // Paused while a focused-tile preview plays; sound follows Settings > Preview sound.
            // derivedStateOf: a rail focus move (new dwell state) must not recompose the hero.
            val tiles = com.khouch.tv.ui.common.LocalTilePreview.current
            val tilePlaying by remember(tiles) { androidx.compose.runtime.derivedStateOf { tiles?.isPlaying == true } }
            com.khouch.tv.ui.common.TrailerPreview(
                pick.trailerKey,
                heroFocused && !leaving && !tilePlaying,
                Modifier.fillMaxSize(),
                sound = tiles?.sound == true,
            )
        }
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.horizontalGradient(
                        0f to KhouchColors.Bg,
                        0.35f to KhouchColors.Bg.copy(alpha = 0.85f),
                        0.7f to KhouchColors.Bg.copy(alpha = 0.2f),
                        1f to Color.Transparent,
                    )
                )
                .background(
                    Brush.verticalGradient(
                        0f to Color(0x66000000),
                        0.55f to Color.Transparent,
                        1f to KhouchColors.Bg,
                    )
                ),
        )

        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(start = TvDimens.SafeH, end = 64.dp, top = 16.dp, bottom = 12.dp),
            verticalArrangement = Arrangement.Bottom,
        ) {
            // Hero logo only when the home payload already carries one —
            // no extra per-hero /api/poster fetch. Text otherwise.
            val heroLogo = TitleLogoLogic.pick(pick.logo)
            // Layout changes (1-line plot, tag in the meta row) only once the
            // logo has really loaded; a 404 keeps the plain text layout.
            var heroLogoShown by remember(heroLogo) { mutableStateOf(false) }
            // The tag the logo hides (language / quality) leads the meta row:
            // the fixed-height band has no room for a caption row. Shown only
            // while the logo is (the text title already carries it), and only
            // for adults: the kids hero has no meta row and stays unchanged.
            val heroTag = if (heroLogoShown && !kid) TitleLogoLogic.tagCaption(pick.name) else null
            TitleLogo(
                logoUrl = heroLogo,
                title = pick.name,
                onLogoShown = { heroLogoShown = it },
                // The hero is a fixed ~210-250dp band; anything taller than
                // the budget squashes Play / More Info. The extra 18dp over
                // the 2-line text title is paid for by a 1-line plot below.
                height = 90.dp,
                maxWidth = 560.dp,
            ) {
                Text(
                    pick.name,
                    color = Color.White,
                    fontSize = 32.sp,
                    lineHeight = 36.sp,
                    style = com.khouch.tv.ui.theme.KhouchDisplay,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.width(640.dp),
                )
            }
            Spacer(Modifier.height(8.dp))
            // Kids: title + plot + buttons only (no year / rating / cert / runtime chips).
            if (!kid) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                heroTag?.let { Text(it, color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.SemiBold) }
                pick.year?.takeIf { it.isNotBlank() }?.let { Text(it, color = Color(0xFFDDDDDD), fontSize = 14.sp) }
                pick.rating?.let { Text("★ %.1f".format(it), color = KhouchColors.Accent2, fontSize = 14.sp, fontWeight = FontWeight.SemiBold) }
                pick.usCert?.takeIf { it.isNotBlank() }?.let {
                    Text(
                        it,
                        color = Color.White,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier
                            .background(Color(0x55FFFFFF), RoundedCornerShape(3.dp))
                            .padding(horizontal = 6.dp, vertical = 1.dp),
                    )
                }
                pick.runtime?.takeIf { it > 0 }?.let {
                    val h = it / 60; val m = it % 60
                    Text(if (h > 0) "${h}h ${m}m" else "${m}m", color = Color(0xFFDDDDDD), fontSize = 14.sp)
                }
            }
            val plot = pick.plot
            if (!plot.isNullOrBlank()) {
                Spacer(Modifier.height(10.dp))
                Text(
                    plot,
                    color = Color(0xFFEDEDED),
                    fontSize = 15.sp,
                    lineHeight = 20.sp,
                    // 1 line under a logo: it pays for the taller logo box.
                    maxLines = if (heroLogoShown) 1 else 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.width(600.dp),
                )
            }
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.trapHorizontalFocus()) {
                androidx.tv.material3.Button(
                    onClick = { leaving = true; if (canPlayDirect) onPlay(pick.id) else openDetail() },
                    colors = com.khouch.tv.ui.common.primaryButtonColors(),
                    border = com.khouch.tv.ui.common.primaryButtonBorder(),
                    modifier = Modifier.let { if (focusRequester != null) it.focusRequester(focusRequester) else it },
                ) {
                    Text(
                        if (canPlayDirect) "▶  Play" else if (hasProgress) "▶  Resume" else "▶  Watch",
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 0.dp),
                    )
                }
                androidx.tv.material3.Button(
                    onClick = { leaving = true; openDetail() },
                    colors = com.khouch.tv.ui.common.secondaryButtonColors(),
                ) {
                    Text(
                        "ⓘ  More Info",
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 0.dp),
                    )
                }
            }
        }
    }
}

// Collapsed filter control above the rails: one "Filters" button (with the number
// of active filters) that opens a dialog with the language / 4K / region chips.
@Composable
private fun FilterChipStrip(
    chips: List<Pair<String, String>>,
    active: Set<String>,
    onToggle: (String) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = TvDimens.SafeH, vertical = 4.dp).trapHorizontalFocus(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        FilterChip(
            label = if (active.isEmpty()) "Filters" else "Filters (${active.size})",
            selected = active.isNotEmpty(),
            onClick = { open = true },
        )
        if (active.isNotEmpty()) {
            val names = chips.filter { it.first in active }.joinToString(", ") { it.second }
            Text(names, color = KhouchColors.FgDim, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
    if (open) {
        androidx.compose.ui.window.Dialog(onDismissRequest = { open = false }) {
            Column(
                modifier = Modifier
                    .background(KhouchColors.Bg2, RoundedCornerShape(16.dp))
                    .border(1.dp, KhouchColors.Line, RoundedCornerShape(16.dp))
                    .padding(20.dp)
                    .width(420.dp),
            ) {
                Text("Filters", color = KhouchColors.Fg, fontSize = 22.sp, style = com.khouch.tv.ui.theme.KhouchDisplay)
                Spacer(Modifier.height(12.dp))
                LazyColumn(modifier = Modifier.height(360.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(chips, key = { it.first }) { (key, label) ->
                        val selected = if (key == "all") active.isEmpty() else key in active
                        Box(Modifier.fillMaxWidth()) {
                            FilterChip(label = if (selected && key != "all") "\u2713  $label" else label, selected = selected, onClick = { onToggle(key) })
                        }
                    }
                }
            }
        }
    }
}

// Same states as TvGuideScreen's FilterChip (chipColors).
@Composable
private fun FilterChip(label: String, selected: Boolean, onClick: () -> Unit) {
    Card(
        onClick = onClick,
        colors = com.khouch.tv.ui.common.chipColors(selected, idleContent = KhouchColors.FgDim),
        border = com.khouch.tv.ui.common.KhouchChipBorder(),
    ) {
        Text(label, fontSize = 14.sp, modifier = Modifier.padding(horizontal = 10.dp, vertical = 2.dp))
    }
}

// Keyed rail items: stable and unique even when server rails share a title.
// [keys] = items.rowKeys(): position-independent, so a refresh moves rows instead of
// recreating them (and dropping focus).
private inline fun androidx.compose.foundation.lazy.LazyListScope.railItems(
    items: List<HomeRail>,
    keys: List<String>,
    crossinline content: @Composable (Int, HomeRail) -> Unit,
) {
    items(items.size, key = { i -> keys[i] }) { i ->
        content(i, items[i])
    }
}

// "Browse by language": big tiles that apply the same server-tag filter as the
// Filters dialog (only that language active; pick it again to clear).
@Composable
private fun LanguageTilesRow(tiles: List<LangTile>, active: Set<String>, onPick: (String) -> Unit) {
    Column(Modifier.fillMaxWidth().focusGroup()) {
        Text(
            "BROWSE BY LANGUAGE",
            color = KhouchColors.FgDim,
            fontSize = 14.sp,
            style = com.khouch.tv.ui.theme.KhouchDisplay,
            modifier = Modifier.padding(start = TvDimens.SafeH, top = 6.dp, bottom = 2.dp),
        )
        LazyRow(
            contentPadding = PaddingValues(horizontal = TvDimens.SafeH, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.trapHorizontalFocus(),
        ) {
            items(tiles, key = { it.key }) { t ->
                val selected = active == setOf(t.key)
                Card(
                    onClick = { onPick(t.key) },
                    colors = CardDefaults.colors(
                        containerColor = if (selected) KhouchColors.Selected else KhouchColors.Bg2,
                        contentColor = KhouchColors.Fg,
                        focusedContainerColor = if (selected) KhouchColors.Selected else KhouchColors.Bg3,
                        focusedContentColor = KhouchColors.Fg,
                    ),
                    border = com.khouch.tv.ui.common.KhouchCardBorder(corner = 12.dp),
                    glow = com.khouch.tv.ui.common.KhouchCardGlow(),
                    scale = com.khouch.tv.ui.common.KhouchCardScale(),
                    modifier = Modifier.size(width = 200.dp, height = 112.dp),
                ) {
                    Column(
                        modifier = Modifier.fillMaxSize().padding(12.dp),
                        verticalArrangement = Arrangement.Center,
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text(
                            t.nativeName,
                            fontSize = 32.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = if (selected) KhouchColors.AccentInk else KhouchColors.Fg,
                            maxLines = 1,
                        )
                        if (t.nativeName != t.english) {
                            Text(t.english, fontSize = 16.sp, maxLines = 1)
                        }
                    }
                }
            }
        }
    }
}
