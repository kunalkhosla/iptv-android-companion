package com.khouch.tv.ui.detail

import com.khouch.tv.data.model.EpisodeMeta
import com.khouch.tv.data.model.EpisodesResponse
import com.khouch.tv.data.model.GuestStar
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class EpisodeInfoTest {
    @Test fun richerFields() {
        val r = Json { ignoreUnknownKeys = true }.decodeFromString(EpisodesResponse.serializer(),
            """{"seasons":[{"season":2,"overview":"Season two.","episodes":[{"id":"5","display_title":"Breakage","runtime_mins":47,"rating":8.1,
               "plot":"Hank...","guest_stars":[{"name":"A","character":"Cop"}],"directors":["D"],"writers":null}]}]}""")
        val m = EpisodeMetaLogic.byId(r)["5"]
        assertEquals(mapOf(2 to "Season two."), EpisodeMetaLogic.seasonOverviews(r))
        assertEquals("Breakage", EpisodeMetaLogic.title(m, "fallback"))
        assertEquals("47m · ★ 8.1", EpisodeMetaLogic.metaLine(m, "48m · 2009-03-08"))
        assertEquals("Guest stars: A (Cop) · Directed by D", EpisodeMetaLogic.credits(m))
        assertEquals("Hank...", EpisodeMetaLogic.synopsis(m, "panel"))
    }

    @Test fun fallbacks() {
        assertEquals("48m", EpisodeMetaLogic.metaLine(null, "48m"))
        assertEquals("48m · ★ 7.0", EpisodeMetaLogic.metaLine(EpisodeMeta(rating = 7.0), "48m"))
        assertNull(EpisodeMetaLogic.credits(EpisodeMeta(guestStars = listOf(GuestStar(" ")))))
        assertEquals("x", EpisodeMetaLogic.title(EpisodeMeta(displayTitle = " "), "x"))
    }
}
