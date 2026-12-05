package com.khouch.tv.ui.home

import com.khouch.tv.data.model.HomeItem
import com.khouch.tv.data.model.HomeRail
import com.khouch.tv.data.model.HomeResponse
import com.khouch.tv.data.model.UserState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowseNotifyTest {
    private fun items(vararg ids: Long) = ids.map { HomeItem(id = it, name = "t$it") }
    private val cw = HomeRail(title = "Continue Watching", total = 3, items = items(1, 2, 3))

    @Test fun withoutContinueDropsTheTileAndTheEmptyRail() {
        val r = HomeResponse(rails = listOf(cw, HomeRail(title = "For You", items = items(1, 9))))
        val one = r.withoutContinue(2)
        assertEquals(listOf(1L, 3L), one.rails[0].items.map { it.id })
        assertEquals(2, one.rails[0].total)
        assertEquals("other rails keep the title", listOf(1L, 9L), one.rails[1].items.map { it.id })
        val gone = HomeResponse(rails = listOf(HomeRail(title = "Continue Watching", total = 1, items = items(5)))).withoutContinue(5)
        assertTrue(gone.rails.isEmpty())
    }

    @Test fun focusGoesToTheNeighbourThenTheNextRow() {
        assertEquals("b", neighbourAfterRemoval(listOf("a", "b", "c"), "a"))
        assertEquals("b", neighbourAfterRemoval(listOf("a", "b", "c"), "c"))
        assertNull(neighbourAfterRemoval(listOf("a"), "a"))
        val rows = listOf("cw" to listOf("m:1"), "empty" to emptyList(), "fy" to listOf("m:7", "m:8"))
        assertEquals("fy" to "m:7", focusAfterRemoval(rows, 0, "m:1"))
        assertEquals("fy" to "m:8", focusAfterRemoval(rows, 2, "m:7"))
        assertNull(focusAfterRemoval(listOf("cw" to listOf("m:1")), 0, "m:1"))
    }

    @Test fun mixedHomePutsNewEpisodesAndNowOnKhouchUnderContinue() {
        val movie = HomeResponse(rails = listOf(
            cw,
            HomeRail(title = "Now on Khouch", categoryId = NOW_ON_KHOUCH_RAIL_ID, items = items(40)),
            HomeRail(title = "Mood", categoryId = "__rail-mood", items = items(70, 71)),
        ))
        val series = HomeResponse(rails = listOf(
            HomeRail(title = "New episodes", categoryId = NEW_EPISODES_RAIL_ID, items = listOf(HomeItem(id = 30, name = "S", newEpisodes = 2))),
            HomeRail(title = "Now on Khouch", categoryId = NOW_ON_KHOUCH_RAIL_ID, items = items(41)),
        ))
        val m = buildMixedHome(movie, series, homeRecency(UserState()))
        val titles = m.rails().map { it.title }
        assertEquals(listOf("Continue Watching", "New episodes", "Now on Khouch"), titles.take(3))
        assertEquals(listOf("movie" to 40L, "series" to 41L), m.nowOnKhouch!!.items.map { it.srcMode to it.id })
        assertEquals("series", m.newEpisodes!!.items.single().srcMode)
        assertEquals("not repeated as a curated extra", 1, titles.count { it == "New episodes" })
        assertTrue(m.continueRail!!.isContinueRail())
    }
}
