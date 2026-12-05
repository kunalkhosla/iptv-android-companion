package com.khouch.tv.ui.detail

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.tv.material3.Button
import com.khouch.tv.ui.common.HeroArt
import com.khouch.tv.ui.common.KeepVisibleScroll
import com.khouch.tv.ui.common.TV_BACKDROP_SIZE
import com.khouch.tv.ui.common.TV_DETAIL_POSTER_SIZE
import com.khouch.tv.ui.common.TitleLogo
import com.khouch.tv.ui.common.TitleLogoLogic
import com.khouch.tv.ui.common.heroReveal
import com.khouch.tv.ui.common.rememberHeroReveal
import com.khouch.tv.ui.common.tmdbSize
import com.khouch.tv.ui.theme.TvDimens
import androidx.compose.ui.text.font.FontWeight
import androidx.tv.material3.ButtonDefaults
import androidx.tv.material3.Surface
import androidx.tv.material3.SurfaceDefaults
import androidx.tv.material3.Text
import coil3.compose.AsyncImage
import com.khouch.tv.data.model.PosterResponse
import com.khouch.tv.data.model.ProgressEntry
import com.khouch.tv.data.model.Stream
import com.khouch.tv.data.repo.KhouchRepository
import com.khouch.tv.ui.common.FeedbackThumbsRow
import com.khouch.tv.ui.theme.KhouchColors
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.koin.androidx.compose.koinViewModel
import org.koin.core.parameter.parametersOf

