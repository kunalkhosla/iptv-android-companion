package com.khouch.phone.ui.detail

import com.khouch.fonts.display
import com.khouch.core.util.HeroArt
import com.khouch.core.util.TitleLogoLogic
import com.khouch.phone.ui.common.isWide
import com.khouch.phone.ui.common.TitleLogo
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.DownloadDone
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Downloading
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
import androidx.lifecycle.repeatOnLifecycle
import coil3.compose.AsyncImage
import com.khouch.core.data.model.PosterResponse
import com.khouch.core.data.model.ProgressEntry
import com.khouch.core.data.model.SimilarRail
import com.khouch.core.data.model.Stream
import com.khouch.core.data.repo.KhouchRepository
import com.khouch.phone.ui.common.CertBadge
import com.khouch.phone.ui.common.FeedbackThumbsRow
import com.khouch.phone.ui.common.formatPos
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.koin.androidx.compose.koinViewModel
import org.koin.core.parameter.parametersOf

class MovieDetailViewModel(
    private val repo: KhouchRepository,
    private val downloads: com.khouch.core.data.downloads.DownloadsRepo,
    private val movieId: Int,
) : ViewModel() {
    private val _poster = MutableStateFlow<PosterResponse?>(null)
    val poster = _poster.asStateFlow()
    // The poster fetch finished (success or failure): the hero picks its
    // layout once, then (no reflow when the art arrives).
    private val _posterDone = MutableStateFlow(false)
    val posterDone = _posterDone.asStateFlow()

    val userState = repo.userState
    val downloadItems = downloads.items

    val stream: Stream? get() = repo.lookupStream("movie", movieId.toLong())
    fun progressNow(): ProgressEntry? = repo.progressFor("movie", movieId.toLong())

    private val _favOn = MutableStateFlow(repo.isFavorite("movie", movieId.toLong()))
    val favOn = _favOn.asStateFlow()
    private val _myListOn = MutableStateFlow(repo.isInMyList("movie", movieId.toLong()))
    val myListOn = _myListOn.asStateFlow()
    private val _feedback = MutableStateFlow(repo.feedbackFor("movie", movieId.toLong()))
    val feedback = _feedback.asStateFlow()
    // "More Like This" rails. Server builds the full rail list
    // (ordered, filtered, capped). Empty until load() resolves; the
    // section composable hides itself when this is empty.
    private val _similar = MutableStateFlow<List<SimilarRail>>(emptyList())
    val similar = _similar.asStateFlow()
    // "Watch in" copies of this title; null until loaded / older server.
    private val _variants = MutableStateFlow<com.khouch.core.variants.VariantsResponse?>(null)
    val variants = _variants.asStateFlow()

    fun downloadEntry(): com.khouch.core.data.downloads.DownloadEntry? =
        downloads.entryFor("movie", movieId)

    /**
     * Queue a download for this movie and return the message to show. The
     * server prepares a 720p MP4 first (DownloadsRepo polls it), then
     * DownloadManager fetches it. Works without the catalog entry: the index
     * holds one copy per TMDB title, so a language/quality copy opened from
     * "Watch in", a rail or search has no `stream` (that used to make the tap
     * a silent no-op).
     */
    /** Returns a message to show now, or null when the server's answer will be announced. */
    fun enqueueDownload(fallbackName: String): String? {
        val s = stream
        val p = _poster.value
        val name = s?.name?.takeIf { it.isNotBlank() }
            ?: fallbackName.takeIf { it.isNotBlank() }
            ?: p?.tmdbTitle?.takeIf { it.isNotBlank() }
            ?: "Movie $movieId"
        val before = downloads.entryFor("movie", movieId)?.status
        return try {
            downloads.enqueue(
                mode = "movie",
                id = movieId,
                name = name,
                ext = "mp4",
                poster = p?.poster ?: s?.icon,
                year = s?.year ?: p?.year,
            )
            com.khouch.core.data.downloads.enqueueToast(name, before)
        } catch (t: Throwable) {
            android.util.Log.w("KhouchDownloads", "movie_$movieId enqueue failed", t)
            "Couldn't queue the download: ${com.khouch.core.util.friendlyError(t)}"
        }
    }

    fun deleteDownload() = downloads.delete("movie", movieId)

    // Save to Disk (owner only): a copy on the home server, not this phone.
    val disk = DiskSaveController(repo, viewModelScope, "movie")

    fun displayName(fallbackName: String): String =
        stream?.name?.takeIf { it.isNotBlank() }
            ?: fallbackName.takeIf { it.isNotBlank() }
            ?: _poster.value?.tmdbTitle?.takeIf { it.isNotBlank() }
            ?: "Movie $movieId"

    fun saveToDisk(fallbackName: String, onMessage: (String) -> Unit) {
        val year = stream?.year ?: _poster.value?.year
        disk.queue(com.khouch.core.disk.SaveToDisk.movieRequest(movieId.toLong(), displayName(fallbackName), year), onMessage)
    }

    fun load() {
        // Lazily, off the main load: a slow/absent endpoint never delays the page.
        viewModelScope.launch {
            runCatching { repo.variants("movie", movieId.toLong()) }.onSuccess { _variants.value = it }
        }
        viewModelScope.launch {
            // Make sure the mode index is loaded so lookupStream returns
            // a non-null Stream (rails screen only fetches /api/home).
            if (repo.lookupStream("movie", movieId.toLong()) == null) {
                runCatching { repo.loadIndex("movie") }
            }
            if (userState.value.progress.isEmpty()) {
                runCatching { repo.bootstrap() }
            }
            runCatching { repo.poster("movie", movieId) }.onSuccess { _poster.value = it }
            _posterDone.value = true
            _favOn.value = repo.isFavorite("movie", movieId.toLong())
            _myListOn.value = repo.isInMyList("movie", movieId.toLong())
            _feedback.value = repo.feedbackFor("movie", movieId.toLong())
            runCatching { repo.similar("movie", movieId) }
                .onSuccess { _similar.value = it.rails }
        }
    }

    fun toggleFav() = viewModelScope.launch {
        runCatching { _favOn.value = repo.toggleFavorite("movie", movieId.toLong()) }
    }
    fun toggleMyList() = viewModelScope.launch {
        runCatching { _myListOn.value = repo.toggleMyList("movie", movieId.toLong()) }
    }
    fun toggleFeedback(dir: String) = viewModelScope.launch {
        runCatching {
            val turnedOn = repo.toggleFeedback("movie", movieId.toLong(), dir)
            _feedback.value = if (turnedOn) dir else null
        }
    }
}

