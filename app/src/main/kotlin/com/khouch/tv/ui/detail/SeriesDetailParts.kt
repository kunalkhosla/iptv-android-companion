package com.khouch.tv.ui.detail

import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Button
import androidx.tv.material3.ButtonDefaults
import androidx.tv.material3.Card
import androidx.tv.material3.CardDefaults
import androidx.tv.material3.Text
import coil3.compose.AsyncImage
import com.khouch.tv.ui.common.KhouchCardBorder
import com.khouch.tv.ui.common.TitleLogo
import com.khouch.tv.ui.common.TitleLogoLogic
import com.khouch.tv.ui.theme.KhouchColors
import com.khouch.tv.ui.theme.TvDimens
import kotlinx.coroutines.delay

// Building blocks shared by the panel series detail (SeriesDetailScreen)
// and the Save-to-Disk series group (DiskSeriesDetailScreen): backdrop,
// the seasons rail and the episode strip, plus the focus choreography that
// ties the strip to the hero's primary button.

/** One season in the rail. */
data class SeasonUi(val season: Int, val count: Int, val watchedFraction: Float)

/** One episode card. [key] is the episode id as the caller knows it. */
data class EpisodeUi(
    val key: String,
    val num: Int,
    val title: String,
    val meta: String,
    val plot: String?,
    /** "Guest stars: … · Directed by …" for the focused card's caption, or null. */
    val credits: String? = null,
    val still: String?,
    val progress: Float?,
    val watched: Boolean,
    /** Has a saved position to resume from (duration may be unknown). */
    val resumable: Boolean,
)

private val SCRIM_COLOR = KhouchColors.Bg
private val EPISODE_CARD_WIDTH = 164.dp // until the strip is measured
private const val CARDS_PER_VIEW = 4
private val STRIP_START_PAD = 4.dp
private val EPISODE_GAP = 12.dp
private val SEASON_RAIL_WIDTH = 184.dp
private val CARD_SHAPE = RoundedCornerShape(6.dp)
private val RAIL_ITEM_SHAPE = RoundedCornerShape(6.dp)

/**
 * Backdrop in the top-right, faded into the background to the left (behind
 * the title/plot) and to the bottom (behind the seasons/episodes band).
 * [url] must be a REAL landscape backdrop (see HeroArt.realBackdrop): when
 * there is none, [posterUrl] is shown at its own 2:3 shape in the top-right
 * instead of being blown up to fill the backdrop area.
 */
