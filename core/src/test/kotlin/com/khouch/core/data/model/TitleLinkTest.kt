package com.khouch.core.data.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TitleLinkTest {
    @Test fun parsesTitlePaths() {
        assertEquals(TitleLink("movie", 501), TitleLink.parse("/open/movie/501"))
        assertEquals(TitleLink("series", 701), TitleLink.parse("/open/series/701/"))
        assertEquals(TitleLink("disk", 3716732956583568L), TitleLink.parse("/open/disk/3716732956583568"))
    }

    @Test fun rejectsEverythingElse() {
        assertNull(TitleLink.parse(null))
        assertEquals(TitleLink("live", 1), TitleLink.parse("/open/live/1"))
        assertNull(TitleLink.parse("/open/radio/1"))
        assertNull(TitleLink.parse("/open/movie/abc"))
        assertNull(TitleLink.parse("/open/movie/1/play"))
        assertNull(TitleLink.parse("/movie/open/1"))
        assertNull(TitleLink.parse("/open/movie/99999999999"))
    }
}
