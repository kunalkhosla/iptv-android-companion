package com.khouch.core.playback

import com.khouch.core.data.model.HomeItem
import com.khouch.core.data.model.HomeRail

/** The server's "New trailers" rail: tiles play their trailer natively instead of opening detail. */
fun HomeRail.isTrailerRail(): Boolean = Trailers.isTrailerRail(categoryId, title)

/** The tile's trailer key when it is one the native player can request, else null. */
fun HomeItem.playableTrailerKey(): String? = trailerKey?.takeIf { Trailers.isValidKey(it) }

/**
 * Keep only playable tiles on trailer rails and drop a trailer rail that
 * ends up empty (the rail hides itself rather than showing dead tiles).
 * Other rails pass through untouched.
 */
fun List<HomeRail>.withPlayableTrailers(): List<HomeRail> = mapNotNull { rail ->
    if (!rail.isTrailerRail()) rail
    else rail.items.filter { it.playableTrailerKey() != null }
        .takeIf { it.isNotEmpty() }
        ?.let { rail.copy(items = it, total = it.size) }
}