@Composable
fun BoxScope.SeriesBackdrop(
    url: String?,
    posterUrl: String? = null,
    // Muted trailer preview over a real backdrop while [previewActive] (hero focus dwell).
    previewKey: String? = null,
    previewActive: Boolean = false,
) {
    Box(
        modifier = Modifier
            .align(Alignment.TopEnd)
            .fillMaxWidth(0.72f)
            .fillMaxHeight(0.66f),
    ) {
        if (!url.isNullOrBlank()) {
            AsyncImage(
                model = url,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
            com.khouch.tv.ui.common.TrailerPreview(previewKey, previewActive, Modifier.fillMaxSize())
        }
        Box(
            Modifier.fillMaxSize().background(
                Brush.horizontalGradient(
                    0f to SCRIM_COLOR, 0.35f to SCRIM_COLOR.copy(alpha = 0.7f), 1f to Color.Transparent,
                ),
            ),
        )
        Box(
            Modifier.fillMaxSize().background(
                Brush.verticalGradient(
                    0f to Color.Transparent, 0.55f to SCRIM_COLOR.copy(alpha = 0.35f), 1f to SCRIM_COLOR,
                ),
            ),
        )
        // No real backdrop: the poster at its own shape, drawn AFTER the
        // scrims so it isn't darkened.
        if (url.isNullOrBlank() && !posterUrl.isNullOrBlank()) {
            AsyncImage(
                model = posterUrl,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(top = TvDimens.SafeV, end = TvDimens.SafeH)
                    // Stays inside the hero band (~42% of the screen); this
                    // box is 66% tall and also sits behind the episode band.
                    .fillMaxHeight(0.55f)
                    .aspectRatio(2f / 3f)
                    .clip(RoundedCornerShape(8.dp)),
            )
        }
    }
}

/**
 * Big title (or its logo art) + caller's meta line + plot, the text half of
 * the hero. The plot is 2 lines, or 1 once a logo has actually loaded (the
 * logo is taller than the text title and the band height is fixed).
 * [compact]: the band also holds the "Watch in" row, so the logo shrinks
 * and the plot is dropped (otherwise the action buttons get squashed).
 */
@Composable
fun SeriesHeroText(
    title: String,
    plot: String?,
    logo: String? = null,
    caption: String? = null,
    compact: Boolean = false,
    meta: @Composable () -> Unit,
) {
    // Title logo art when TMDB has one (hero sits on the dark scrim); the
    // text title shows while it loads / if it fails.
    val logoUrl = TitleLogoLogic.pick(logo)
    // Layout changes (1-line plot, tag in the meta line) only once the logo
    // has really loaded; a 404 keeps the plain text layout.
    var logoShown by remember(logoUrl) { mutableStateOf(false) }
    TitleLogo(
        logoUrl = logoUrl,
        title = title,
        onLogoShown = { logoShown = it },
        // The hero band is only ~42% of 540dp (~200dp usable) and also
        // holds the action row: 80dp + a 1-line plot fits, more squashes
        // the buttons.
        height = if (compact) 56.dp else 80.dp,
        maxWidth = 560.dp,
    ) {
        Text(
            title,
            color = KhouchColors.Fg,
            fontSize = 44.sp,
            lineHeight = 50.sp,
            style = com.khouch.tv.ui.theme.KhouchDisplay,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.fillMaxWidth(0.7f),
        )
    }
    Spacer(Modifier.height(4.dp))
    // The tag the logo hides (language / quality) leads the meta line; the
    // band has no height to spare for a caption row under the logo.
    val tag = caption?.takeIf { logoShown && it.isNotBlank() }
    if (tag != null) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(tag, color = KhouchColors.Fg, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.width(14.dp))
            meta()
        }
    } else {
        meta()
    }
    if (!plot.isNullOrBlank() && !compact) {
        Spacer(Modifier.height(8.dp))
        Text(
            plot,
            color = KhouchColors.Fg.copy(alpha = 0.88f),
            fontSize = 15.sp,
            lineHeight = 20.sp,
            maxLines = if (logoShown) 1 else 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.fillMaxWidth(0.6f),
        )
    }
}

private fun isKey(e: androidx.compose.ui.input.key.KeyEvent, k: Key) =
    e.type == KeyEventType.KeyDown && e.key == k

/**
 * Focus state of the seasons + episodes band. The hero calls [focusEntry]
 * on DOWN; season changes re-aim the entry card.
 */
@Stable
class EpisodeBandState(val rowState: LazyListState) {
    val entryRequester = FocusRequester()
    var entryIndex by mutableIntStateOf(0)
    internal var focusEntryTick by mutableIntStateOf(0)
    // The band leaves composition when the page scrolls down to cast/rails;
    // its effects restart when it comes back. These remember what was
    // already done so a return trip neither re-steals focus nor re-scrolls.
    internal var handledTick = 0
    internal var aimedFor: Any? = null
    // Measured strip width, kept here so a return trip neither re-sizes the
    // cards nor re-aims the row.
    internal var stripWidthPx by mutableIntStateOf(0)

    /** Moves focus to the entry card (after it is scrolled into view). */
    fun focusEntry() { focusEntryTick++ }
}

@Composable
fun rememberEpisodeBandState(): EpisodeBandState {
    val rowState = androidx.compose.foundation.lazy.rememberLazyListState()
    return remember { EpisodeBandState(rowState) }
}

/** How much of the previous card peeks in when the strip is aimed at card [i]. */
private val PEEK = 56.dp

/**
 * Seasons rail (left) + episode strip (right) + the focused episode's
 * synopsis. Focusing a season previews it after [PREVIEW_DEBOUNCE_MS];
 * RIGHT commits it at once and moves into its episodes. UP from anywhere in
 * the band goes to [upTarget] (the hero's primary button). OK on a card plays
 * it (resuming a saved position). No long-press action: a held OK must never
 * throw away a resume point (Start over lives on the hero).
 * [onEngage] fires when focus first enters the band (the screen then stops
 * auto-switching the season under the user).
 */