class MovieDetailViewModel(
    private val repo: KhouchRepository,
    private val movieId: Int,
) : ViewModel() {
    private val _poster = MutableStateFlow<PosterResponse?>(null)
    val poster = _poster.asStateFlow()
    // The poster fetch finished (success or failure): the hero picks its
    // layout once, then (no reflow when the art arrives).
    private val _posterDone = MutableStateFlow(false)
    val posterDone = _posterDone.asStateFlow()

    // Expose userState as a flow so the detail screen recomposes when
    // progress / favorites / my-list arrive from bootstrap. Using a
    // simple `get()` property bound the read to first composition;
    // when userState hadn't loaded yet, the Resume button stayed
    // labeled "Play" forever.
    val userState = repo.userState

    // The repo's index isn't a flow, so a plain `get()` property
    // bound the title to whatever value `lookupStream` returned at
    // first composition. When the index loaded later, the screen never
    // recomposed — title stayed "Loading…" forever on cold-start
    // navigations from /api/home (which now ships before the index
    // does). Cache the result into a StateFlow that load() populates
    // once the index is ready.
    private val _stream = MutableStateFlow(repo.lookupStream("movie", movieId.toLong()))
    val stream: StateFlow<Stream?> = _stream.asStateFlow()
    val isFav get() = repo.isFavorite("movie", movieId.toLong())
    val inMyList get() = repo.isInMyList("movie", movieId.toLong())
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
    private val _similar = MutableStateFlow<List<com.khouch.tv.data.model.SimilarRail>>(emptyList())
    val similar = _similar.asStateFlow()
    // "Watch in" copies of this title; null until loaded / older server.
    private val _variants = MutableStateFlow<com.khouch.tv.variants.VariantsResponse?>(null)
    val variants = _variants.asStateFlow()

    fun load() {
        // Lazily, off the main load: a slow/absent endpoint never delays the page.
        viewModelScope.launch {
            runCatching { repo.variants("movie", movieId.toLong()) }.onSuccess { _variants.value = it }
        }
        viewModelScope.launch {
            // Cheap single-item fetch (~200 B) instead of the old pattern
            // of pulling the 15 MB index just to seed the title. Falls
            // back to repo.lookupStream first in case the live/movie
            // index is already loaded for other reasons.
            if (_stream.value == null) {
                _stream.value = repo.getItem("movie", movieId.toLong())
            }
            runCatching { repo.poster("movie", movieId) }
                .onSuccess { _poster.value = it }
            _posterDone.value = true
            // Make sure bootstrap has run so userState.progress is
            // populated before we read it. Cheap when already cached.
            if (userState.value.progress.isEmpty()) {
                runCatching { repo.bootstrap() }
            }
            runCatching { repo.similar("movie", movieId) }
                .onSuccess { _similar.value = it.rails }
        }
    }

    fun toggleFav() {
        viewModelScope.launch {
            runCatching { _favOn.value = repo.toggleFavorite("movie", movieId.toLong()) }
        }
    }
    fun toggleMyList() {
        viewModelScope.launch {
            runCatching { _myListOn.value = repo.toggleMyList("movie", movieId.toLong()) }
        }
    }
    fun toggleFeedback(dir: String) {
        viewModelScope.launch {
            runCatching {
                val turnedOn = repo.toggleFeedback("movie", movieId.toLong(), dir)
                _feedback.value = if (turnedOn) dir else null
            }
        }
    }
}

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
fun MovieDetailScreen(
    movieId: Int,
    onPlay: (fromStart: Boolean) -> Unit,
    onPerson: (name: String) -> Unit = {},
    onOpenSimilar: (mode: String, id: Int, name: String) -> Unit = { _, _, _ -> },
    // "Part of <collection>": open the TMDB collection page.
    onOpenCollection: (id: Long, name: String) -> Unit = { _, _ -> },
    // "Watch in": open another language/quality copy in place of this page.
    onSwitchVariant: (id: Int) -> Unit = {},
    onBack: () -> Unit,
) {
    val vm: MovieDetailViewModel = koinViewModel { parametersOf(movieId) }
    val poster by vm.poster.collectAsState()
    val posterDone by vm.posterDone.collectAsState()
    val favOn by vm.favOn.collectAsState()
    val myListOn by vm.myListOn.collectAsState()
    val feedback by vm.feedback.collectAsState()
    // Subscribe to userState so the Resume button reflects the saved
    // position as soon as bootstrap lands (and updates in real time
    // when the user finishes a play session and progress is written
    // through).
    val userState by vm.userState.collectAsState()
    val similar by vm.similar.collectAsState()
    val stream by vm.stream.collectAsState()
    val variants by vm.variants.collectAsState()
    LaunchedEffect(movieId) { vm.load() }

    // Opened by a "Watch in" switch: focus goes back to the chip row, not
    // Play. Captured once; falls back to Play when the row never shows.
    val fromSwitch = remember(movieId) { WatchInFocus.consume(movieId.toLong()) }
    var chipFocusPending by remember(movieId) { mutableStateOf(fromSwitch) }
    // Set once the chip actually took focus: a late `stream` must not move it to Play.
    var chipTookFocus by remember(movieId) { mutableStateOf(false) }
    val playFocus = remember { FocusRequester() }
    LaunchedEffect(stream) {
        // After a "Watch in" switch the chip row takes focus instead.
        if (stream != null && !chipFocusPending && !chipTookFocus) runCatching { playFocus.requestFocus() }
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
        if (stream != null) runCatching { playFocus.requestFocus() }
    }
    // Back button's own FocusRequester — kept so it can still be
    // targeted directly (e.g. initial-focus scenarios), even though
    // Favorite no longer tries to redirect RIGHT to it (see Favorite's
    // focusProperties below for why).
    val backFocus = remember { FocusRequester() }
    val heroReveal = rememberHeroReveal()
    val scope = rememberCoroutineScope()
    // Hero art: a REAL backdrop fills the screen (never the poster blown
    // up). Backdrop + title logo → Netflix style, no poster; otherwise the
    // poster stays next to the title. Until the poster fetch finishes the
    // hero is PENDING (dark, no poster box, text title at the left margin)
    // so it switches layout exactly once.
    val backdropUrl = HeroArt.realBackdrop(poster?.backdrop, poster?.poster, stream?.icon)
    val logoUrl = TitleLogoLogic.pick(poster?.logo)
    val heroLayout = HeroArt.layout(backdropUrl, logoUrl, artResolved = posterDone)
    val netflix = heroLayout == HeroArt.Layout.BACKDROP_LOGO
    val showPoster = heroLayout == HeroArt.Layout.BACKDROP_POSTER || heroLayout == HeroArt.Layout.POSTER_ONLY

    Surface(
        modifier = Modifier.fillMaxSize(),
        colors = SurfaceDefaults.colors(
            containerColor = KhouchColors.Bg,
            contentColor = KhouchColors.Fg,
        ),
    ) {
        Box(modifier = Modifier.fillMaxSize()) {

            // Backdrop fills the entire screen, faded into the bg at
            // bottom so the text content is readable.
            // Muted trailer preview over the backdrop after a focus dwell on the
            // header (title / Watch in / buttons); stops as soon as focus leaves it.
            var headerFocused by remember { mutableStateOf(false) }
            // Play pressed: drop the preview before the player opens its decoder.
            var leaving by remember { mutableStateOf(false) }
            BackdropLayer(
                url = backdropUrl,
                netflix = netflix,
                previewKey = poster?.trailer?.key ?: poster?.trailerKey,
                previewActive = headerFocused && !leaving,
            )

            // Focusing Play (or anything else already on screen) must not
            // scroll the page: TV's default bring-into-view pivots it to
            // ~30% height and cut the hero's top off on the real TV.
            KeepVisibleScroll { restore ->
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(top = 24.dp)
                        // Vertical scroll so D-pad DOWN past the cast row
                        // reveals the More Like This rails. Without this
                        // they're laid out below the viewport with no way
                        // to focus into them.
                        .verticalScroll(rememberScrollState())
                        // Side padding inside the scroll container: its clip is then the
                        // screen, so the cast / More Like This rails (bleedHorizontal) can
                        // scroll to the screen edge instead of being cut at the inset.
                        .padding(horizontal = TvDimens.SafeH),
                ) {
                    restore {
                        Row(
                            verticalAlignment = Alignment.Top,
                            modifier = Modifier
                                .heroReveal(heroReveal)
                                .onFocusChanged { headerFocused = it.hasFocus },
                        ) {
                            if (showPoster) {
                                Box(
                                    modifier = Modifier
                                        .width(160.dp)
                                        .aspectRatio(2f / 3f)
                                        .clip(RoundedCornerShape(8.dp)),
                                ) {
                                    com.khouch.tv.ui.common.PosterImage(
                                        url = (poster?.poster ?: stream?.icon).tmdbSize(TV_DETAIL_POSTER_SIZE),
                                        title = stream?.name.orEmpty(),
                                        modifier = Modifier.fillMaxSize(),
                                    )
                                }
                                Spacer(Modifier.width(36.dp))
                            }

                            // Netflix style: the text block starts at the left
                            // safe margin and stays over the dark side of the
                            // left-to-right scrim.
                            Column(modifier = if (!showPoster) Modifier.widthIn(max = 600.dp) else Modifier.weight(1f)) {
                                // Film's own logo art when TMDB has one (over the
                                // dark backdrop scrim); text while it loads / on failure.
                                val movieTitle = stream?.name ?: "Loading…"
                                var logoShown by remember(logoUrl) { mutableStateOf(false) }
                                TitleLogo(
                                    logoUrl = logoUrl,
                                    title = movieTitle,
                                    // Both keep the whole hero (logo, meta, 3-line
                                    // plot, buttons) on one 1080p screen.
                                    height = if (netflix) 120.dp else 80.dp,
                                    maxWidth = if (netflix) 540.dp else 480.dp,
                                    onLogoShown = { logoShown = it },
                                ) {
                                    Text(
                                        movieTitle,
                                        color = KhouchColors.Fg,
                                        fontSize = 34.sp,
                                        lineHeight = 38.sp,
                                        style = com.khouch.tv.ui.theme.KhouchDisplay,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                Spacer(Modifier.height(8.dp))
                                // What the logo hides from the IPTV name (language /
                                // quality) leads the meta row, only while the logo
                                // shows (the text title already carries it).
                                MetaRow(
                                    poster = poster,
                                    stream = stream,
                                    lead = if (logoShown) TitleLogoLogic.tagCaption(stream?.name, poster?.tmdbTitle) else null,
                                )
                                Spacer(Modifier.height(16.dp))
                                val plot = poster?.plot ?: stream?.plot
                                if (!plot.isNullOrBlank()) {
                                    Text(
                                        plot,
                                        color = KhouchColors.Fg,
                                        fontSize = 16.sp,
                                        lineHeight = 22.sp,
                                        maxLines = 3,
                                        overflow = TextOverflow.Ellipsis,
                                        // Netflix layout: stay over the dark side of the scrim.
                                        modifier = if (netflix) Modifier.widthIn(max = 520.dp) else Modifier,
                                    )
                                }
                                Spacer(Modifier.height(12.dp))
                                WatchInRow(
                                    mode = "movie",
                                    currentId = movieId.toLong(),
                                    variants = variants,
                                    onSwitch = { v -> onSwitchVariant(v.id.toInt()) },
                                    focusOnEntry = chipFocusPending,
                                    onEntryFocused = { chipFocusPending = false; chipTookFocus = true },
                                    modifier = Modifier
                                        .padding(bottom = 8.dp)
                                        .onFocusChanged { if (it.hasFocus) scope.launch { heroReveal.reveal() } },
                                )

                                // focusGroup() gives the D-pad focus search a hard
                                // boundary around this button row — without it,
                                // LEFT from the leftmost button ("Resume"/"Play")
                                // could fall through to an unrelated composable
                                // below (the Cast/Director section), confirmed via
                                // the QA pass. The individual edge buttons below
                                // (Play/Resume, Back) additionally clamp their own
                                // left/right to Cancel — NOT set here at the row
                                // level, which would incorrectly block normal
                                // LEFT/RIGHT movement *between* the buttons too.
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                    verticalArrangement = Arrangement.spacedBy(12.dp),
                                    modifier = Modifier
                                        .focusGroup()
                                        // Coming back UP to the buttons from
                                        // the extras: reveal the whole hero,
                                        // not just the button row.
                                        .onFocusChanged { if (it.hasFocus) scope.launch { heroReveal.reveal() } },
                                ) {
                                    // Read progress derived from the subscribed
                                    // userState so the label updates the moment
                                    // bootstrap lands (or after the user comes
                                    // back from a play session that wrote a
                                    // new progress entry through).
                                    //
                                    // When the server has a saved position we show
                                    // BOTH a "Resume at h:mm:ss" button and a
                                    // smaller "Start over" button so the user can
                                    // pick — auto-resuming silently kept losing
                                    // the user when the position was bogus (panel
                                    // didn't supply a duration so the old
                                    // `p < (d - 10)` check hid the timestamp even
                                    // though the server had it). Threshold lowered
                                    // to 5 s because "just opened it to check
                                    // something" is a real flow.
                                    val prog = remember(userState, movieId) { vm.progressNow() }
                                    val hasResume = prog != null && prog.p > 5
                                    Button(
                                        onClick = { leaving = true; onPlay(!hasResume) },
                                        colors = com.khouch.tv.ui.common.primaryButtonColors(),
                                        border = com.khouch.tv.ui.common.primaryButtonBorder(),
                                        modifier = Modifier
                                            .focusRequester(playFocus)
                                            .focusProperties { left = FocusRequester.Cancel },
                                    ) {
                                        Text(
                                            if (hasResume) "▸ Resume at ${com.khouch.tv.ui.common.formatPlaybackPos(prog!!.p)}" else "▸ Play",
                                            fontSize = 15.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 2.dp),
                                        )
                                    }
                                    if (hasResume) {
                                        Button(
                                            onClick = { leaving = true; onPlay(true) },
                                            colors = com.khouch.tv.ui.common.secondaryButtonColors(),
                                        ) {
                                            Text(
                                                "Start over",
                                                fontSize = 15.sp, modifier = Modifier.padding(horizontal = 12.dp, vertical = 2.dp),
                                            )
                                        }
                                    }
                                    Button(
                                        onClick = { vm.toggleMyList() },
                                        colors = com.khouch.tv.ui.common.secondaryButtonColors(),
                                    ) {
                                        Text(
                                            if (myListOn) "✓ My List" else "+ My List",
                                            fontSize = 15.sp, modifier = Modifier.padding(horizontal = 12.dp, vertical = 2.dp),
                                        )
                                    }
                                    FeedbackThumbsRow(
                                        feedback = feedback,
                                        onThumb = { vm.toggleFeedback(it) },
                                        lastModifier = Modifier.focusProperties { right = FocusRequester.Cancel },
                                    )
                                }
                            }
                        }

                        // Cast + director + tagline + keywords. Used to live
                        // inside the hero row's right column; now full-width
                        // below so the hero stays a fixed short height and
                        // cast cards have room to spread.
                        Spacer(Modifier.height(28.dp))
                        // "Part of <collection>" (2+ titles in the library): opens the collection page.
                        val col = poster?.collection
                        if (col != null && !col.url.isNullOrBlank()) {
                            PartOfCollection(
                                name = col.name,
                                count = col.count,
                                art = col.backdrop ?: col.poster,
                                onClick = { onOpenCollection(col.id, col.name) },
                            )
                            Spacer(Modifier.height(24.dp))
                        }
                        // restore: the rows keep the TV's own horizontal scroll (as on series detail).
                        restore { TmdbExtrasRow(mode = "movie", poster = poster, onPerson = onPerson) }
                        if (similar.isNotEmpty()) {
                            Spacer(Modifier.height(28.dp))
                            restore {
                                MoreLikeThisSection(
                                    mode = "movie",
                                    rails = similar,
                                    onItemClick = onOpenSimilar,
                                )
                            }
                        }
                        // Bottom safe area inside the scroll (not as outer
                        // padding) so the keep-visible bottom margin is
                        // reachable for the last rail.
                        Spacer(Modifier.height(TvDimens.SafeV))
                    }
                }
            }
        }
    }
}

