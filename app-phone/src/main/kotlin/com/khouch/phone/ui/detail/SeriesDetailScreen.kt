package com.khouch.phone.ui.detail

import com.khouch.fonts.display
import com.khouch.phone.ui.common.isWide
import com.khouch.core.util.HeroArt
import com.khouch.core.util.TitleLogoLogic
import com.khouch.phone.ui.common.TitleLogo
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.DownloadDone
import androidx.compose.material.icons.filled.Downloading
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.StarBorder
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.khouch.core.util.tmdbSize
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import coil3.compose.AsyncImage
import com.khouch.core.data.model.Episode
import com.khouch.core.data.model.PosterResponse
import com.khouch.core.data.model.SeriesInfoResponse
import com.khouch.core.data.model.Stream
import com.khouch.core.data.repo.KhouchRepository
import com.khouch.core.series.NextUp
import com.khouch.core.series.PrimaryPlay
import com.khouch.core.series.episodeDurationSecs
import com.khouch.phone.ui.common.EpisodeProgressOverlay
import androidx.lifecycle.repeatOnLifecycle
import com.khouch.core.series.hasResumePoint
import com.khouch.core.series.lastEpisodeId
import com.khouch.core.series.nextUp
import com.khouch.core.series.orderedEpisodes
import com.khouch.core.series.orderedSeasons
import com.khouch.core.series.primaryPlay
import com.khouch.core.series.seasonEpisodes
import com.khouch.core.series.seasonLabel
import com.khouch.phone.ui.common.CertBadge
import com.khouch.phone.ui.common.FeedbackThumbsRow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import org.koin.androidx.compose.koinViewModel
import org.koin.core.parameter.parametersOf

/**
 * True when the screen should say episodes are unavailable (with Retry)
 * instead of silently showing an empty list: the fetch failed, or it
 * succeeded with no episodes at all.
 */
fun episodesUnavailable(infoLoad: InfoLoad, hasAnyEpisode: Boolean): Boolean =
    infoLoad == InfoLoad.FAILED || (infoLoad == InfoLoad.LOADED && !hasAnyEpisode)

