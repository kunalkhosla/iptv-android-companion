package com.khouch.phone.ui.player

import com.khouch.fonts.display
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.VideoLibrary
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.khouch.core.series.PanelEpisode
import com.khouch.core.series.PlayerEpisodes
import com.khouch.core.series.seasonLabel

/** Player top-row buttons for a series: Episodes (opens the sheet) and Next episode. */
@Composable
fun SeriesPlayerButtons(hasEpisodes: Boolean, hasNext: Boolean, onEpisodes: () -> Unit, onNext: () -> Unit) {
    if (hasEpisodes) {
        IconButton(onClick = onEpisodes, modifier = Modifier.size(48.dp)) {
            Icon(Icons.Filled.VideoLibrary, contentDescription = "Episodes", tint = Color.White)
        }
    }
    if (hasNext) {
        IconButton(onClick = onNext, modifier = Modifier.size(48.dp)) {
            Icon(Icons.Filled.SkipNext, contentDescription = "Next episode", tint = Color.White)
        }
    }
}

/**
 * Episodes sheet: season chips, then the season's episodes (still, E# /
 * runtime / rating, title, progress). Tapping one plays it (resuming a
 * half-watched one); the playing episode is marked and just closes the sheet.
 */
@Composable
fun EpisodesSheet(
    episodes: List<PanelEpisode>,
    playingId: Long,
    onPick: (PanelEpisode) -> Unit,
    onDismiss: () -> Unit,
) {
    val seasons = PlayerEpisodes.seasons(episodes)
    var season by remember(episodes.isEmpty()) { mutableStateOf(PlayerEpisodes.openingSeason(episodes, playingId)) }
    val rows = season?.let { PlayerEpisodes.inSeason(episodes, it) }.orEmpty()
    val listState = rememberLazyListState()
    LaunchedEffect(season) {
        val i = rows.indexOfFirst { it.id == playingId }
        listState.scrollToItem(if (i >= 0) i else 0)
    }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        KeepImmersive()
        Column(Modifier.fillMaxWidth().padding(bottom = 16.dp)) {
            Text(
                "Episodes",
                style = MaterialTheme.typography.titleLarge.display(),
                modifier = Modifier.padding(horizontal = 16.dp),
            )
            if (seasons.size > 1) {
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(seasons) { s ->
                        FilterChip(selected = s == season, onClick = { season = s }, label = { Text(seasonLabel(s)) })
                    }
                }
            } else {
                season?.let {
                    Text(
                        seasonLabel(it),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    )
                }
            }
            if (episodes.isEmpty()) {
                Box(Modifier.fillMaxWidth().height(120.dp), contentAlignment = Alignment.Center) {
                    androidx.compose.material3.CircularProgressIndicator()
                }
            }
            LazyColumn(state = listState, modifier = Modifier.heightIn(max = 520.dp)) {
                items(rows, key = { it.id }) { e ->
                    SheetEpisodeRow(e, playing = e.id == playingId, onClick = { onPick(e) })
                }
            }
        }
    }
}

@Composable
private fun SheetEpisodeRow(e: PanelEpisode, playing: Boolean, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .background(if (playing) MaterialTheme.colorScheme.surfaceVariant else Color.Transparent)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .width(128.dp)
                .height(72.dp)
                .clip(RoundedCornerShape(6.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant),
        ) {
            if (!e.still.isNullOrBlank()) {
                AsyncImage(model = e.still, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            } else {
                Text("E${e.num}", fontWeight = FontWeight.Bold, modifier = Modifier.align(Alignment.Center))
            }
            if (e.watched && !playing) {
                Box(
                    Modifier.align(Alignment.TopEnd).padding(4.dp).size(18.dp).clip(CircleShape)
                        .background(MaterialTheme.colorScheme.primary),
                    contentAlignment = Alignment.Center,
                ) {
                    Text("✓", color = MaterialTheme.colorScheme.onPrimary, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                }
            } else if (e.progress != null) {
                val f = e.progress ?: 0f
                Box(Modifier.align(Alignment.BottomStart).fillMaxWidth().height(3.dp).background(Color(0x66FFFFFF))) {
                    Box(Modifier.fillMaxWidth(f.coerceIn(0f, 1f)).height(3.dp).background(MaterialTheme.colorScheme.primary))
                }
            }
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                e.meta,
                style = MaterialTheme.typography.bodySmall,
                color = if (playing) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                e.title,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.SemiBold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (playing) {
                Text("Now playing", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
            }
        }
    }
}
