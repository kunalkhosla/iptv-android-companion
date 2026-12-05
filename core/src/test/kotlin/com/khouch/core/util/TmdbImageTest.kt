package com.khouch.core.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TmdbImageTest {
    @Test fun rewritesWidthSize() {
        assertEquals(
            "https://image.tmdb.org/t/p/w342/abc.jpg",
            "https://image.tmdb.org/t/p/w154/abc.jpg".tmdbSize("w342"),
        )
    }

    @Test fun rewritesOriginal() {
        assertEquals(
            "https://image.tmdb.org/t/p/w500/abc.jpg",
            "https://image.tmdb.org/t/p/original/abc.jpg".tmdbSize("w500"),
        )
    }

    @Test fun leavesOtherUrlsAndNull() {
        val other = "https://example.com/t/p/w154/abc.jpg"
        assertEquals(other, other.tmdbSize("w342"))
        assertEquals("/local/poster.jpg", "/local/poster.jpg".tmdbSize("w342"))
        assertNull(null.tmdbSize("w342"))
    }
}
