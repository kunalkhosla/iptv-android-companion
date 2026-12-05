package com.khouch.core.playback

import com.khouch.core.data.model.CollectionDetail
import com.khouch.core.data.model.EpisodesResponse
import com.khouch.core.data.model.HomeResponse
import com.khouch.core.data.model.PosterResponse
import com.khouch.core.data.model.ProgressEntry
import com.khouch.core.series.EpisodeMetaLogic
import com.khouch.core.util.TitleCard
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NetflixFeaturesTest {
    private val json = Json { ignoreUnknownKeys = true; coerceInputValues = true; isLenient = true }

    @After fun tearDown() = StillWatching.reset()

    // --- Trickplay ---

    @Test fun frameForPicksLargestAtOrBefore() {
        val f = listOf(0.0, 12.0, 24.0, 36.0)
        assertEquals(0.0, Trickplay.frameFor(f, 5.0)!!, 0.0)
        assertEquals(12.0, Trickplay.frameFor(f, 12.0)!!, 0.0)
        assertEquals(24.0, Trickplay.frameFor(f, 35.9)!!, 0.0)
        assertEquals(36.0, Trickplay.frameFor(f, 60.0)!!, 0.0)
        // Far past the encoded range: no misleading frame.
        assertNull(Trickplay.frameFor(f, 9999.0))
    }

    @Test fun frameForBeforeFirstFrameAndEmpty() {
        assertEquals(600.0, Trickplay.frameFor(listOf(600.0, 610.0), 590.0)!!, 0.0)
        assertNull(Trickplay.frameFor(listOf(600.0, 610.0), 10.0))
        // In a gap: the next frame when it is close, nothing when both are far.
        assertEquals(400.0, Trickplay.frameFor(listOf(100.0, 400.0), 395.0)!!, 0.0)
        assertNull(Trickplay.frameFor(listOf(100.0, 400.0), 250.0))
        assertNull(Trickplay.frameFor(emptyList(), 10.0))
    }

    @Test fun framePathUsesIntegralSeconds() {
        assertEquals("/api/trickplay/series/123/24.jpg", Trickplay.framePath("series", 123, 24.0))
        assertEquals("/api/trickplay/disk/3449230133125834/0.jpg", Trickplay.framePath("disk", 3449230133125834, 0.0))
    }

    @Test fun trickplayParsesNoneAndSome() {
        val none = json.decodeFromString(TrickplayInfo.serializer(),
            """{"mode":"disk","id":"2873199981318912","interval":10,"width":null,"height":null,"complete":false,"count":0,"frames":[],"url":"/api/trickplay/disk/2873199981318912/{t}.jpg"}""")
        assertEquals(0, none.count)
        assertTrue(none.frames.isEmpty())
        val some = json.decodeFromString(TrickplayInfo.serializer(),
            """{"mode":"series","id":"123456","interval":10,"width":240,"height":136,"complete":true,"count":3,"frames":[0,12,24]}""")
        assertEquals(listOf(0.0, 12.0, 24.0), some.frames)
        assertEquals(240, some.width)
        assertFalse(Trickplay.mayGrow(some, onTranscode = true))
        assertTrue(Trickplay.mayGrow(none, onTranscode = true))
        assertFalse(Trickplay.mayGrow(none, onTranscode = false))
    }

    @Test fun previewLeftStaysInside() {
        assertEquals(0f, Trickplay.previewLeft(0f, 10f, 1000f, 200f, 1020f), 0.01f)
        assertEquals(410f, Trickplay.previewLeft(0.5f, 10f, 1000f, 200f, 1020f), 0.01f)
        assertEquals(820f, Trickplay.previewLeft(1f, 10f, 1000f, 200f, 1020f), 0.01f)
    }

    // --- Skip markers ---

    private val m = SkipMarkers(introStart = 96.4, introEnd = 127.8, creditsStart = 3034.3)

    @Test fun skipIntroOnlyInsideTheSpan() {
        assertNull(SkipLogic.action(m, 90.0, 3100.0, hasNext = true))
        val a = SkipLogic.action(m, 100.0, 3100.0, hasNext = true)!!
        assertEquals(SkipKind.INTRO, a.kind)
        assertEquals(127.8, a.targetSec!!, 0.0)
        assertNull(SkipLogic.action(m, 127.0, 3100.0, hasNext = true))
        assertNull(SkipLogic.action(m, 200.0, 3100.0, hasNext = true))
    }

    @Test fun creditsNeedANextEpisode() {
        assertEquals(SkipKind.CREDITS, SkipLogic.action(m, 3040.0, 3100.0, hasNext = true)!!.kind)
        assertNull(SkipLogic.action(m, 3040.0, 3100.0, hasNext = false))
        assertTrue(SkipLogic.inCredits(m, 3040.0, 0.0))
        // A credits start past the known end is bogus.
        assertFalse(SkipLogic.inCredits(m, 3040.0, 3000.0))
    }

    @Test fun nullMarkersShowNothing() {
        val n = json.decodeFromString(SkipMarkers.serializer(),
            """{"mode":"disk","id":"1","introStart":null,"introEnd":null,"recapStart":null,"recapEnd":null,"creditsStart":null,"source":null,"support":{"intro":0,"credits":0},"analysed":{"head":false,"tail":false}}""")
        assertNull(SkipLogic.action(n, 100.0, 3000.0, hasNext = true))
        assertNull(SkipLogic.action(null, 100.0, 3000.0, hasNext = true))
        assertTrue(SkipLogic.worthRefetch(n))
        assertFalse(SkipLogic.worthRefetch(n.copy(analysed = MarkersAnalysed(head = true))))
        assertFalse(SkipLogic.worthRefetch(m))
    }

    @Test fun halfMarkersShowNothing() {
        assertNull(SkipLogic.action(SkipMarkers(introStart = 10.0), 12.0, 3000.0, true))
        assertNull(SkipLogic.action(SkipMarkers(introStart = 10.0, introEnd = 12.0), 11.0, 3000.0, true))
    }

    @Test fun countdownCounts() {
        assertEquals(10, SkipLogic.countdownLeft(0))
        assertEquals(7, SkipLogic.countdownLeft(3_100))
        assertEquals(0, SkipLogic.countdownLeft(59_000))
    }

    // --- Still watching ---

    @Test fun promptAfterThreeConsecutiveAutoPlays() {
        assertFalse(StillWatching.onPlayerStart()) // manual start
        StillWatching.noteAutoAdvance(); assertFalse(StillWatching.onPlayerStart())
        StillWatching.noteAutoAdvance(); assertFalse(StillWatching.onPlayerStart())
        StillWatching.noteAutoAdvance(); assertTrue(StillWatching.onPlayerStart())
    }

    @Test fun profileLimitDecidesWhenToAsk() {
        StillWatching.noteAutoAdvance(); assertFalse(StillWatching.onPlayerStart(2))
        StillWatching.noteAutoAdvance(); assertTrue(StillWatching.onPlayerStart(2))
        StillWatching.reset()
        StillWatching.noteAutoAdvance(); assertTrue(StillWatching.onPlayerStart(1))
        StillWatching.reset()
        repeat(8) { StillWatching.noteAutoAdvance(); assertFalse(StillWatching.onPlayerStart(0)) }
    }

    @Test fun interactionOrManualStartResets() {
        StillWatching.noteAutoAdvance(); StillWatching.onPlayerStart()
        StillWatching.noteAutoAdvance(); StillWatching.onPlayerStart()
        StillWatching.onUserInteraction()
        StillWatching.noteAutoAdvance(); assertFalse(StillWatching.onPlayerStart())
        StillWatching.noteAutoAdvance(); StillWatching.onPlayerStart()
        assertFalse(StillWatching.onPlayerStart()) // a manual pick
        assertEquals(0, StillWatching.autoPlayCount())
    }

    // --- Title card ---

    @Test fun titleCardCleansNames() {
        assertEquals("Freedomland", TitleCard.displayTitle("Freedomland (2006)"))
        assertEquals("Peter Pan", TitleCard.displayTitle("EN: Peter Pan 2003"))
        assertEquals("Peter Pan", TitleCard.displayTitle("4K - Peter Pan [4K] (Hindi)"))
        assertEquals("Up - The Movie", TitleCard.displayTitle("Up - The Movie"))
        assertEquals("2012", TitleCard.displayTitle("2012"))
        assertEquals("(2006)", TitleCard.displayTitle("(2006)"))
        assertEquals("1917", TitleCard.displayTitle("1917 (2019)"))
    }

    @Test fun titleCardPaletteIsStable() {
        val i = TitleCard.paletteIndex("Peter Pan (2003)")
        assertEquals(i, TitleCard.paletteIndex("Peter Pan"))
        assertTrue(i in TitleCard.PALETTE.indices)
    }

    // --- Episodes ---

    @Test fun episodeMarksPreferServerThenLocal() {
        val r = json.decodeFromString(EpisodesResponse.serializer(), """
            {"id":1,"mode":"disk","seasons":[{"season":5,"episodes":[
              {"id":3449230133125834,"episode_num":1,"duration_secs":2673,"still":"https://image.tmdb.org/t/p/w400/x.jpg",
               "progress":{"position":71,"duration":null,"pct":null,"updated_at":1},"watched":false},
              {"id":"998877","episode_num":2,"still":"http://panel/x.jpg","progress":{"position":1200,"duration":2673,"pct":45},"watched":true}
            ]}],"last_episode":null}""")
        val by = EpisodeMetaLogic.byId(r)
        val a = EpisodeMetaLogic.mark(by["3449230133125834"], null, null, null)
        assertEquals("https://image.tmdb.org/t/p/w400/x.jpg", a.still)
        assertEquals(71f / 2673f, a.fraction!!, 0.001f)
        val b = EpisodeMetaLogic.mark(by["998877"], null, null, "https://fallback")
        assertEquals("https://fallback", b.still) // http still is never used
        assertEquals(0.45f, b.fraction!!, 0.001f)
        assertTrue(b.watched)
        val c = EpisodeMetaLogic.mark(null, ProgressEntry(p = 600.0, d = 0.0), 1200.0, null)
        assertEquals(0.5f, c.fraction!!, 0.001f)
        assertNull(EpisodeMetaLogic.mark(null, null, 1200.0, null).fraction)
        // Watched, progress dropped server-side: a stale local position draws no bar.
        val w = EpisodeMetaLogic.byId(json.decodeFromString(EpisodesResponse.serializer(),
            """{"seasons":[{"season":1,"episodes":[{"id":"5","progress":null,"watched":true}]}]}"""))
        assertNull(EpisodeMetaLogic.mark(w["5"], ProgressEntry(p = 600.0, d = 1200.0), null, null).fraction)
    }

    // --- Payload shapes ---

    @Test fun homeCarriesCollectionsAndHeroPreview() {
        val h = json.decodeFromString(HomeResponse.serializer(), """
            {"mode":"movie","hero":[{"id":164188,"name":"Freedomland (2006)","trailer_key":"aCy6_bgJ6-k","preview":"/api/trailer/aCy6_bgJ6-k/preview.mp4"}],
             "rails":[],"collections":{"title":"Collections","total":1235,"items":[
               {"id":263,"name":"The Dark Knight Collection","poster":"https://image.tmdb.org/t/p/w342/o.jpg","count":3,"first_year":2005,"last_year":2012}]}}""")
        assertEquals("aCy6_bgJ6-k", h.hero[0].trailerKey)
        assertEquals(263L, h.collections!!.items[0].id)
        assertEquals(2005, h.collections!!.items[0].firstYear)
        assertNull(json.decodeFromString(HomeResponse.serializer(), """{"mode":"series"}""").collections)
    }

    @Test fun detailCarriesCollectionAndTrailer() {
        val p = json.decodeFromString(PosterResponse.serializer(), """
            {"collection":{"id":263,"name":"The Dark Knight Collection","poster_path":"/o.jpg","poster":"https://image.tmdb.org/t/p/w342/o.jpg","count":3,"url":"/api/collections/263"},
             "trailer":{"key":"lirBhHXvDSg","url":"/api/trailer/lirBhHXvDSg.mp4","preview":"/api/trailer/lirBhHXvDSg/preview.mp4","cached":false}}""")
        assertEquals("/api/collections/263", p.collection!!.url)
        assertEquals(3, p.collection!!.count)
        assertEquals("lirBhHXvDSg", p.trailer!!.key)
        val c = json.decodeFromString(CollectionDetail.serializer(), """
            {"id":263,"name":"The Dark Knight Collection","overview":null,"items":[{"id":493528,"name":"Batman Begins (2005)","year":"2005","rating":7.7,"us_cert":"PG-13","trailer_key":"lirBhHXvDSg"}]}""")
        assertEquals(493528L, c.items[0].id)
        assertEquals(7.7, c.items[0].rating!!, 0.0)
        assertNotNull(c.items[0].usCert)
    }

    @Test fun progressBodyUsesServerFieldNames() {
        assertEquals("""{"position":71.5,"duration":2673.0}""",
            Json.encodeToString(com.khouch.core.data.model.ProgressUpdate.serializer(), com.khouch.core.data.model.ProgressUpdate(71.5, 2673.0)))
    }

    @Test fun previewUrlFromKey() {
        assertEquals("https://k.example/api/trailer/aCy6_bgJ6-k/preview.mp4", Trailers.previewUrl("https://k.example/", "aCy6_bgJ6-k"))
        assertNull(Trailers.previewUrl("https://k.example", "../x"))
        assertNull(Trailers.previewUrl("", "aCy6_bgJ6-k"))
    }
}
