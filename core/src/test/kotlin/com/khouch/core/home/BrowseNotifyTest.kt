package com.khouch.core.home

import com.khouch.core.data.model.HomeItem
import com.khouch.core.data.model.HomeRail
import com.khouch.core.data.model.HomeResponse
import com.khouch.core.data.model.UserState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowseNotifyTest {
    private fun items(vararg ids: Long) = ids.map { HomeItem(id = it, name = "t$it") }

    @Test fun withoutContinueDropsTheTileAndTheEmptyRail() {
        val r = HomeResponse(rails = listOf(
            HomeRail(title = "Continue Watching", total = 2, items = items(1, 2)),
            HomeRail(title = "For You", items = items(1)),
        ))
        val one = r.withoutContinue(1)
        assertEquals(listOf(2L), one.rails[0].items.map { it.id })
        assertEquals(1, one.rails[0].total)
        assertEquals(listOf(1L), one.rails[1].items.map { it.id })
        assertTrue(one.withoutContinue(2).rails.none { it.isContinueRail() })
    }

    @Test fun newEpisodesAndNowOnKhouchSitUnderContinue() {
        val movie = HomeResponse(rails = listOf(
            HomeRail(title = "Continue Watching", items = items(1)),
            HomeRail(title = "Now on Khouch", categoryId = NOW_ON_KHOUCH_RAIL_ID, items = items(40)),
        ))
        val series = HomeResponse(rails = listOf(
            HomeRail(title = "New episodes", categoryId = NEW_EPISODES_RAIL_ID, items = listOf(HomeItem(id = 30, name = "S", newEpisodes = 1))),
        ))
        val m = buildMixedHome(movie, series, homeRecency(UserState()))
        assertEquals(listOf("Continue Watching", "New episodes", "Now on Khouch"), m.rails.map { it.title }.take(3))
        assertEquals(1, m.rails.count { it.categoryId == NEW_EPISODES_RAIL_ID })
        assertEquals(1, m.liveNowSlot)
    }
}
