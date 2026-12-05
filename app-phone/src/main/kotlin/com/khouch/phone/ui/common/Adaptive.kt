package com.khouch.phone.ui.common

import android.app.Activity
import androidx.compose.material3.windowsizeclass.ExperimentalMaterial3WindowSizeClassApi
import androidx.compose.material3.windowsizeclass.WindowHeightSizeClass
import androidx.compose.material3.windowsizeclass.WindowWidthSizeClass
import androidx.compose.material3.windowsizeclass.calculateWindowSizeClass
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.ui.Alignment
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Material 3 window width class. Phones are [Compact] and keep the phone
 * layouts unchanged; tablets (Galaxy Tab S7+: 824 dp portrait = [Medium],
 * 1317 dp landscape = [Expanded]) get the adaptive ones.
 */
enum class WidthClass { Compact, Medium, Expanded }

val WidthClass.isWide: Boolean get() = this != WidthClass.Compact

/** Provided by MainActivity from the activity's window metrics; Compact when absent (previews). */
val LocalWidthClass = staticCompositionLocalOf { WidthClass.Compact }

@OptIn(ExperimentalMaterial3WindowSizeClassApi::class)
@Composable
fun widthClassOf(activity: Activity): WidthClass {
    val size = calculateWindowSizeClass(activity)
    // A phone in landscape is 850-930 dp wide but under 480 dp tall: it keeps
    // the phone layouts. Only a window that is also not short counts as wide.
    if (size.heightSizeClass == WindowHeightSizeClass.Compact) return WidthClass.Compact
    return when (size.widthSizeClass) {
        WindowWidthSizeClass.Expanded -> WidthClass.Expanded
        WindowWidthSizeClass.Medium -> WidthClass.Medium
        else -> WidthClass.Compact
    }
}

/** Longest comfortable line for body text (plot, reviews) on a wide screen. */
val ReadableTextWidth: Dp = 720.dp

/** Single-column forms and lists (settings, sign-in, downloads) on a wide screen. */
val FormMaxWidth: Dp = 640.dp

/**
 * Detail-page header art height on a tablet, from the window height so the
 * title, Play and the actions fit on the first screen: 16:9 capped to 42% of
 * the height in landscape (346 dp on a Tab S7+), 38% in portrait (16:9 wins
 * there: 463 dp at 824 dp wide).
 */
@Composable
fun detailBackdropHeight(): Dp {
    val cfg = LocalConfiguration.current
    val natural = cfg.screenWidthDp * 9f / 16f
    val share = if (cfg.screenWidthDp > cfg.screenHeightDp) 0.42f else 0.38f
    return natural.coerceAtMost(cfg.screenHeightDp * share).toInt().dp
}

/**
 * Width of the detail page's action column on a tablet (and of rows that line
 * up with it): half the window up to 440 dp in two-pane, [FormMaxWidth] below.
 */
@Composable
fun detailActionPaneWidth(): Dp {
    val w = LocalConfiguration.current.screenWidthDp
    return if (w >= DETAIL_TWO_PANE_MIN_DP) ((w - 64) / 2).coerceAtMost(440).dp else FormMaxWidth
}

/** Two panes (actions left, text right) on detail pages once the window is this wide. */
const val DETAIL_TWO_PANE_MIN_DP = 720

/**
 * Detail-page body below the header. Phone: one column, [actions] then [text],
 * exactly as before. Tablet at >= [DETAIL_TWO_PANE_MIN_DP]: actions on the
 * left (at most 440 dp), text on the right capped at [ReadableTextWidth].
 * Narrower tablets: one column capped at [FormMaxWidth].
 */
@Composable
fun DetailPanes(
    modifier: Modifier,
    actions: @Composable ColumnScope.() -> Unit,
    text: @Composable ColumnScope.() -> Unit,
) {
    val wide = LocalWidthClass.current.isWide
    val w = LocalConfiguration.current.screenWidthDp
    when {
        wide && w >= DETAIL_TWO_PANE_MIN_DP -> Row(modifier) {
            Column(Modifier.width(detailActionPaneWidth()), content = actions)
            Spacer(Modifier.width(32.dp))
            // weight() passes a fixed width, so the cap goes on an inner column.
            Box(Modifier.weight(1f)) { Column(Modifier.widthIn(max = ReadableTextWidth), content = text) }
        }
        wide -> Column(modifier.widthIn(max = FormMaxWidth)) { actions(); text() }
        else -> Column(modifier) { actions(); text() }
    }
}

/**
 * Tablet: side padding that centers a full-width list's content in [FormMaxWidth]
 * while the list itself (and its scroll area) stays full width. Phone: 0.
 */
@Composable
fun formSidePadding(): Dp {
    if (!LocalWidthClass.current.isWide) return 0.dp
    return ((LocalConfiguration.current.screenWidthDp - FormMaxWidth.value) / 2f).coerceAtLeast(0f).dp
}

/**
 * Tablet: center this full-width form / list and cap it at [FormMaxWidth].
 * Phone: no-op. Put it after the padding; after a verticalScroll the whole width still scrolls.
 */
@Composable
fun Modifier.formWidth(): Modifier =
    if (LocalWidthClass.current.isWide) {
        this.fillMaxWidth().wrapContentWidth(Alignment.CenterHorizontally).widthIn(max = FormMaxWidth)
    } else this
