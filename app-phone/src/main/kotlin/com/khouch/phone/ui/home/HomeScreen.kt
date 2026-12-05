package com.khouch.phone.ui.home

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.mutableStateOf
import com.khouch.fonts.display
import com.khouch.core.util.TitleLogoLogic
import com.khouch.phone.ui.common.TitleLogo
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.Translate
import androidx.compose.material.icons.filled.Tv
import androidx.compose.material.icons.filled.VideoLibrary
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.em
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import coil3.compose.AsyncImage
import com.khouch.core.data.model.FilterConfig
import com.khouch.core.data.model.HeroItem
import com.khouch.core.data.model.HomeItem
import com.khouch.core.home.isContinueRail
import com.khouch.core.home.withoutContinue
import com.khouch.core.playback.isTrailerRail
import com.khouch.core.playback.playableTrailerKey
import com.khouch.core.playback.withPlayableTrailers
import com.khouch.core.data.model.HomeRail
import com.khouch.core.data.model.HomeResponse
import com.khouch.core.data.model.Stream
import com.khouch.core.data.repo.KhouchRepository
import com.khouch.core.util.tmdbSize
import com.khouch.phone.ui.common.CertBadge
import com.khouch.phone.ui.common.isWide
import com.khouch.phone.ui.guide.TvGuideScreen
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.koin.androidx.compose.koinViewModel

// Navigation contract: from a tile, the home screen can either open a
// detail screen (movie/series) or play directly (live). The phone
// nav host decides which based on `mode`.
sealed class HomeAction {
    // Long, not Int — id comes from HomeItem.id, shared across all
    // modes; disk ids can overflow Int32.
    data class OpenDetail(val mode: String, val id: Long, val name: String) : HomeAction()
    data class PlayLive(val item: HomeItem) : HomeAction()
    // A past programme on a catch-up channel (epoch seconds).
    data class ReplayLive(val item: HomeItem, val startSec: Long) : HomeAction()
    data class SeeAll(val mode: String, val categoryId: String, val title: String) : HomeAction()
    // Disk mode only: a tile grouping Save-to-Disk episodes under one
    // series (HomeItem.isSeriesGroup) — opens the episode picker
    // instead of a normal detail screen.
    data class OpenDiskSeries(val id: Long, val name: String) : HomeAction()
    // A TMDB collection tile (Harry Potter, MCU...): its titles in release order.
    data class OpenCollection(val id: Long, val name: String) : HomeAction()
}

class HomeViewModel(private val repo: KhouchRepository) : ViewModel() {
    private val _home = MutableStateFlow<Map<String, HomeResponse>>(emptyMap())
    val home = _home.asStateFlow()
    private val _loading = MutableStateFlow(false)
    val loading = _loading.asStateFlow()
    private val _errors = MutableStateFlow<Map<String, String>>(emptyMap())
    val errors = _errors.asStateFlow()
    val filterConfig = repo.filterConfig
    val diskEnabled = repo.diskEnabled

    // Active chip filter per mode. Set<String> of tag keys; AND logic.
    private val _filters = MutableStateFlow<Map<String, Set<String>>>(emptyMap())
    val filters = _filters.asStateFlow()

    fun toggleFilter(mode: String, key: String) {
        val cur = _filters.value[mode].orEmpty()
        val next = if (key in cur) cur - key else cur + key
        _filters.value = _filters.value + (mode to next)
    }

    // Modes with a fetch in flight (main thread only) and when each payload last arrived.
    private val inFlight = HashSet<String>()
    private val fetchedAt = HashMap<String, Long>()
    // Set when Home opened a detail / the player: the next refresh is not throttled.
    private var leftForContent = false
    // Modes whose forced refresh arrived while a fetch was in flight: re-run after it.
    private val pendingForce = HashSet<String>()

    fun load(mode: String) {
        if (_home.value.containsKey(mode)) return
        fetch(mode, initial = true)
    }

    private fun fetch(mode: String, initial: Boolean, force: Boolean = false) {
        if (!inFlight.add(mode)) {
            if (force) pendingForce.add(mode)
            return
        }
        viewModelScope.launch {
            if (initial) { _loading.value = true; _errors.value = _errors.value - mode }
            try {
                runCatching { repo.home(mode) }
                    .onSuccess {
                        _home.value = _home.value + (mode to it)
                        _errors.value = _errors.value - mode
                        fetchedAt[mode] = android.os.SystemClock.elapsedRealtime()
                    }
                    .onFailure {
                        android.util.Log.e("HomeViewModel", "fetch($mode) failed", it)
                        // A failed silent refresh keeps the old payload and shows no error.
                        if (initial) _errors.value = _errors.value + (mode to com.khouch.core.util.friendlyError(it))
                    }
            } finally {
                inFlight.remove(mode)
                if (initial) _loading.value = false
                if (pendingForce.remove(mode)) fetch(mode, initial = false)
            }
        }
    }

