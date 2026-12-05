package com.khouch.core.series

import com.khouch.core.data.model.EpisodeMeta
import com.khouch.core.data.model.EpisodesResponse
import com.khouch.core.data.model.GuestStar
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EpisodeInfoLogicTest {
    private val json = Json { ignoreUnknownKeys = true }

    @Test fun parsesRicherEpisodesPayload() {
        val r = json.decodeFromString(EpisodesResponse.serializer(), """
            {"id":1,"seasons":[{"season":1,"name":"Season 1","overview":"S1 ov","poster":"https://x/p.jpg","air_date":"2008-01-20",
              "episodes":[{"id":"998","episode_num":1,"title":"BB - S01E01 - Pilot","display_title":"Pilot","plot":"Walt...",
                "runtime_mins":59,"rating":8.5,"still_large":"https://x/s.jpg","directors":["Vince Gilligan"],"writers":["Vince Gilligan"],
                "guest_stars":[{"name":"A","character":"Cop","profile":null},{"name":"B"}],"progress":null,"watched":false},
               {"id":999,"episode_num":2}]}]}
        """.trimIndent())
        val m = EpisodeMetaLogic.byId(r)["998"]!!
        assertEquals("Pilot", EpisodeInfoLogic.title(m, "x"))
        assertEquals("E1 · 59m · ★ 8.5", EpisodeInfoLogic.metaLine(1, m, null))
        assertEquals("A (Cop), B", EpisodeInfoLogic.guests(m))
        assertEquals("Directed by Vince Gilligan · Written by Vince Gilligan", EpisodeInfoLogic.crew(m))
        assertEquals(mapOf(1 to "S1 ov"), EpisodeInfoLogic.seasonOverviews(r))
        val bare = EpisodeMetaLogic.byId(r)["999"]!!
        assertEquals("Episode 2", EpisodeInfoLogic.title(bare, "Episode 2"))
        assertEquals("E2", EpisodeInfoLogic.metaLine(2, bare, null))
        assertFalse(EpisodeInfoLogic.hasMore(bare))
    }

    @Test fun nullsFromServerDoNotFailTheParse() {
        val r = json.decodeFromString(EpisodesResponse.serializer(),
            """{"seasons":[{"season":1,"overview":null,"episodes":[{"id":"1","guest_stars":null,"directors":null,"runtime_mins":null}]}]}""")
        assertTrue(EpisodeInfoLogic.seasonOverviews(r).isEmpty())
        assertEquals("", EpisodeInfoLogic.crew(EpisodeMetaLogic.byId(r)["1"]))
    }

    @Test fun runtimeFallsBackToDuration() {
        assertEquals("45m", EpisodeInfoLogic.runtime(null, 2673.0))
        assertEquals("1h 5m", EpisodeInfoLogic.runtime(EpisodeMeta(runtimeMins = 65.0), null))
        assertEquals("", EpisodeInfoLogic.runtime(null, null))
    }

    @Test fun synopsisAndMore() {
        assertEquals("panel", EpisodeInfoLogic.synopsis(EpisodeMeta(plot = "  "), " panel "))
        assertEquals("srv", EpisodeInfoLogic.synopsis(EpisodeMeta(plot = "srv"), "panel"))
        assertNull(EpisodeInfoLogic.synopsis(null, null))
        assertTrue(EpisodeInfoLogic.hasMore(EpisodeMeta(guestStars = listOf(GuestStar("A")))))
        assertTrue(EpisodeInfoLogic.hasMore(EpisodeMeta(airDate = "2020-01-02")))
        assertFalse(EpisodeInfoLogic.hasMore(EpisodeMeta(plot = "x".repeat(300))))
        assertNull(EpisodeInfoLogic.airDate(EpisodeMeta(airDate = "2020")))
    }
}
