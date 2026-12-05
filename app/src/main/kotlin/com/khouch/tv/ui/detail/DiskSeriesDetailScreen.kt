package com.khouch.tv.ui.detail

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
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
import androidx.tv.material3.Text
import com.khouch.tv.data.model.DiskSeriesInfo
import com.khouch.tv.data.model.Episode
import com.khouch.tv.data.model.ProgressEntry
import com.khouch.tv.data.repo.KhouchRepository
import com.khouch.tv.ui.common.HeroArt
import com.khouch.tv.ui.common.TitleLogoLogic
import com.khouch.tv.ui.theme.KhouchColors
import com.khouch.tv.ui.theme.TvDimens
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.koin.androidx.compose.koinViewModel
import org.koin.core.parameter.parametersOf

// Episode picker for a disk series-group tile (HomeItem.isSeriesGroup) —
// Save-to-Disk episodes grouped under one tile server-side. Same layout as
// SeriesDetailScreen (hero + seasons rail + episode strip, shared parts in
// SeriesDetailParts.kt) but without favourites/thumbs/cast/"more like
// this": it's already-downloaded local content.
class DiskSeriesDetailViewModel(
    private val repo: KhouchRepository,
    private val seriesId: Long,
) : ViewModel() {
    private val _info = MutableStateFlow<DiskSeriesInfo?>(null)
    val info = _info.asStateFlow()
    private val _error = MutableStateFlow<String?>(null)
    val error = _error.asStateFlow()
    val userState = repo.userState
    private val _activeSeason = MutableStateFlow<Int?>(null)
    val activeSeason = _activeSeason.asStateFlow()
    private var seasonPickedByUser = false

    init { load() }

    fun load() {
        _error.value = null
        viewModelScope.launch {
            runCatching { repo.diskSeriesInfo(seriesId) }
                .onSuccess { _info.value = it }
                .onFailure { _error.value = com.khouch.tv.ui.live.friendlyError(it, "load this series") }
        }
    }

    fun progressFor(id: String): ProgressEntry? = id.toLongOrNull()?.let { repo.progressFor("disk", it) }

    // GET /api/episodes/disk: TMDB still + server progress / watched per episode id.
    private val _epMeta = MutableStateFlow<Map<String, com.khouch.tv.data.model.EpisodeMeta>>(emptyMap())
    val epMeta = _epMeta.asStateFlow()
    // Season number -> TMDB season overview (same response).
    private val _seasonOverviews = MutableStateFlow<Map<Int, String>>(emptyMap())
    val seasonOverviews = _seasonOverviews.asStateFlow()

    /** (Re)read the per-episode stills / progress / watched (on open and every resume). */
    fun refreshEpisodeMeta() = viewModelScope.launch {
        runCatching { repo.episodes("disk", seriesId) }
            .onSuccess {
                _epMeta.value = EpisodeMetaLogic.byId(it)
                _seasonOverviews.value = EpisodeMetaLogic.seasonOverviews(it)
            }
    }

    fun ordered(): List<SeriesEp> = _info.value?.let { diskAsEpisodes(it) }.orEmpty()

    /**
     * Disk has no continue pointer: the last-played episode comes from
     * recents.disk (see [diskLastPlayed]) — resume it when it has a saved
     * position, else play that same episode. Never skips forward: a missing
     * position can mean finished OR barely started (the server drops both,
     * and the player records the play before the stream resolves).
     */
    fun nextUp(eps: List<SeriesEp>): NextUp? = nextUp(
        episodes = eps,
        lastEpisodeId = diskLastPlayed(eps, userState.value.recents["disk"].orEmpty(), ::progressFor),
        progressOf = ::progressFor,
        durationOf = { episodeDurationSecs(it.episode.info) },
    )

    fun ensureSeason(target: Int?) {
        if (seasonPickedByUser || target == null) return
        _activeSeason.value = target
    }

    fun selectSeason(n: Int) {
        seasonPickedByUser = true
        _activeSeason.value = n
    }

    fun lockSeason() { seasonPickedByUser = true }
}

/** Disk episodes in the panel Episode shape so the shared series logic applies. */
internal fun diskAsEpisodes(info: DiskSeriesInfo): List<SeriesEp> =
    orderedEpisodes(
        info.seasons.groupBy { it.season }.mapKeys { it.key.toString() }.mapValues { (_, ss) ->
            ss.flatMap { it.episodes }.map { d ->
                Episode(
                    id = d.id.toString(),
                    title = d.title,
                    episodeNum = JsonPrimitive(d.episodeNum),
                    container = d.container,
                    info = d.durationSecs?.let { JsonObject(mapOf("duration_secs" to JsonPrimitive(it))) },
                )
            }
        },
    )

