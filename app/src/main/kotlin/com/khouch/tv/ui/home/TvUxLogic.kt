package com.khouch.tv.ui.home

import com.khouch.tv.data.model.HeroItem

// Pure UX logic for the TV browse screens (unit-tested).

/** A "Browse by language" tile: [key] is the server filter tag, names are shown big on the tile. */
data class LangTile(val key: String, val nativeName: String, val english: String)

val LANGUAGE_TILES: List<LangTile> = listOf(
    LangTile("hindi", "हिन्दी", "Hindi"),
    LangTile("punjabi", "ਪੰਜਾਬੀ", "Punjabi"),
    LangTile("urdu", "اردو", "Urdu"),
    LangTile("english", "English", "English"),
)

/**
 * Tiles to show: the four base languages, limited to the languages the server offers
 * ([serverKeys], empty/null = no restriction) and, when the profile finished onboarding,
 * to the ones it chose ([onboardedGroups]).
 */
fun languageTiles(
    onboarded: Boolean,
    onboardedGroups: Set<String>,
    serverKeys: Set<String>?,
): List<LangTile> = LANGUAGE_TILES
    .filter { serverKeys.isNullOrEmpty() || it.key in serverKeys }
    .filter { !onboarded || onboardedGroups.isEmpty() || it.key in onboardedGroups }

const val POSTER_TILE_DP = 136
const val KIDS_POSTER_TILE_DP = 176

/** Poster tile width: kids profiles get larger tiles. */
fun posterTileWidthDp(kid: Boolean): Int = if (kid) KIDS_POSTER_TILE_DP else POSTER_TILE_DP

private val CAM_TITLE = Regex(
    """[(\[]\s*(?:hd[\s-]?)?(?:cam|ts|tc|telesync|telecine|cam[\s-]?rip|scr|screener)\s*[)\]]|\bhd[\s-]?cam\b|\bcam[\s-]?rip\b|\bhd[\s-]?ts\b""",
    RegexOption.IGNORE_CASE,
)

/** True for titles that look like camera-recorded releases (CAM / HDCAM / TS in brackets, etc). */
fun isCamTitle(name: String): Boolean = CAM_TITLE.containsMatchIn(name)

/** Best hero: skip camera-recorded titles, prefer ones with a backdrop; falls back to the first item. */
fun pickHero(items: List<HeroItem>): HeroItem? {
    val clean = items.filter { !isCamTitle(it.name) }
    return clean.firstOrNull { !it.backdrop.isNullOrBlank() } ?: clean.firstOrNull() ?: items.firstOrNull()
}

/**
 * Library row restore: the tile key to focus in row [rowKey] after returning from a detail /
 * player. The remembered tile by key, else the tile now at the remembered index (clamped).
 * Null when [lastRowKey] is another row or this row is empty.
 */
fun restoreTileKey(lastRowKey: String?, lastTileKey: String?, lastIndex: Int, rowKey: String, tileKeys: List<String>): String? {
    if (lastRowKey == null || lastRowKey != rowKey || tileKeys.isEmpty()) return null
    return lastTileKey?.takeIf { it in tileKeys } ?: tileKeys[lastIndex.coerceIn(0, tileKeys.size - 1)]
}

/**
 * Index of the tile a row should focus when focus re-enters it: the tile [key] wherever it
 * sits now (rows are reordered by a refresh), else [fallback] clamped. Null for an empty row.
 */
fun resolveTileIndex(tileKeys: List<String>, key: String?, fallback: Int): Int? {
    if (tileKeys.isEmpty()) return null
    val byKey = if (key == null) -1 else tileKeys.indexOf(key)
    return if (byKey >= 0) byKey else fallback.coerceIn(0, tileKeys.size - 1)
}

/**
 * Position-independent row keys: each base key plus its occurrence count so far ("Action#0",
 * "Action#1" for two rails with the same key). Inserting, removing or reordering a row leaves
 * every other row's key unchanged, so LazyColumn moves those items instead of recreating them
 * (recreating the focused row drops focus to the root and the next D-pad press hits the nav).
 */
fun occurrenceKeys(baseKeys: List<String>): List<String> {
    val seen = HashMap<String, Int>()
    return baseKeys.map { k ->
        val n = seen[k] ?: 0
        seen[k] = n + 1
        "$k#$n"
    }
}

