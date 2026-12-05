package com.khouch.tv.ui.common

// Pure helpers for 10-foot image sizing and progress display. Kept free of
// Android/Compose types so they unit-test on the JVM.

private val TMDB_SIZE_RE = Regex("""^(https?://image\.tmdb\.org/t/p/)(?:w\d+|original)(/.*)$""")

/**
 * Rewrites a TMDB image URL to the requested size (e.g. "w342", "w780").
 * Only `image.tmdb.org/t/p/` URLs are touched; anything else is returned
 * as-is. Same behaviour as the phone app's `core.util.tmdbSize`.
 */
fun String?.tmdbSize(size: String): String? {
    if (this == null) return null
    val m = TMDB_SIZE_RE.matchEntire(this) ?: return this
    return m.groupValues[1] + size + m.groupValues[2]
}

/** Poster tiles render ~190dp wide; w342 is sharp on 1080p without waste. */
const val TV_POSTER_SIZE = "w342"
/** Detail-screen poster (~220dp). */
const val TV_DETAIL_POSTER_SIZE = "w500"
/** Full-bleed billboard / detail backdrop on a 1080p panel. */
const val TV_BACKDROP_SIZE = "w1280"

/** Fraction 0..1 of a progress bar for a resume position, or null when it should not be drawn. */
fun progressFraction(position: Double?, duration: Double?): Float? {
    if (position == null || duration == null) return null
    if (position <= 5.0 || duration <= 0.0) return null
    return (position / duration).toFloat().coerceIn(0.02f, 1f)
}

/** Clamps a remembered per-rail focus index to the current item count. */
fun clampFocusIndex(remembered: Int?, itemCount: Int): Int {
    if (itemCount <= 0) return 0
    return (remembered ?: 0).coerceIn(0, itemCount - 1)
}