@Composable
fun DiskSeriesDetailScreen(
    seriesId: Long,
    onPlayEpisode: (episodeId: Long, ext: String, fromStart: Boolean) -> Unit,
    onBack: () -> Unit,
) {
    val vm: DiskSeriesDetailViewModel = koinViewModel { parametersOf(seriesId) }
    val info by vm.info.collectAsState()
    val error by vm.error.collectAsState()
    val userState by vm.userState.collectAsState()
    val activeSeason by vm.activeSeason.collectAsState()
    val epMeta by vm.epMeta.collectAsState()
    val seasonOverviews by vm.seasonOverviews.collectAsState()
    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    LaunchedEffect(lifecycleOwner) {
        lifecycleOwner.lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.RESUMED) { vm.refreshEpisodeMeta() }
    }

    val ordered = remember(info) { vm.ordered() }
    val next = remember(info, userState) { vm.nextUp(ordered) }
    LaunchedEffect(next?.ep?.season, ordered.size) { vm.ensureSeason(next?.ep?.season ?: ordered.firstOrNull()?.season) }

    val playFocus = remember { FocusRequester() }
    val band = rememberEpisodeBandState()
    var bandFocus by remember { mutableStateOf(false) }
    val retryFocus = remember { FocusRequester() }

    fun play(e: SeriesEp, fromStart: Boolean) {
        val id = e.id.toLongOrNull() ?: return
        onPlayEpisode(id, e.episode.container ?: "mp4", fromStart)
    }

    val epUi = remember(ordered, userState, next, info, epMeta) {
        ordered.associate { e ->
            val prog = vm.progressFor(e.id)
            val dur = episodeDurationSecs(e.episode.info)
            val meta = epMeta[e.id]
            e.id to EpisodeUi(
                key = e.id,
                num = e.num,
                title = EpisodeMetaLogic.title(meta, cleanEpisodeTitle(e.episode.title, e.num)),
                meta = EpisodeMetaLogic.metaLine(meta, episodeMeta(e.episode.info)),
                plot = EpisodeMetaLogic.synopsis(meta, null),
                credits = EpisodeMetaLogic.credits(meta),
                still = EpisodeMetaLogic.still(meta, null),
                // Live local mirror first; the server's copy fills in what this device never saw.
                progress = progressFraction(prog, dur) ?: EpisodeMetaLogic.serverFraction(meta, dur),
                watched = episodeDone(prog, dur) || meta?.watched == true,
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
    val hasNext = next != null
    LaunchedEffect(hasNext) { if (hasNext) runCatching { playFocus.requestFocus() } }
    val hasError = error != null
    LaunchedEffect(hasError) { if (hasError) runCatching { retryFocus.requestFocus() } }

    BackHandler(onBack = onBack)
    BackHandler(enabled = bandFocus) { runCatching { playFocus.requestFocus() } }

    val screenH = LocalConfiguration.current.screenHeightDp.dp
    val current = info
    androidx.tv.material3.Surface(
        modifier = Modifier.fillMaxSize(),
        colors = androidx.tv.material3.SurfaceDefaults.colors(containerColor = KhouchColors.Bg, contentColor = KhouchColors.Fg),
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            when {
                error != null -> Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(error.orEmpty(), color = KhouchColors.FgDim)
                    Spacer(Modifier.height(12.dp))
                    Button(
                        onClick = { vm.load() },
                        colors = com.khouch.tv.ui.common.primaryButtonColors(),
                        border = com.khouch.tv.ui.common.primaryButtonBorder(),
                        modifier = Modifier.focusRequester(retryFocus),
                    ) { Text("Retry", fontSize = 15.sp, modifier = Modifier.padding(horizontal = 12.dp)) }
                }
                current == null -> Text("Loading…", color = KhouchColors.FgDim, modifier = Modifier.align(Alignment.Center))
                else -> {
                    SeriesBackdrop(HeroArt.realBackdrop(current.backdrop, current.poster), current.poster)
                    Column(Modifier.fillMaxSize()) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(screenH * 0.42f)
                                .padding(start = TvDimens.SafeH, end = TvDimens.SafeH, top = TvDimens.SafeV),
                            verticalArrangement = Arrangement.Bottom,
                        ) {
                            SeriesHeroText(
                                title = current.name,
                                plot = current.plot,
                                logo = current.logo,
                                caption = TitleLogoLogic.tagCaption(current.name),
                            ) {
                                val n = seasons.count { it.season != 0 }
                                val meta = listOfNotNull(
                                    current.year?.takeIf { it.isNotBlank() },
                                    current.usCert?.takeIf { it.isNotBlank() },
                                    n.takeIf { it > 0 }?.let { if (it == 1) "1 Season" else "$it Seasons" },
                                ).joinToString(" · ")
                                if (meta.isNotEmpty()) Text(meta, color = KhouchColors.FgDim, fontSize = 15.sp)
                            }
                            Spacer(Modifier.height(14.dp))
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                                modifier = Modifier
                                    .focusGroup()
                                    .onPreviewKeyEvent { e ->
                                        if (e.type == KeyEventType.KeyDown && e.key == Key.DirectionDown && stripEps.isNotEmpty()) {
                                            vm.lockSeason()
                                            band.focusEntry(); true
                                        } else false
                                    },
                            ) {
                                if (next != null) {
                                    Button(
                                        onClick = { play(next.ep, fromStart = next.resumeSeconds == null) },
                                        colors = com.khouch.tv.ui.common.primaryButtonColors(),
                                        border = com.khouch.tv.ui.common.primaryButtonBorder(),
                                        modifier = Modifier
                                            .focusRequester(playFocus)
                                            .focusProperties {
                                                left = FocusRequester.Cancel
                                                if (next.resumeSeconds == null) right = FocusRequester.Cancel
                                            },
                                    ) {
                                        Text(
                                            "▸ " + nextUpLabel(next),
                                            fontSize = 15.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 2.dp),
                                        )
                                    }
                                    if (next.resumeSeconds != null) {
                                        Button(
                                            onClick = { play(next.ep, fromStart = true) },
                                            colors = com.khouch.tv.ui.common.secondaryButtonColors(),
                                            modifier = Modifier.focusProperties { right = FocusRequester.Cancel },
                                        ) {
                                            Text("Start over", fontSize = 15.sp, modifier = Modifier.padding(horizontal = 12.dp, vertical = 2.dp))
                                        }
                                    }
                                } else {
                                    Text("No episodes on disk.", color = KhouchColors.FgDim, fontSize = 15.sp)
                                }
                            }
                        }
                        if (ordered.isNotEmpty()) {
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
                                    .weight(1f)
                                    .padding(top = 8.dp)
                                    .onFocusChanged { bandFocus = it.hasFocus },
                            )
                        }
                    }
                }
            }
        }
    }
}
