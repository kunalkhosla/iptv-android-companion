package com.khouch.phone.ui.detail

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.StarBorder
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.animation.core.Animatable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.khouch.phone.ui.common.ThumbGlyph
import com.khouch.phone.ui.common.rememberAnimationsOn
import com.khouch.phone.ui.common.thumbPop
import kotlinx.coroutines.launch

/** One entry of a detail page's "More" sheet. */
data class DetailMenuItem(
    val icon: ImageVector,
    val label: String,
    val onClick: () -> Unit,
    val supporting: String? = null,
    // Unspecified: the sheet's normal text colour.
    val color: Color = Color.Unspecified,
    val enabled: Boolean = true,
    val busy: Boolean = false,
)

/** A download / Disk save that is running (or failed), shown on the page itself. */
data class DetailJob(
    val text: String,
    // 0..1; null = no bar.
    val progress: Float? = null,
    val failed: Boolean = false,
)

/**
 * Phone: the one row of icon-over-label actions under Play. Watch Later,
 * Favorite, Play on TV, thumbs up / down and More.
 */
@Composable
fun DetailActionRow(
    myListOn: Boolean,
    onMyList: () -> Unit,
    favOn: Boolean,
    onFav: () -> Unit,
    // null: nothing to send yet (episode list still loading).
    onPlayOnTv: (() -> Unit)?,
    feedback: String?,
    onThumb: (String) -> Unit,
    // null: the More sheet would be empty.
    onMore: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val on = MaterialTheme.colorScheme.primary
    val off = MaterialTheme.colorScheme.onBackground
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
        RowAction("Watch Later", onMyList, if (myListOn) on else off, state = if (myListOn) "In Watch Later" else null) {
            Icon(if (myListOn) Icons.Default.Check else Icons.Outlined.Add, null, Modifier.size(24.dp))
        }
        RowAction("Favorite", onFav, if (favOn) on else off, state = if (favOn) "Favorited" else null) {
            Icon(if (favOn) Icons.Default.Star else Icons.Outlined.StarBorder, null, Modifier.size(24.dp))
        }
        RowAction("Play on TV", onPlayOnTv, off) {
            com.khouch.phone.remote.PlayOnTvIcon(Modifier.size(24.dp))
        }
        ThumbAction("up", "Like", feedback, onThumb)
        ThumbAction("down", "Dislike", feedback, onThumb)
        RowAction("More", onMore, off) { Icon(Icons.Default.MoreVert, null, Modifier.size(24.dp)) }
    }
}

@Composable
private fun RowScope.ThumbAction(which: String, label: String, feedback: String?, onThumb: (String) -> Unit) {
    val selected = feedback == which
    val scale = remember { Animatable(1f) }
    val scope = rememberCoroutineScope()
    val animationsOn = rememberAnimationsOn()
    val onBg = MaterialTheme.colorScheme.onBackground
    val description = if (which == "up") "More like this" else "Not for me"
    RowAction(
        label,
        onClick = {
            if (!selected) scope.launch { scale.thumbPop(animationsOn) }
            onThumb(which)
        },
        color = if (selected) MaterialTheme.colorScheme.primary else onBg,
        state = if (selected) "Selected" else null,
    ) {
        ThumbGlyph(
            down = which == "down",
            selected = selected,
            outline = onBg,
            fill = MaterialTheme.colorScheme.primary,
            detail = MaterialTheme.colorScheme.background,
            contentDescription = description,
            modifier = Modifier.graphicsLayer { scaleX = scale.value; scaleY = scale.value },
        )
    }
}

@Composable
private fun RowScope.RowAction(
    label: String,
    onClick: (() -> Unit)?,
    color: Color,
    state: String? = null,
    icon: @Composable () -> Unit,
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .weight(1f)
            .clip(RoundedCornerShape(10.dp))
            .clickable(enabled = onClick != null, role = Role.Button) { onClick?.invoke() }
            .semantics(mergeDescendants = true) { if (state != null) stateDescription = state }
            .alpha(if (onClick != null) 1f else 0.38f)
            .heightIn(min = 56.dp)
            .padding(vertical = 6.dp),
    ) {
        androidx.compose.runtime.CompositionLocalProvider(androidx.compose.material3.LocalContentColor provides color) {
            icon()
        }
        Spacer(Modifier.height(4.dp))
        Text(label, fontSize = 11.sp, lineHeight = 14.sp, color = color, textAlign = TextAlign.Center, maxLines = 2)
    }
}

/** The small progress line for a running / failed job; a tap opens More when [onClick] is set. */
@Composable
fun DetailJobLine(job: DetailJob, onClick: (() -> Unit)?, modifier: Modifier = Modifier) {
    val color = if (job.failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
    Column(
        modifier
            .fillMaxWidth()
            .then(if (onClick != null) Modifier.clickable(onClickLabel = "Open More", onClick = onClick).heightIn(min = 48.dp) else Modifier)
            .padding(vertical = 6.dp),
        verticalArrangement = Arrangement.Center,
    ) {
        Text(job.text, fontSize = 13.sp, color = color, maxLines = 2, overflow = TextOverflow.Ellipsis)
        job.progress?.let {
            LinearProgressIndicator(progress = { it }, modifier = Modifier.fillMaxWidth().padding(top = 4.dp))
        }
    }
}

/** The "More" bottom sheet. A tap closes it, then runs the item. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DetailMoreSheet(items: List<DetailMenuItem>, onDismiss: () -> Unit) {
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).navigationBarsPadding().padding(bottom = 12.dp)) {
            items.forEach { item ->
                val color = if (item.color == Color.Unspecified) MaterialTheme.colorScheme.onSurface else item.color
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(enabled = item.enabled, role = Role.Button) { onDismiss(); item.onClick() }
                        .alpha(if (item.enabled) 1f else 0.38f)
                        .heightIn(min = 56.dp)
                        .padding(horizontal = 24.dp, vertical = 8.dp),
                ) {
                    if (item.busy) CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                    else Icon(item.icon, null, Modifier.size(24.dp), tint = color)
                    Spacer(Modifier.width(16.dp))
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.Center) {
                        Text(item.label, fontSize = 16.sp, color = color)
                        item.supporting?.let {
                            Text(it, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        }
    }
}