@Composable
fun SeasonsAndEpisodes(
    seasons: List<SeasonUi>,
    activeSeason: Int?,
    episodes: List<EpisodeUi>,
    /** TMDB overview of the active season: the caption while no card has focus. */
    seasonOverview: String? = null,
    /** Card the band should land on for this season (resume / up next), or 0. */
    entryIndex: Int,
    state: EpisodeBandState,
    upTarget: FocusRequester,
    onSelectSeason: (Int) -> Unit,
    onEpisodeClick: (EpisodeUi) -> Unit,
    onEngage: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val seasonRequesters = remember(seasons.map { it.season }) { seasons.associate { it.season to FocusRequester() } }
    var pendingSeason by remember { mutableStateOf<Int?>(null) }
    var focusedEpisode by remember { mutableStateOf<String?>(null) }
    var stripHasFocus by remember { mutableStateOf(false) }
    // Offset into the PREVIOUS card so only PEEK of it shows (non-negative
    // offsets only: scrollToItem rejects negative ones on some versions).
    val density = androidx.compose.ui.platform.LocalDensity.current
    // Cards are sized so exactly CARDS_PER_VIEW fit: at the end of a season
    // the row then stops on whole cards instead of a clipped first card.
    val stripWidthPx = state.stripWidthPx
    val cardWidth = with(density) {
        if (stripWidthPx == 0) EPISODE_CARD_WIDTH
        else ((stripWidthPx.toDp() - STRIP_START_PAD - TvDimens.SafeH - EPISODE_GAP * (CARDS_PER_VIEW - 1)) / CARDS_PER_VIEW)
            .coerceAtLeast(120.dp)
    }
    val prevOffsetPx = with(density) { (cardWidth + EPISODE_GAP - PEEK).roundToPx() }

    suspend fun aimAt(i: Int) {
        // Target card fully in view with its predecessor peeking: one scroll,
        // so the focus bring-into-view that follows has nothing left to do.
        if (i <= 0) state.rowState.scrollToItem(0) else state.rowState.scrollToItem(i - 1, prevOffsetPx)
    }

    // Re-aim on season / list change so the entry card is composed (its
    // FocusRequester attached) before anyone targets it. Never while the
    // user is moving through the strip.
    LaunchedEffect(activeSeason, episodes.size, entryIndex, stripWidthPx) {
        val i = entryIndex.coerceIn(0, (episodes.size - 1).coerceAtLeast(0))
        val key = listOf(activeSeason, episodes.size, i, stripWidthPx)
        if (stripHasFocus || state.aimedFor == key) return@LaunchedEffect
        state.aimedFor = key
        state.entryIndex = i
        if (episodes.isNotEmpty()) runCatching { aimAt(i) }
    }
    LaunchedEffect(state.focusEntryTick) {
        if (state.focusEntryTick == state.handledTick || episodes.isEmpty()) return@LaunchedEffect
        state.handledTick = state.focusEntryTick
        runCatching { aimAt(state.entryIndex) }
        // The card may compose a frame or two later (season just switched):
        // retry until its requester is attached and focus actually landed.
        repeat(10) {
            withFrameNanos { }
            if (runCatching { state.entryRequester.requestFocus() }.isSuccess) {
                withFrameNanos { }
                if (stripHasFocus) return@LaunchedEffect
            }
        }
    }
    // Debounced preview of the focused season.
    LaunchedEffect(pendingSeason) {
        val n = pendingSeason ?: return@LaunchedEffect
        delay(PREVIEW_DEBOUNCE_MS)
        if (n != activeSeason) onSelectSeason(n)
    }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .onFocusChanged { if (it.hasFocus) onEngage() },
    ) {
        // ── Seasons rail ─────────────────────────────────────────────
        val activeRequester = activeSeason?.let { seasonRequesters[it] }
        Column(
            modifier = Modifier
                .padding(start = TvDimens.SafeH)
                .width(SEASON_RAIL_WIDTH)
                .fillMaxHeight()
                // Entering the rail from any side lands on the ACTIVE season.
                .focusProperties { enter = { activeRequester ?: FocusRequester.Default } }
                .focusGroup()
                .verticalScroll(rememberScrollState())
                .padding(vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            seasons.forEachIndexed { idx, s ->
                SeasonRailItem(
                    season = s,
                    selected = s.season == activeSeason,
                    modifier = Modifier
                        .focusRequester(seasonRequesters.getValue(s.season))
                        .onFocusChanged { if (it.isFocused) pendingSeason = s.season }
                        .onPreviewKeyEvent { e ->
                            when {
                                isKey(e, Key.DirectionRight) -> {
                                    if (s.season != activeSeason) onSelectSeason(s.season)
                                    pendingSeason = null
                                    state.focusEntry()
                                    true
                                }
                                isKey(e, Key.DirectionUp) && idx == 0 -> {
                                    runCatching { upTarget.requestFocus() }
                                    true
                                }
                                else -> false
                            }
                        },
                    onClick = {
                        if (s.season != activeSeason) onSelectSeason(s.season)
                        pendingSeason = null
                        state.focusEntry()
                    },
                )
            }
        }
        Spacer(Modifier.width(16.dp))
        // ── Episodes ────────────────────────────────────────────────
        Column(
            modifier = Modifier
                .weight(1f)
                .onSizeChanged { state.stripWidthPx = it.width },
        ) {
            if (episodes.isEmpty()) {
                Text(
                    "No episodes in this season.",
                    color = KhouchColors.FgDim,
                    fontSize = 15.sp,
                    modifier = Modifier.padding(top = 12.dp),
                )
            } else {
                LazyRow(
                    state = state.rowState,
                    contentPadding = PaddingValues(start = STRIP_START_PAD, top = 6.dp, bottom = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(EPISODE_GAP),
                    // The row itself stops at the safe area (and clips there),
                    // so no fifth card is drawn past SafeH.
                    modifier = Modifier
                        .padding(end = TvDimens.SafeH)
                        .fillMaxWidth()
                        .onFocusChanged {
                            stripHasFocus = it.hasFocus
                            if (!it.hasFocus) focusedEpisode = null
                        }
                        .focusGroup(),
                ) {
                    itemsIndexed(episodes, key = { _, e -> e.key }) { i, ep ->
                        EpisodeCard(
                            ep = ep,
                            width = cardWidth,
                            onClick = { onEpisodeClick(ep) },
                            modifier = Modifier
                                .then(if (i == state.entryIndex) Modifier.focusRequester(state.entryRequester) else Modifier)
                                .onFocusChanged {
                                    if (it.isFocused) focusedEpisode = ep.key
                                    else if (focusedEpisode == ep.key) focusedEpisode = null
                                }
                                .onPreviewKeyEvent { e ->
                                    when {
                                        isKey(e, Key.DirectionUp) -> {
                                            focusedEpisode = null
                                            runCatching { upTarget.requestFocus() }
                                            true
                                        }
                                        // Leaving the strip to the left lands on the
                                        // ACTIVE season, not the geometrically nearest.
                                        isKey(e, Key.DirectionLeft) && i == 0 -> {
                                            val r = activeRequester
                                            r != null && runCatching { r.requestFocus() }.isSuccess
                                        }
                                        else -> false
                                    }
                                },
                        )
                    }
                }
                val focusedUi = if (stripHasFocus) episodes.firstOrNull { it.key == focusedEpisode } else null
                EpisodeCaption(
                    text = if (focusedUi != null) focusedUi.plot else seasonOverview,
                    credits = focusedUi?.credits,
                )
            }
        }
    }
}

/**
 * The focused card's synopsis (3 lines) and guest stars / director (1 line);
 * with no card focused, the season's overview. Fixed height either way so
 * focus moves never shift the page.
 */
@Composable
private fun EpisodeCaption(text: String?, credits: String?) {
    Column(
        modifier = Modifier
            .padding(start = 4.dp, end = TvDimens.SafeH, top = 2.dp)
            .height(CAPTION_HEIGHT)
            .clipToBounds(),
    ) {
        Text(
            text.orEmpty(),
            color = KhouchColors.FgDim,
            fontSize = 13.sp,
            lineHeight = 18.sp,
            maxLines = 3,
            overflow = TextOverflow.Ellipsis,
        )
        if (!credits.isNullOrBlank()) {
            Text(
                credits,
                color = KhouchColors.FgDim.copy(alpha = 0.8f),
                fontSize = 12.sp,
                lineHeight = 16.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 2.dp),
            )
        }
    }
}