/**
 * Full-screen hero art. [url] is a REAL landscape backdrop or null (then
 * just the dark gradient: the poster is never blown up as the background).
 * [netflix]: no poster on screen, the text block sits on the left, so the
 * scrim darkens left-to-right (plus the bottom, behind the extras) and the
 * right side of the backdrop stays clear.
 */
@Composable
fun BackdropLayer(url: String?, netflix: Boolean, previewKey: String? = null, previewActive: Boolean = false) {
    val sized = url.tmdbSize(TV_BACKDROP_SIZE)
    if (!sized.isNullOrBlank()) {
        AsyncImage(
            model = sized,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize().background(KhouchColors.Bg),
        )
        // Only over a real backdrop: the dark gradient alone would hide it.
        com.khouch.tv.ui.common.TrailerPreview(previewKey, previewActive, Modifier.fillMaxSize())
    }
    val bg = KhouchColors.Bg
    if (netflix) {
        Box(
            Modifier.fillMaxSize().background(
                Brush.horizontalGradient(
                    0f to bg.copy(alpha = 0.95f),
                    0.38f to bg.copy(alpha = 0.78f),
                    0.72f to bg.copy(alpha = 0.25f),
                    0.8f to Color.Transparent,
                ),
            ),
        )
        Box(
            Modifier.fillMaxSize().background(
                Brush.verticalGradient(0f to Color.Transparent, 0.6f to Color.Transparent, 1f to bg),
            ),
        )
    } else {
        // Vertical gradient so text on top is readable regardless of
        // whether the backdrop was light or dark (or absent).
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        listOf(bg.copy(alpha = 0.8f), bg.copy(alpha = 0.67f), bg),
                    )
                ),
        )
    }
}

