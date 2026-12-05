package com.khouch.tv.ui.common

import androidx.compose.foundation.layout.Arrangement
import android.provider.Settings
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.keyframes
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.tv.material3.Icon
import androidx.tv.material3.LocalContentColor
import kotlinx.coroutines.launch
import com.khouch.fonts.R as FontsR
import androidx.compose.foundation.layout.Column
import androidx.compose.ui.Alignment
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Button
import androidx.tv.material3.ButtonDefaults
import androidx.tv.material3.Text
import com.khouch.tv.ui.theme.KhouchColors

/**
 * Taste-feedback thumbs shared by the movie and series detail screens.
 * [feedback] is "up" / "down" / null (server's mutually-exclusive
 * per-id store — see KhouchRepository.feedbackFor). Deliberately a
 * separate Row below the main action-button focusGroup() rather than
 * appended to it — that row already carries documented D-pad focus
 * fragility at 5 buttons (see the "CENTER exits the screen" comment
 * on the Favorite button), so a second short row keeps this additive
 * without touching that boundary.
 */
/** Label shown under a thumb button: "Liked" / "Not for me" only when that rating is selected. */
fun thumbLabel(feedback: String?, which: String): String? = when {
    feedback != which -> null
    which == "up" -> "Liked"
    which == "down" -> "Not for me"
    else -> null
}

/**
 * The Khouch thumb (`:fonts` drawable/khouch_thumb*): an outline when idle; when [selected], the
 * silhouette in [fill] with the cuff seam in [detail]. [down] rotates it 180 degrees.
 */
@Composable
fun ThumbGlyph(
    down: Boolean,
    selected: Boolean,
    fill: Color,
    detail: Color,
    modifier: Modifier = Modifier,
    outline: Color = LocalContentColor.current,
    size: Dp = 20.dp,
) {
    Box(modifier.size(size).rotate(if (down) 180f else 0f)) {
        if (selected) {
            Icon(painterResource(FontsR.drawable.khouch_thumb_filled), null, Modifier.matchParentSize(), tint = fill)
            Icon(painterResource(FontsR.drawable.khouch_thumb_detail), null, Modifier.matchParentSize(), tint = detail)
        } else {
            Icon(painterResource(FontsR.drawable.khouch_thumb), null, Modifier.matchParentSize(), tint = outline)
        }
    }
}

/** Pop on select: scale 1 -> 1.15 -> 1 over ~180 ms; instant when animations are off. */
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
private fun ThumbButton(
    which: String,
    feedback: String?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val selected = feedback == which
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val scale = remember { Animatable(1f) }
    val scope = rememberCoroutineScope()
    val animationsOn = rememberAnimationsOn()
    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = modifier) {
        Button(
            onClick = {
                if (!selected) scope.launch { scale.thumbPop(animationsOn) }
                onClick()
            },
            interactionSource = interaction,
            colors = ButtonDefaults.colors(
                containerColor = if (selected) KhouchColors.Selected else KhouchColors.Glass,
                contentColor = KhouchColors.Fg,
                focusedContainerColor = if (selected) KhouchColors.FocusSelected else KhouchColors.Focus,
                focusedContentColor = KhouchColors.OnFocus,
            ),
        ) {
            // Selected: ochre silhouette with a charcoal seam; under focus the ochre fill moves to
            // the button, so the glyph inverts to OnFocus with the seam in the fill colour.
            ThumbGlyph(
                down = which == "down",
                selected = selected,
                fill = if (focused) KhouchColors.OnFocus else KhouchColors.Accent,
                detail = if (focused) KhouchColors.FocusSelected else KhouchColors.Bg,
                modifier = Modifier
                    .padding(horizontal = 4.dp)
                    .graphicsLayer { scaleX = scale.value; scaleY = scale.value }
                    .semantics { contentDescription = if (which == "up") "More like this" else "Not for me" },
            )
        }
        thumbLabel(feedback, which)?.let {
            Text(it, color = KhouchColors.AccentInk, fontSize = 12.sp, modifier = Modifier.padding(top = 2.dp))
        }
    }
}

@Composable
fun FeedbackThumbsRow(feedback: String?, onThumb: (String) -> Unit, lastModifier: Modifier = Modifier) {
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.Top) {
        ThumbButton("up", feedback, { onThumb("up") })
        ThumbButton("down", feedback, { onThumb("down") }, lastModifier)
    }
}