private val CAPTION_HEIGHT = 76.dp

const val PREVIEW_DEBOUNCE_MS = 250L

@Composable
private fun SeasonRailItem(
    season: SeasonUi,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    // Selected = accent bar + bright label; focused = hairline ring + lifted
    // fill. The two never share a look, so "which season am I on" and
    // "where is the cursor" read separately.
    Card(
        onClick = onClick,
        modifier = modifier.fillMaxWidth(),
        shape = CardDefaults.shape(RAIL_ITEM_SHAPE),
        colors = CardDefaults.colors(
            containerColor = if (selected) KhouchColors.Bg2 else Color.Transparent,
            contentColor = KhouchColors.Fg,
            focusedContainerColor = KhouchColors.Bg3,
            focusedContentColor = KhouchColors.Fg,
        ),
        border = KhouchCardBorder(corner = 6.dp),
        scale = CardDefaults.scale(focusedScale = 1f),
    ) {
        Row(modifier = Modifier.height(IntrinsicSize.Min)) {
            Box(
                Modifier
                    .width(4.dp)
                    .fillMaxHeight()
                    .background(if (selected) KhouchColors.Accent else Color.Transparent),
            )
            Column(modifier = Modifier.padding(start = 10.dp, end = 10.dp, top = 7.dp, bottom = 7.dp)) {
                Row(verticalAlignment = Alignment.Bottom) {
                    Text(
                        seasonLabel(season.season),
                        color = if (selected) KhouchColors.Fg else KhouchColors.FgDim,
                        fontSize = 15.sp,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                        maxLines = 1,
                    )
                    Text(
                        " · ${season.count} ep",
                        color = KhouchColors.FgDim,
                        fontSize = 13.sp,
                        maxLines = 1,
                    )
                }
                if (season.watchedFraction > 0f) {
                    Spacer(Modifier.height(5.dp))
                    ProgressLine(season.watchedFraction, KhouchColors.Accent2, Modifier.fillMaxWidth())
                }
            }
        }
    }
}

