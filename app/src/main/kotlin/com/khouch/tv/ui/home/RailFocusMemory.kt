package com.khouch.tv.ui.home

import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import com.khouch.tv.data.model.HomeItem
import com.khouch.tv.data.model.HomeRail

/** Stable rail identity for focus memory (server category, else the title). */
internal fun HomeRail.memoKey(): String = categoryId ?: title

/** Stable tile identity for focus memory (same key the rail's LazyRow uses). */
internal fun HomeItem.tileKey(): String = "${srcMode}:${id}"

/** Position-independent key per rail (see [occurrenceKeys]); also the LazyColumn item key. */
internal fun List<HomeRail>.rowKeys(): List<String> = occurrenceKeys(map { it.memoKey() })

/** (row key, tile keys) per rail, the shape [resolveRailRestore] takes. */
internal fun List<HomeRail>.restoreRows(): List<Pair<String, List<String>>> =
    rowKeys().zip(this) { k, r -> k to r.items.map { it.tileKey() } }

/**
 * Focus memory for a rail screen. A detail / player push takes the whole Main entry out of
 * composition; NavHost saves its rememberSaveable state (LazyListState scroll included) and
 * hands it back on BACK, so this survives the round trip while a tab change, a Movies <->
 * Series switch (keyed by mode) or a profile switch (Main is popped) starts clean.
 *
 * [memo] is the tile last focused in a rail; null means the hero (or nothing) had focus, in
 * which case coming back lands on the hero at the top as before.
 */
@Stable
internal class RailFocusMemory(initial: RailFocusMemo? = null) {
    var memo by mutableStateOf(initial)

    fun onTileFocused(rowKey: String, tileKey: String, idx: Int) {
        memo = RailFocusMemo(rowKey, tileKey, idx)
    }

    fun onHeroFocused() {
        memo = null
    }

    companion object {
        val Saver: Saver<RailFocusMemory, List<Any>> = Saver(
            save = { m -> m.memo?.let { listOf(it.rowKey, it.tileKey, it.tileIndex) } ?: emptyList() },
            restore = { l ->
                RailFocusMemory(
                    if (l.size == 3) RailFocusMemo(l[0] as String, l[1] as String, l[2] as Int) else null,
                )
            },
        )
    }
}

@Composable
internal fun rememberRailFocusMemory(key: Any?): RailFocusMemory =
    rememberSaveable(key, saver = RailFocusMemory.Saver) { RailFocusMemory() }

/**
 * Backstop for a data refresh while the user is on the screen (e.g. Continue Watching
 * appearing after the player): if the list had focus when its rows changed and has lost it
 * a couple of frames later (the focused row was disposed), run [refocus]. Never fires when
 * focus was elsewhere (nav bar, chips dialog), so it can't steal it.
 */
@Composable
internal fun RefocusIfDropped(rowKeys: List<String>, listHasFocus: Boolean, refocus: suspend () -> Unit) {
    val hadFocus = remember(rowKeys) { listHasFocus }
    val hasFocusNow by rememberUpdatedState(listHasFocus)
    val currentRefocus by rememberUpdatedState(refocus)
    LaunchedEffect(rowKeys) {
        if (!hadFocus) return@LaunchedEffect
        withFrameNanos {}
        withFrameNanos {}
        if (!hasFocusNow) currentRefocus()
    }
}

/**
 * Restore helper: the rail [key] fully on screen with the least scroll (only when the screen
 * edge actually cuts it; KeepVisibleScroll does the fine margin on focus). The saved
 * LazyColumn position is index based and rows above it (language tiles, Live now) can come
 * and go, so it may come back a row off and leave the rail half under the screen edge.
 * Off screen: [index].
 */
internal suspend fun LazyListState.revealRow(key: Any, index: Int) {
    val info = layoutInfo.visibleItemsInfo.firstOrNull { it.key == key }
    if (info == null) { runCatching { scrollToItem(index) }; return }
    val d = revealDelta(info.offset, info.offset + info.size, layoutInfo.viewportStartOffset, layoutInfo.viewportEndOffset)
    if (d != 0) runCatching { scrollBy(d.toFloat()) }
}
