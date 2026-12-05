package com.khouch.tv.ui.detail

import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Card
import androidx.tv.material3.CardDefaults
import androidx.tv.material3.Text
import com.khouch.tv.ui.common.KhouchCardBorder
import com.khouch.tv.ui.theme.KhouchColors
import com.khouch.tv.variants.TitleVariant
import com.khouch.tv.variants.VariantChoiceMemory
import com.khouch.tv.variants.VariantLabels
import com.khouch.tv.variants.VariantsResponse

/**
 * The copy a "Watch in" switch just opened: its page puts focus back on that
 * chip (not on Play), so the user stays where they were in the row.
 */
internal object WatchInFocus {
    @Volatile var pendingId: Long? = null

    /** Read ONCE when a detail page opens (remember it): true if a switch opened it. Clears the flag. */
    fun consume(id: Long): Boolean = (pendingId == id).also { pendingId = null }
}

/** How long a switched-to page waits for its chip row before Play takes focus. */
internal const val WATCH_IN_FOCUS_WAIT_MS = 3_000L

/**
 * "Watch in": the title's language / quality copies (GET /api/variants).
 * The chip of the copy this page shows is highlighted; picking another one
 * remembers it for the session and opens that copy ([onSwitch]). Hidden
 * when there is no choice (one copy, kids, older server).
 */
@Composable
fun WatchInRow(
    mode: String,
    currentId: Long,
    variants: VariantsResponse?,
    onSwitch: (TitleVariant) -> Unit,
    modifier: Modifier = Modifier,
    // Page opened by a switch: focus the current chip once it is composed,
    // then report it via [onEntryFocused].
    focusOnEntry: Boolean = false,
    onEntryFocused: () -> Unit = {},
) {
    if (!VariantLabels.showPicker(variants)) return
    val list = VariantLabels.pickerOrder(variants!!.variants)
    val state = rememberLazyListState()
    val currentFocus = remember { FocusRequester() }
    LaunchedEffect(currentId, list.size) {
        val i = list.indexOfFirst { it.id == currentId }
        if (i > 1) runCatching { state.scrollToItem(i - 1) }
        if (focusOnEntry) {
            // The chip composes a frame after the scroll.
            repeat(5) {
                withFrameNanos { }
                if (runCatching { currentFocus.requestFocus() }.isSuccess) {
                    onEntryFocused()
                    return@LaunchedEffect
                }
            }
        }
    }
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(
            "Watch in",
            color = KhouchColors.FgDim,
            fontSize = 14.sp,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(end = 12.dp),
        )
        LazyRow(
            state = state,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            // Room for the focused chip's scale-up.
            contentPadding = PaddingValues(horizontal = 4.dp, vertical = 4.dp),
            modifier = Modifier.focusGroup(),
        ) {
            itemsIndexed(list, key = { _, v -> v.id }) { i, v ->
                var m: Modifier = Modifier
                if (v.id == currentId) m = m.focusRequester(currentFocus)
                // LEFT stops at the row's first chip (like the edge buttons).
                if (i == 0) m = m.focusProperties { left = FocusRequester.Cancel }
                if (i == list.lastIndex) m = m.focusProperties { right = FocusRequester.Cancel }
                VariantChip(v, selected = v.id == currentId, modifier = m) {
                    if (v.id != currentId) {
                        VariantChoiceMemory.remember(mode, list, v.id)
                        WatchInFocus.pendingId = v.id
                        onSwitch(v)
                    }
                }
            }
        }
    }
}

@Composable
private fun VariantChip(v: TitleVariant, selected: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val muted = v.langName.isNullOrBlank() || v.lowQuality
    Card(
        onClick = onClick,
        colors = com.khouch.tv.ui.common.chipColors(selected, idleContent = if (muted) KhouchColors.FgDim else KhouchColors.Fg),
        border = com.khouch.tv.ui.common.KhouchChipBorder(),
        modifier = modifier,
    ) {
        Text(
            (if (selected) "✓  " else "") + VariantLabels.chip(v),
            fontSize = 14.sp,
            fontStyle = if (v.langName.isNullOrBlank()) FontStyle.Italic else FontStyle.Normal,
            maxLines = 1,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
        )
    }
}