@Composable
private fun ProgressLine(fraction: Float, color: Color, modifier: Modifier = Modifier) {
    Box(modifier.height(3.dp).clip(RoundedCornerShape(2.dp)).background(KhouchColors.Track)) {
        Box(Modifier.fillMaxWidth(fraction.coerceIn(0f, 1f)).fillMaxHeight().background(color))
    }
}

@Composable
private fun EpisodeCard(
    ep: EpisodeUi,
    onClick: () -> Unit,
    width: androidx.compose.ui.unit.Dp,
    modifier: Modifier = Modifier,
) {
    Card(
        onClick = onClick,
        modifier = modifier.width(width),
        shape = CardDefaults.shape(CARD_SHAPE),
        colors = CardDefaults.colors(
            containerColor = KhouchColors.Bg2,
            contentColor = KhouchColors.Fg,
            focusedContainerColor = KhouchColors.Bg3,
            focusedContentColor = KhouchColors.Fg,
        ),
        // 1.03 keeps the focused card inside the 12dp gutter.
        scale = CardDefaults.scale(focusedScale = 1.03f),
        border = KhouchCardBorder(corner = 6.dp),
        glow = com.khouch.tv.ui.common.KhouchCardGlow(),
    ) {
        Column {
            Box(modifier = Modifier.fillMaxWidth().aspectRatio(16f / 9f).background(KhouchColors.Bg3)) {
                if (!ep.still.isNullOrBlank()) {
                    AsyncImage(
                        model = ep.still,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                } else {
                    Text(
                        "E${ep.num}",
                        color = KhouchColors.FgDim,
                        fontSize = 20.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.align(Alignment.Center),
                    )
                }
                if (ep.watched) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(5.dp)
                            .size(20.dp)
                            .clip(CircleShape)
                            .background(KhouchColors.Accent),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text("✓", color = KhouchColors.Bg, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    }
                } else if (ep.progress != null) {
                    ProgressLine(
                        ep.progress,
                        KhouchColors.Accent,
                        Modifier.align(Alignment.BottomStart).fillMaxWidth(),
                    )
                }
            }
            Column(modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp)) {
                Text(
                    "E${ep.num} · ${ep.title}",
                    fontSize = 13.sp,
                    lineHeight = 17.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    ep.meta,
                    color = KhouchColors.FgDim,
                    fontSize = 11.sp,
                    lineHeight = 15.sp,
                    maxLines = 1,
                )
            }
        }
    }
}
