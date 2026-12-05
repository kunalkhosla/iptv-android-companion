package com.khouch.core.util

private val TMDB_SIZE_RE = Regex("""^(https?://image\.tmdb\.org/t/p/)(?:w\d+|original)(/.*)$""")

/**
 * Rewrites a TMDB image URL to the requested size (e.g. "w342", "w500").
 * Only `image.tmdb.org/t/p/` URLs are touched; anything else is returned as-is.
 */
fun String?.tmdbSize(size: String): String? {
    if (this == null) return null
    val m = TMDB_SIZE_RE.matchEntire(this) ?: return this
    return m.groupValues[1] + size + m.groupValues[2]
}
