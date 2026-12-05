package com.khouch.tv.ui.player

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import coil3.compose.AsyncImage
import com.khouch.tv.ui.detail.seasonLabel
import com.khouch.tv.ui.theme.KhouchColors

/**
 * Series action bar under the scrubber: Episodes / Next episode / Options.
 * Dim pills while the player has the remote; the highlighted pill is white
 * once DOWN hands the remote to the bar.
 */
@Composable
fun BoxScope.PlayerActionBar(
    actions: List<PlayerEpisodes.Action>,
    focused: Boolean,
    selected: Int,
    bottom: Dp,
) {
    Row(
        modifier = Modifier
            .align(Alignment.BottomStart)
            .padding(start = 24.dp, bottom = bottom),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        actions.forEachIndexed { i, a ->
            val hi = focused && i == selected
            val label = when (a) {
                PlayerEpisodes.Action.EPISODES -> "Episodes"
                PlayerEpisodes.Action.NEXT -> "Next episode  ▸"
                PlayerEpisodes.Action.OPTIONS -> "Options"
            }
            Box(
                Modifier
                    .background(if (hi) KhouchColors.Focus else KhouchColors.Scrim.copy(alpha = 0.72f), RoundedCornerShape(50))
                    .then(if (hi) Modifier else Modifier.border(1.dp, Color(0x33FFFFFF), RoundedCornerShape(50)))
                    .padding(horizontal = 20.dp, vertical = 9.dp),
            ) {
                Text(
                    label,
                    color = if (hi) KhouchColors.OnFocus else KhouchColors.Fg,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }
    }
}

/**
 * In-player Episodes panel (right side): season chips on top (LEFT / RIGHT),
 * the season's episodes below (UP / DOWN, OK plays, BACK closes). Keys are
 * handled by PlayerScreen's root handler; this only draws.
 */
@Composable
fun BoxScope.EpisodesPanel(
    episodes: List<PanelEpisode>,
    season: Int,
    highlight: Int,
    playingId: Long,
) {
    val seasons = PlayerEpisodes.seasons(episodes)
    val rows = PlayerEpisodes.inSeason(episodes, season)
    val listState = rememberLazyListState()
    val seasonState = rememberLazyListState()
    LaunchedEffect(season, highlight) {
        // Keep one row of context above the highlighted episode.
        if (rows.isNotEmpty()) listState.animateScrollToItem((highlight - 1).coerceAtLeast(0))
    }
    LaunchedEffect(season) {
        seasons.indexOf(season).takeIf { it >= 0 }?.let { seasonState.animateScrollToItem(it) }
    }
    Column(
        modifier = Modifier
            .align(Alignment.CenterEnd)
            .fillMaxHeight()
            .width(480.dp)
            .background(KhouchColors.Scrim.copy(alpha = 0.95f))
            .padding(start = 24.dp, end = 24.dp, top = 28.dp, bottom = 16.dp),
    ) {
        Text("Episodes", color = KhouchColors.Fg, fontSize = 24.sp, style = com.khouch.tv.ui.theme.KhouchDisplay)
        Spacer(Modifier.height(12.dp))
        if (seasons.size > 1) {
            LazyRow(state = seasonState, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                itemsIndexed(seasons) { _, s ->
                    val on = s == season
                    Box(
                        Modifier
                            .background(if (on) KhouchColors.Selected else KhouchColors.Glass, RoundedCornerShape(50))
                            .padding(horizontal = 14.dp, vertical = 6.dp),
                    ) {
                        Text(
                            seasonLabel(s),
                            color = if (on) KhouchColors.AccentInk else KhouchColors.Fg,
                            fontSize = 15.sp,
                            fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal,
                        )
                    }
                }
            }
            Spacer(Modifier.height(4.dp))
        } else {
            Text(seasonLabel(season), color = KhouchColors.FgDim, fontSize = 15.sp)
        }
        Spacer(Modifier.height(12.dp))
        LazyColumn(state = listState, verticalArrangement = Arrangement.spacedBy(10.dp)) {
            itemsIndexed(rows, key = { _, e -> e.id }) { i, e ->
                EpisodeRow(e, highlighted = i == highlight, playing = e.id == playingId)
            }
        }
    }
}

@Composable
private fun EpisodeRow(e: PanelEpisode, highlighted: Boolean, playing: Boolean) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(if (highlighted) KhouchColors.Bg3 else Color.Transparent, RoundedCornerShape(10.dp))
            .then(if (highlighted) Modifier.border(1.5.dp, KhouchColors.Ring, RoundedCornerShape(10.dp)) else Modifier)
            .padding(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .width(160.dp)
                .height(90.dp)
                .clip(RoundedCornerShape(6.dp))
                .background(KhouchColors.Bg2),
        ) {
            if (!e.still.isNullOrBlank()) {
                AsyncImage(
                    model = e.still,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                Text(
                    "E${e.num}",
                    color = KhouchColors.FgDim,
                    fontSize = 20.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.align(Alignment.Center),
                )
            }
            if (e.watched && !playing) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(5.dp)
                        .size(20.dp)
                        .clip(CircleShape)
                        .background(KhouchColors.Accent),
                    contentAlignment = Alignment.Center,
                ) {
                    Text("✓", color = KhouchColors.OnAccent, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                }
            } else if (e.progress != null) {
                Box(
                    Modifier
                        .align(Alignment.BottomStart)
                        .fillMaxWidth()
                        .height(4.dp)
                        .background(Color(0x66FFFFFF)),
                ) {
                    Box(Modifier.fillMaxWidth(e.progress.coerceIn(0f, 1f)).height(4.dp).background(KhouchColors.Accent))
                }
            }
        }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(
                PlayerEpisodes.caption(e),
                color = if (playing) KhouchColors.Accent else KhouchColors.FgDim,
                fontSize = 13.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(2.dp))
            Text(
                e.title,
                color = KhouchColors.Fg,
                fontSize = 17.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (playing) {
                Spacer(Modifier.height(2.dp))
                Text("Now playing", color = KhouchColors.Accent, fontSize = 13.sp)
            }
        }
    }
}
