package com.khouch.tv.ui.common

/**
 * Copy of `:core` HeroArt (the TV app does not depend on `:core`); keep in sync.
 *
 * Which artwork a detail hero shows. The bug this guards against: when a
 * title has no landscape backdrop the screens used to fall back to the
 * POSTER as the full-screen background, so the poster appeared twice (and
 * blown up). Even with a real backdrop, the small poster next to the title
 * often repeats the same key art.
 */
object HeroArt {

    private val TMDB = Regex("""^https?://image\.tmdb\.org/t/p/[^/]+/([^/?#]+)""", RegexOption.IGNORE_CASE)

    /**
     * Identity of an image URL. TMDB images: the file name (size, scheme and
     * query ignored; case kept, TMDB file names are case-sensitive). Any
     * other host: the whole trimmed URL.
     */
    fun imageKey(url: String?): String? {
        val u = url?.trim()?.takeIf { it.isNotEmpty() && it != "null" } ?: return null
        TMDB.find(u)?.let { return "tmdb:" + it.groupValues[1] }
        return u
    }

    /**
     * [backdrop] if it's a real landscape backdrop: present and not the same
     * image as any of [posters] (the TMDB poster, the catalog icon / cover).
     * Null means "no backdrop": show a plain dark background, never the
     * poster blown up.
     */
    fun realBackdrop(backdrop: String?, vararg posters: String?): String? {
        val key = imageKey(backdrop) ?: return null
        if (posters.any { imageKey(it) == key }) return null
        return backdrop!!.trim()
    }

    enum class Layout {
        /** Art not known yet (poster fetch in flight): neutral, no poster box. */
        PENDING,
        /** Backdrop + title logo, no poster (Netflix style). */
        BACKDROP_LOGO,
        /** Backdrop + poster + text title. */
        BACKDROP_POSTER,
        /** No real backdrop: dark background + poster + title (text or logo). */
        POSTER_ONLY,
    }

    /**
     * The hero layout. [artResolved] = the poster fetch finished (success or
     * failure); until then [Layout.PENDING] so the screen switches layout
     * exactly once. Depends on the logo URL being present, not on it having
     * loaded: a logo that fails to load keeps the layout and shows the text
     * title in the logo's place (no second reflow).
     */
    fun layout(realBackdrop: String?, logoUrl: String?, artResolved: Boolean = true): Layout = when {
        !artResolved -> Layout.PENDING
        realBackdrop == null -> Layout.POSTER_ONLY
        logoUrl != null -> Layout.BACKDROP_LOGO
        else -> Layout.BACKDROP_POSTER
    }
}
