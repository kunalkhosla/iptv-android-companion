package com.khouch.tv.ui.live

import com.khouch.tv.data.model.EpgEntry
import com.khouch.tv.data.model.Stream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveLogicTest {
    @Test fun normalizesPrefixesAndQualityTags() {
        assertEquals("Willow", normalizeChannelName("CRIC || Willow HD"))
        assertEquals("ESPN", normalizeChannelName("US| ESPN fHD"))
        assertEquals("BBC One", normalizeChannelName("UK: BBC One 1080p"))
        assertEquals("Star Sports 1", normalizeChannelName("IN|| Star Sports 1 HEVC HD"))
        assertEquals("CNN", normalizeChannelName("CNN"))
        assertEquals("TNT SPORTS 1", normalizeChannelName("TNT SPORTS 1 \u1DA0\u1D34\u1D30"))
    }

    @Test fun blankResultFallsBackToRaw() {
        assertEquals("HD", normalizeChannelName("HD"))
        assertEquals("||", normalizeChannelName("||"))
    }

    @Test fun nowNextPicksCurrentAndNext() {
        val now = 1_000_000_000L
        val p = listOf(
            EpgEntry("B", null, (now / 1000) + 1800, (now / 1000) + 3600),
            EpgEntry("A", null, (now / 1000) - 600, (now / 1000) + 600),
            EpgEntry("untimed", null, null, null),
        )
        val r = nowNext(p, now)
        assertEquals("A", r.now?.title)
        assertEquals("B", r.next?.title)
        assertEquals(0.5f, r.progress!!, 0.001f)
    }

    @Test fun nowNextEmpty() {
        val r = nowNext(emptyList(), 5L)
        assertNull(r.now); assertNull(r.next); assertNull(r.progress)
    }

    @Test fun friendlyErrorHidesDetail() {
        assertEquals("Can't reach the server. Check Wi-Fi and try again.", friendlyError(java.net.UnknownHostException("x.y")))
        assertNotNull(friendlyError(RuntimeException("boom 500")))
        assertTrue("boom" !in friendlyError(RuntimeException("boom 500")))
    }

    @Test fun liveNowFavsFirstThenEpgOnlyCapped() {
        val pool = (1L..10L).map { Stream(id = it, name = "c$it", epgChannelId = if (it == 4L) null else "e$it") }
        val picks = liveNowPicks(pool, favs = setOf(9L, 4L), max = 4)
        assertEquals(listOf(9L, 1L, 2L, 3L), picks.map { it.id })
    }
}