/**
 * Year · cert chip · runtime · ★ rating · genre, shared by the movie and
 * series detail screens. Series pass showRuntime = false (TMDB's series
 * runtime is a per-episode guess) and their season count in [extra].
 */
@Composable
internal fun MetaRow(
    poster: PosterResponse?,
    stream: Stream?,
    showRuntime: Boolean = true,
    extra: List<String> = emptyList(),
    lead: String? = null,
) {
    val bits = mutableListOf<Pair<String, Color>>()
    lead?.takeIf { it.isNotBlank() }?.let { bits += it to KhouchColors.Fg }
    val year = poster?.year?.takeIf { it.isNotBlank() }
        ?: stream?.year?.take(4)?.takeIf { it.isNotBlank() }
    if (year != null) bits += year to KhouchColors.FgDim
    poster?.usCert?.takeIf { it.isNotBlank() }?.let { bits += it to KhouchColors.Fg }
    if (showRuntime) poster?.runtime?.let { bits += "$it min" to KhouchColors.FgDim }
    val rating = poster?.rating ?: stream?.rating?.toDoubleOrNull()
    if (rating != null) bits += "★ ${"%.1f".format(rating)}" to KhouchColors.Accent2
    poster?.genres?.firstOrNull()?.let { bits += it to KhouchColors.FgDim }
    extra.forEach { bits += it to KhouchColors.FgDim }
    // Surround ("5.1 · E-AC3", "Atmos"), drawn as an outlined accent chip.
    val surround = poster?.let { com.khouch.tv.ui.common.SurroundBadge.detail(it.audioBadge, it.audioChannels, it.audioFormat) }

    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        bits.forEach { (text, color) ->
            if (text == poster?.usCert && poster.usCert != null) {
                // Render the cert as a chip
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(3.dp))
                        .background(KhouchColors.Bg3)
                        .padding(horizontal = 10.dp, vertical = 3.dp),
                ) {
                    Text(text, color = color, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                }
            } else {
                Text(text, color = color, fontSize = 15.sp)
            }
        }
        if (surround != null) {
            Box(
                modifier = Modifier
                    .border(1.dp, KhouchColors.Accent, RoundedCornerShape(3.dp))
                    .padding(horizontal = 10.dp, vertical = 3.dp),
            ) {
                Text(surround, color = KhouchColors.Accent, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false)
            }
        }
    }
}