@Composable
fun MovieDetailScreen(
    movieId: Int,
    fallbackName: String = "",
    onPlay: (ext: String) -> Unit,
    onPerson: (name: String) -> Unit = {},
    onOpenSimilar: (mode: String, id: Int, name: String) -> Unit = { _, _, _ -> },
    // "Part of <collection>": the collection page (titles in release order).
    onOpenCollection: (id: Long, name: String) -> Unit = { _, _ -> },
    // "Watch in": open another language/quality copy in place of this page.
    onSwitchVariant: (id: Int, name: String) -> Unit = { _, _ -> },
    onBack: () -> Unit,
) {
    val vm: MovieDetailViewModel = koinViewModel { parametersOf(movieId) }
    val phoneRemote: com.khouch.phone.remote.PhoneRemote = org.koin.compose.koinInject()
    val poster by vm.poster.collectAsState()
    val posterDone by vm.posterDone.collectAsState()
    val favOn by vm.favOn.collectAsState()
    val myListOn by vm.myListOn.collectAsState()
    val feedback by vm.feedback.collectAsState()
    val userState by vm.userState.collectAsState()
    val similar by vm.similar.collectAsState()
    val variants by vm.variants.collectAsState()
    val stream = vm.stream
    LaunchedEffect(movieId) { vm.load() }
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

    Box(
        Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
    ) {
        val scroll = rememberScrollState()
        val headerInView by remember { derivedStateOf { scroll.value < 48 && !scroll.isScrollInProgress } }
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(scroll),
        ) {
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
                        MetaRow(poster = poster, stream = stream)
                    }
                }
            }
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
                // Cast first: pick a Chromecast before pressing Play.
                com.khouch.phone.cast.CastButton(
                    Modifier.align(Alignment.TopEnd).statusBarsPadding().padding(4.dp),
                )
            }

            // Poster + title block, overlapping the backdrop slightly
            if (!titleInHero) {
                titleBlock(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp)
                        .offset(y = (-40).dp),
                )
            }

            // Phone: Play, the action row, then the plot. Tablet: Watch in, Play
            // and Rate this on the left; the plot and the action tiles on the right.
            com.khouch.phone.ui.common.DetailPanes(
                if (titleInHero) Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp)
                else Modifier.padding(horizontal = 16.dp).offset(y = (-24).dp),
                actions = {
                    val prog = remember(userState, movieId) { vm.progressNow() }
                    // No duration comparison — matches the player's resume
                    // gate (PlayerViewModel.resolve()) and TV's detail screen.
                    val resume = prog != null && prog.p > 5
                    WatchInRow(
                        mode = "movie",
                        currentId = movieId.toLong(),
                        variants = variants,
                        onSwitch = { v -> onSwitchVariant(v.id.toInt(), v.name) },
                        modifier = Modifier.padding(bottom = if (wide) 12.dp else 4.dp),
                        heading = wide,
                    )
                    Button(
                        onClick = { onPlay(stream?.container ?: "mp4") },
                        modifier = Modifier.fillMaxWidth().height(if (wide) 52.dp else 48.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.primary,
                        ),
                    ) {
                        androidx.compose.material3.Icon(Icons.Default.PlayArrow, null, Modifier.size(26.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(
                            if (resume) "Resume at ${formatPos(prog!!.p)}" else "Play",
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                    val remoteTitle = {
                        com.khouch.core.remote.RemoteTitle("movie", movieId.toString(), stream?.container ?: "mp4", title = fallbackName)
                    }
                    if (wide) {
                        Spacer(Modifier.height(8.dp))
                        com.khouch.phone.remote.PlayOnTvButton(title = remoteTitle)
                        Spacer(Modifier.height(8.dp))
                        FeedbackThumbsRow(feedback = feedback, onThumb = { vm.toggleFeedback(it) })
                        Spacer(Modifier.height(12.dp))
                    } else {
                        Spacer(Modifier.height(8.dp))
                        MovieSecondaryActions(
                            vm, movieId, fallbackName, myListOn, favOn, wide = false,
                            feedback = feedback, onPlayOnTv = { phoneRemote.playOnTv(remoteTitle()) },
                        )
                        Spacer(Modifier.height(8.dp))
                    }
                },
                text = {
                    val plot = poster?.plot ?: stream?.plot
                    if (!plot.isNullOrBlank()) DetailPlot(plot, wide)
                    if (wide) {
                        if (!plot.isNullOrBlank()) Spacer(Modifier.height(16.dp))
                        MovieSecondaryActions(vm, movieId, fallbackName, myListOn, favOn, wide = true)
                    }
                    Spacer(Modifier.height(16.dp))
                },
            )
            // TMDB enrichment block — tagline, trailer, director,
            // cast strip, keywords. Sits outside the action-column's
            // 16-dp horizontal padding because it has its own (so
            // the cast LazyRow can bleed into the right margin for
            // a nicer "scroll to see more" affordance).
            var trailerKey by remember { mutableStateOf<String?>(null) }
            trailerKey?.let { DetailTrailer(it, poster?.tmdbTitle) { trailerKey = null } }
            TmdbExtrasSection(
                mode = "movie",
                poster = poster,
                onPerson = onPerson,
                onTrailer = { trailerKey = it },
            )
            poster?.collection?.takeIf { it.url != null && (it.count ?: 0) >= 2 }?.let { c ->
                Spacer(Modifier.height(20.dp))
                PartOfCollectionRow(c) { onOpenCollection(c.id, c.name) }
            }
            if (similar.isNotEmpty()) {
                Spacer(Modifier.height(24.dp))
                MoreLikeThisSection(
                    mode = "movie",
                    rails = similar,
                    onItemClick = onOpenSimilar,
                )
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

/**
 * Watch Later, Favorite and More (Download, owner's Save to Disk) with their
 * dialogs and the running-job lines. Phone: the icon row (also Play on TV and
 * the thumbs); tablet ([wide]): a row of icon tiles.
 */
@Composable
private fun MovieSecondaryActions(
    vm: MovieDetailViewModel,
    movieId: Int,
    fallbackName: String,
    myListOn: Boolean,
    favOn: Boolean,
    wide: Boolean,
    feedback: String? = null,
    onPlayOnTv: () -> Unit = {},
) {
    val primary = MaterialTheme.colorScheme.primary
    val ctx = androidx.compose.ui.platform.LocalContext.current
    var showMore by rememberSaveable { mutableStateOf(false) }

    // Download: the label follows every emission of the shared downloads
    // list so progress text stays honest while the DownloadManager runs.
    val dlItems by vm.downloadItems.collectAsState()
    val dlEntry = remember(dlItems) { vm.downloadEntry() }
    val dlStatus = dlEntry?.status
    var confirmRemove by remember { mutableStateOf(false) }
    // Entry gone or failed meanwhile: nothing left to cancel.
    LaunchedEffect(dlStatus) {
        if (dlStatus == null || dlStatus == com.khouch.core.data.downloads.DownloadEntry.Status.FAILED) confirmRemove = false
    }
    val downloadItem = DetailMenuItem(
        icon = when (dlStatus) {
            com.khouch.core.data.downloads.DownloadEntry.Status.COMPLETED -> Icons.Default.DownloadDone
            com.khouch.core.data.downloads.DownloadEntry.Status.PREPARING,
            com.khouch.core.data.downloads.DownloadEntry.Status.RUNNING,
            com.khouch.core.data.downloads.DownloadEntry.Status.PENDING -> Icons.Default.Downloading
            else -> Icons.Default.Download
        },
        // "720p" suffix on the idle label sets expectations:
        // downloads are server-side 720p transcodes.
        label = com.khouch.core.data.downloads.detailButtonLabel(dlEntry),
        supporting = when (dlStatus) {
            null -> "Saves to this phone"
            com.khouch.core.data.downloads.DownloadEntry.Status.COMPLETED -> "On this phone. Tap to remove"
            com.khouch.core.data.downloads.DownloadEntry.Status.FAILED -> dlEntry?.let { com.khouch.core.data.downloads.downloadRowLabel(it) }
            else -> dlEntry?.let { com.khouch.core.data.downloads.downloadRowLabel(it) }
        },
        color = if (dlStatus == com.khouch.core.data.downloads.DownloadEntry.Status.COMPLETED) primary else Color.Unspecified,
        onClick = {
            if (dlStatus == null || dlStatus == com.khouch.core.data.downloads.DownloadEntry.Status.FAILED) {
                vm.enqueueDownload(fallbackName)?.let { msg ->
                    android.widget.Toast.makeText(ctx, msg, android.widget.Toast.LENGTH_SHORT).show()
                }
            } else {
                // Never cancel/delete on a single (possibly repeated) tap.
                confirmRemove = true
            }
        },
    )
    if (confirmRemove) {
        val done = dlStatus == com.khouch.core.data.downloads.DownloadEntry.Status.COMPLETED
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { confirmRemove = false },
            title = { Text(if (done) "Remove download?" else "Cancel download?") },
            text = {
                Text(
                    if (done) "The saved file will be deleted from this phone."
                    else dlEntry?.let { com.khouch.core.data.downloads.downloadRowLabel(it) }.orEmpty(),
                )
            },
            confirmButton = {
                androidx.compose.material3.TextButton(onClick = {
                    confirmRemove = false
                    vm.deleteDownload()
                    android.widget.Toast.makeText(
                        ctx, if (done) "Download removed" else "Download cancelled",
                        android.widget.Toast.LENGTH_SHORT,
                    ).show()
                }) { Text(if (done) "Remove" else "Cancel download", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                androidx.compose.material3.TextButton(onClick = { confirmRemove = false }) {
                    Text(if (done) "Keep" else "Keep downloading")
                }
            },
        )
    }

    // Save to home server (Disk): owner + adult profile only.
    val canSaveDisk by vm.disk.canSave.collectAsState()
    var confirmDisk by remember { mutableStateOf(false) }
    // Rights gone (profile switch): drop a pending sheet instead of reopening it later.
    LaunchedEffect(canSaveDisk) { if (!canSaveDisk) confirmDisk = false }
    val diskJobs by vm.disk.jobs.collectAsState()
    val diskWindow by vm.disk.window.collectAsState()
    val diskBusy by vm.disk.busy.collectAsState()
    val diskState = remember(diskJobs) { vm.disk.stateFor(movieId.toLong()) }
    if (canSaveDisk) {
        val diskLifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current
        LaunchedEffect(diskLifecycle) {
            diskLifecycle.lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.RESUMED) {
                vm.disk.pollLoop { listOf(movieId.toLong()) }
            }
        }
        if (confirmDisk) {
            MovieDiskConfirmSheet(
                title = vm.displayName(fallbackName),
                onConfirm = {
                    confirmDisk = false
                    val appCtx = ctx.applicationContext
                    vm.saveToDisk(fallbackName) { msg ->
                        android.widget.Toast.makeText(appCtx, msg, android.widget.Toast.LENGTH_LONG).show()
                    }
                },
                onDismiss = { confirmDisk = false },
            )
        }
    }
    val diskItem = if (!canSaveDisk) null else saveToDiskMenuItem(
        state = diskState,
        label = com.khouch.core.disk.SaveToDisk.buttonLabel(diskState),
        busy = diskBusy,
        onClick = {
            if (diskState.blocksRequeue) {
                android.widget.Toast.makeText(
                    ctx, com.khouch.core.disk.SaveToDisk.statusMessage(diskState, diskWindow),
                    android.widget.Toast.LENGTH_LONG,
                ).show()
            } else {
                confirmDisk = true
            }
        },
    )
    if (showMore) DetailMoreSheet(listOfNotNull(downloadItem, diskItem)) { showMore = false }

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
            DetailActionTile(Icons.Default.MoreVert, "More", { showMore = true }, cell)
        }
    } else {
        DetailActionRow(
            myListOn = myListOn, onMyList = { vm.toggleMyList() },
            favOn = favOn, onFav = { vm.toggleFav() },
            onPlayOnTv = onPlayOnTv,
            feedback = feedback, onThumb = { vm.toggleFeedback(it) },
            onMore = { showMore = true },
        )
    }

    // A running or failed job stays visible without opening More.
    dlEntry?.takeIf { it.status != com.khouch.core.data.downloads.DownloadEntry.Status.COMPLETED }?.let { e ->
        val failed = e.status == com.khouch.core.data.downloads.DownloadEntry.Status.FAILED
        DetailJobLine(
            DetailJob(
                "Download: " + com.khouch.core.data.downloads.downloadRowLabel(e),
                progress = e.pct.takeIf { e.status == com.khouch.core.data.downloads.DownloadEntry.Status.PREPARING && it > 0 }
                    ?.let { it / 100f },
                failed = failed,
            ),
            onClick = { showMore = true },
        )
    }
    if (canSaveDisk && (diskState.isActive || diskState is com.khouch.core.disk.DiskState.Failed)) {
        DetailJobLine(
            DetailJob(
                com.khouch.core.disk.SaveToDisk.buttonLabel(diskState),
                progress = (diskState as? com.khouch.core.disk.DiskState.Saving)?.pct?.let { it / 100f },
                failed = diskState is com.khouch.core.disk.DiskState.Failed,
            ),
            onClick = { showMore = true },
        )
    }
}

@Composable
private fun MetaRow(poster: PosterResponse?, stream: Stream?) {
    val year = poster?.year?.takeIf { it.isNotBlank() }
        ?: stream?.year?.take(4)?.takeIf { it.isNotBlank() }
    val rating = poster?.rating ?: stream?.rating?.toDoubleOrNull()
    val runtime = poster?.runtime

    Row(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        year?.let {
            Text(it, fontSize = 14.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        poster?.usCert?.let { CertBadge(it) }
        poster?.let { p -> com.khouch.core.util.SurroundBadge.of(p.audioBadge, p.audioChannels) }?.let { com.khouch.phone.ui.common.SurroundPill(it) }
        runtime?.let {
            val h = it / 60; val m = it % 60
            Text(
                if (h > 0) "${h}h ${m}m" else "${m}m",
                fontSize = 14.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (rating != null) {
            androidx.compose.material3.Icon(
                Icons.Default.Star, null, Modifier.size(16.dp),
                tint = Color(0xFFD4A544),
            )
            Text(
                "%.1f".format(rating),
                fontSize = 14.sp,
                color = Color(0xFFD4A544),
            )
        }
    }
}


// "Part of <collection>": the collection's art + name + size; opens the
// collection page (all its titles, release order).
@Composable
private fun PartOfCollectionRow(c: com.khouch.core.data.model.TmdbCollection, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        color = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(8.dp),
        // Tablet: the same width as the action pane, not the whole screen.
        modifier = Modifier
            .then(if (com.khouch.phone.ui.common.LocalWidthClass.current.isWide) Modifier.widthIn(max = com.khouch.phone.ui.common.detailActionPaneWidth() + 32.dp) else Modifier)
            .fillMaxWidth()
            .padding(horizontal = 16.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            com.khouch.phone.ui.common.PosterImage(
                url = (c.backdrop ?: c.poster).tmdbSize("w780"),
                title = c.name,
                contentDescription = null,
                modifier = Modifier
                    .width(140.dp)
                    .aspectRatio(16f / 9f)
                    .clip(RoundedCornerShape(topStart = 8.dp, bottomStart = 8.dp)),
            )
            Column(Modifier.weight(1f).padding(horizontal = 12.dp, vertical = 8.dp)) {
                Text(
                    "PART OF",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 0.8.sp,
                    color = MaterialTheme.colorScheme.primary,
                )
                Text(
                    c.name,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                c.count?.let {
                    Text(
                        "$it films",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}
