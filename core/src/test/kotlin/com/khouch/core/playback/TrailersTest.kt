package com.khouch.core.playback

import com.khouch.core.data.model.HomeItem
import com.khouch.core.data.model.HomeRail
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TrailersTest {
    @Test fun streamUrlBuildsFromServerAndKey() {
        assertEquals("https://k.example/api/trailer/dQw4w9WgXcQ.mp4", Trailers.streamUrl("https://k.example/", "dQw4w9WgXcQ"))
        assertEquals("http://10.0.0.2:3000/api/trailer/a-b_C12345.mp4", Trailers.streamUrl(" http://10.0.0.2:3000 ", "a-b_C12345"))
    }

    @Test fun streamUrlRejectsUnusableInput() {
        assertNull(Trailers.streamUrl("", "dQw4w9WgXcQ"))
        assertNull(Trailers.streamUrl(null, "dQw4w9WgXcQ"))
        assertNull(Trailers.streamUrl("https://k", null))
        assertNull(Trailers.streamUrl("https://k", "../../etc"))
        assertNull(Trailers.streamUrl("https://k", "abc?x=1"))
        assertNull(Trailers.streamUrl("https://k", "abc"))
        assertNull(Trailers.streamUrl("https://k", "a".repeat(21)))
    }

    @Test fun trailerRailMatchesIdOrTitleFallback() {
        assertTrue(Trailers.isTrailerRail("__rail-new-trailers", "Anything"))
        assertTrue(Trailers.isTrailerRail(null, "New trailers"))
        assertTrue(Trailers.isTrailerRail(null, "new Trailers"))
        assertFalse(Trailers.isTrailerRail("__rail-for-you", "New trailers"))
        assertFalse(Trailers.isTrailerRail(null, "Recently Added"))
    }

    @Test fun loadingMessageExplainsSlowFirstFetch() {
        assertEquals("Loading trailer…", Trailers.loadingMessage(0))
        assertTrue(Trailers.loadingMessage(Trailers.SLOW_HINT_MS).contains("up to a minute"))
    }

    @Test fun stallTimeoutIsAMinute() {
        assertFalse(Trailers.stalledOut(59_999))
        assertTrue(Trailers.stalledOut(60_000))
        assertTrue(Trailers.READ_TIMEOUT_MS > Trailers.STALL_TIMEOUT_MS)
    }

    @Test fun youtubeFallbackUrl() {
        assertEquals("https://www.youtube.com/watch?v=dQw4w9WgXcQ", Trailers.youtubeUrl("dQw4w9WgXcQ"))
    }

    private fun tile(id: Long, key: String?) = HomeItem(id = id, name = "t$id", trailerKey = key)

    @Test fun playableTrailersFiltersTilesAndHidesEmptyRail() {
        val rails = listOf(
            HomeRail(title = "Recently Added", items = listOf(tile(1, null))),
            HomeRail(title = "New trailers", categoryId = "__rail-new-trailers", total = 9, items = listOf(tile(2, "dQw4w9WgXcQ"), tile(3, null), tile(4, "bad key"))),
        )
        val out = rails.withPlayableTrailers()
        assertEquals(2, out.size)
        assertEquals(listOf(1L), out[0].items.map { it.id })
        assertEquals(listOf(2L), out[1].items.map { it.id })
        assertEquals(1, out[1].total)

        val empty = listOf(HomeRail(title = "x", categoryId = "__rail-new-trailers", items = listOf(tile(5, null))))
        assertTrue(empty.withPlayableTrailers().isEmpty())
    }

    @Test fun playableKeyOnlyForValidKeys() {
        assertEquals("dQw4w9WgXcQ", tile(1, "dQw4w9WgXcQ").playableTrailerKey())
        assertNull(tile(1, "").playableTrailerKey())
        assertNull(tile(1, null).playableTrailerKey())
    }

    @Test fun trailerKeyDeserializesFromSnakeCase() {
        val json = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }
        val rail = json.decodeFromString(HomeRail.serializer(),
            """{"title":"New trailers","category_id":"__rail-new-trailers","total":1,"items":[{"id":7,"name":"X","trailer_key":"dQw4w9WgXcQ"}]}""")
        assertTrue(rail.isTrailerRail())
        assertEquals("dQw4w9WgXcQ", rail.items.single().trailerKey)
    }

    @Test fun youtubeFallbackOnlyForKnownAdultProfiles() {
        assertTrue(Trailers.youtubeFallbackAllowed(kid = false, profileKnown = true, profileIsKid = false))
        assertFalse(Trailers.youtubeFallbackAllowed(kid = true, profileKnown = true, profileIsKid = false))
        assertFalse(Trailers.youtubeFallbackAllowed(kid = false, profileKnown = true, profileIsKid = true))
        assertFalse(Trailers.youtubeFallbackAllowed(kid = false, profileKnown = false, profileIsKid = false))
    }

    @Test fun fourXxIsNeverRetried() {
        assertFalse(Trailers.shouldRetryHttp(404))
        assertFalse(Trailers.shouldRetryHttp(401))
        assertFalse(Trailers.shouldRetryHttp(400))
        assertTrue(Trailers.shouldRetryHttp(500))
        assertTrue(Trailers.shouldRetryHttp(503))
    }
}