/** "Part of <collection>" card on movie detail (OK opens the collection page). */
@Composable
private fun PartOfCollection(name: String, count: Int?, art: String?, onClick: () -> Unit) {
    androidx.tv.material3.Card(
        onClick = onClick,
        colors = androidx.tv.material3.CardDefaults.colors(
            containerColor = KhouchColors.Bg2,
            contentColor = KhouchColors.Fg,
            focusedContainerColor = KhouchColors.Bg3,
            focusedContentColor = KhouchColors.Fg,
        ),
        border = com.khouch.tv.ui.common.KhouchCardBorder(corner = 10.dp),
        glow = com.khouch.tv.ui.common.KhouchCardGlow(),
        scale = androidx.tv.material3.CardDefaults.scale(focusedScale = 1.03f),
        modifier = Modifier.widthIn(max = 560.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(10.dp)) {
            Box(
                Modifier
                    .width(128.dp)
                    .aspectRatio(16f / 9f)
                    .clip(RoundedCornerShape(6.dp)),
            ) {
                com.khouch.tv.ui.common.PosterImage(url = art.tmdbSize("w300"), title = name, modifier = Modifier.fillMaxSize())
            }
            Spacer(Modifier.width(16.dp))
            Column(Modifier.padding(end = 12.dp)) {
                Text("PART OF", color = KhouchColors.FgDim, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                Text(name, fontSize = 18.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (count != null && count > 1) {
                    Text("$count titles  \u203A", color = KhouchColors.FgDim, fontSize = 14.sp)
                }
            }
        }
    }
}
