package com.khouch.tv.ui.common

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TvImageTest {
    @Test fun rewritesWidthAndOriginal() {
        assertEquals("https://image.tmdb.org/t/p/w342/a.jpg", "https://image.tmdb.org/t/p/w154/a.jpg".tmdbSize("w342"))
        assertEquals("https://image.tmdb.org/t/p/w1280/a.jpg", "https://image.tmdb.org/t/p/original/a.jpg".tmdbSize(TV_BACKDROP_SIZE))
    }

    @Test fun leavesOtherUrlsAndNull() {
        assertEquals("https://example.com/t/p/w154/a.jpg", "https://example.com/t/p/w154/a.jpg".tmdbSize("w342"))
        assertEquals("/local/p.jpg", "/local/p.jpg".tmdbSize("w342"))
        assertNull(null.tmdbSize("w342"))
    }

    @Test fun progressFractionBounds() {
        assertNull(progressFraction(null, 100.0))
        assertNull(progressFraction(3.0, 100.0))
        assertNull(progressFraction(50.0, null))
        assertNull(progressFraction(50.0, 0.0))
        assertEquals(0.5f, progressFraction(50.0, 100.0)!!, 0.001f)
        assertEquals(1f, progressFraction(500.0, 100.0)!!, 0.001f)
    }

    @Test fun clampFocusIndex() {
        assertEquals(0, clampFocusIndex(null, 5))
        assertEquals(3, clampFocusIndex(3, 5))
        assertEquals(4, clampFocusIndex(9, 5))
        assertEquals(0, clampFocusIndex(2, 0))
        assertEquals(0, clampFocusIndex(-1, 5))
    }
}
