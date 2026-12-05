package com.khouch.phone.ui.detail

import com.khouch.fonts.display
import com.khouch.phone.ui.common.formWidth
import com.khouch.core.util.HeroArt
import com.khouch.core.util.TitleLogoLogic
import com.khouch.phone.ui.common.TitleLogo
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import coil3.compose.AsyncImage
import com.khouch.core.data.model.DiskEpisode
import com.khouch.core.data.model.DiskSeriesInfo
import com.khouch.core.data.repo.KhouchRepository
import com.khouch.core.data.model.UserState
import com.khouch.core.series.NextUp
import com.khouch.core.series.diskAsEpisodes
import com.khouch.core.series.diskNextUp
import com.khouch.core.series.episodeDurationSecs
import com.khouch.core.series.nextUpLabel
import com.khouch.core.series.hasResumePoint
import com.khouch.phone.ui.common.EpisodeProgressOverlay
import androidx.lifecycle.repeatOnLifecycle
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.runtime.remember
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.koin.androidx.compose.koinViewModel
import org.koin.core.parameter.parametersOf

// Episode picker for a disk series-group tile (HomeItem.isSeriesGroup) —
// Save-to-Disk episodes grouped under one tile server-side instead of a
// flat per-episode dump. Its own screen rather than reusing
// SeriesDetailScreen: a disk group has no favorites/thumbs/downloads
// (it's already local, already-downloaded content), just a title/
// backdrop/plot and an episode list to play from.
class DiskSeriesDetailViewModel(
    private val repo: KhouchRepository,
    private val seriesId: Long,
) : ViewModel() {
    private val _info = MutableStateFlow<DiskSeriesInfo?>(null)
    val info = _info.asStateFlow()
    private val _error = MutableStateFlow<String?>(null)
    val error = _error.asStateFlow()
    val userState = repo.userState
    // GET /api/episodes/disk: still + progress + watched per episode id.
    private val _episodeMeta = MutableStateFlow<Map<String, com.khouch.core.data.model.EpisodeMeta>>(emptyMap())
    val episodeMeta = _episodeMeta.asStateFlow()
    // Season number -> TMDB season overview (same response).
    private val _seasonOverviews = MutableStateFlow<Map<Int, String>>(emptyMap())
    val seasonOverviews = _seasonOverviews.asStateFlow()
    private var episodesJob: kotlinx.coroutines.Job? = null

    /** Page open and every resume (back from the player). */
    fun refreshEpisodes() {
        if (episodesJob?.isActive == true) return
        episodesJob = viewModelScope.launch {
            runCatching { repo.episodes("disk", seriesId) }
                .onSuccess {
                    _episodeMeta.value = com.khouch.core.series.EpisodeMetaLogic.byId(it)
                    _seasonOverviews.value = com.khouch.core.series.EpisodeInfoLogic.seasonOverviews(it)
                }
        }
    }

    fun episodeMark(ep: DiskEpisode, meta: Map<String, com.khouch.core.data.model.EpisodeMeta>): com.khouch.core.series.EpisodeMark =
        com.khouch.core.series.EpisodeMetaLogic.mark(
            meta = meta[ep.id.toString()],
            local = repo.progressFor("disk", ep.id),
            fallbackDurationSec = ep.durationSecs?.toDouble(),
            fallbackStill = null,
        )

    /**
     * The primary button's target: the last-played episode (recents.disk),
     * resumed when it has a saved position, advanced past when 90%+ played,
     * else that same episode; no history → the first (see [diskNextUp]).
     */
    /** A saved, unfinished position: a row tap resumes it, otherwise plays from the start. */
    fun isResumable(ep: DiskEpisode): Boolean =
        hasResumePoint(repo.progressFor("disk", ep.id), ep.durationSecs?.toDouble())

    fun nextUp(info: DiskSeriesInfo, us: UserState): NextUp? = diskNextUp(
        episodes = diskAsEpisodes(info),
        recentIds = us.recents["disk"].orEmpty(),
        progressOf = { id -> id.trim().toLongOrNull()?.let { repo.progressFor("disk", it) } },
        durationOf = { episodeDurationSecs(it.episode.info) },
    )

    init {
        // userState (recents.disk / progress) feeds the primary button; it is a
        // flow, so it is fetched alongside the episode list.
        if (repo.userState.value.progress.isEmpty() && repo.userState.value.recents.isEmpty()) {
            viewModelScope.launch { runCatching { repo.bootstrap() } }
        }
        viewModelScope.launch {
            runCatching { repo.diskSeriesInfo(seriesId) }
                .onSuccess { _info.value = it }
                .onFailure { _error.value = com.khouch.core.util.friendlyError(it) }
        }
    }
}