    /** Re-fetch [mode] unless it arrived < [REFRESH_MIN_MS] ago ([force] skips that). Loads if never loaded. */
    fun refresh(mode: String, force: Boolean = false) {
        if (!_home.value.containsKey(mode)) return load(mode)
        val age = android.os.SystemClock.elapsedRealtime() - (fetchedAt[mode] ?: 0L)
        if (!force && age < REFRESH_MIN_MS) return
        fetch(mode, initial = false, force = force)
    }

    fun markLeftForContent() { leftForContent = true }

    /** Remove one title from [mode]'s Continue Watching: the rail updates at once, then the server call. */
    fun removeContinue(mode: String, id: Long) {
        _home.value[mode]?.let { _home.value = _home.value + (mode to it.withoutContinue(id)) }
        viewModelScope.launch {
            runCatching { repo.removeRecent(mode, id) }
            refresh(mode, force = true)
        }
    }

    /** Mixed Home tab: on entering it and on every resume. */
    fun refreshHome(modes: List<String>) {
        val force = leftForContent
        leftForContent = false
        modes.forEach { refresh(it, force) }
    }

    companion object {
        const val REFRESH_MIN_MS = 45_000L
    }
}

@Composable
fun HomeScreen(
    onAction: (HomeAction) -> Unit,
    onSearch: () -> Unit,
    onSettings: () -> Unit,
    onMovieNight: () -> Unit = {},
) {
    val vm: HomeViewModel = koinViewModel()
    // Anything that leaves for content (from any tab, search or settings) forces
    // the mixed Home tab's next refresh, so Continue Watching is fresh on return.
    val navAction: (HomeAction) -> Unit = { vm.markLeftForContent(); onAction(it) }
    val navSearch = { vm.markLeftForContent(); onSearch() }
    val navSettings = { vm.markLeftForContent(); onSettings() }
    // rememberSaveable so the selected tab survives leaving and
    // returning (e.g. via the player) — without it, every return
    // from PlayerScreen reset to Movies even when the user was on Live.
    var selectedTab by rememberSaveable { mutableIntStateOf(0) }
    val diskEnabled by vm.diskEnabled.collectAsState()
    val tabs = remember(diskEnabled) {
        buildList {
            add("Home" to "home")
            add("Movies" to "movie")
            add("Series" to "series")
            add("Live" to "live")
            if (diskEnabled) add("Disk" to "disk")
        }
    }
    // A saved instance state from before the Hindi tab was removed (or
    // from a session where Disk wasn't enabled yet) could restore an
    // out-of-bounds index — now out of bounds for the current tab list,
    // which would crash HomeScreen on first composition.
    if (selectedTab !in tabs.indices) selectedTab = 0
    // selectedTab is local Compose state, not a NavHost destination —
    // Home is the terminal back-stack entry, so with no BackHandler a
    // single hardware Back press from any non-first tab fell straight
    // through to the default finish-Activity behavior and exited the
    // whole app. Netflix/YouTube-style convention: Back returns to the
    // first tab before ever exiting.
    BackHandler(enabled = selectedTab != 0) { selectedTab = 0 }
    val wide = com.khouch.phone.ui.common.LocalWidthClass.current.isWide

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    // Brand lockup: the couch + play tile and the KHOUCH wordmark.
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        androidx.compose.foundation.Image(
                            painter = androidx.compose.ui.res.painterResource(
                                id = com.khouch.phone.R.drawable.brand_mark,
                            ),
                            contentDescription = null,
                            modifier = androidx.compose.ui.Modifier.size(32.dp),
                        )
                        Spacer(Modifier.width(10.dp))
                        Text(
                            "KHOUCH",
                            style = MaterialTheme.typography.titleLarge.display(),
                            color = MaterialTheme.colorScheme.onBackground,
                        )
                    }
                },
                actions = {
                    com.khouch.phone.cast.CastButton()
                    IconButton(onClick = { vm.markLeftForContent(); onMovieNight() }) {
                        Icon(
                            androidx.compose.ui.res.painterResource(com.khouch.phone.R.drawable.ic_movie_night),
                            contentDescription = "Movie night",
                        )
                    }
                    IconButton(onClick = navSearch) {
                        Icon(Icons.Default.Search, contentDescription = "Search")
                    }
                    IconButton(onClick = navSettings) {
                        Icon(Icons.Default.Settings, contentDescription = "Settings")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                ),
            )
        },
        bottomBar = {
            // Tablets (medium / expanded width) get a navigation rail instead.
            if (!wide) NavigationBar(containerColor = MaterialTheme.colorScheme.surface) {
                tabs.forEachIndexed { i, (label, _) ->
                    NavigationBarItem(
                        selected = selectedTab == i,
                        onClick = { selectedTab = i },
                        icon = { Icon(tabIcon(label), contentDescription = label) },
                        label = { Text(label) },
                        colors = NavigationBarItemDefaults.colors(
                            selectedIconColor = MaterialTheme.colorScheme.primary,
                            selectedTextColor = MaterialTheme.colorScheme.primary,
                            indicatorColor = MaterialTheme.colorScheme.surface,
                        ),
                    )
                }
            }
        },
        containerColor = MaterialTheme.colorScheme.background,
    ) { pv ->
        val (_, mode) = tabs[selectedTab]

        Row(Modifier.fillMaxSize().padding(pv)) {
        if (wide) {
            NavigationRail(
                containerColor = MaterialTheme.colorScheme.background,
                // The Scaffold padding already holds the system bars.
                windowInsets = WindowInsets(0, 0, 0, 0),
            ) {
                Spacer(Modifier.height(8.dp))
                tabs.forEachIndexed { i, (label, _) ->
                    NavigationRailItem(
                        selected = selectedTab == i,
                        onClick = { selectedTab = i },
                        icon = { Icon(tabIcon(label), contentDescription = label) },
                        label = { Text(label) },
                        colors = NavigationRailItemDefaults.colors(
                            selectedIconColor = MaterialTheme.colorScheme.primary,
                            selectedTextColor = MaterialTheme.colorScheme.primary,
                            indicatorColor = MaterialTheme.colorScheme.surface,
                        ),
                    )
                }
            }
        }
        Box(
            Modifier
                .weight(1f)
                .fillMaxHeight(),
        ) {
            if (mode == "home") {
                MixedHomeTab(vm, navAction)
            } else if (mode == "live") {
                // Phone live mode shows a dedicated EPG channel list
                // (not the home-rails layout). Matches the web's TV
                // Guide view.
                TvGuideScreen(
                    onPlay = { ch -> navAction(HomeAction.PlayLive(streamToHomeItem(ch))) },
                    onReplay = { ch, startSec -> navAction(HomeAction.ReplayLive(streamToHomeItem(ch), startSec)) },
                )
            } else {
                LaunchedEffect(mode) { vm.load(mode) }
                val homeData by vm.home.collectAsState()
                val loading by vm.loading.collectAsState()
                val errors by vm.errors.collectAsState()
                val filters by vm.filters.collectAsState()
                val filterConfig by vm.filterConfig.collectAsState()
                val data = homeData[mode]
                val activeFilter = filters[mode].orEmpty()

                when {
                    loading && data == null -> CircularProgressIndicator(
                        Modifier.align(Alignment.Center),
                        color = MaterialTheme.colorScheme.primary,
                    )
                    data != null -> HomeContent(
                        hero = data.hero,
                        rails = data.rails,
                        collections = data.collections?.items.orEmpty(),
                        chips = data.chips,
                        mode = mode,
                        filterConfig = filterConfig,
                        activeFilter = activeFilter,
                        onToggleFilter = { key -> vm.toggleFilter(mode, key) },
                        onAction = navAction,
                        onRemoveContinue = { id -> vm.removeContinue(mode, id) },
                    )
                    errors[mode] != null -> com.khouch.phone.ui.common.ErrorState(errors[mode]!!, onRetry = { vm.load(mode) }, modifier = Modifier.align(Alignment.Center))
                    else -> Text(
                        "Nothing to show",
                        Modifier.align(Alignment.Center),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        }
    }
}

private fun tabIcon(label: String) = when (label) {
    "Home"   -> Icons.Default.Home
    "Movies" -> Icons.Default.Movie
    "Series" -> Icons.Default.VideoLibrary
    "Disk"   -> Icons.Default.Download
    else     -> Icons.Default.Tv
}

// Rail index the Collections row is shown before (after the personal rails).
internal const val COLLECTIONS_SLOT = 4

// Hero previews play only while the hero is at the top and the list is still.
internal fun heroPreviewAllowed(state: androidx.compose.foundation.lazy.LazyListState): Boolean =
    !state.isScrollInProgress && state.firstVisibleItemIndex == 0 && state.firstVisibleItemScrollOffset < 48

/** "Collections" row: one wide tile per TMDB collection. */
@Composable
internal fun CollectionsRail(items: List<com.khouch.core.data.model.CollectionTile>, onAction: (HomeAction) -> Unit) {
    Column {
        Spacer(Modifier.height(8.dp))
        RailHeader(HomeRail(title = "Collections"), onSeeAll = null)
        LazyRow(
            contentPadding = PaddingValues(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            items(items, key = { it.id }) { c ->
                CollectionCard(c) { onAction(HomeAction.OpenCollection(c.id, c.name)) }
            }
        }
    }
}

@Composable
internal fun CollectionCard(c: com.khouch.core.data.model.CollectionTile, width: androidx.compose.ui.unit.Dp = 220.dp, onClick: () -> Unit) {
    Column(Modifier.width(width).clickable(onClick = onClick)) {
        Box(
            Modifier
                .fillMaxWidth()
                .aspectRatio(16f / 9f)
                .clip(RoundedCornerShape(6.dp))
                .background(MaterialTheme.colorScheme.surface),
        ) {
            com.khouch.phone.ui.common.PosterImage(
                url = (c.backdrop ?: c.poster).tmdbSize("w780"),
                title = c.name,
                modifier = Modifier.fillMaxSize(),
            )
            Box(
                Modifier.fillMaxSize().background(
                    Brush.verticalGradient(0.45f to Color.Transparent, 1f to Color(0xE60D1124)),
                ),
            )
            Text(
                c.name.removeSuffix(" Collection"),
                color = Color.White,
                fontSize = 15.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.align(Alignment.BottomStart).padding(8.dp),
            )
        }
        Spacer(Modifier.height(4.dp))
        Text(
            collectionMeta(c.count, c.firstYear, c.lastYear),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
        )
    }
}

internal fun collectionMeta(count: Int, first: Int?, last: Int?): String {
    val films = if (count == 1) "1 film" else "$count films"
    val years = when {
        first == null -> null
        last == null || last == first -> "$first"
        else -> "$first-$last"
    }
    return listOfNotNull(films.takeIf { count > 0 }, years).joinToString(" · ")
}

internal fun streamToHomeItem(s: Stream): HomeItem = HomeItem(
    id = s.id,
    name = s.name,
    icon = s.icon,
    year = s.year,
    poster = null,
    usCert = null,
    container = s.container,
    tags = s.tags,
)

@Composable
private fun HomeContent(
    hero: List<HeroItem>,
    rails: List<HomeRail>,
    collections: List<com.khouch.core.data.model.CollectionTile>,
    chips: List<com.khouch.core.data.model.ChipDef>,
    mode: String,
    filterConfig: FilterConfig?,
    activeFilter: Set<String>,
    onToggleFilter: (String) -> Unit,
    onAction: (HomeAction) -> Unit,
    onRemoveContinue: (Long) -> Unit,
) {
    val filteredRails = remember(rails, activeFilter) {
        val playable = rails.withPlayableTrailers()
        if (activeFilter.isEmpty()) playable
        else playable.map { rail ->
            rail.copy(items = rail.items.filter { item ->
                activeFilter.all { key -> item.tags.contains(key) }
            })
        }.filter { it.items.isNotEmpty() }
    }

    // "New trailers" tile whose trailer is playing (null = none).
    var trailerItem by remember { mutableStateOf<HomeItem?>(null) }
    val profile by org.koin.compose.koinInject<com.khouch.core.data.repo.KhouchRepository>().profile.collectAsState()
    // Fail closed: no profile yet (bootstrap failed, mid-switch) counts as a kid.
    val kid = profile == null || profile?.kidsBirthYear != null
    trailerItem?.let { item ->
        com.khouch.phone.ui.player.TrailerPlayer(
            trailerKey = item.playableTrailerKey() ?: return@let,
            title = item.name,
            kid = kid,
            onClose = { trailerItem = null },
            onMoreInfo = {
                trailerItem = null
                if (item.isSeriesGroup) onAction(HomeAction.OpenDiskSeries(item.id, item.name))
                else onAction(HomeAction.OpenDetail(mode, item.id, item.name))
            },
        )
    }

    val listState = androidx.compose.foundation.lazy.rememberLazyListState()
    val heroInView by remember { derivedStateOf { heroPreviewAllowed(listState) } }
    LazyColumn(state = listState, contentPadding = PaddingValues(bottom = 16.dp)) {
        if (hero.isNotEmpty() && activeFilter.isEmpty()) {
            item { HeroPager(hero, mode, onAction, previewAllowed = heroInView) }
        }
        item {
            ChipStrip(
                chips = chips,
                fallbackConfig = filterConfig,
                active = activeFilter,
                onToggle = onToggleFilter,
            )
        }
        if (filteredRails.isEmpty() && activeFilter.isNotEmpty()) {
            item {
                Text(
                    "No content matches your filters",
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(32.dp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        itemsIndexed(filteredRails) { i, rail ->
            if (i == COLLECTIONS_SLOT && activeFilter.isEmpty() && collections.isNotEmpty()) {
                CollectionsRail(collections, onAction)
            }
            Spacer(Modifier.height(8.dp))
            // Rail header: title + total + optional "See all" link.
            // The server stamps a category_id on every rail, including
            // synthetic/user-curated ones (Continue Watching / My List /
            // Favorites / "For You" get a "__recents"/"__mylist"/"__favs"/
            // "__rail-<slug>" pseudo id) — CategoryScreen branches on that
            // prefix to source items from /api/home instead of the
            // panel-category streams endpoint, which only understands
            // real numeric category ids.
            val canSeeAll = rail.categoryId != null && rail.total > rail.items.size
            RailHeader(rail, onSeeAll = if (canSeeAll) {
                { onAction(HomeAction.SeeAll(mode, rail.categoryId!!, rail.title)) }
            } else null)
            LazyRow(
                contentPadding = PaddingValues(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                val trailerRail = rail.isTrailerRail()
                items(rail.items) { item ->
                    val openDetail = {
                        if (item.isSeriesGroup) onAction(HomeAction.OpenDiskSeries(item.id, item.name))
                        else onAction(HomeAction.OpenDetail(mode, item.id, item.name))
                    }
                    if (rail.numbered && item.rank != null) {
                        RankedCard(item, item.rank!!, openDetail)
                    } else if (trailerRail && item.playableTrailerKey() != null) {
                        // Trailer-first: tap plays, long-press opens the title.
                        StreamCard(item, playBadge = true, onLongClick = openDetail) { trailerItem = item }
                    } else if (rail.isContinueRail()) {
                        ContinueCard(item, onClick = openDetail) { onRemoveContinue(item.id) }
                    } else if (mode == "disk" && !item.isSeriesGroup) {
                        // Disk files have no detail page: hold for "Play on TV".
                        val menu = remember { mutableStateOf(false) }
                        Box {
                            StreamCard(item, onLongClick = { menu.value = true }, onClick = openDetail)
                            com.khouch.phone.remote.TvMenu(menu, com.khouch.core.remote.RemoteTitle("disk", item.id.toString(), item.container ?: "mp4", title = item.name))
                        }
                    } else {
                        StreamCard(item, onClick = openDetail)
                    }
                }
            }
        }
        if (filteredRails.size <= COLLECTIONS_SLOT && activeFilter.isEmpty() && collections.isNotEmpty()) {
            item { CollectionsRail(collections, onAction) }
        }
    }
}

/** Top 10 tile: the place as a large numeral beside the poster. */
@Composable
internal fun RankedCard(item: HomeItem, rank: Int, onClick: () -> Unit) {
    Row(verticalAlignment = Alignment.Top) {
        Box(Modifier.height(186.dp).padding(end = 4.dp), contentAlignment = Alignment.BottomEnd) {
            Text(
                "$rank",
                style = MaterialTheme.typography.displayLarge.display(),
                fontSize = 96.sp,
                lineHeight = 96.sp,
                maxLines = 1,
                softWrap = false,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        StreamCard(item, onClick = onClick)
    }
}

// Rail header: title + total + optional "See all" link (shown when
// [onSeeAll] is non-null).
@Composable
internal fun RailHeader(rail: HomeRail, onSeeAll: (() -> Unit)?) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .then(if (onSeeAll != null) Modifier.clickable(onClick = onSeeAll) else Modifier)
            .padding(horizontal = 16.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            rail.title,
            style = MaterialTheme.typography.titleMedium.display(),
            fontSize = 18.sp,
            color = MaterialTheme.colorScheme.onBackground,
        )
        if (rail.total > rail.items.size) {
            Spacer(Modifier.width(8.dp))
            Text(
                "${rail.total}",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (onSeeAll != null) {
            Spacer(Modifier.weight(1f))
            Text(
                "See all ›",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
                fontWeight = FontWeight.SemiBold,
            )
        }
    }
}

@Composable
private fun ChipStrip(
    chips: List<com.khouch.core.data.model.ChipDef>,
    fallbackConfig: FilterConfig?,
    active: Set<String>,
    onToggle: (String) -> Unit,
) {
    // The server ships `chips` in /api/home — already filtered to the
    // keys that appear in this profile's rails. On older servers the
    // list is empty, in which case we fall back to filterConfig's
    // master catalog (less precise but at least functional).
    val resolved = remember(chips, fallbackConfig) {
        if (chips.isNotEmpty()) chips.map { it.key to it.label }
        else buildList {
            add("4k" to "4K")
            add("movies" to "Movies")
            fallbackConfig?.groups?.forEach { add(it.key to it.label) }
        }
    }
    if (resolved.isEmpty()) return
    LazyRow(
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        items(resolved) { (key, label) ->
            val on = key in active
            Surface(
                onClick = { onToggle(key) },
                color = if (on) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.surface,
                shape = RoundedCornerShape(16.dp),
            ) {
                Text(
                    label,
                    color = if (on) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface,
                    fontSize = 14.sp,
                    fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                )
            }
        }
    }
}

// HeroPager — swipeable carousel of all server-picked heroes with
// a slow auto-advance. Replaces the old "render hero.first() and
// stop" path that meant the phone effectively showed one item ever.
//
// Auto-advance uses the pager's animateScrollToPage so a finger
// swipe smoothly hands off to the next auto-tick. The timer
// restarts every time currentPage changes (i.e. any swipe), so
// users get a full window on whichever slide they landed on.
// [modeAt] gives each page's source mode (the mixed Home tab alternates
// movie and series heroes); per-mode tabs use [mode] for every page.
@Composable
internal fun HeroPager(
    hero: List<HeroItem>,
    mode: String,
    onAction: (HomeAction) -> Unit,
    modeAt: (Int) -> String = { mode },
    // False while the list is scrolled / scrolling: no trailer preview then.
    previewAllowed: Boolean = true,
) {
    // Page whose muted trailer preview is on screen (-1 = none): the
    // auto-advance waits for it; its end moves on to the next page.
    var previewPage by remember { mutableIntStateOf(-1) }
    if (hero.size == 1) {
        // No pager chrome for a single item — would just confuse.
        HeroBanner(hero[0], modeAt(0), onAction, previewActive = previewAllowed)
        return
    }
    val pagerState = rememberPagerState(pageCount = { hero.size })
    val scope = rememberCoroutineScope()
    LaunchedEffect(pagerState.currentPage, hero.size, previewPage) {
        if (previewPage == pagerState.currentPage) return@LaunchedEffect
        // Swiped away from a page mid-preview: that preview is gone.
        previewPage = -1
        // Looped: a drag that cancels the animation before the page flips
        // leaves the keys unchanged, and the next tick tries again.
        while (true) {
            kotlinx.coroutines.delay(6_000L)
            val next = (pagerState.currentPage + 1) % hero.size
            // Outside this effect: currentPage flips halfway through the
            // animation, which restarts the effect; animating in it would cancel
            // the scroll and leave the pager stuck between two pages.
            scope.launch { pagerState.animateScrollToPage(next) }
        }
    }
    val settled by remember {
        derivedStateOf { !pagerState.isScrollInProgress && kotlin.math.abs(pagerState.currentPageOffsetFraction) < 0.01f }
    }
    Box {
        HorizontalPager(state = pagerState) { page ->
            HeroBanner(
                hero[page], modeAt(page), onAction,
                previewActive = previewAllowed && settled && page == pagerState.currentPage,
                onPreviewStarted = { previewPage = page },
                onPreviewStopped = { if (previewPage == page) previewPage = -1 },
                onPreviewEnded = {
                    if (previewPage == page) {
                        previewPage = -1
                        if (pagerState.currentPage == page) scope.launch {
                            pagerState.animateScrollToPage((page + 1) % hero.size)
                        }
                    }
                },
            )
        }
        // Page indicator dots, bottom-center. Tight pill on the
        // active page, dim circles for the rest — same visual
        // grammar as the web hero so the two surfaces feel
        // related.
        Row(
            Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            repeat(hero.size) { i ->
                val active = i == pagerState.currentPage
                Box(
                    Modifier
                        .size(width = if (active) 18.dp else 6.dp, height = 6.dp)
                        .clip(if (active) RoundedCornerShape(3.dp) else CircleShape)
                        .background(
                            if (active) MaterialTheme.colorScheme.primary
                            else Color(0x99FFFFFF),
                        ),
                )
            }
        }
    }
}

@Composable
private fun HeroBanner(
    hero: HeroItem,
    mode: String,
    onAction: (HomeAction) -> Unit,
    previewActive: Boolean = false,
    onPreviewStarted: () -> Unit = {},
    onPreviewEnded: () -> Unit = {},
    onPreviewStopped: () -> Unit = {},
) {
    val cfg = androidx.compose.ui.platform.LocalConfiguration.current
    // Tablet (medium / expanded width): a wide backdrop billboard, see below.
    val wide = com.khouch.phone.ui.common.LocalWidthClass.current.isWide
    val portrait = !wide && cfg.orientation != android.content.res.Configuration.ORIENTATION_LANDSCAPE
    val open = {
        if (hero.isSeriesGroup) onAction(HomeAction.OpenDiskSeries(hero.id, hero.name))
        else onAction(HomeAction.OpenDetail(mode, hero.id, hero.name))
    }
    // Portrait: tall Netflix-style billboard (55% of screen height, max 460dp).
    // Landscape: keep the old compact 16:9 banner capped at 220dp. A
    // fillMaxWidth 16:9 banner in landscape is taller than the whole visible
    // content area (~220-260dp), which pushed every rail off-screen. In that
    // chain heightIn MUST precede aspectRatio, otherwise aspectRatio commits
    // to a large fixed height before the cap applies and the box collapses
    // into a small sliver (reproduced on an emulator).
    // Tablet: the backdrop at full width, half the window tall (280-460dp),
    // text block capped so it doesn't run across a 1300dp-wide screen.
    val sizeMod = if (wide) {
        Modifier.height((cfg.screenHeightDp * 0.5f).coerceIn(280f, 460f).dp)
    } else if (portrait) {
        Modifier.height((cfg.screenHeightDp * 0.55f).coerceAtMost(460f).dp)
    } else {
        Modifier.heightIn(max = 220.dp).aspectRatio(16f / 9f)
    }
    Box(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = if (wide) 16.dp else if (portrait) 12.dp else 0.dp)
            .then(sizeMod)
            .clip(RoundedCornerShape(if (portrait || wide) 12.dp else 0.dp))
            .clickable(onClick = open),
    ) {
        val img = if (portrait) (hero.poster ?: hero.backdrop ?: hero.icon).tmdbSize("w780")
                  else if (wide) (hero.backdrop ?: hero.poster ?: hero.icon).tmdbSize("w1280")
                  else (hero.backdrop ?: hero.poster ?: hero.icon)
        AsyncImage(
            model = img,
            contentDescription = hero.name,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize(),
        )
        // Muted trailer preview over the art (Settings "Play trailers"; see PreviewPolicy).
        val previewKey = hero.trailerKey?.takeIf { com.khouch.core.playback.Trailers.isValidKey(it) }
        if (previewKey != null) {
            com.khouch.phone.ui.common.TrailerPreview(
                trailerKey = previewKey,
                active = previewActive,
                modifier = Modifier.fillMaxSize(),
                onStarted = onPreviewStarted,
                onEnded = onPreviewEnded,
                onStopped = onPreviewStopped,
            )
        }
        Box(
            Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        0f to Color.Transparent,
                        0.35f to Color(0x22000000),
                        0.65f to Color(0xB30D1124),
                        1f to Color(0xFA0D1124),
                    ),
                ),
        )
        Column(
            Modifier
                .align(Alignment.BottomStart)
                .then(if (wide) Modifier.widthIn(max = 560.dp) else Modifier)
                .padding(
                    start = if (wide) 28.dp else 16.dp, end = 16.dp, top = 12.dp,
                    bottom = if (portrait || wide) 28.dp else 18.dp,
                ),
        ) {
            // Hero logo only when the home payload already carries one —
            // no extra per-hero /api/poster fetch. Text otherwise.
            TitleLogo(
                logoUrl = TitleLogoLogic.pick(hero.logo),
                title = hero.name,
                height = if (wide) 96.dp else if (portrait) 80.dp else 64.dp,
                maxWidth = if (wide) 360.dp else 280.dp,
                caption = TitleLogoLogic.tagCaption(hero.name),
            ) {
                Text(
                    hero.name,
                    style = MaterialTheme.typography.headlineSmall.display(),
                    fontSize = 28.sp,
                    lineHeight = 33.sp,
                    color = Color.White,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.height(6.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                hero.year?.let {
                    Text(it, fontSize = 14.sp, color = Color(0xFFCCCCCC))
                    Spacer(Modifier.width(10.dp))
                }
                hero.rating?.let { r ->
                    Icon(Icons.Default.Star, null, Modifier.size(16.dp), tint = Color(0xFFD4A544))
                    Spacer(Modifier.width(3.dp))
                    Text("%.1f".format(r), fontSize = 14.sp, color = Color(0xFFD4A544))
                    Spacer(Modifier.width(10.dp))
                }
                hero.usCert?.let {
                    CertBadge(it)
                    Spacer(Modifier.width(10.dp))
                }
                hero.runtime?.let { rt ->
                    val h = rt / 60; val m = rt % 60
                    val label = if (h > 0) "${h}h ${m}m" else "${m}m"
                    Text(label, fontSize = 14.sp, color = Color(0xFFCCCCCC))
                }
            }
            if (portrait || wide) hero.plot?.let {
                Spacer(Modifier.height(6.dp))
                Text(
                    it,
                    style = MaterialTheme.typography.bodyMedium,
                    color = Color(0xFFDDDDDD),
                    maxLines = if (wide) 3 else 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Button(
                    onClick = open,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = Color.White,
                        contentColor = Color(0xFF0D1124),
                    ),
                    contentPadding = PaddingValues(horizontal = 22.dp, vertical = 0.dp),
                    modifier = Modifier.height(48.dp),
                ) {
                    Icon(Icons.Default.PlayArrow, null, Modifier.size(24.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Play", fontSize = 16.sp, fontWeight = FontWeight.Bold)
                }
                OutlinedButton(
                    onClick = open,
                    border = androidx.compose.foundation.BorderStroke(1.5.dp, Color(0xCCFFFFFF)),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = Color.White),
                    contentPadding = PaddingValues(horizontal = 18.dp, vertical = 0.dp),
                    modifier = Modifier.height(48.dp),
                ) {
                    Icon(Icons.Default.Info, null, Modifier.size(20.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("More Info", fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}

// item.dubLang (a full language key, e.g. "malayalam") -> a short badge
// code. The full word at badge scale ("MALAYALAM"/"GUJARATI") would crowd
// the cert badge sharing the same tile corner. ISO 639-1, same codes the
// server uses for TMDB matching.
private fun langBadgeCode(lang: String): String = when (lang) {
    "english" -> "EN"; "hindi" -> "HI"; "tamil" -> "TA"; "telugu" -> "TE"
    "malayalam" -> "ML"; "kannada" -> "KN"; "marathi" -> "MR"; "gujarati" -> "GU"
    "bengali" -> "BN"; "urdu" -> "UR"; "punjabi" -> "PA"; "arabic" -> "AR"; "turkish" -> "TR"
    else -> lang.take(2).uppercase()
}

/** A Continue Watching tile: long-press opens a menu with "Remove from Continue Watching". */
@Composable
internal fun ContinueCard(item: HomeItem, onClick: () -> Unit, onRemove: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    Box {
        StreamCard(item, onLongClick = { menu = true }, onClick = onClick)
        androidx.compose.material3.DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            androidx.compose.material3.DropdownMenuItem(
                text = { Text("Remove from Continue Watching") },
                onClick = { menu = false; onRemove() },
            )
        }
    }
}

// Internal (not private) so MoreLikeThisSection on the detail screen
// can reuse the same poster-tile layout instead of duplicating it.
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun StreamCard(
    item: HomeItem,
    playBadge: Boolean = false,
    onLongClick: (() -> Unit)? = null,
    onClick: () -> Unit,
) {
    Column(
        Modifier
            .width(124.dp)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick),
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .aspectRatio(2f / 3f)
                .clip(RoundedCornerShape(6.dp))
                .background(MaterialTheme.colorScheme.surface),
        ) {
            com.khouch.phone.ui.common.PosterImage(
                url = (item.poster ?: item.icon).tmdbSize("w342"),
                title = item.name,
                modifier = Modifier.fillMaxSize(),
            )
            item.usCert?.let { cert ->
                Box(Modifier.align(Alignment.TopEnd).padding(4.dp)) {
                    CertBadge(cert)
                }
            }
            // MKV titles always go through the server transcoder
            // (Chrome can't decode mkv natively; ExoPlayer can but
            // many of these are also HEVC and trip our audio-codec
            // auto-fallback). Surfacing the container on the tile
            // sets expectations for the slower first-segment wait.
            if ((item.container ?: "").equals("mkv", ignoreCase = true)) {
                Text(
                    "MKV",
                    color = Color.White,
                    fontSize = 12.sp,
                    fontWeight = androidx.compose.ui.text.font.FontWeight.Bold,
                    letterSpacing = 0.06.em,
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(4.dp)
                        .background(Color(0xB3000000), RoundedCornerShape(3.dp))
                        .padding(horizontal = 4.dp, vertical = 2.dp),
                )
            }
            if (playBadge) {
                Box(
                    Modifier
                        .align(Alignment.Center)
                        .size(44.dp)
                        .background(Color(0xB3000000), androidx.compose.foundation.shape.CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.Default.PlayArrow, contentDescription = "Play trailer", tint = Color.White, modifier = Modifier.size(28.dp))
                }
            }
            item.year?.let { y ->
                Text(
                    y,
                    style = MaterialTheme.typography.labelSmall,
                    color = Color.White,
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .background(Color(0x99000000), RoundedCornerShape(topEnd = 4.dp))
                        .padding(horizontal = 4.dp, vertical = 2.dp),
                )
            }
            // Surround badge ("5.1" / "7.1" / "Atmos"), subtle, bottom-right.
            com.khouch.core.util.SurroundBadge.of(item.audioBadge, item.audioChannels)?.let { b ->
                Text(
                    b,
                    color = Color.White,
                    fontSize = 11.sp,
                    fontWeight = androidx.compose.ui.text.font.FontWeight.Bold,
                    letterSpacing = 0.04.em,
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(4.dp)
                        .background(Color(0x99000000), RoundedCornerShape(3.dp))
                        .padding(horizontal = 4.dp, vertical = 1.dp),
                )
            }
            // Followed series with episodes added since this profile last opened it.
            com.khouch.core.notify.NotifyLogic.newEpisodesBadge(item.newEpisodes)?.let { b ->
                Text(
                    b,
                    color = Color(0xFF14110A),
                    fontSize = 11.sp,
                    fontWeight = androidx.compose.ui.text.font.FontWeight.Bold,
                    letterSpacing = 0.04.em,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = 24.dp)
                        .background(MaterialTheme.colorScheme.primary, RoundedCornerShape(3.dp))
                        .padding(horizontal = 5.dp, vertical = 2.dp),
                )
            }
            // Language badge — search can return several same-poster dub
            // variants of one title side by side now ("Kohrra" / "Kohrra
            // (Hindi)" / "Kohrra (Punjabi)"), and the title text alone is
            // easy to miss at tile scale.
            item.dubLang?.let { lang ->
                Text(
                    langBadgeCode(lang),
                    color = Color(0xFF14110A),
                    fontSize = 12.sp,
                    fontWeight = androidx.compose.ui.text.font.FontWeight.Bold,
                    letterSpacing = 0.06.em,
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .padding(4.dp)
                        .background(Color(0xFFD4A544).copy(alpha = 0.92f), RoundedCornerShape(3.dp))
                        .padding(horizontal = 4.dp, vertical = 2.dp),
                )
            }
        }
        Spacer(Modifier.height(4.dp))
        Text(
            item.name,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            lineHeight = 17.sp,
        )
    }
}
