package com.khouch.tv.ui

import com.khouch.tv.data.model.Episode
import com.khouch.tv.data.model.EpisodeMeta
import com.khouch.tv.data.model.EpisodeProgress
import com.khouch.tv.data.model.ProgressEntry
import com.khouch.tv.data.model.SeriesInfoResponse
import com.khouch.tv.playback.SubtitleStyle
import com.khouch.tv.ui.player.PanelEpisode
import com.khouch.tv.ui.player.PlayerEpisodes
import com.khouch.tv.ui.player.PlayerEpisodes.Action
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerEpisodesTest {
    private fun ep(id: String, n: Int, title: String? = null, mins: Int? = null) = Episode(
        id = id,
        title = title,
        episodeNum = JsonPrimitive(n),
        info = mins?.let { m -> buildJsonObject { put("duration_secs", m * 60) } },
        container = "mkv",
    )

    private val info = SeriesInfoResponse(
        episodes = mapOf(
            "2" to listOf(ep("21", 1), ep("22", 2)),
            "1" to listOf(ep("12", 2, "Show - S01E02 - Second", 40), ep("11", 1, "Show - S01E01 - Pilot", 40), ep("bad", 3)),
            "0" to listOf(ep("1", 1)),
        ),
    )

    @Test fun buildOrdersAndAppliesDetailRules() {
        val meta = mapOf(
            "11" to EpisodeMeta(id = JsonPrimitive("11"), displayTitle = "The Pilot", runtimeMins = 52.0, rating = 8.4, still = "https://image.tmdb.org/a.jpg"),
            "22" to EpisodeMeta(id = JsonPrimitive("22"), watched = true),
            "21" to EpisodeMeta(id = JsonPrimitive("21"), still = "http://insecure/x.jpg", progress = EpisodeProgress(pct = 50.0)),
        )
        val prog = mapOf(12L to ProgressEntry(p = 1200.0, d = 2400.0, t = 1))
        val list = PlayerEpisodes.build(info, meta) { prog[it] }
        assertEquals(listOf(11L, 12L, 21L, 22L, 1L), list.map { it.id })
        assertEquals(listOf(1, 2, 0), PlayerEpisodes.seasons(list))
        val e11 = list[0]
        assertEquals("The Pilot", e11.title)
        assertEquals("52m · ★ 8.4", e11.meta)
        assertEquals("https://image.tmdb.org/a.jpg", e11.still)
        assertEquals("mkv", e11.ext)
        assertEquals("Second", list[1].title)
        assertEquals(0.5f, list[1].progress!!, 0.001f)
        assertNull(list[2].still)
        assertEquals(0.5f, list[2].progress!!, 0.001f)
        assertTrue(list[3].watched)
        assertEquals("E1 · 52m · ★ 8.4", PlayerEpisodes.caption(e11))
        assertEquals("E1", PlayerEpisodes.caption(list[4]))
    }

    @Test fun seasonAndRowNavigation() {
        val list = PlayerEpisodes.build(info, emptyMap()) { null }
        assertEquals(2, PlayerEpisodes.openingSeason(list, 22L))
        assertEquals(1, PlayerEpisodes.openingSeason(list, 999L))
        assertEquals(1, PlayerEpisodes.highlightFor(list, 2, 22L))
        assertEquals(0, PlayerEpisodes.highlightFor(list, 1, 22L))
        val seasons = PlayerEpisodes.seasons(list)
        assertEquals(2, PlayerEpisodes.stepSeason(seasons, 1, 1))
        assertEquals(0, PlayerEpisodes.stepSeason(seasons, 2, 1))
        assertNull(PlayerEpisodes.stepSeason(seasons, 0, 1))
        assertNull(PlayerEpisodes.stepSeason(seasons, 1, -1))
        assertEquals(0, PlayerEpisodes.moveRow(0, -1, 3))
        assertEquals(2, PlayerEpisodes.moveRow(2, 1, 3))
        assertEquals(1, PlayerEpisodes.moveRow(0, 1, 3))
        assertEquals(0, PlayerEpisodes.moveRow(4, 1, 0))
        assertNull(PlayerEpisodes.openingSeason(emptyList<PanelEpisode>(), 1L))
    }

    @Test fun actionBarItems() {
        assertEquals(listOf(Action.EPISODES, Action.NEXT, Action.OPTIONS), PlayerEpisodes.actions(true, true))
        assertEquals(listOf(Action.NEXT, Action.OPTIONS), PlayerEpisodes.actions(false, true))
        assertEquals(listOf(Action.OPTIONS), PlayerEpisodes.actions(false, false))
        assertEquals(0, PlayerEpisodes.initialAction(PlayerEpisodes.actions(true, true)))
        // Never lands on Next episode.
        assertEquals(1, PlayerEpisodes.initialAction(PlayerEpisodes.actions(false, true)))
    }

    @Test fun subtitleStyleDefaultsAndValues() {
        val d = SubtitleStyle.of(null, null, null)
        assertEquals(20f, d.sizeSp, 0.01f)
        assertEquals(0x80000000L, d.backgroundArgb)
        assertEquals(0xFFFFFFFFL, d.textArgb)
        assertTrue(d.shadow)
        assertEquals(SubtitleStyle(), SubtitleStyle.of(9, "pink", "green"))
        val big = SubtitleStyle.of(3, SubtitleStyle.BG_SOLID, SubtitleStyle.COLOR_YELLOW)
        assertEquals(34f, big.sizeSp, 0.01f)
        assertEquals(0xFF000000L, big.backgroundArgb)
        assertEquals(0xFFFFE14DL, big.textArgb)
        assertFalse(big.shadow)
        assertEquals(0L, SubtitleStyle.of(0, SubtitleStyle.BG_NONE, null).backgroundArgb)
        assertEquals(16f, SubtitleStyle.of(0, null, null).sizeSp, 0.01f)
    }
}
