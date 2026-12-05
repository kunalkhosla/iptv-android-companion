package com.khouch.tv.ui.live

// Pure channel-surfing logic for the live player (unit-tested).
//
// The zap list is the channels UP/DOWN walk through while watching live:
// favourites first (in the profile's order), then recently watched channels,
// wrapping at both ends. Number keys 1-9 jump to the nth favourite.

/** Recently watched channels added after the favourites. */
const val ZAP_RECENTS_MAX = 30

/**
 * Favourites, then recents (most recent first) not already in favourites,
 * keeping only ids that [exists] (stale ids from another device or a panel
 * refresh are dropped). Distinct, order-preserving.
 */
fun zapList(
    favorites: List<Long>,
    recents: List<Long>,
    exists: (Long) -> Boolean,
    recentsMax: Int = ZAP_RECENTS_MAX,
): List<Long> {
    val favs = favorites.filter(exists).distinct()
    val favSet = favs.toSet()
    val rec = recents.asSequence().filter { it !in favSet && exists(it) }.distinct().take(recentsMax).toList()
    return favs + rec
}

/**
 * The channel [direction] steps (+1 = channel up = next in the list) from
 * [current], wrapping. A current channel that isn't in the list enters it at
 * the first (up) or last (down) entry. Null when there is nowhere to go.
 */
fun zapStep(list: List<Long>, current: Long, direction: Int): Long? {
    if (list.isEmpty() || direction == 0) return null
    val idx = list.indexOf(current)
    val next = if (idx < 0) {
        if (direction > 0) list.first() else list.last()
    } else {
        list[Math.floorMod(idx + direction, list.size)]
    }
    return next.takeIf { it != current }
}

/** Number key [digit] (1-9) -> the nth favourite, or null. */
fun favouriteForDigit(favorites: List<Long>, digit: Int): Long? =
    if (digit in 1..9) favorites.distinct().getOrNull(digit - 1) else null

/** Digit 0-9 for an Android number key (top row or numpad), else null. */
fun digitForKeyCode(keyCode: Int): Int? = when (keyCode) {
    in android.view.KeyEvent.KEYCODE_0..android.view.KeyEvent.KEYCODE_9 -> keyCode - android.view.KeyEvent.KEYCODE_0
    in android.view.KeyEvent.KEYCODE_NUMPAD_0..android.view.KeyEvent.KEYCODE_NUMPAD_9 -> keyCode - android.view.KeyEvent.KEYCODE_NUMPAD_0
    else -> null
}

/** 1-based favourite slot of [id] (what its number key is), or null. */
fun favouriteSlot(favorites: List<Long>, id: Long): Int? =
    favorites.distinct().indexOf(id).takeIf { it >= 0 }?.plus(1)

/** Most channels the no-history fallback walks. */
const val ZAP_FALLBACK_MAX = 50

/**
 * Fallback when favourites + recents give fewer than 2 channels: the current
 * channel's category (index order), a window of at most [cap] around it.
 * Empty when the current channel is unknown or has no category.
 */
fun categoryFallback(all: List<com.khouch.tv.data.model.Stream>, current: Long, cap: Int = ZAP_FALLBACK_MAX): List<Long> {
    val cat = all.firstOrNull { it.id == current }?.categoryId ?: return emptyList()
    val ids = all.filter { it.categoryId == cat }.map { it.id }
    if (ids.size <= cap) return ids
    val idx = ids.indexOf(current).coerceAtLeast(0)
    val start = (idx - cap / 2).coerceIn(0, ids.size - cap)
    return ids.subList(start, start + cap)
}

/**
 * The zap list to use: [core] (favourites + recents) when it has 2+ entries,
 * else the category [fallback]. [cacheable] is false when neither has 2+
 * entries (index not loaded yet): rebuild on the next press.
 */
data class ZapPick(val list: List<Long>, val cacheable: Boolean)

fun pickZapList(core: List<Long>, fallback: () -> List<Long>): ZapPick {
    if (core.size >= 2) return ZapPick(core, true)
    val fb = fallback()
    if (fb.size >= 2) return ZapPick(fb, true)
    return ZapPick(if (fb.size > core.size) fb else core, false)
}

/** Neighbours worth warming (guide data only) around [current]: next and previous. */
fun zapNeighbours(list: List<Long>, current: Long): List<Long> =
    listOfNotNull(zapStep(list, current, +1), zapStep(list, current, -1)).distinct()
