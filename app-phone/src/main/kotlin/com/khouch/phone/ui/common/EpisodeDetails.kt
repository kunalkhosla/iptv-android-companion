package com.khouch.phone.ui.common

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.khouch.core.data.model.EpisodeMeta
import com.khouch.core.series.EpisodeInfoLogic

/**
 * Below an episode row's still/title: the synopsis (3 lines; all of it when
 * [expanded]) and, expanded, the air date, guest stars and director/writers
 * from GET /api/episodes.
 */
@Composable
fun EpisodeSynopsis(
    synopsis: String?,
    meta: EpisodeMeta?,
    expanded: Boolean,
    /** Details beyond the synopsis exist (EpisodeInfoLogic.hasMore). */
    hasMore: Boolean,
    /** Reports whether the collapsed synopsis is cut off (so it can expand). */
    onOverflow: (Boolean) -> Unit,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val guests = if (expanded) EpisodeInfoLogic.guests(meta) else ""
    val crew = if (expanded) EpisodeInfoLogic.crew(meta) else ""
    val air = if (expanded) EpisodeInfoLogic.airDate(meta) else null
    var overflowed by remember(synopsis) { mutableStateOf(false) }
    val canExpand = hasMore || overflowed || expanded
    if (synopsis.isNullOrBlank() && guests.isEmpty() && crew.isEmpty() && air == null && !canExpand) return
    Column(modifier) {
        Row(verticalAlignment = Alignment.Top) {
            Text(
                synopsis.orEmpty(),
                fontSize = 14.sp,
                lineHeight = 19.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = if (expanded) Int.MAX_VALUE else 3,
                overflow = TextOverflow.Ellipsis,
                onTextLayout = { r ->
                    // Always report while collapsed: the row's copy of the flag
                    // must follow a synopsis that changed (panel -> server plot).
                    if (!expanded) {
                        overflowed = r.hasVisualOverflow
                        onOverflow(r.hasVisualOverflow)
                    }
                },
                modifier = Modifier.weight(1f),
            )
            if (canExpand) EpisodeExpandButton(expanded, onToggle)
        }
        if (expanded) {
            for (line in listOfNotNull(air?.let { "Aired $it" }, guests.takeIf { it.isNotEmpty() }?.let { "Guest stars: $it" }, crew.takeIf { it.isNotEmpty() })) {
                Spacer(Modifier.height(4.dp))
                Text(line, fontSize = 13.sp, lineHeight = 18.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

/** Chevron that opens / closes the row's details. */
@Composable
fun EpisodeExpandButton(expanded: Boolean, onToggle: () -> Unit) {
    IconButton(onClick = onToggle, modifier = Modifier.size(40.dp)) {
        Icon(
            if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
            contentDescription = if (expanded) "Less about this episode" else "More about this episode",
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
