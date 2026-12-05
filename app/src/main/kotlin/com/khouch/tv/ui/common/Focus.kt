package com.khouch.tv.ui.common

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.foundation.focusGroup
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.layout.layout
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Border
import androidx.tv.material3.CardDefaults
import androidx.tv.material3.Glow
import com.khouch.tv.ui.theme.KhouchColors

// App-wide focus language:
// - Poster / landscape tiles: CardDefaults.scale (draw-phase graphicsLayer, no re-layout)
//   + a hairline ring + a faint glow (KhouchColors.Ring / Glow).
// - Buttons, chips, menu rows: focus = a solid fill (KhouchColors.Focus), no ring.
//   Idle controls are translucent glass; a selected (current) choice is accent text on a
//   slightly stronger glass.
// No idle outlines on focusables (dialogs and player pills keep a hairline edge).

private val RING_WIDTH = 1.5.dp
private val DEFAULT_CORNER = 8.dp

// Hoisted Border / Glow / scale objects: allocated once, not per recompose (~36 tiles on a
// Home first paint).
private val RING_STROKE = BorderStroke(RING_WIDTH, KhouchColors.Ring)
private fun ringOf(corner: Dp) = Border(border = RING_STROKE, shape = RoundedCornerShape(corner))
private val RING_6 = ringOf(6.dp)
private val RING_8 = ringOf(8.dp)
private val RING_10 = ringOf(10.dp)
private val RING_12 = ringOf(12.dp)
private val RINGS = HashMap<Dp, Border>()
private fun ring(corner: Dp): Border = when (corner) {
    6.dp -> RING_6
    8.dp -> RING_8
    10.dp -> RING_10
    12.dp -> RING_12
    else -> RINGS.getOrPut(corner) { ringOf(corner) }
}
private val TILE_GLOW = CardDefaults.glow(focusedGlow = Glow(elevationColor = KhouchColors.Glow, elevation = 8.dp))

private val TILE_SCALE = CardDefaults.scale(focusedScale = 1.08f)

/** Focus scale for poster/landscape tiles (Netflix-style pop). Draw-phase only. */
@Composable
fun KhouchCardScale(focused: Float = 1.08f) =
    if (focused == 1.08f) TILE_SCALE else CardDefaults.scale(focusedScale = focused)

/** Tiles: a hairline ring when focused. */
@Composable
fun KhouchCardBorder(corner: Dp = DEFAULT_CORNER) = CardDefaults.border(focusedBorder = ring(corner))

/** Chips / menu rows / tabs: focus is the fill, never a ring. */
@Composable
fun KhouchChipBorder() = CardDefaults.border(focusedBorder = Border.None)

/** Soft glow under a focused tile (pairs with [KhouchCardBorder] + [KhouchCardScale]). */
@Composable
fun KhouchCardGlow() = TILE_GLOW

/**
 * Chip / tab / menu-row colours. Idle = glass (or [idle]); [selected] = accent text on a
 * stronger glass; focused = the solid cream fill, ochre when the chip is also the
 * selected one (so toggling the chip under the cursor visibly changes it).
 */
@Composable
fun chipColors(selected: Boolean = false, idle: Color = KhouchColors.Glass, idleContent: Color = KhouchColors.Fg) =
    CardDefaults.colors(
        containerColor = if (selected) KhouchColors.Selected else idle,
        contentColor = if (selected) KhouchColors.AccentInk else idleContent,
        focusedContainerColor = if (selected) KhouchColors.FocusSelected else KhouchColors.Focus,
        focusedContentColor = KhouchColors.OnFocus,
    )

// For non-Card surfaces (Box + clickable, etc): the same hairline ring, no scale.
fun Modifier.focusBorder(corner: Dp = DEFAULT_CORNER): Modifier = composed {
    var focused by remember { mutableStateOf(false) }
    this
        .onFocusChanged { focused = it.isFocused }
        .then(if (focused) Modifier.border(RING_STROKE, RoundedCornerShape(corner)) else Modifier)
}

/** Primary action buttons (Play/Resume/Watch): glass with accent text idle, the solid focus fill when focused. */
@Composable
fun primaryButtonColors() = androidx.tv.material3.ButtonDefaults.colors(
    containerColor = KhouchColors.Selected,
    contentColor = KhouchColors.AccentInk,
    focusedContainerColor = KhouchColors.Focus,
    focusedContentColor = KhouchColors.OnFocus,
)

@Composable
fun primaryButtonBorder() = androidx.tv.material3.ButtonDefaults.border()

/** Secondary buttons next to the primary (More Info, thumbs, My List): glass idle, focus fill. */
@Composable
fun secondaryButtonColors(
    containerColor: Color = KhouchColors.Glass,
    contentColor: Color = KhouchColors.Fg,
) = androidx.tv.material3.ButtonDefaults.colors(
    containerColor = containerColor,
    contentColor = contentColor,
    focusedContainerColor = KhouchColors.Focus,
    focusedContentColor = KhouchColors.OnFocus,
)

/**
 * A horizontal row (rail, chip strip, button row) as a focus group that LEFT / RIGHT
 * can't leave. Without it RIGHT on the row's last item jumps to whatever focusable sits
 * further right anywhere on screen (a nav tab, the profile chip, another section's button).
 */
fun Modifier.trapHorizontalFocus(): Modifier = this
    .focusProperties {
        exit = { if (it == FocusDirection.Left || it == FocusDirection.Right) FocusRequester.Cancel else FocusRequester.Default }
    }
    .focusGroup()

/**
 * Lets a horizontally scrolling row inside a padded parent span [amount] further on both
 * sides (to the screen edges), so tiles scroll off the screen edge instead of being cut at
 * the parent's padding. Pair with contentPadding = [amount] to keep the first tile aligned.
 */
fun Modifier.bleedHorizontal(amount: Dp): Modifier = layout { measurable, constraints ->
    val px = amount.roundToPx()
    val wide = if (constraints.hasBoundedWidth) {
        constraints.copy(minWidth = constraints.minWidth + 2 * px, maxWidth = constraints.maxWidth + 2 * px)
    } else constraints
    val placeable = measurable.measure(wide)
    val width = (placeable.width - 2 * px).coerceIn(constraints.minWidth, constraints.maxWidth)
    layout(width, placeable.height) { placeable.place(-px, 0) }
}
