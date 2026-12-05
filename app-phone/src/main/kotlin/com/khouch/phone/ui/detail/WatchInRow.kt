package com.khouch.phone.ui.detail

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.khouch.core.variants.TitleVariant
import com.khouch.core.variants.VariantChoiceMemory
import com.khouch.core.variants.VariantLabels
import com.khouch.core.variants.VariantsResponse

/**
 * "Watch in": the title's language / quality copies (GET /api/variants).
 * The chip of the copy this page shows is selected; picking another one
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
    // Phone: just the chips.
    heading: Boolean = true,
) {
    if (!VariantLabels.showPicker(variants)) return
    val list = VariantLabels.pickerOrder(variants!!.variants)
    val state = rememberLazyListState()
    // Keep the selected copy in view (it may sit past the screen edge), with
    // the chip before it peeking in so the row reads as scrollable.
    LaunchedEffect(currentId, list.size) {
        val i = list.indexOfFirst { it.id == currentId }
        if (i > 1) runCatching { state.scrollToItem(i - 1) }
    }
    Column(modifier) {
        if (heading) Text(
            "Watch in",
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(bottom = 4.dp),
        )
        LazyRow(
            state = state,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            contentPadding = PaddingValues(end = 8.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            items(list, key = { it.id }) { v ->
                val selected = v.id == currentId
                val guessed = v.langName.isNullOrBlank()
                FilterChip(
                    selected = selected,
                    onClick = {
                        if (!selected) {
                            VariantChoiceMemory.remember(mode, list, v.id)
                            onSwitch(v)
                        }
                    },
                    label = {
                        Text(
                            VariantLabels.chip(v),
                            fontSize = 13.sp,
                            fontStyle = if (guessed) FontStyle.Italic else FontStyle.Normal,
                            maxLines = 1,
                        )
                    },
                    colors = FilterChipDefaults.filterChipColors(
                        labelColor = if (guessed || v.lowQuality) MaterialTheme.colorScheme.onSurfaceVariant
                        else MaterialTheme.colorScheme.onSurface,
                    ),
                )
            }
        }
    }
}