/** LazyColumn index of rail [i] on Movies/Series/Downloads: hero?, language tiles?, chip strip, rails. */
fun homeRailLazyIndex(i: Int, hasHero: Boolean, hasLangTiles: Boolean): Int =
    (if (hasHero) 1 else 0) + (if (hasLangTiles) 1 else 0) + 1 + i

/** LazyColumn index of Home rail [i]: after the hero, with "Live now" right below rail 0 (adults). */
fun mixedRailLazyIndex(i: Int, hasHero: Boolean, kid: Boolean): Int =
    (if (hasHero) 1 else 0) + i + (if (!kid && i >= 1) 1 else 0)

/**
 * Where focus was on a rail screen when a detail / player was opened from it: the rail's
 * stable key, the tile's stable key, and the tile index as a fallback if the tile is gone.
 */
data class RailFocusMemo(val rowKey: String, val tileKey: String, val tileIndex: Int)

/**
 * Scroll (px, positive = down) that brings a list item spanning [start, end) fully inside the
 * viewport [vStart, vEnd), moving as little as possible; 0 when it already fits. An item taller
 * than the viewport is aligned to the top.
 */
fun revealDelta(start: Int, end: Int, vStart: Int, vEnd: Int): Int = when {
    start < vStart || end - start > vEnd - vStart -> start - vStart
    end > vEnd -> end - vEnd
    else -> 0
}

/** Row scroll after its tiles changed: first visible index, keep the old pixel offset, tile to refocus. */
data class RowAnchor(val first: Int, val keepOffset: Boolean, val refocus: String? = null)

/**
 * Where a row should scroll when its tiles change under it (a refresh: the server reshuffles
 * tiles per visit, Continue Watching reorders after playback). LazyRow keeps the KEY of its
 * first visible tile, so a reshuffle throws the row to wherever that tile went (often the end),
 * taking the focused tile off screen. Instead: the focused tile keeps its column on screen
 * ([focusedKey] at the same distance from the first visible tile); if it left the row, the
 * tile now at its old index takes its place ([RowAnchor.refocus], focus would otherwise drop
 * to the root); an unfocused row keeps its index position. Null when nothing changed.
 */
fun keepRowPosition(oldKeys: List<String>, newKeys: List<String>, focusedKey: String?, oldFirst: Int): RowAnchor? {
    if (oldKeys == newKeys || newKeys.isEmpty()) return null
    val oldIdx = focusedKey?.let { oldKeys.indexOf(it) } ?: -1
    if (oldIdx < 0) return RowAnchor(oldFirst.coerceIn(0, newKeys.size - 1), true)
    val kept = newKeys.indexOf(focusedKey)
    val newIdx = if (kept >= 0) kept else oldIdx.coerceAtMost(newKeys.size - 1)
    val refocus = if (kept >= 0) null else newKeys[newIdx]
    val first = newIdx - (oldIdx - oldFirst).coerceAtLeast(0)
    return if (first < 0) RowAnchor(0, false, refocus) else RowAnchor(first, true, refocus)
}

/** A tile restore target: the rail's row key and the tile's key (both position-independent). */
data class RailRestore(val row: Int, val rowKey: String, val tileKey: String)

/**
 * Rail + tile to restore focus to after coming back. [rows] are (rail key, tile keys) in
 * display order. The tile is found by key (the rail may have been refreshed and reordered,
 * e.g. Continue Watching or the server's per-visit shuffle), else the tile now at the old
 * index (clamped). Keys, not indexes, are handed on: a refresh that lands while the restore
 * is under way moves the tile, and the restore must follow it.
 * Null when there is nothing to restore or the rail is gone / empty (caller falls back to the top).
 */
fun resolveRailRestore(memo: RailFocusMemo?, rows: List<Pair<String, List<String>>>): RailRestore? {
    if (memo == null) return null
    val r = rows.indexOfFirst { it.first == memo.rowKey }
    if (r < 0) return null
    val tiles = rows[r].second
    val idx = resolveTileIndex(tiles, memo.tileKey, memo.tileIndex) ?: return null
    return RailRestore(r, rows[r].first, tiles[idx])
}
