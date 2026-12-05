package com.khouch.core.home

import com.khouch.core.data.model.HomeItem
import com.khouch.core.data.model.Stream
import org.junit.Assert.assertEquals
import org.junit.Test

class SeeAllTest {
    @Test fun railFirstInRailOrderThenTheRest() {
        val rail = listOf(HomeItem(id = 3, name = "C", poster = "p3", rating = "7"), HomeItem(id = 1, name = "A", icon = "i1"))
        val out = seeAllItems(rail, listOf(Stream(id = 1, name = "A"), Stream(id = 2, name = "B"), Stream(id = 3, name = "C")))
        assertEquals(listOf(3L, 1L, 2L), out.map { it.id })
        assertEquals(listOf("p3", "i1", null), out.map { it.icon })
        assertEquals("7", out[0].rating)
    }
}