class SeriesDetailViewModel(
    private val repo: KhouchRepository,
    private val downloads: com.khouch.core.data.downloads.DownloadsRepo,
    private val seriesId: Int,
) : ViewModel() {

    val downloadItems = downloads.items

    fun isEpisodeDownloaded(episodeId: Int): com.khouch.core.data.downloads.DownloadEntry.Status? =
        downloads.entryFor("series", episodeId)?.status

    fun episodeEntry(episodeId: Int): com.khouch.core.data.downloads.DownloadEntry? =
        downloads.entryFor("series", episodeId)

    sealed interface EpisodeQueue {
        data class Queued(val message: String?) : EpisodeQueue
        data class Error(val message: String) : EpisodeQueue
    }

    /** Queue one episode. Queued.message is null when the server's answer will be announced. */
    fun enqueueEpisode(episode: Episode, season: Int?, fallbackName: String, announce: Boolean = true): EpisodeQueue {
        val epIdInt = episode.id.toIntOrNull() ?: run {
            android.util.Log.w("KhouchDownloads", "series $seriesId: episode id '${episode.id}' is not numeric")
            return EpisodeQueue.Error("Can't download this episode (unexpected id)")
        }
        // No catalog entry for language/quality copies: same fallbacks as movies.
        val showName = stream?.name?.takeIf { it.isNotBlank() }
            ?: fallbackName.takeIf { it.isNotBlank() }
            ?: _poster.value?.tmdbTitle?.takeIf { it.isNotBlank() }
            ?: "Series $seriesId"
        val epNum = episode.episodeNum?.let { runCatching {
            it.jsonPrimitive.contentOrNull
        }.getOrNull() } ?: ""
        val label = if (episode.title.isNullOrBlank())
            "$showName · S${season ?: "?"}E$epNum"
        else "$showName · $epNum · ${episode.title}"
        val before = downloads.entryFor("series", epIdInt)?.status
        return try {
            downloads.enqueue(
                mode = "series",
                id = epIdInt,
                name = label,
                ext = "mp4",
                poster = _poster.value?.poster,
                seriesId = seriesId,
                seasonNum = season,
                episodeNum = epNum,
                announce = announce,
            )
            EpisodeQueue.Queued(com.khouch.core.data.downloads.enqueueToast(label, before))
        } catch (t: Throwable) {
            android.util.Log.w("KhouchDownloads", "series_$epIdInt enqueue failed", t)
            EpisodeQueue.Error("Couldn't queue the download: ${com.khouch.core.util.friendlyError(t)}")
        }
    }

    /** Queue every episode of a season not already in Downloads (failed ones are retried). */
    fun enqueueSeason(season: Int, fallbackName: String): String {
        val eps = info.value?.episodes?.let { seasonEpisodes(it, season) }.orEmpty()
        if (eps.isEmpty()) return "No episodes to download in season $season"
        var queued = 0
        var lastError: String? = null
        for (ep in eps) {
            val st = downloads.entryFor("series", ep.id.toIntOrNull() ?: continue)?.status
            if (st != null && st != com.khouch.core.data.downloads.DownloadEntry.Status.FAILED) continue
            when (val r = enqueueEpisode(ep, season, fallbackName, announce = false)) {
                is EpisodeQueue.Queued -> queued++
                is EpisodeQueue.Error -> lastError = r.message
            }
        }
        return when {
            queued > 0 -> "Queued $queued episode${if (queued == 1) "" else "s"} of season $season. They download one at a time." +
                (lastError?.let { " Some failed: $it" } ?: "")
            lastError != null -> lastError!!
            else -> "Season $season is already in Downloads"
        }
    }

    fun deleteEpisode(episodeId: Int) = downloads.delete("series", episodeId)

    // Save to Disk (owner only): copies on the home server, not this phone.
    val disk = DiskSaveController(repo, viewModelScope, "series")

    fun showName(fallbackName: String): String =
        stream?.name?.takeIf { it.isNotBlank() }
            ?: fallbackName.takeIf { it.isNotBlank() }
            ?: _poster.value?.tmdbTitle?.takeIf { it.isNotBlank() }
            ?: "Series $seriesId"

    fun allEpisodes(): List<com.khouch.core.series.SeriesEp> =
        info.value?.let { orderedEpisodes(it.episodes) }.orEmpty()

    fun episodeSourceIds(): List<Long> = allEpisodes().mapNotNull { it.episode.id.trim().toLongOrNull() }

    fun saveEpisodesToDisk(eps: List<com.khouch.core.series.SeriesEp>, fallbackName: String, onMessage: (String) -> Unit) {
        val reqs = com.khouch.core.disk.SaveToDisk.episodeRequests(eps, showName(fallbackName), _poster.value?.year ?: stream?.year)
        if (reqs.isEmpty()) {
            onMessage("Couldn't save to Disk: these episodes have no usable id")
            return
        }
        disk.queue(com.khouch.core.disk.SaveToDisk.seriesRequest(reqs), onMessage)
    }
    private val _poster = MutableStateFlow<PosterResponse?>(null)
    val poster = _poster.asStateFlow()
    // The poster fetch finished (success or failure): the hero picks its
    // layout once, then (no reflow when the art arrives).
    private val _posterDone = MutableStateFlow(false)
    val posterDone = _posterDone.asStateFlow()
    private val infoLoader = InfoLoader { repo.seriesInfo(seriesId) }
    val info: kotlinx.coroutines.flow.StateFlow<SeriesInfoResponse?> = infoLoader.value
    val infoLoad: kotlinx.coroutines.flow.StateFlow<InfoLoad> = infoLoader.state
    private val _stills = MutableStateFlow<Map<String, String>>(emptyMap())
    val stills = _stills.asStateFlow()
    // GET /api/episodes: per-episode still + progress + watched (by episode id).
    private val _episodeMeta = MutableStateFlow<Map<String, com.khouch.core.data.model.EpisodeMeta>>(emptyMap())
    val episodeMeta = _episodeMeta.asStateFlow()
    // Season number -> TMDB season overview (same response).
    private val _seasonOverviews = MutableStateFlow<Map<Int, String>>(emptyMap())
    val seasonOverviews = _seasonOverviews.asStateFlow()
    private var episodesJob: kotlinx.coroutines.Job? = null

    /** Page open and every resume (back from the player): progress bars stay current. */
    fun refreshEpisodes() {
        if (episodesJob?.isActive == true) return
        episodesJob = viewModelScope.launch {
            runCatching { repo.episodes("series", seriesId.toLong()) }
                .onSuccess {
                    _episodeMeta.value = com.khouch.core.series.EpisodeMetaLogic.byId(it)
                    _seasonOverviews.value = com.khouch.core.series.EpisodeInfoLogic.seasonOverviews(it)
                }
        }
    }

    /** What an episode row draws: still, progress bar, watched check. */
    fun episodeMark(ep: Episode, still: String?): com.khouch.core.series.EpisodeMark =
        com.khouch.core.series.EpisodeMetaLogic.mark(
            meta = _episodeMeta.value[ep.id.trim()],
            local = ep.id.trim().toLongOrNull()?.let { repo.progressFor("series", it) },
            fallbackDurationSec = episodeDurationSecs(ep.info)?.toDouble(),
            fallbackStill = still,
        )
    private val _activeSeason = MutableStateFlow<Int?>(null)
    val activeSeason = _activeSeason.asStateFlow()
    private val _myListOn = MutableStateFlow(repo.isInMyList("series", seriesId.toLong()))
    val myListOn = _myListOn.asStateFlow()
    private val _favOn = MutableStateFlow(repo.isFavorite("series", seriesId.toLong()))
    val favOn = _favOn.asStateFlow()
    private val _feedback = MutableStateFlow(repo.feedbackFor("series", seriesId.toLong()))
    val feedback = _feedback.asStateFlow()
    // "More Like This" rails — see MovieDetailViewModel.similar.
    private val _similar = MutableStateFlow<List<com.khouch.core.data.model.SimilarRail>>(emptyList())
    val similar = _similar.asStateFlow()
    // "Watch in" copies (each language copy is its own series id).
    private val _variants = MutableStateFlow<com.khouch.core.variants.VariantsResponse?>(null)
    val variants = _variants.asStateFlow()

    val stream: Stream? get() = repo.lookupStream("series", seriesId.toLong())

    val userState = repo.userState

    // Until the user picks a season, the list follows the up-next episode.
    private var seasonPickedByUser = false

    /**
     * What the primary button plays: the server's continue pointer for this
     * series, resumed / advanced per [nextUp]. The player route takes an Int
     * id, so wider ids are left out. Null while info is missing or empty.
     */
    fun nextUp(info: SeriesInfoResponse?, us: com.khouch.core.data.model.UserState): NextUp? {
        val eps = info?.let { orderedEpisodes(it.episodes) }.orEmpty()
            .filter { it.id.trim().toIntOrNull() != null }
        return nextUp(
            episodes = eps,
            lastEpisodeId = lastEpisodeId(us.lastEpisode[seriesId.toString()]),
            progressOf = { id -> id.trim().toLongOrNull()?.let { repo.progressFor("series", it) } },
            durationOf = { episodeDurationSecs(it.episode.info) },
        )
    }

    /** A saved, unfinished position: a row tap resumes it, otherwise plays from the start. */
    fun isResumable(ep: Episode): Boolean = hasResumePoint(
        ep.id.trim().toLongOrNull()?.let { repo.progressFor("series", it) },
        episodeDurationSecs(ep.info),
    )

    fun load() {
        // The primary button needs the continue pointer / progress; fetched
        // alongside the page (userState is a flow, the label updates on arrival).
        if (userState.value.progress.isEmpty() && userState.value.lastEpisode.isEmpty()) {
            viewModelScope.launch { runCatching { repo.bootstrap() } }
        }
        viewModelScope.launch {
            runCatching { repo.variants("series", seriesId.toLong()) }.onSuccess { _variants.value = it }
        }
        viewModelScope.launch {
            if (repo.lookupStream("series", seriesId.toLong()) == null) {
                runCatching { repo.loadIndex("series") }
            }
            runCatching { repo.poster("series", seriesId) }.onSuccess { _poster.value = it }
            _posterDone.value = true
            fetchInfo()
            _favOn.value = repo.isFavorite("series", seriesId.toLong())
            _myListOn.value = repo.isInMyList("series", seriesId.toLong())
            _feedback.value = repo.feedbackFor("series", seriesId.toLong())
            runCatching { repo.similar("series", seriesId) }
                .onSuccess { _similar.value = it.rails }
        }
    }

    /** Retry after a failed episode-list load. No-op while one is in flight. */
    fun retryInfo() {
        if (!infoLoader.canRetry()) return
        viewModelScope.launch { fetchInfo() }
    }

    // FAILED only on a first load; a failed refetch keeps the list shown.
    private suspend fun fetchInfo() {
        val i = infoLoader.load() ?: return
        if (_activeSeason.value == null) {
            val target = nextUp(i, userState.value)?.ep?.season ?: orderedSeasons(i.episodes.keys).firstOrNull()
            target?.let { showSeason(it) }
        }
    }

    fun selectSeason(n: Int) {
        seasonPickedByUser = true
        showSeason(n)
    }

    /** Jump to the up-next episode's season (e.g. userState arrived late), unless the user picked one. */
    fun followNextUp(season: Int) {
        if (seasonPickedByUser || _activeSeason.value == season || info.value == null) return
        showSeason(season)
    }

    private fun showSeason(n: Int) {
        if (_activeSeason.value == n) return
        _activeSeason.value = n
        loadStills(n)
    }

    private fun loadStills(n: Int) {
        viewModelScope.launch {
            runCatching { repo.seasonStills(seriesId, n) }
                .onSuccess { _stills.value = it.stills }
        }
    }

    fun toggleFav() = viewModelScope.launch {
        runCatching { _favOn.value = repo.toggleFavorite("series", seriesId.toLong()) }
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

@Composable
fun SeriesDetailScreen(
    seriesId: Int,
    fallbackName: String = "",
    // fromStart: open the player ignoring any saved position.
    onPlayEpisode: (episodeId: Int, ext: String, fromStart: Boolean) -> Unit,
    onPerson: (name: String) -> Unit = {},
    onOpenSimilar: (mode: String, id: Int, name: String) -> Unit = { _, _, _ -> },
    // "Watch in": open another language copy (another series id, with its own
    // seasons and continue pointer) in place of this page.
    onSwitchVariant: (id: Int, name: String) -> Unit = { _, _ -> },
    onBack: () -> Unit,
) {
    val phoneRemote: com.khouch.phone.remote.PhoneRemote = org.koin.compose.koinInject()
    val vm: SeriesDetailViewModel = koinViewModel { parametersOf(seriesId) }
    val poster by vm.poster.collectAsState()
    val posterDone by vm.posterDone.collectAsState()
    val info by vm.info.collectAsState()
    val stills by vm.stills.collectAsState()
    val episodeMeta by vm.episodeMeta.collectAsState()
    val seasonOverviews by vm.seasonOverviews.collectAsState()
    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    LaunchedEffect(lifecycleOwner) {
        lifecycleOwner.lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.RESUMED) { vm.refreshEpisodes() }
    }
    // Save to Disk status polling: screen level (not inside a lazy item, which
    // would stop polling while scrolled off); only for the owner, once episodes load.
    val canSaveDiskTop by vm.disk.canSave.collectAsState()
    val hasEpisodes = info?.episodes?.values?.any { it.isNotEmpty() } == true
    LaunchedEffect(lifecycleOwner, canSaveDiskTop, hasEpisodes) {
        if (!canSaveDiskTop || !hasEpisodes) return@LaunchedEffect
        lifecycleOwner.lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.RESUMED) {
            vm.disk.pollLoop { vm.episodeSourceIds() }
        }
    }
    val activeSeason by vm.activeSeason.collectAsState()
    val myListOn by vm.myListOn.collectAsState()
    val favOn by vm.favOn.collectAsState()
    val feedback by vm.feedback.collectAsState()
    val similar by vm.similar.collectAsState()
    val variants by vm.variants.collectAsState()
    val infoLoad by vm.infoLoad.collectAsState()
    val userState by vm.userState.collectAsState()
    val stream = vm.stream
    val ctx = androidx.compose.ui.platform.LocalContext.current
    // Episode whose active/finished download the user tapped: confirm first.
    var confirmRemoveEp by remember { mutableStateOf<Int?>(null) }
    val dlItemsForConfirm by vm.downloadItems.collectAsState()
    // Entry gone or failed meanwhile: nothing left to cancel.
    LaunchedEffect(confirmRemoveEp, dlItemsForConfirm) {
        val id = confirmRemoveEp ?: return@LaunchedEffect
        val st = vm.episodeEntry(id)?.status
        if (st == null || st == com.khouch.core.data.downloads.DownloadEntry.Status.FAILED) confirmRemoveEp = null
    }
    confirmRemoveEp?.let { epId ->
        val entry = vm.episodeEntry(epId)
        val done = entry?.status == com.khouch.core.data.downloads.DownloadEntry.Status.COMPLETED
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { confirmRemoveEp = null },
            title = { Text(if (done) "Remove download?" else "Cancel download?") },
            text = {
                Text(
                    if (done) "The saved episode will be deleted from this phone."
                    else entry?.let { com.khouch.core.data.downloads.downloadRowLabel(it) }.orEmpty(),
                )
            },
            confirmButton = {
                androidx.compose.material3.TextButton(onClick = {
                    confirmRemoveEp = null
                    vm.deleteEpisode(epId)
                    android.widget.Toast.makeText(
                        ctx, if (done) "Download removed" else "Download cancelled",
                        android.widget.Toast.LENGTH_SHORT,
                    ).show()
                }) { Text(if (done) "Remove" else "Cancel download", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                androidx.compose.material3.TextButton(onClick = { confirmRemoveEp = null }) {
                    Text(if (done) "Keep" else "Keep downloading")
                }
            },
        )
    }

    // Recomputed when the episode list or userState (continue pointer,
    // progress) changes, e.g. on returning from the player.
    val next = remember(info, userState) { vm.nextUp(info, userState) }
    val primary = primaryPlay(
        loaded = infoLoad == InfoLoad.LOADED,
        failed = episodesUnavailable(infoLoad, info?.episodes?.values?.any { it.isNotEmpty() } == true),
        next = next,
    )
    LaunchedEffect(next?.ep?.season) { next?.ep?.season?.let { vm.followNextUp(it) } }
    val playNext: (NextUp) -> Unit = { n ->
        n.ep.id.trim().toIntOrNull()?.let { id ->
            vm.recordLastEpisode(id)
            onPlayEpisode(id, n.ep.episode.container ?: "mp4", n.fromStart)
        }
    }

    LaunchedEffect(seriesId) { vm.load() }
    BackHandler { onBack() }
    // Hero art: only a REAL backdrop fills the header (never the poster
    // blown up). Backdrop + title logo → Netflix style: no separate poster.
    val heroBackdrop = HeroArt.realBackdrop(poster?.backdrop, poster?.poster, stream?.icon)
    val heroLogo = TitleLogoLogic.pick(poster?.logo)
    val heroLayout = HeroArt.layout(heroBackdrop, heroLogo, artResolved = posterDone)
    val netflix = heroLayout == HeroArt.Layout.BACKDROP_LOGO
    // PENDING (poster fetch in flight): a dark 16:9 band and no poster box,
    // so the header switches layout once when the art arrives.
    val showPoster = heroLayout == HeroArt.Layout.BACKDROP_POSTER || heroLayout == HeroArt.Layout.POSTER_ONLY
    val tallBand = heroLayout != HeroArt.Layout.POSTER_ONLY
    val wide = com.khouch.phone.ui.common.LocalWidthClass.current.isWide
    // A short tablet hero (small window) keeps the title under the art: the
    // poster block (192 dp) would not fit on it.
    val heroFitsTitle = com.khouch.phone.ui.common.detailBackdropHeight() >= 240.dp
    // Tablet: episodes in a grid of ~360dp cards (2 on a portrait tablet, 3 landscape).
    val episodeColumns = if (wide) ((androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp - 16) / 360).coerceAtLeast(1) else 1

    // collectAsState must be inside the @Composable scope, not the
    // LazyColumn DSL — so it lives here at the top, and we pass the
    // snapshot down to the per-row composable.
    val dlItems by vm.downloadItems.collectAsState()

    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        val listState = androidx.compose.foundation.lazy.rememberLazyListState()
        val headerInView by remember { androidx.compose.runtime.derivedStateOf { com.khouch.phone.ui.home.heroPreviewAllowed(listState) } }
        var trailerKey by remember { mutableStateOf<String?>(null) }
        trailerKey?.let { DetailTrailer(it, poster?.tmdbTitle) { trailerKey = null } }
        LazyColumn(Modifier.fillMaxSize(), state = listState) {
            // Tablet: the title block sits on the art (bottom-left, over the
            // scrim) instead of under it, so the actions fit above the fold.
            val titleInHero = wide && tallBand && heroFitsTitle
            val titleBlock: @Composable (Modifier) -> Unit = { m ->
                Row(m, verticalAlignment = Alignment.Bottom) {
                    if (showPoster) {
                        val posterUrl = poster?.poster ?: stream?.icon
                        Box(
                            Modifier
                                .width(if (wide) 128.dp else 120.dp)
                                .aspectRatio(2f / 3f)
                                .clip(RoundedCornerShape(6.dp))
                                .background(MaterialTheme.colorScheme.surface),
                            contentAlignment = Alignment.Center,
                        ) {
                            com.khouch.phone.ui.common.PosterImage(
                                url = posterUrl?.tmdbSize("w500"),
                                title = stream?.name ?: fallbackName,
                                contentDescription = stream?.name,
                                modifier = Modifier.fillMaxSize(),
                            )
                        }
                        Spacer(Modifier.width(12.dp))
                    }
                    Column(Modifier.weight(1f).padding(bottom = 4.dp)) {
                        val title = stream?.name?.takeIf { it.isNotBlank() }
                            ?: poster?.tmdbTitle?.takeIf { it.isNotBlank() }
                            ?: fallbackName.takeIf { it.isNotBlank() }
                            ?: "…"
                        // Film's own logo art when TMDB has one (sits on the dark
                        // backdrop scrim); text title while it loads / on failure.
                        TitleLogo(
                            logoUrl = heroLogo,
                            title = title,
                            height = if (netflix) 96.dp else 72.dp,
                            maxWidth = if (netflix) 320.dp else 240.dp,
                            // What the logo hides from the IPTV name (language / quality).
                            // Phone: the "Watch in" chips already say it when there is a choice.
                            caption = TitleLogoLogic.tagCaption(stream?.name ?: fallbackName, poster?.tmdbTitle)
                                .takeIf { wide || !com.khouch.core.variants.VariantLabels.showPicker(variants) },
                        ) {
                            Text(
                                title,
                                style = MaterialTheme.typography.titleLarge.display(),
                                color = MaterialTheme.colorScheme.onBackground,
                                maxLines = 3,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Spacer(Modifier.height(6.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            (poster?.year ?: stream?.year?.take(4))?.takeIf { it.isNotBlank() }?.let {
                                Text(
                                    it, fontSize = 14.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            poster?.usCert?.let { CertBadge(it) }
                            poster?.let { p -> com.khouch.core.util.SurroundBadge.of(p.audioBadge, p.audioChannels) }?.let { com.khouch.phone.ui.common.SurroundPill(it) }
                            (poster?.rating ?: stream?.rating?.toDoubleOrNull())?.let { r ->
                                Icon(Icons.Default.Star, null, Modifier.size(16.dp),
                                    tint = Color(0xFFD4A544))
                                Text(
                                    "%.1f".format(r),
                                    fontSize = 14.sp,
                                    color = Color(0xFFD4A544),
                                )
                            }
                        }
                    }
                }
            }
            item(key = "backdrop") {
                // Backdrop hero (trailer preview in the same box, faded into the page).
                DetailHeroArt(
                    backdropUrl = heroBackdrop.tmdbSize("w1280"),
                    trailerKey = poster?.trailer?.key?.takeIf { com.khouch.core.playback.Trailers.isValidKey(it) },
                    trailerActive = headerInView,
                    wide = wide,
                    modifier = Modifier
                        .fillMaxWidth()
                        // No backdrop: a short dark band, not an empty 16:9 hole.
                        .then(
                            if (!tallBand) Modifier.statusBarsPadding().height(72.dp)
                            // Tablet: sized from the window height (see detailBackdropHeight).
                            else if (wide) Modifier.height(com.khouch.phone.ui.common.detailBackdropHeight())
                            else Modifier.aspectRatio(16f / 9f),
                        ),
                ) {
                    if (titleInHero) {
                        titleBlock(Modifier.align(Alignment.BottomStart).fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 4.dp))
                    }
                    // No back button — system back gesture handles
                    // it (see BackHandler above). A floating button
                    // on the backdrop just adds visual noise.
                    // Cast first: pick a Chromecast before playing an episode.
                    com.khouch.phone.cast.CastButton(
                        Modifier.align(Alignment.TopEnd).statusBarsPadding().padding(4.dp),
                    )
                }
            }

            if (!titleInHero) {
                item(key = "title") {
                    titleBlock(
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp)
                            .offset(y = (-40).dp),
                    )
                }
            }

            item(key = "actions") {
                // Phone: Play, the action row, then the plot. Tablet: Watch in, Play
                // and Rate this on the left; the plot and the action tiles on the right.
                com.khouch.phone.ui.common.DetailPanes(
                    if (titleInHero) Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp)
                    else Modifier.padding(horizontal = 16.dp).offset(y = (-24).dp),
                    actions = {
                        WatchInRow(
                            mode = "series",
                            currentId = seriesId.toLong(),
                            variants = variants,
                            onSwitch = { v -> onSwitchVariant(v.id.toInt(), v.name) },
                            modifier = Modifier.padding(bottom = if (wide) 12.dp else 4.dp),
                            heading = wide,
                        )
                        PrimaryPlayButton(primary, height = if (wide) 52.dp else 48.dp, onPlay = playNext, onRetry = { vm.retryInfo() })
                        val remoteTitle: (() -> com.khouch.core.remote.RemoteTitle)? =
                            (primary as? PrimaryPlay.Ready)?.next?.let { n ->
                                {
                                    com.khouch.core.remote.RemoteTitle(
                                        "series", n.ep.id.trim(), n.ep.episode.container ?: "mp4", seriesId.toString(),
                                        fallbackName, fromStart = n.fromStart,
                                    )
                                }
                            }
                        if (wide) {
                            if (remoteTitle != null) {
                                Spacer(Modifier.height(8.dp))
                                com.khouch.phone.remote.PlayOnTvButton(title = remoteTitle)
                            }
                            Spacer(Modifier.height(8.dp))
                            FeedbackThumbsRow(feedback = feedback, onThumb = { vm.toggleFeedback(it) })
                            Spacer(Modifier.height(12.dp))
                        } else {
                            Spacer(Modifier.height(8.dp))
                            SeriesSecondaryActions(
                                vm, info, activeSeason, fallbackName, myListOn, favOn, wide = false,
                                feedback = feedback,
                                onPlayOnTv = remoteTitle?.let { t -> { phoneRemote.playOnTv(t()) } },
                            )
                            Spacer(Modifier.height(8.dp))
                        }
                    },
                    text = {
                        val plot = poster?.plot ?: stream?.plot
                        if (!plot.isNullOrBlank()) {
                            DetailPlot(plot, wide)
                            Spacer(Modifier.height(16.dp))
                        }
                        if (wide) {
                            SeriesSecondaryActions(vm, info, activeSeason, fallbackName, myListOn, favOn, wide = true)
                            Spacer(Modifier.height(16.dp))
                        }
                    },
                )
            }
            // Season picker
            val seasonNums = info?.episodes?.keys?.let { orderedSeasons(it) }.orEmpty()
            if (seasonNums.size > 1) {
                item(key = "chips") {
                    // Keep the active (up-next) season's chip in view.
                    val chips = androidx.compose.foundation.lazy.rememberLazyListState()
                    LaunchedEffect(activeSeason, seasonNums) {
                        val i = seasonNums.indexOf(activeSeason)
                        if (i >= 0) chips.animateScrollToItem((i - 1).coerceAtLeast(0))
                    }
                    LazyRow(
                        state = chips,
                        contentPadding = PaddingValues(horizontal = 16.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.padding(bottom = 12.dp),
                    ) {
                        items(seasonNums, key = { it }) { n ->
                            val isActive = n == activeSeason
                            Surface(
                                onClick = { vm.selectSeason(n) },
                                color = if (isActive) MaterialTheme.colorScheme.primary
                                        else MaterialTheme.colorScheme.surface,
                                shape = RoundedCornerShape(16.dp),
                            ) {
                                Text(
                                    seasonLabel(n),
                                    color = if (isActive) MaterialTheme.colorScheme.onPrimary
                                            else MaterialTheme.colorScheme.onSurface,
                                    fontSize = 15.sp,
                                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                                )
                            }
                        }
                    }
                }
            }

            val episodes = activeSeason
                ?.let { s -> info?.let { orderedEpisodes(it.episodes) }.orEmpty().filter { it.season == s }.map { it.episode } }
                .orEmpty()
            val seasonOverview = activeSeason?.let { seasonOverviews[it] }
            if (seasonOverview != null) {
                item(key = "season-overview") {
                    Text(
                        seasonOverview,
                        fontSize = 14.sp,
                        lineHeight = 19.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 4,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .padding(start = 16.dp, end = 16.dp, bottom = 8.dp)
                            .then(if (wide) Modifier.widthIn(max = com.khouch.phone.ui.common.ReadableTextWidth) else Modifier),
                    )
                }
            }
            // Episodes — dlItems is hoisted above the LazyColumn.
            @Composable
            fun EpisodeCell(ep: Episode, hPad: androidx.compose.ui.unit.Dp, fillHeight: Boolean = false) {
                val epIdInt = ep.id.toIntOrNull()
                val dlStatus = remember(dlItems, epIdInt) {
                    epIdInt?.let { vm.isEpisodeDownloaded(it) }
                }
                val isNext = next != null && next.ep.id == ep.id
                EpisodeRow(
                    episode = ep,
                    meta = episodeMeta[ep.id.trim()],
                    mark = remember(ep, stills, episodeMeta, userState) { vm.episodeMark(ep, stills[ep.id]) },
                    downloadStatus = dlStatus,
                    upNext = if (isNext) next else null,
                    onPlayOnTv = {
                        phoneRemote.playOnTv(
                            com.khouch.core.remote.RemoteTitle(
                                "series", ep.id.trim(), ep.container ?: "mp4", seriesId.toString(),
                                ep.title ?: fallbackName,
                                // Like a tap on the row: a watched episode starts over.
                                fromStart = epIdInt?.let { !vm.isResumable(ep) } ?: false,
                            ),
                        )
                    },
                    onPlay = {
                        if (isNext) return@EpisodeRow playNext(next!!)
                        val id = epIdInt ?: return@EpisodeRow
                        vm.recordLastEpisode(id)
                        // Like the TV: a watched (90%+) episode starts over.
                        onPlayEpisode(id, ep.container ?: "mp4", !vm.isResumable(ep))
                    },
                    onDownloadToggle = {
                        if (dlStatus == null || dlStatus == com.khouch.core.data.downloads.DownloadEntry.Status.FAILED) {
                            val msg = when (val r = vm.enqueueEpisode(ep, activeSeason, fallbackName)) {
                                is SeriesDetailViewModel.EpisodeQueue.Queued -> r.message
                                is SeriesDetailViewModel.EpisodeQueue.Error -> r.message
                            }
                            msg?.let { android.widget.Toast.makeText(ctx, it, android.widget.Toast.LENGTH_SHORT).show() }
                        } else {
                            // Never cancel/delete on a single (possibly repeated) tap.
                            confirmRemoveEp = epIdInt
                        }
                    },
                    horizontalPadding = hPad,
                    fillHeight = fillHeight,
                )
            }
            if (episodeColumns == 1) {
                items(episodes, key = { "ep-${it.id}" }) { ep -> EpisodeCell(ep, 16.dp) }
            } else {
                items(episodes.chunked(episodeColumns), key = { "eprow-${it.first().id}" }) { row ->
                    // Cards in a row share the tallest one's height.
                    Row(Modifier.padding(horizontal = 8.dp).height(IntrinsicSize.Min)) {
                        row.forEach { ep ->
                            key(ep.id) { Box(Modifier.weight(1f).fillMaxHeight()) { EpisodeCell(ep, 8.dp, fillHeight = true) } }
                        }
                        repeat(episodeColumns - row.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
            }
            // Extras below the episodes.
            item(key = "extras-gap") { Spacer(Modifier.height(16.dp)) }
            // TMDB enrichment block — same shape as movies, just with
            // "CREATED BY" instead of "DIRECTED BY".
            item(key = "extras") {
                TmdbExtrasSection(
                    mode = "series",
                    poster = poster,
                    onPerson = onPerson,
                    onTrailer = { trailerKey = it },
                )
                Spacer(Modifier.height(16.dp))
            }
            if (similar.isNotEmpty()) {
                item(key = "similar") {
                    MoreLikeThisSection(
                        mode = "series",
                        rails = similar,
                        onItemClick = onOpenSimilar,
                    )
                    Spacer(Modifier.height(16.dp))
                }
            }

            item(key = "bottom") { Spacer(Modifier.height(24.dp)) }
        }
    }
}

/**
 * Watch Later, Favorite and More (download the season, owner's Save to Disk
 * with its episode picker) with the running-job lines. Phone: the icon row
 * (also Play on TV and the thumbs); tablet ([wide]): a row of icon tiles.
 */
@Composable
private fun SeriesSecondaryActions(
    vm: SeriesDetailViewModel,
    info: SeriesInfoResponse?,
    activeSeason: Int?,
    fallbackName: String,
    myListOn: Boolean,
    favOn: Boolean,
    wide: Boolean,
    feedback: String? = null,
    onPlayOnTv: (() -> Unit)? = null,
) {
    val primary = MaterialTheme.colorScheme.primary
    val ctx = androidx.compose.ui.platform.LocalContext.current
    var showMore by rememberSaveable { mutableStateOf(false) }
    // Save to home server (Disk): owner + adult profile, once episodes are known.
    val canSaveDisk by vm.disk.canSave.collectAsState()
    val allEps = remember(info) { vm.allEpisodes() }
    val showDisk = canSaveDisk && allEps.isNotEmpty()
    val diskJobs by vm.disk.jobs.collectAsState()
    val diskBusy by vm.disk.busy.collectAsState()
    // Newest job per episode, built once per jobs update.
    val diskLatest = remember(diskJobs) { com.khouch.core.disk.SaveToDisk.latestByEpisode(diskJobs, "series") }
    val diskStates = remember(diskLatest, allEps) {
        vm.episodeSourceIds().map { com.khouch.core.disk.SaveToDisk.stateIn(diskLatest, it) }
    }
    var pickDisk by remember { mutableStateOf(false) }
    // Rights gone (profile switch): drop a pending sheet instead of reopening it later.
    LaunchedEffect(showDisk) { if (!showDisk) pickDisk = false }
    if (showDisk && pickDisk) {
        SeriesDiskPickerSheet(
            seriesTitle = vm.showName(fallbackName),
            episodes = allEps,
            initialSeason = activeSeason,
            // Captures the jobs snapshot so the sheet redraws when a poll lands.
            stateOf = { id -> com.khouch.core.disk.SaveToDisk.stateIn(diskLatest, id) },
            onConfirm = { picked ->
                pickDisk = false
                val appCtx = ctx.applicationContext
                vm.saveEpisodesToDisk(picked, fallbackName) { msg ->
                    android.widget.Toast.makeText(appCtx, msg, android.widget.Toast.LENGTH_LONG).show()
                }
            },
            onDismiss = { pickDisk = false },
        )
    }
    val hasSeason = activeSeason != null &&
        info?.let { seasonEpisodes(it.episodes, activeSeason) }.orEmpty().isNotEmpty()
    val seasonItem = if (!hasSeason) null else DetailMenuItem(
        icon = Icons.Default.Download,
        label = if (activeSeason == 0) "Download all Specials" else "Download all of Season $activeSeason",
        supporting = "720p, saves to this phone",
        onClick = {
            activeSeason?.let {
                android.widget.Toast.makeText(ctx, vm.enqueueSeason(it, fallbackName), android.widget.Toast.LENGTH_LONG).show()
            }
        },
    )
    val diskState = diskStates.firstOrNull { it is com.khouch.core.disk.DiskState.Saving }
        ?: if (diskStates.isNotEmpty() && diskStates.all { it == com.khouch.core.disk.DiskState.Saved }) com.khouch.core.disk.DiskState.Saved
        else com.khouch.core.disk.DiskState.None
    val diskLabel = com.khouch.core.disk.SaveToDisk.seriesLabel(diskStates)
    val diskItem = if (!showDisk) null else saveToDiskMenuItem(
        state = diskState,
        label = diskLabel,
        busy = diskBusy,
        onClick = { pickDisk = true },
    )
    val menu = listOfNotNull(seasonItem, diskItem)
    // Nothing left to list (profile switch, list gone): don't reopen later.
    LaunchedEffect(menu.isEmpty()) { if (menu.isEmpty()) showMore = false }
    if (showMore && menu.isNotEmpty()) DetailMoreSheet(menu) { showMore = false }
    val openMore: (() -> Unit)? = if (menu.isEmpty()) null else ({ showMore = true })

    if (wide) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min),
        ) {
            val cell = Modifier.weight(1f).fillMaxHeight()
            DetailActionTile(
                if (myListOn) Icons.Default.Check else Icons.Outlined.Add,
                if (myListOn) "In Watch Later" else "Watch Later",
                { vm.toggleMyList() }, cell,
                contentColor = if (myListOn) primary else MaterialTheme.colorScheme.onBackground,
            )
            DetailActionTile(
                if (favOn) Icons.Default.Star else Icons.Outlined.StarBorder,
                if (favOn) "Favorited" else "Favorite",
                { vm.toggleFav() }, cell,
                contentColor = if (favOn) primary else MaterialTheme.colorScheme.onBackground,
            )
            DetailActionTile(Icons.Default.MoreVert, "More", { showMore = true }, cell, enabled = openMore != null)
        }
    } else {
        DetailActionRow(
            myListOn = myListOn, onMyList = { vm.toggleMyList() },
            favOn = favOn, onFav = { vm.toggleFav() },
            onPlayOnTv = onPlayOnTv,
            feedback = feedback, onThumb = { vm.toggleFeedback(it) },
            onMore = openMore,
        )
    }

    // Running and failed downloads of this show (any season) stay visible; the
    // episode rows are where they are cancelled or retried.
    val dlItems by vm.downloadItems.collectAsState()
    val unfinished = remember(dlItems, info) {
        val ids = vm.episodeSourceIds().toSet()
        dlItems.filter {
            it.mode == "series" && it.id.toLong() in ids &&
                it.status != com.khouch.core.data.downloads.DownloadEntry.Status.COMPLETED
        }
    }
    val (failed, downloading) = unfinished.partition { it.status == com.khouch.core.data.downloads.DownloadEntry.Status.FAILED }
    if (downloading.isNotEmpty()) {
        val one = downloading.singleOrNull()
        DetailJobLine(
            DetailJob(
                if (one != null) "Download: " + com.khouch.core.data.downloads.downloadRowLabel(one)
                else "Downloading ${downloading.size} episodes",
                progress = one?.pct?.takeIf { one.status == com.khouch.core.data.downloads.DownloadEntry.Status.PREPARING && it > 0 }
                    ?.let { it / 100f },
            ),
            onClick = null,
        )
    }
    if (failed.isNotEmpty()) {
        DetailJobLine(
            DetailJob(
                if (failed.size == 1) "1 episode download failed" else "${failed.size} episode downloads failed",
                failed = true,
            ),
            onClick = null,
        )
    }
    val diskFailed = diskStates.any { it is com.khouch.core.disk.DiskState.Failed }
    if (showDisk && (diskFailed || diskStates.any { it.isActive })) {
        DetailJobLine(
            DetailJob(
                diskLabel,
                progress = (diskState as? com.khouch.core.disk.DiskState.Saving)?.pct?.let { it / 100f },
                failed = diskStates.none { it.isActive },
            ),
            onClick = openMore,
        )
    }
}

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun EpisodeRow(
    episode: Episode,
    meta: com.khouch.core.data.model.EpisodeMeta?,
    mark: com.khouch.core.series.EpisodeMark,
    downloadStatus: com.khouch.core.data.downloads.DownloadEntry.Status?,
    upNext: NextUp? = null,
    onPlay: () -> Unit,
    onDownloadToggle: () -> Unit,
    horizontalPadding: androidx.compose.ui.unit.Dp = 16.dp,
    // Grid cell: stretch to the row's height.
    fillHeight: Boolean = false,
    onPlayOnTv: () -> Unit,
) {
    val info = com.khouch.core.series.EpisodeInfoLogic
    val epNum = episode.episodeNum?.jsonPrimitive?.contentOrNull?.trim()?.toIntOrNull()
    val panelPlot = runCatching {
        (episode.info as? kotlinx.serialization.json.JsonObject)
            ?.get("plot")?.jsonPrimitive?.contentOrNull
    }.getOrNull()
    val synopsis = info.synopsis(meta, panelPlot)
    val hasMore = info.hasMore(meta)
    var expanded by rememberSaveable(episode.id) { mutableStateOf(false) }
    var overflowed by remember(episode.id) { mutableStateOf(false) }
    Surface(
        color = if (upNext != null) MaterialTheme.colorScheme.primary.copy(alpha = 0.12f)
                else MaterialTheme.colorScheme.surface,
        border = if (upNext != null) androidx.compose.foundation.BorderStroke(2.dp, MaterialTheme.colorScheme.primary) else null,
        modifier = Modifier
            .fillMaxWidth()
            .then(if (fillHeight) Modifier.fillMaxHeight() else Modifier)
            .padding(horizontal = horizontalPadding, vertical = 4.dp)
            .clip(RoundedCornerShape(6.dp))
            .combinedClickable(
                onClick = onPlay,
                role = androidx.compose.ui.semantics.Role.Button,
                onLongClickLabel = if (expanded) "Less about this episode" else "More about this episode",
                onLongClick = if (hasMore || overflowed || expanded) ({ expanded = !expanded }) else null,
            ),
        shape = RoundedCornerShape(6.dp),
    ) {
      Column(Modifier.padding(8.dp)) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier
                    .width(140.dp)
                    .aspectRatio(16f / 9f)
                    .clip(RoundedCornerShape(4.dp))
                    .background(Color(0xFF222742)),
                contentAlignment = Alignment.Center,
            ) {
                if (!mark.still.isNullOrBlank()) {
                    AsyncImage(
                        model = mark.still,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                } else {
                    Icon(
                        Icons.Default.PlayArrow, null,
                        Modifier.size(28.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                EpisodeProgressOverlay(mark)
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                if (upNext != null) {
                    Text(
                        if (upNext.resumeSeconds != null) "CONTINUE WATCHING" else "UP NEXT",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 0.8.sp,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    Spacer(Modifier.height(2.dp))
                }
                Text(
                    info.title(meta, episode.title ?: "Untitled"),
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                val metaLine = info.metaLine(epNum, meta, episodeDurationSecs(episode.info)?.toDouble())
                if (metaLine.isNotEmpty()) {
                    Spacer(Modifier.height(2.dp))
                    Text(metaLine, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            // Tap-target on the right edge of the row, separate from
            // the play-row click. Tapping toggles download (queue /
            // delete) — same UX as the movie detail's third button
            // but compressed into an icon.
            IconButton(onClick = onPlayOnTv, modifier = Modifier.size(40.dp)) {
                com.khouch.phone.remote.PlayOnTvIcon(Modifier.size(22.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            IconButton(
                onClick = onDownloadToggle,
                modifier = Modifier.size(48.dp),
            ) {
                val icon = when (downloadStatus) {
                    com.khouch.core.data.downloads.DownloadEntry.Status.COMPLETED -> Icons.Default.DownloadDone
                    com.khouch.core.data.downloads.DownloadEntry.Status.PREPARING,
                    com.khouch.core.data.downloads.DownloadEntry.Status.RUNNING,
                    com.khouch.core.data.downloads.DownloadEntry.Status.PENDING -> Icons.Default.Downloading
                    com.khouch.core.data.downloads.DownloadEntry.Status.FAILED -> Icons.Default.ErrorOutline
                    else -> Icons.Default.Download
                }
                val tint = when (downloadStatus) {
                    com.khouch.core.data.downloads.DownloadEntry.Status.COMPLETED,
                    com.khouch.core.data.downloads.DownloadEntry.Status.PREPARING,
                    com.khouch.core.data.downloads.DownloadEntry.Status.RUNNING,
                    com.khouch.core.data.downloads.DownloadEntry.Status.PENDING -> MaterialTheme.colorScheme.primary
                    com.khouch.core.data.downloads.DownloadEntry.Status.FAILED -> MaterialTheme.colorScheme.error
                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                }
                val dlDesc = when (downloadStatus) {
                    com.khouch.core.data.downloads.DownloadEntry.Status.COMPLETED -> "Downloaded"
                    com.khouch.core.data.downloads.DownloadEntry.Status.PREPARING,
                    com.khouch.core.data.downloads.DownloadEntry.Status.RUNNING,
                    com.khouch.core.data.downloads.DownloadEntry.Status.PENDING -> "Downloading"
                    com.khouch.core.data.downloads.DownloadEntry.Status.FAILED -> "Download failed, retry"
                    else -> "Download"
                }
                Icon(icon, dlDesc, tint = tint, modifier = Modifier.size(24.dp))
            }
        }
        com.khouch.phone.ui.common.EpisodeSynopsis(
            synopsis = synopsis,
            meta = meta,
            expanded = expanded,
            hasMore = hasMore,
            onOverflow = { overflowed = it },
            onToggle = { expanded = !expanded },
            modifier = Modifier.padding(start = 4.dp, top = 8.dp, bottom = 2.dp),
        )
      }
    }
}

/**
 * The page's primary action: a full-width Play/Resume for the up-next episode.
 * While the episode list loads it is a disabled "Loading…" of the same size;
 * when the list failed or is empty, the "unavailable" message with Retry
 * takes its place (never a dead button).
 */
@Composable
private fun PrimaryPlayButton(primary: PrimaryPlay, height: androidx.compose.ui.unit.Dp, onPlay: (NextUp) -> Unit, onRetry: () -> Unit) {
    when (primary) {
        PrimaryPlay.Unavailable -> Row(
            Modifier.fillMaxWidth().heightIn(min = height),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                "Episodes aren't available right now.",
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(8.dp))
            OutlinedButton(onClick = onRetry, modifier = Modifier.heightIn(min = 48.dp)) {
                Text("Retry", fontSize = 15.sp)
            }
        }
        else -> {
            val ready = primary as? PrimaryPlay.Ready
            Button(
                onClick = { ready?.let { onPlay(it.next) } },
                enabled = ready != null,
                modifier = Modifier.fillMaxWidth().height(height),
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary),
            ) {
                if (ready != null) {
                    Icon(Icons.Default.PlayArrow, null, Modifier.size(26.dp))
                    Spacer(Modifier.width(6.dp))
                }
                Text(
                    ready?.label ?: "Loading…",
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}
