package com.khouch.tv.ui.common

import com.khouch.tv.ui.common.HeroArt.Layout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

class HeroArtTest {
    private val poster = "https://image.tmdb.org/t/p/w500/wqkWrOFtYnZSvIMu8Lsmz7WIvKC.jpg"
    private val backdrop = "https://image.tmdb.org/t/p/w1280/cgjLr9VVQzp0mYQ6IUc3JlZ8Frp.jpg"
    private val logo = "https://image.tmdb.org/t/p/w500/gbtCQ04eG3tcRNSlMNTrkHEKfR7.png"

    @Test fun imageKeyIgnoresTmdbSizeSchemeAndQuery() {
        val k = HeroArt.imageKey(poster)
        assertEquals(k, HeroArt.imageKey("https://image.tmdb.org/t/p/w600_and_h900_bestv2/wqkWrOFtYnZSvIMu8Lsmz7WIvKC.jpg"))
        assertEquals(k, HeroArt.imageKey("http://IMAGE.tmdb.org/t/p/original/wqkWrOFtYnZSvIMu8Lsmz7WIvKC.jpg?api=1"))
    }

    @Test fun imageKeyKeepsTmdbFileNameCase() {
        assertNotEquals(HeroArt.imageKey(poster), HeroArt.imageKey("https://image.tmdb.org/t/p/w500/WQKWROFTYNZSVIMU8LSMZ7WIVKC.jpg"))
    }

    @Test fun otherHostsCompareTheWholeUrl() {
        assertEquals("http://panel/x.jpg?token=1", HeroArt.imageKey(" http://panel/x.jpg?token=1 "))
        assertNotEquals(HeroArt.imageKey("http://panel/x.jpg?token=1"), HeroArt.imageKey("http://panel/x.jpg?token=2"))
    }

    @Test fun blankOrNullStringsHaveNoKey() {
        assertNull(HeroArt.imageKey(null))
        assertNull(HeroArt.imageKey(" "))
        assertNull(HeroArt.imageKey("null"))
        assertNull(HeroArt.imageKey(" null "))
    }

    @Test fun realBackdropKept() {
        assertEquals(backdrop, HeroArt.realBackdrop(backdrop, poster, null))
    }

    @Test fun missingBackdropIsNotReplacedByThePoster() {
        assertNull(HeroArt.realBackdrop(null, poster))
        assertNull(HeroArt.realBackdrop("", poster))
        assertNull(HeroArt.realBackdrop(" null ", poster))
    }

    @Test fun backdropThatIsThePosterIsRejected() {
        assertNull(HeroArt.realBackdrop("https://image.tmdb.org/t/p/w1280/wqkWrOFtYnZSvIMu8Lsmz7WIvKC.jpg", poster))
        // Matching only the third candidate (the panel cover) is enough.
        assertNull(HeroArt.realBackdrop("http://panel/cover.jpg", poster, "http://panel/icon.jpg", "http://panel/cover.jpg"))
    }

    @Test fun layoutModes() {
        assertEquals(Layout.BACKDROP_LOGO, HeroArt.layout(backdrop, logo))
        assertEquals(Layout.BACKDROP_POSTER, HeroArt.layout(backdrop, null))
        assertEquals(Layout.POSTER_ONLY, HeroArt.layout(null, logo))
        assertEquals(Layout.POSTER_ONLY, HeroArt.layout(null, null))
    }

    @Test fun pendingUntilTheArtFetchFinishes() {
        assertEquals(Layout.PENDING, HeroArt.layout(null, null, artResolved = false))
        assertEquals(Layout.PENDING, HeroArt.layout(backdrop, logo, artResolved = false))
        // Fetch failed: resolved with nothing → poster layout, once.
        assertEquals(Layout.POSTER_ONLY, HeroArt.layout(null, null, artResolved = true))
    }

    @Test fun logoLoadFailureKeepsTheLayout() {
        // The decision only uses the logo URL; a logo that 404s later shows
        // the text title in the same Netflix layout (no second reflow).
        assertEquals(Layout.BACKDROP_LOGO, HeroArt.layout(backdrop, logo))
    }
}
