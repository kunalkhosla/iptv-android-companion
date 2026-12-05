package com.khouch.tv.ui.detail

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.focusGroup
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.tv.material3.Button
import androidx.tv.material3.ButtonDefaults
import androidx.tv.material3.Icon
import androidx.tv.material3.IconButton
import androidx.tv.material3.IconButtonDefaults
import androidx.tv.material3.Surface
import androidx.tv.material3.SurfaceDefaults
import androidx.tv.material3.Text
import com.khouch.tv.data.model.PosterResponse
import com.khouch.tv.data.model.ProgressEntry
import com.khouch.tv.data.model.SeriesInfoResponse
import com.khouch.tv.data.model.Stream
import com.khouch.tv.data.repo.KhouchRepository
import com.khouch.tv.ui.common.FeedbackThumbsRow
import com.khouch.tv.ui.common.HeroArt
import com.khouch.tv.ui.common.KeepVisibleScroll
import com.khouch.tv.ui.common.TV_BACKDROP_SIZE
import com.khouch.tv.ui.common.TV_DETAIL_POSTER_SIZE
import com.khouch.tv.ui.common.TitleLogoLogic
import com.khouch.tv.ui.common.heroReveal
import com.khouch.tv.ui.common.rememberHeroReveal
import com.khouch.tv.ui.common.tmdbSize
import com.khouch.tv.ui.theme.KhouchColors
import com.khouch.tv.ui.theme.TvDimens
import com.khouch.tv.variants.VariantLabels
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import org.koin.androidx.compose.koinViewModel
import org.koin.core.parameter.parametersOf

/** What the hero's primary button shows. */
enum class SeriesPrimary { LOADING, UNAVAILABLE, CONTINUE, PLAY_FIRST }

/**
 * Pure decision for the primary button, so the "stuck on Loading…" cases
 * are unit-testable. UNAVAILABLE covers both a failed info fetch and an
 * info answer with no playable episode — either way there's nothing to
 * wait for, so the screen offers Retry instead of a dead placeholder.
 */
fun seriesPrimaryAction(
    infoLoad: InfoLoad,
    hasContinue: Boolean,
    hasFirstEpisode: Boolean,
    userStateReady: Boolean,
): SeriesPrimary = when {
    infoLoad == InfoLoad.FAILED -> SeriesPrimary.UNAVAILABLE
    infoLoad == InfoLoad.LOADING -> SeriesPrimary.LOADING
    hasContinue -> SeriesPrimary.CONTINUE
    !hasFirstEpisode -> SeriesPrimary.UNAVAILABLE
    userStateReady -> SeriesPrimary.PLAY_FIRST
    else -> SeriesPrimary.LOADING
}

