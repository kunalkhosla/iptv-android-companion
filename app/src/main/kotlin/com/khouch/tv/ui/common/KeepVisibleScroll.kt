package com.khouch.tv.ui.common

import androidx.compose.animation.core.AnimationSpec
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.runtime.Stable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Bring-into-view for TV screens whose top must not be pivoted away.
 *
 * All values are px along the scroll axis; offset is the focused child's
 * leading edge relative to the viewport's leading edge.
 * - Child fully inside the viewport minus the margins → 0 (no scroll).
 * - Child above that band → scroll up so its top sits [topMargin] below the
 *   viewport top (room for a rail header and the focus scale overflow).
 * - Child below it → scroll down so its bottom sits [bottomMargin] above
 *   the viewport bottom (room for the focus scale, a draw-time transform
 *   the scroll container would otherwise clip).
 * - Child taller than the band → align its top with the top margin.
 *
 * Compose re-evaluates this on every frame of the scroll animation and
 * stops once it returns 0, so each target above is a fixed point: the
 * scroll converges onto the margin and stays there. Near a scroll end the
 * margin may be unreachable; Compose then cancels the animation because
 * the scroll isn't consumed.
 *
 * Why: on Android TV devices (FEATURE_LEANBACK) Compose's default
 * BringIntoViewSpec pivots every focused child to ~30% of the viewport
 * even when it's already on screen. That scrolled the detail hero's top
 * (poster, title / logo) off screen as soon as Play took focus, and pushed
 * the Home hero under the nav. The google_apis emulator image has no
 * LEANBACK, so it never pivots there.
 */
@OptIn(ExperimentalFoundationApi::class)
class KeepVisibleBringIntoViewSpec(
    private val fallback: BringIntoViewSpec,
    private val topMargin: Float = 0f,
    private val bottomMargin: Float = 0f,
) : BringIntoViewSpec {

    @Suppress("DEPRECATION")
    override val scrollAnimationSpec: AnimationSpec<Float>
        get() = fallback.scrollAnimationSpec

    override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float =
        keepVisibleScrollDistance(offset, size, containerSize, topMargin, bottomMargin)
}

/** The pure rule behind [KeepVisibleBringIntoViewSpec] (see its KDoc). */
fun keepVisibleScrollDistance(
    offset: Float,
    size: Float,
    containerSize: Float,
    topMargin: Float,
    bottomMargin: Float,
): Float {
    val top = topMargin.coerceAtLeast(0f)
    val bottom = bottomMargin.coerceAtLeast(0f)
    val band = containerSize - top - bottom
    return when {
        size > band -> offset - top
        offset < top -> offset - top
        offset + size > containerSize - bottom -> offset + size - (containerSize - bottom)
        else -> 0f
    }
}

/**
 * Wraps ONE scroll container: [container] is composed with
 * [KeepVisibleBringIntoViewSpec] (the scroll modifier reads it at the
 * container's own position), and whatever the container passes to
 * `restore` gets the original spec back, so nested rails (cast, More Like
 * This, episodes, Home rails) keep their normal TV pivot behaviour.
 */
/** Default margins: room for a rail header + focus-scale overflow above. */
val KeepVisibleTopMargin: Dp = 48.dp

/** Default bottom margin: the focused card's scale isn't clipped. */
val KeepVisibleBottomMargin: Dp = 32.dp

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun KeepVisibleScroll(
    topMargin: Dp = KeepVisibleTopMargin,
    bottomMargin: Dp = KeepVisibleBottomMargin,
    container: @Composable (restore: @Composable (@Composable () -> Unit) -> Unit) -> Unit,
) {
    val parent = LocalBringIntoViewSpec.current
    val density = LocalDensity.current
    val topPx = with(density) { topMargin.toPx() }
    val bottomPx = with(density) { bottomMargin.toPx() }
    val keep = remember(parent, topPx, bottomPx) { KeepVisibleBringIntoViewSpec(parent, topPx, bottomPx) }
    val restore: @Composable (@Composable () -> Unit) -> Unit = { inner ->
        CompositionLocalProvider(LocalBringIntoViewSpec provides parent) { inner() }
    }
    CompositionLocalProvider(LocalBringIntoViewSpec provides keep) {
        container(restore)
    }
}

/**
 * Vertical span (top, bottom) of the rect a hero at the top of a
 * keep-visible list should request, in the hero's own px coordinates.
 *
 * The spec puts a requested rect's top [topMarginPx] below the viewport
 * top. The hero is the first item, so asking for the hero itself targets a
 * scroll position above the list start: unreachable, and the scroll ends
 * abruptly (Compose cancels it). Asking for the hero minus its top
 * [topMarginPx] instead makes the target exactly "hero top at the viewport
 * top", i.e. the list start, so the scroll lands cleanly.
 */
fun heroRevealSpan(heroHeight: Float, topMarginPx: Float): Pair<Float, Float> =
    topMarginPx.coerceIn(0f, (heroHeight - 1f).coerceAtLeast(0f)) to heroHeight

/** Brings a top-of-list hero fully into view (see [heroRevealSpan]). */
@OptIn(ExperimentalFoundationApi::class)
@Stable
class HeroReveal internal constructor(
    internal val requester: BringIntoViewRequester,
    private val topMarginPx: Float,
) {
    internal var size: IntSize = IntSize.Zero

    suspend fun reveal() {
        if (size.height <= 0) return requester.bringIntoView()
        val (top, bottom) = heroRevealSpan(size.height.toFloat(), topMarginPx)
        requester.bringIntoView(Rect(0f, top, size.width.toFloat(), bottom))
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun rememberHeroReveal(topMargin: Dp = KeepVisibleTopMargin): HeroReveal {
    val px = with(LocalDensity.current) { topMargin.toPx() }
    return remember(px) { HeroReveal(BringIntoViewRequester(), px) }
}

/** Attach to the hero container that [HeroReveal.reveal] should show. */
@OptIn(ExperimentalFoundationApi::class)
fun Modifier.heroReveal(reveal: HeroReveal): Modifier =
    bringIntoViewRequester(reveal.requester).onSizeChanged { reveal.size = it }
