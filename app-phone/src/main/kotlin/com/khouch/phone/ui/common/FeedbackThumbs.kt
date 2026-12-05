package com.khouch.phone.ui.common

import android.provider.Settings
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.keyframes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import com.khouch.fonts.R as FontsR

/**
 * The Khouch thumb (`:fonts` drawable/khouch_thumb*): an [outline] when idle; when [selected], the
 * silhouette in [fill] with the cuff seam in [detail]. [down] rotates it 180 degrees.
 */
@Composable
fun ThumbGlyph(
    down: Boolean,
    selected: Boolean,
    outline: Color,
    fill: Color,
    detail: Color,
    contentDescription: String?,
    modifier: Modifier = Modifier,
) {
    Box(modifier.size(24.dp).rotate(if (down) 180f else 0f)) {
        if (selected) {
            Icon(painterResource(FontsR.drawable.khouch_thumb_filled), contentDescription, Modifier.matchParentSize(), tint = fill)
            Icon(painterResource(FontsR.drawable.khouch_thumb_detail), null, Modifier.matchParentSize(), tint = detail)
        } else {
            Icon(painterResource(FontsR.drawable.khouch_thumb), contentDescription, Modifier.matchParentSize(), tint = outline)
        }
    }
}

/** Pop on select: scale 1 -> 1.15 -> 1 over ~180 ms; nothing when animations are off. */
suspend fun Animatable<Float, AnimationVector1D>.thumbPop(animationsOn: Boolean) {
    if (!animationsOn) return
    snapTo(1f)
    animateTo(1f, keyframes { durationMillis = 180; 1.15f at 90 using FastOutSlowInEasing })
}

/** False when the system animator duration scale is 0 (Remove animations). */
@Composable
fun rememberAnimationsOn(): Boolean {
    val cr = LocalContext.current.contentResolver
    return remember(cr) { Settings.Global.getFloat(cr, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) != 0f }
}

@Composable
private fun ThumbIconButton(which: String, feedback: String?, onThumb: (String) -> Unit) {
    val selected = feedback == which
    val scale = remember { Animatable(1f) }
    val scope = rememberCoroutineScope()
    val animationsOn = rememberAnimationsOn()
    IconButton(onClick = {
        if (!selected) scope.launch { scale.thumbPop(animationsOn) }
        onThumb(which)
    }) {
        ThumbGlyph(
            down = which == "down",
            selected = selected,
            outline = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.7f),
            fill = MaterialTheme.colorScheme.primary,
            detail = MaterialTheme.colorScheme.background,
            contentDescription = if (which == "up") "More like this" else "Not for me",
            modifier = Modifier.graphicsLayer { scaleX = scale.value; scaleY = scale.value },
        )
    }
}

/**
 * Taste-feedback thumbs shared by the movie and series detail screens.
 * [feedback] is "up" / "down" / null (server's mutually-exclusive
 * per-id store — see KhouchRepository.feedbackFor).
 */
@Composable
fun FeedbackThumbsRow(feedback: String?, onThumb: (String) -> Unit, modifier: Modifier = Modifier) {
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(0.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            "Rate this",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.55f),
        )
        ThumbIconButton("up", feedback, onThumb)
        ThumbIconButton("down", feedback, onThumb)
    }
}