/** `{ "episode_id": "<id>", "auto": true, … }` → the id and whether the server auto-advanced to it. */
internal fun parseLastEpisode(entry: kotlinx.serialization.json.JsonElement?): Pair<String, Boolean>? {
    val o = entry as? JsonObject ?: return null
    val id = (o["episode_id"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    val auto = (o["auto"] as? JsonPrimitive)?.booleanOrNull == true
    return id to auto
}

class SeriesDetailViewModel(
    private val repo: KhouchRepository,
    private val seriesId: Int,
) : ViewModel() {
    private val _poster = MutableStateFlow<PosterResponse?>(null)
    val poster = _poster.asStateFlow()
    // The poster fetch finished (success or failure): the hero picks its
    // layout once, then (no reflow when the art arrives).
    private val _posterDone = MutableStateFlow(false)
    val posterDone = _posterDone.asStateFlow()
    // Variants fetch finished: the compact / regular hero is decided once.
    private val _variantsDone = MutableStateFlow(false)
    val variantsDone = _variantsDone.asStateFlow()
    private val infoLoader = InfoLoader { repo.seriesInfo(seriesId) }
    val info: StateFlow<SeriesInfoResponse?> = infoLoader.value
    val infoLoad: StateFlow<InfoLoad> = infoLoader.state
    private val _stills = MutableStateFlow<Map<String, String>>(emptyMap())
    val stills = _stills.asStateFlow()
    private val stillsLoaded = mutableSetOf<Int>()
    // GET /api/episodes: TMDB still + server progress / watched per episode id.
    private val _epMeta = MutableStateFlow<Map<String, com.khouch.tv.data.model.EpisodeMeta>>(emptyMap())
    val epMeta = _epMeta.asStateFlow()
    // Season number -> TMDB season overview (same response).
    private val _seasonOverviews = MutableStateFlow<Map<Int, String>>(emptyMap())
    val seasonOverviews = _seasonOverviews.asStateFlow()

    /** (Re)read the per-episode stills / progress / watched (on open and every resume). */
    fun refreshEpisodeMeta() = viewModelScope.launch {
        runCatching { repo.episodes("series", seriesId.toLong()) }
            .onSuccess {
                _epMeta.value = EpisodeMetaLogic.byId(it)
                _seasonOverviews.value = EpisodeMetaLogic.seasonOverviews(it)
            }
    }
    private val _activeSeason = MutableStateFlow<Int?>(null)
    val activeSeason = _activeSeason.asStateFlow()
    private val _myListOn = MutableStateFlow(repo.isInMyList("series", seriesId.toLong()))
    val myListOn = _myListOn.asStateFlow()
    private val _feedback = MutableStateFlow(repo.feedbackFor("series", seriesId.toLong()))
    val feedback = _feedback.asStateFlow()
    // "More Like This" rails — see MovieDetailViewModel.similar.
    private val _similar = MutableStateFlow<List<com.khouch.tv.data.model.SimilarRail>>(emptyList())
    val similar = _similar.asStateFlow()
    // "Watch in" copies (each language copy is its own series id).
    private val _variants = MutableStateFlow<com.khouch.tv.variants.VariantsResponse?>(null)
    val variants = _variants.asStateFlow()

    // StateFlow rather than a plain get() property so Compose can
    // observe the index-load completion — see MovieDetailViewModel.
    private val _stream = MutableStateFlow(repo.lookupStream("series", seriesId.toLong()))
    val stream: StateFlow<Stream?> = _stream.asStateFlow()

    // Surface the server's userState so the episode cards recompose when a
    // played episode lands a new resume position on userState.progress.
    val userState = repo.userState

    fun progressForEpisode(episodeId: String): ProgressEntry? =
        episodeId.trim().toLongOrNull()?.let { repo.progressFor("series", it) }

    // True until the user has manually picked a season. While true,
    // load() and lastEpisode arrivals can auto-jump to the season of the
    // up-next episode. Once flipped, the user's choice sticks.
    private var seasonPickedByUser = false

    // True once userState is confirmed (already loaded, or a bootstrap
    // succeeded) OR bootstrap failed twice. Without it, a profile that has
    // never watched anything never looks "loaded" and Play S1 E1 never
    // replaced the Loading placeholder. If userState lands later, the
    // primary flips to Resume and regains focus.
    private val _bootstrapDone = MutableStateFlow(false)
    val bootstrapDone = _bootstrapDone.asStateFlow()

    /** The server's continue pointer for this series: episode id + auto-advanced flag. */
    fun lastEpisode(): Pair<String, Boolean>? =
        parseLastEpisode(userState.value.lastEpisode[seriesId.toString()])

    // The player route takes an Int id; anything wider can't be opened.
    fun orderedEpisodes(): List<SeriesEp> = info.value?.let { orderedEpisodes(it.episodes) }.orEmpty()
        .filter { it.id.trim().toIntOrNull() != null }

    fun nextUp(eps: List<SeriesEp> = orderedEpisodes()): NextUp? = nextUp(
        episodes = eps,
        lastEpisodeId = lastEpisode()?.first,
        progressOf = ::progressForEpisode,
        durationOf = { episodeDurationSecs(it.episode.info) },
    )

    /** True when the server's continue pointer names an episode we can show. */
    fun hasContinue(eps: List<SeriesEp>): Boolean {
        val id = lastEpisode()?.first ?: return false
        val n = id.toLongOrNull()
        return eps.any { it.id == id || (n != null && it.id.trim().toLongOrNull() == n) }
    }

    /**
     * The episode right before an auto-advanced continue pointer: the server
     * only advances the pointer when that episode was finished, so it gets
     * the watched badge even though its progress entry was deleted.
     */
    fun finishedBeforePointer(eps: List<SeriesEp>): String? {
        val (id, auto) = lastEpisode() ?: return null
        if (!auto) return null
        val at = eps.indexOfFirst { it.id == id }
        return if (at > 0) eps[at - 1].id else null
    }

    /**
     * Best-effort heuristic for "has userState been loaded from the
     * server yet". Used to defer the "Play S1 E1" fallback so a user with
     * a saved lastEpisode doesn't briefly see Play-from-start.
     */
    fun isUserStateProbablyLoaded(state: com.khouch.tv.data.model.UserState): Boolean =
        state.lastEpisode.isNotEmpty() ||
            state.progress.isNotEmpty() ||
            state.recents.values.any { it.isNotEmpty() } ||
            state.favorites.values.any { it.isNotEmpty() }

    fun load() {
        viewModelScope.launch {
            runCatching { repo.variants("series", seriesId.toLong()) }.onSuccess { _variants.value = it }
            _variantsDone.value = true
        }
        viewModelScope.launch {
            // Cheap single-item endpoint replaces the 15 MB index download.
            if (_stream.value == null) {
                runCatching { repo.getItem("series", seriesId.toLong()) }
                    .onSuccess { _stream.value = it }
            }
            // Bootstrap if userState looks empty so the continue pointer
            // resolves → Resume instead of the "Play S1 E1" placeholder.
            ensureUserState(
                alreadyLoaded = { isUserStateProbablyLoaded(userState.value) },
                bootstrap = { repo.bootstrap() },
            )
            _bootstrapDone.value = true
            runCatching { repo.poster("series", seriesId) }.onSuccess { _poster.value = it }
            _posterDone.value = true
            fetchInfo()
            runCatching { repo.similar("series", seriesId) }
                .onSuccess { _similar.value = it.rails }
        }
    }

    /** Retry after a failed episode-list load. No-op while one is in flight. */
    fun retryInfo() {
        if (!infoLoader.canRetry()) return
        viewModelScope.launch {
            // Offline on open loses the title/artwork too, not just episodes.
            if (_stream.value == null) {
                runCatching { repo.getItem("series", seriesId.toLong()) }.onSuccess { _stream.value = it }
            }
            if (_poster.value == null) {
                runCatching { repo.poster("series", seriesId) }.onSuccess { _poster.value = it }
            }
            fetchInfo()
        }
    }

    // A failure surfaces as InfoLoad.FAILED (first load only — a failed
    // refetch keeps the loaded episodes on screen).
    private suspend fun fetchInfo() {
        infoLoader.load() ?: return
        if (!seasonPickedByUser) {
            // Open on the season of the up-next episode (resume / next after
            // a finished one / S1 E1). A later userState arrival re-picks
            // via ensureSeasonReflectsLastEpisode.
            val eps = orderedEpisodes()
            val target = nextUp(eps)?.ep?.season ?: eps.firstOrNull()?.season
            if (target != null) setSeason(target)
        }
    }

    /** Re-pick the up-next season when userState lands after info. No-op after a manual pick. */
    fun ensureSeasonReflectsLastEpisode() {
        if (seasonPickedByUser) return
        val target = nextUp()?.ep?.season ?: return
        if (_activeSeason.value != target) setSeason(target)
    }

    fun selectSeason(n: Int) {
        seasonPickedByUser = true
        setSeason(n)
    }

    /** Focus entered the seasons/episodes band: stop auto-switching the season under the user. */
    fun lockSeason() { seasonPickedByUser = true }

    private fun setSeason(n: Int) {
        _activeSeason.value = n
        if (stillsLoaded.add(n)) {
            viewModelScope.launch {
                runCatching { repo.seasonStills(seriesId, n) }
                    .onSuccess { _stills.value = _stills.value + it.stills }
                    .onFailure { stillsLoaded.remove(n) }
            }
        }
    }

    fun toggleMyList() = viewModelScope.launch {
        runCatching { _myListOn.value = repo.toggleMyList("series", seriesId.toLong()) }
    }
    fun toggleFeedback(dir: String) = viewModelScope.launch {
        runCatching {
            val turnedOn = repo.toggleFeedback("series", seriesId.toLong(), dir)
            _feedback.value = if (turnedOn) dir else null
        }
    }
    fun recordLastEpisode(episodeId: Int) = viewModelScope.launch {
        runCatching { repo.setLastEpisode(seriesId, episodeId.toLong()) }
    }
}

private fun isKeyDown(e: androidx.compose.ui.input.key.KeyEvent, k: Key) =
    e.type == KeyEventType.KeyDown && e.key == k

@Composable
fun SeriesDetailScreen(
    seriesId: Int,
    onPlayEpisode: (episodeId: Int, ext: String, fromStart: Boolean) -> Unit,
    onPerson: (name: String) -> Unit = {},
    onOpenSimilar: (mode: String, id: Int, name: String) -> Unit = { _, _, _ -> },
    // "Watch in": open another language copy (another series id, with its own
    // seasons and continue pointer) in place of this page.
    onSwitchVariant: (id: Int) -> Unit = {},
    onBack: () -> Unit,
) {
    val vm: SeriesDetailViewModel = koinViewModel { parametersOf(seriesId) }
    val poster by vm.poster.collectAsState()
    val posterDone by vm.posterDone.collectAsState()
    val variantsDone by vm.variantsDone.collectAsState()
    val info by vm.info.collectAsState()
    val stills by vm.stills.collectAsState()
    val activeSeason by vm.activeSeason.collectAsState()
    val myListOn by vm.myListOn.collectAsState()
    val feedback by vm.feedback.collectAsState()
    val similar by vm.similar.collectAsState()
    val variants by vm.variants.collectAsState()
    val stream by vm.stream.collectAsState()
    val userState by vm.userState.collectAsState()
    val infoLoad by vm.infoLoad.collectAsState()
    val bootstrapDone by vm.bootstrapDone.collectAsState()
    LaunchedEffect(seriesId) { vm.load() }
    LaunchedEffect(userState, info) { vm.ensureSeasonReflectsLastEpisode() }
    val epMeta by vm.epMeta.collectAsState()
    val seasonOverviews by vm.seasonOverviews.collectAsState()
    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    LaunchedEffect(lifecycleOwner) {
        lifecycleOwner.lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.RESUMED) { vm.refreshEpisodeMeta() }
    }

    val ordered = remember(info) { vm.orderedEpisodes() }
    val next = remember(userState, info) { vm.nextUp(ordered) }
    val finishedId = remember(userState, info) { vm.finishedBeforePointer(ordered) }
    val primary = seriesPrimaryAction(
        infoLoad = infoLoad,
        hasContinue = remember(userState, info) { vm.hasContinue(ordered) },
        hasFirstEpisode = ordered.isNotEmpty(),
        userStateReady = bootstrapDone || vm.isUserStateProbablyLoaded(userState),
    )
    // Title/plot/art: TMDB first, then the catalog item, then the panel's own
    // series info (when the item/poster lookups failed but info loaded).
    val infoMeta = info?.info
    val seriesName = poster?.tmdbTitle?.takeIf { it.isNotBlank() } ?: stream?.name ?: seriesInfoText(infoMeta, "name", "title")
    val seriesPlot = poster?.plot ?: stream?.plot ?: seriesInfoText(infoMeta, "plot", "description")
    // Only a REAL landscape backdrop fills the hero; never the poster / panel
    // cover blown up (that showed the same art twice). No backdrop → the
    // poster sits at its own shape in the top-right.
    // Until the poster fetch finishes, neither (dark band): one art switch.
    val heroPoster = (poster?.poster ?: stream?.icon ?: seriesInfoText(infoMeta, "cover")).takeIf { posterDone }
    val posterCandidates = arrayOf(poster?.poster, stream?.icon, seriesInfoText(infoMeta, "cover"))
    val backdropUrl = (
        HeroArt.realBackdrop(poster?.backdrop, *posterCandidates)
            ?: HeroArt.realBackdrop(seriesInfoText(infoMeta, "backdrop_path"), *posterCandidates)
        ).takeIf { posterDone }

    // Per-episode view state for every episode (seasons rail meters need all
    // seasons, the strip only the active one).
    val epUi = remember(ordered, userState, stills, next, seriesName, epMeta) {
        ordered.associate { e ->
            val prog = vm.progressForEpisode(e.id)
            val dur = episodeDurationSecs(e.episode.info)
            val meta = epMeta[e.id.trim()]
            e.id to EpisodeUi(
                key = e.id,
                num = e.num,
                title = EpisodeMetaLogic.title(meta, cleanEpisodeTitle(e.episode.title, e.num)),
                meta = EpisodeMetaLogic.metaLine(meta, episodeMeta(e.episode.info)),
                plot = EpisodeMetaLogic.synopsis(meta, episodePlot(e.episode.info)),
                credits = EpisodeMetaLogic.credits(meta),
                still = stills[e.id] ?: EpisodeMetaLogic.still(meta, null) ?: (e.episode.info as? JsonObject)
                    ?.let { (it["movie_image"] as? JsonPrimitive)?.contentOrNull?.takeIf { u -> u.startsWith("http") } },
                // Live local mirror first; the server's copy fills in what this device never saw.
                progress = progressFraction(prog, dur) ?: EpisodeMetaLogic.serverFraction(meta, dur),
                watched = episodeDone(prog, dur) || e.id == finishedId || meta?.watched == true,
                resumable = hasResumePoint(prog, dur),
            )
        }
    }
    val seasons = remember(ordered, epUi) {
        ordered.groupBy { it.season }.map { (s, eps) ->
            SeasonUi(s, eps.size, seasonProgress(eps.map { it.episode }) { epUi[it.id]?.watched == true }.fraction)
        }
    }
    val seasonEps = remember(ordered, activeSeason) { ordered.filter { it.season == activeSeason } }
    val stripEps = remember(seasonEps, epUi) { seasonEps.mapNotNull { epUi[it.id] } }
    val entryIndex = next?.let { n -> seasonEps.indexOfFirst { it.id == n.ep.id } }?.takeIf { it >= 0 } ?: 0

    // Opened by a "Watch in" switch: focus goes back to the chip row, not
    // Play. Captured once on entry; falls back to Play when the row never shows.
    val fromSwitch = remember(seriesId) { WatchInFocus.consume(seriesId.toLong()) }
    var chipFocusPending by remember(seriesId) { mutableStateOf(fromSwitch) }
    val playFocus = remember { FocusRequester() }
    val band = rememberEpisodeBandState()
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val heroReveal = rememberHeroReveal()
    // Which band below the hero holds focus (BACK handling).
    var bandFocus by remember { mutableStateOf(false) }
    var castFocus by remember { mutableStateOf(false) }
    var similarFocus by remember { mutableStateOf(false) }
    var heroFocused by remember { mutableStateOf(false) }
    // An episode is opening: drop the trailer preview before the player's decoder starts.
    var leaving by remember { mutableStateOf(false) }

    // Auto-focus the primary button whenever it settles into a new kind, so
    // OK works immediately — incl. a late Play→Resume flip when userState
    // lands after info. Keyed on the kind so a refetch never steals focus.
    LaunchedEffect(primary) {
        // After a "Watch in" switch the chip row takes focus instead (a late
        // Play/Resume flip must not steal it).
        if (primary != SeriesPrimary.LOADING && !fromSwitch) runCatching { playFocus.requestFocus() }
    }
    LaunchedEffect(fromSwitch, variants) {
        if (!chipFocusPending) return@LaunchedEffect
        if (variants != null && !com.khouch.tv.variants.VariantLabels.showPicker(variants)) {
            chipFocusPending = false
        } else {
            kotlinx.coroutines.delay(WATCH_IN_FOCUS_WAIT_MS)
            if (!chipFocusPending) return@LaunchedEffect
            chipFocusPending = false
        }
        // The row never took focus: Play does.
        runCatching { playFocus.requestFocus() }
    }
    // BACK from the episodes / seasons / rails below goes to the primary
    // button first; BACK on the hero leaves.
    BackHandler(enabled = bandFocus || castFocus || similarFocus) {
        scope.launch {
            runCatching { listState.scrollToItem(0) }
            // The hero composes a frame after the scroll; retry until the
            // primary is attached and actually holds focus. The flags are
            // cleared by the hero's own focus callback once it does.
            repeat(10) {
                withFrameNanos { }
                if (heroFocused) return@launch
                runCatching { playFocus.requestFocus() }
            }
        }
    }

    fun play(e: SeriesEp, fromStart: Boolean) {
        val id = e.id.trim().toIntOrNull() ?: return
        leaving = true
        vm.recordLastEpisode(id)
        onPlayEpisode(id, e.episode.container ?: "mp4", fromStart)
    }

    val screenH = LocalConfiguration.current.screenHeightDp.dp

    Surface(
        modifier = Modifier.fillMaxSize(),
        colors = SurfaceDefaults.colors(containerColor = KhouchColors.Bg, contentColor = KhouchColors.Fg),
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            SeriesBackdrop(
                backdropUrl.tmdbSize(TV_BACKDROP_SIZE),
                heroPoster.tmdbSize(TV_DETAIL_POSTER_SIZE),
                previewKey = poster?.trailer?.key ?: poster?.trailerKey,
                previewActive = heroFocused && !leaving,
            )

            // Focus on anything already on screen (hero buttons, the episode
            // band) must not scroll: TV's default bring-into-view pivots it to
            // ~30% height and cuts the hero's top off. Rails keep the default.
            KeepVisibleScroll { restore ->
                LazyColumn(state = listState, modifier = Modifier.fillMaxSize()) {
                    // ── Hero band (~40%) ──────────────────────────────────
                    item("hero") {
                        Column(
                            modifier = Modifier
                                .heroReveal(heroReveal)
                                .fillMaxWidth()
                                .height(screenH * 0.42f)
                                .padding(start = TvDimens.SafeH, end = TvDimens.SafeH, top = TvDimens.SafeV),
                            verticalArrangement = Arrangement.Bottom,
                        ) {
                            val nSeasons = seasons.count { it.season != 0 }
                            // Hidden (space kept, buttons don't move: the band is bottom-arranged)
                            // until the art and the Watch-in decision are known, so the title
                            // block appears once instead of reflowing.
                            Column(Modifier.graphicsLayer { alpha = if (posterDone && variantsDone) 1f else 0f }) {
                                SeriesHeroText(
                                    title = seriesName
                                        ?: if (primary == SeriesPrimary.UNAVAILABLE) "Couldn't load this series" else "Loading…",
                                    plot = seriesPlot,
                                    logo = poster?.logo,
                                    caption = TitleLogoLogic.tagCaption(stream?.name, poster?.tmdbTitle),
                                    // The "Watch in" row shares the fixed hero band.
                                    compact = VariantLabels.showPicker(variants),
                                ) {
                                    MetaRow(
                                        poster = poster,
                                        stream = stream,
                                        showRuntime = false,
                                        extra = listOfNotNull(
                                            nSeasons.takeIf { it > 0 }?.let { if (it == 1) "1 Season" else "$it Seasons" },
                                        ),
                                    )
                                }
                            }
                            Spacer(Modifier.height(10.dp))
                            WatchInRow(
                                mode = "series",
                                currentId = seriesId.toLong(),
                                variants = variants,
                                onSwitch = { v -> onSwitchVariant(v.id.toInt()) },
                                focusOnEntry = chipFocusPending,
                                onEntryFocused = { chipFocusPending = false },
                                modifier = Modifier
                                    .padding(bottom = 6.dp)
                                    .onFocusChanged { if (it.hasFocus) scope.launch { heroReveal.reveal() } },
                            )
                            if (primary == SeriesPrimary.UNAVAILABLE && seriesName != null) {
                                Text("Couldn't load this series.", color = KhouchColors.FgDim, fontSize = 15.sp)
                                Spacer(Modifier.height(8.dp))
                            }
                            HeroActions(
                                primary = primary,
                                next = next,
                                myListOn = myListOn,
                                feedback = feedback,
                                playFocus = playFocus,
                                onPrimary = {
                                    when (primary) {
                                        SeriesPrimary.UNAVAILABLE -> vm.retryInfo()
                                        SeriesPrimary.CONTINUE, SeriesPrimary.PLAY_FIRST ->
                                            next?.let { play(it.ep, fromStart = it.resumeSeconds == null) }
                                        SeriesPrimary.LOADING -> Unit
                                    }
                                },
                                onStartOver = { next?.let { play(it.ep, fromStart = true) } },
                                onMyList = { vm.toggleMyList() },
                                onThumb = { vm.toggleFeedback(it) },
                                modifier = Modifier
                                    .onFocusChanged {
                                        heroFocused = it.hasFocus
                                        if (it.hasFocus) { bandFocus = false; castFocus = false; similarFocus = false }
                                        // Back UP into the hero: reveal all of it, not just the buttons.
                                        if (it.hasFocus) scope.launch { heroReveal.reveal() }
                                    }
                                    .onPreviewKeyEvent { e ->
                                        if (isKeyDown(e, Key.DirectionDown) && stripEps.isNotEmpty()) {
                                            vm.lockSeason()
                                            band.focusEntry(); true
                                        } else false
                                    },
                            )
                        }
                    }

                    // ── Seasons rail + episodes (~56%) ─────────────────────
                    if (ordered.isNotEmpty()) {
                        item("episodes") {
                            restore {
                                SeasonsAndEpisodes(
                                    seasons = seasons,
                                    activeSeason = activeSeason,
                                    episodes = stripEps,
                                    seasonOverview = activeSeason?.let { seasonOverviews[it] },
                                    entryIndex = entryIndex,
                                    state = band,
                                    upTarget = playFocus,
                                    onSelectSeason = { vm.selectSeason(it) },
                                    onEpisodeClick = { ui ->
                                        val e = seasonEps.firstOrNull { it.id == ui.key } ?: return@SeasonsAndEpisodes
                                        play(e, fromStart = !ui.resumable)
                                    },
                                    onEngage = { vm.lockSeason() },
                                    modifier = Modifier
                                        .height(screenH * 0.5f)
                                        .padding(top = 8.dp)
                                        .onFocusChanged { bandFocus = it.hasFocus },
                                )
                            }
                        }
                    }

                    // ── Cast, then More like this ─────────────────────────
                    if (poster != null) {
                        item("cast") {
                            restore {
                                TmdbExtrasRow(
                                    mode = "series",
                                    poster = poster,
                                    onPerson = onPerson,
                                    modifier = Modifier
                                        .onFocusChanged { castFocus = it.hasFocus }
                                        .padding(start = TvDimens.SafeH, end = TvDimens.SafeH, top = 12.dp),
                                )
                            }
                        }
                    }
                    if (similar.isNotEmpty()) {
                        item("similar") {
                            restore {
                                MoreLikeThisSection(
                                    mode = "series",
                                    rails = similar,
                                    onItemClick = onOpenSimilar,
                                    modifier = Modifier
                                        .onFocusChanged { similarFocus = it.hasFocus }
                                        .padding(start = TvDimens.SafeH, end = TvDimens.SafeH, top = 28.dp, bottom = TvDimens.SafeV),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun HeroActions(
    primary: SeriesPrimary,
    next: NextUp?,
    myListOn: Boolean,
    feedback: String?,
    playFocus: FocusRequester,
    onPrimary: () -> Unit,
    onStartOver: () -> Unit,
    onMyList: () -> Unit,
    onThumb: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier.focusGroup(),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.Top,
    ) {
        val label = when (primary) {
            SeriesPrimary.LOADING -> "Loading…"
            SeriesPrimary.UNAVAILABLE -> "Retry"
            else -> next?.let { "▸ " + nextUpLabel(it) } ?: "Loading…"
        }
        val live = primary != SeriesPrimary.LOADING
        Button(
            onClick = onPrimary,
            colors = if (live) com.khouch.tv.ui.common.primaryButtonColors()
            else com.khouch.tv.ui.common.secondaryButtonColors(contentColor = KhouchColors.FgDim),
            border = com.khouch.tv.ui.common.primaryButtonBorder(),
            modifier = Modifier
                .focusRequester(playFocus)
                .focusProperties { left = FocusRequester.Cancel },
        ) {
            Text(
                label,
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 2.dp),
            )
        }
        if (live && next?.resumeSeconds != null) {
            Button(
                onClick = onStartOver,
                colors = com.khouch.tv.ui.common.secondaryButtonColors(),
            ) {
                Text("Start over", fontSize = 15.sp, modifier = Modifier.padding(horizontal = 12.dp, vertical = 2.dp))
            }
        }
        IconButton(
            onClick = onMyList,
            colors = IconButtonDefaults.colors(
                containerColor = KhouchColors.Glass,
                contentColor = KhouchColors.Fg,
                focusedContainerColor = KhouchColors.Focus,
                focusedContentColor = KhouchColors.OnFocus,
            ),
        ) {
            Icon(
                if (myListOn) Icons.Filled.Check else Icons.Filled.Add,
                contentDescription = if (myListOn) "Remove from My List" else "Add to My List",
            )
        }
        FeedbackThumbsRow(
            feedback = feedback,
            onThumb = onThumb,
            lastModifier = Modifier.focusProperties { right = FocusRequester.Cancel },
        )
    }
}
