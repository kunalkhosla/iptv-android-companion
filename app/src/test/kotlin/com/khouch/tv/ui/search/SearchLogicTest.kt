package com.khouch.tv.ui.search

import com.khouch.tv.ui.common.thumbLabel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SearchLogicTest {
    @Test fun adultOrder() = assertEquals(listOf("movie", "series", "live"), searchModeOrder(false))
    @Test fun kidsNoLive() = assertEquals(listOf("movie", "series"), searchModeOrder(true))
    @Test fun thumbLabels() {
        assertEquals("Liked", thumbLabel("up", "up"))
        assertEquals("Not for me", thumbLabel("down", "down"))
        assertNull(thumbLabel("up", "down"))
        assertNull(thumbLabel(null, "up"))
    }
}
