package com.khouch.core.notify

import com.khouch.core.data.model.NotifyEntry
import com.khouch.core.data.model.NotifyLanded
import com.khouch.core.data.model.PersonCreditsElsewhere
import com.khouch.core.data.model.PersonCreditsResponse
import com.khouch.core.data.model.TmdbCard
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NotifyLogicTest {
    private val waiting = NotifyEntry(tmdbId = 1, kind = "movie", title = "A", year = "2027")
    private val landed = NotifyEntry(tmdbId = 2, kind = "tv", title = "B", landed = NotifyLanded("series", 77, 1))

    @Test fun notifyingMeansWaitingNotLanded() {
        val list = listOf(waiting, landed)
        assertTrue(NotifyLogic.isNotifying(list, "movie", 1))
        assertFalse(NotifyLogic.isNotifying(list, "tv", 2))
        assertFalse(NotifyLogic.isNotifying(list, "tv", 1))
    }

    @Test fun labels() {
        assertEquals("Movie · Waiting", NotifyLogic.statusLine(waiting))
        assertEquals("Series · Now on Khouch", NotifyLogic.statusLine(landed))
        assertEquals("A (2027)", NotifyLogic.displayTitle("A", "2027"))
        assertEquals("A", NotifyLogic.displayTitle("A", null))
        val card = TmdbCard(tmdbId = 5, kind = "tv", title = "S", date = "2027-01-02", genres = listOf("Drama"), rating = 7.5)
        assertEquals("Series · Out 2027-01-02 · Drama · ★ 7.5", NotifyLogic.metaLine(card, "2026-11-28"))
        assertEquals("Series · Drama · ★ 7.5", NotifyLogic.metaLine(card, "2027-06-01"))
        assertNull(NotifyLogic.newEpisodesBadge(null))
        assertNull(NotifyLogic.newEpisodesBadge(0))
        assertEquals("NEW EPISODE", NotifyLogic.newEpisodesBadge(1))
        assertEquals("3 NEW EPISODES", NotifyLogic.newEpisodesBadge(3))
    }

    @Test fun elsewhereFlagsComeFromTheLiveList() {
        val d = PersonCreditsResponse(
            name = "X",
            elsewhere = PersonCreditsElsewhere(
                movie = listOf(TmdbCard(tmdbId = 1, kind = "movie", title = "A", notify = false)),
                series = listOf(TmdbCard(tmdbId = 9, kind = "tv", title = "Z", notify = true)),
            ),
        )
        val out = NotifyLogic.elsewhere(d, listOf(waiting))
        assertEquals(listOf(1L, 9L), out.map { it.tmdbId })
        assertEquals(listOf(true, false), out.map { it.notify })
        assertEquals("server flags until the list loads", listOf(false, true), NotifyLogic.elsewhere(d, null).map { it.notify })
        assertTrue(NotifyLogic.isOn(d.elsewhere.series[0], null))
        assertFalse(NotifyLogic.isOn(d.elsewhere.series[0], emptyList()))
        assertEquals("Your Notify me list is full.", NotifyLogic.errorMessage(429))
        assertEquals("Couldn't update Notify me.", NotifyLogic.errorMessage(500))
    }
}