@Composable
fun DiskSeriesDetailScreen(
    seriesId: Long,
    // fromStart: open the player ignoring any saved position.
    onPlayEpisode: (episodeId: Long, ext: String, fromStart: Boolean) -> Unit,
    onBack: () -> Unit,
) {
    val phoneRemote: com.khouch.phone.remote.PhoneRemote = org.koin.compose.koinInject()
    val vm: DiskSeriesDetailViewModel = koinViewModel { parametersOf(seriesId) }
    val info by vm.info.collectAsState()
    val error by vm.error.collectAsState()
    val userState by vm.userState.collectAsState()
    val next = remember(info, userState) { info?.let { vm.nextUp(it, userState) } }
    val episodeMeta by vm.episodeMeta.collectAsState()
    val seasonOverviews by vm.seasonOverviews.collectAsState()
    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    androidx.compose.runtime.LaunchedEffect(lifecycleOwner) {
        lifecycleOwner.lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.RESUMED) { vm.refreshEpisodes() }
    }
    BackHandler { onBack() }

    Box(
        Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
    ) {
        when {
            error != null -> Text(
                error!!,
                Modifier.align(Alignment.Center).padding(24.dp),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            info == null -> CircularProgressIndicator(
                Modifier.align(Alignment.Center),
                color = MaterialTheme.colorScheme.primary,
            )
            else -> DiskSeriesContent(
                info!!, next = next, isResumable = vm::isResumable, onPlayEpisode = onPlayEpisode,
                onPlayOnTv = { id, ext, title, fromStart ->
                    // seriesId stays unset: a Disk episode file plays on its own id.
                    phoneRemote.playOnTv(com.khouch.core.remote.RemoteTitle("disk", id.toString(), ext, title = title, fromStart = fromStart))
                },
                markOf = { ep -> remember(ep, episodeMeta, userState) { vm.episodeMark(ep, episodeMeta) } },
                metaOf = { ep -> episodeMeta[ep.id.toString()] },
                seasonOverviews = seasonOverviews,
            )
        }
    }
}

@Composable
private fun DiskSeriesContent(
    info: DiskSeriesInfo,
    next: NextUp?,
    isResumable: (DiskEpisode) -> Boolean,
    onPlayEpisode: (episodeId: Long, ext: String, fromStart: Boolean) -> Unit,
    markOf: @Composable (DiskEpisode) -> com.khouch.core.series.EpisodeMark,
    metaOf: (DiskEpisode) -> com.khouch.core.data.model.EpisodeMeta? = { null },
    seasonOverviews: Map<Int, String> = emptyMap(),
    onPlayOnTv: (Long, String, String, Boolean) -> Unit,
) {
    val playNext: (NextUp) -> Unit = { n ->
        n.ep.id.trim().toLongOrNull()?.let { onPlayEpisode(it, n.ep.episode.container ?: "mp4", n.fromStart) }
    }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
        item("header") {
            Box(Modifier.fillMaxWidth().height(220.dp)) {
                // Only a REAL backdrop fills the header; without one the poster
                // sits at its own shape on the right (never blown up).
                val backdrop = HeroArt.realBackdrop(info.backdrop, info.poster)
                if (backdrop != null) {
                    AsyncImage(
                        model = backdrop,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                } else if (!info.poster.isNullOrBlank()) {
                    AsyncImage(
                        model = info.poster,
                        contentDescription = null,
                        contentScale = ContentScale.Fit,
                        alignment = Alignment.CenterEnd,
                        modifier = Modifier.fillMaxSize().statusBarsPadding().padding(end = 16.dp, top = 8.dp, bottom = 8.dp),
                    )
                }
                Box(
                    Modifier
                        .fillMaxSize()
                        .background(
                            Brush.verticalGradient(
                                listOf(Color.Transparent, Color(0xCC0D1124), Color(0xFF0D1124)),
                            ),
                        ),
                )
                com.khouch.phone.cast.CastButton(
                    Modifier
                        .align(Alignment.TopEnd)
                        .statusBarsPadding()
                        .padding(4.dp),
                )
                Column(
                    Modifier
                        .fillMaxSize()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.Bottom,
                ) {
                    TitleLogo(
                        logoUrl = TitleLogoLogic.pick(info.logo),
                        title = info.name,
                        height = 72.dp,
                        maxWidth = 280.dp,
                        caption = TitleLogoLogic.tagCaption(info.name),
                    ) {
                        Text(
                            info.name,
                            style = MaterialTheme.typography.headlineSmall.display(),
                            color = MaterialTheme.colorScheme.onBackground,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    val meta = listOfNotNull(info.year, info.usCert).joinToString(" · ")
                    if (meta.isNotBlank()) {
                        Spacer(Modifier.height(4.dp))
                        Text(meta, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            // Primary action: Play / Resume the up-next episode.
            if (next != null) {
                Button(
                    onClick = { playNext(next) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 8.dp)
                        .height(48.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary),
                ) {
                    Icon(Icons.Default.PlayArrow, null, Modifier.size(26.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(
                        nextUpLabel(next),
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            } else {
                Text(
                    "No playable episodes.",
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }
            val plot = info.plot
            if (!plot.isNullOrBlank()) {
                Text(
                    plot,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onBackground,
                    maxLines = 4,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }
        }
        for (season in info.seasons) {
            item("season-${season.season}") {
                Text(
                    com.khouch.core.series.seasonLabel(season.season),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onBackground,
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 8.dp),
                )
                seasonOverviews[season.season]?.let { ov ->
                    Text(
                        ov,
                        fontSize = 14.sp,
                        lineHeight = 19.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 4,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 8.dp),
                    )
                }
            }
            items(season.episodes, key = { "ep-${it.id}" }) { ep ->
                val upNext = next?.takeIf { it.ep.id == ep.id.toString() }
                // Tablet: rows centered at the form width.
                Box(Modifier.formWidth()) {
                    EpisodeRow(ep, markOf(ep), metaOf(ep), upNext = upNext, onClick = {
                        if (upNext != null) playNext(upNext) else onPlayEpisode(ep.id, ep.container ?: "mp4", !isResumable(ep))
                    }, onPlayOnTv = {
                        onPlayOnTv(ep.id, ep.container ?: "mp4", ep.title.ifBlank { "Episode ${ep.episodeNum}" }, upNext == null && !isResumable(ep))
                    })
                }
            }
        }
    }
}

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun EpisodeRow(
    ep: DiskEpisode,
    mark: com.khouch.core.series.EpisodeMark,
    meta: com.khouch.core.data.model.EpisodeMeta?,
    upNext: NextUp?,
    onClick: () -> Unit,
    onPlayOnTv: () -> Unit,
) {
    val info = com.khouch.core.series.EpisodeInfoLogic
    val synopsis = info.synopsis(meta, null)
    val hasMore = info.hasMore(meta)
    var expanded by androidx.compose.runtime.saveable.rememberSaveable(ep.id) { androidx.compose.runtime.mutableStateOf(false) }
    var overflowed by remember(ep.id) { androidx.compose.runtime.mutableStateOf(false) }
    Card(
        border = if (upNext != null) BorderStroke(2.dp, MaterialTheme.colorScheme.primary) else null,
        colors = if (upNext != null) CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.12f),
        ) else CardDefaults.cardColors(),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp)
            .clip(androidx.compose.foundation.shape.RoundedCornerShape(12.dp))
            .combinedClickable(
                onClick = onClick,
                role = androidx.compose.ui.semantics.Role.Button,
                onLongClickLabel = if (expanded) "Less about this episode" else "More about this episode",
                onLongClick = if (hasMore || overflowed || expanded) ({ expanded = !expanded }) else null,
            ),
    ) {
      Column(Modifier.fillMaxWidth().padding(12.dp)) {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (!mark.still.isNullOrBlank() || mark.fraction != null || mark.watched) {
                Box(
                    Modifier
                        .width(120.dp)
                        .aspectRatio(16f / 9f)
                        .clip(androidx.compose.foundation.shape.RoundedCornerShape(4.dp))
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
                    }
                    Text(
                        ep.episodeNum.toString(),
                        color = Color.White,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier
                            .align(Alignment.BottomStart)
                            .padding(start = 4.dp, bottom = 6.dp)
                            .background(Color(0x99000000), androidx.compose.foundation.shape.RoundedCornerShape(3.dp))
                            .padding(horizontal = 4.dp),
                    )
                    EpisodeProgressOverlay(mark)
                }
            } else {
                Text(
                    ep.episodeNum.toString().padStart(2, '0'),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.width(28.dp),
                )
            }
            Column(Modifier.weight(1f)) {
                if (upNext != null) {
                    Text(
                        if (upNext.resumeSeconds != null) "CONTINUE WATCHING" else "UP NEXT",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 0.8.sp,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                Text(
                    info.title(meta, ep.title.ifBlank { "Episode ${ep.episodeNum}" }),
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                val badge = !mark.still.isNullOrBlank() || mark.fraction != null || mark.watched
                val metaLine = info.metaLine(if (badge) null else ep.episodeNum, meta, ep.durationSecs?.toDouble())
                if (metaLine.isNotEmpty()) {
                    Text(metaLine, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            androidx.compose.material3.IconButton(onClick = onPlayOnTv) {
                com.khouch.phone.remote.PlayOnTvIcon(Modifier.size(22.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        com.khouch.phone.ui.common.EpisodeSynopsis(
            synopsis = synopsis,
            meta = meta,
            expanded = expanded,
            hasMore = hasMore,
            onOverflow = { overflowed = it },
            onToggle = { expanded = !expanded },
            modifier = Modifier.padding(top = 8.dp),
        )
      }
    }
}
