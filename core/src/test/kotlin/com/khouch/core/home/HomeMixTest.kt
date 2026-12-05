package com.khouch.core.home

import com.khouch.core.data.model.FilterState
import com.khouch.core.data.model.HeroItem
import com.khouch.core.data.model.HomeItem
import com.khouch.core.data.model.HomeRail
import com.khouch.core.data.model.HomeResponse
import com.khouch.core.data.model.Stream
import com.khouch.core.data.model.UserState
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import com.khouch.core.playback.isTrailerRail
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeMixTest {
    private fun items(n: Int, base: Long = 0) = (1..n).map { HomeItem(id = base + it, name = "t$it") }
    private fun resp(vararg rails: HomeRail, hero: List<HeroItem> = emptyList()) =
        HomeResponse(rails = rails.toList(), hero = hero)

    @Test fun continueMergedNewestFirstAndTaggedPerMode() {
        // Server lists are newest-first; recency = id here.
        val movie = resp(HomeRail(T_CONTINUE, 3, items = items(3).reversed()))
        val series = resp(HomeRail(T_CONTINUE, 3, items = items(3, base = 10).reversed()))
        val c = buildMixedHome(movie, series, recency = { it.id }).continueRail!!
        assertEquals(listOf(13L, 12L, 11L, 3L, 2L, 1L), c.items.map { it.id })
        assertEquals(listOf("series", "series", "series", "movie", "movie", "movie"), c.items.map { it.srcMode })
    }

    @Test fun seriesRecencyComesFromLastEpisodeNotTheSeriesId() {
        // Realistic state: movie progress keyed by movie id; series progress keyed by
        // EPISODE id, plus a lastEpisode pointer per series. Series 50 was watched last.
        val state = UserState(
            progress = mapOf(
                "movie:1" to JsonObject(mapOf("p" to JsonPrimitive(100), "t" to JsonPrimitive(1_000L))),
                "movie:2" to JsonObject(mapOf("p" to JsonPrimitive(100), "t" to JsonPrimitive(3_000L))),
                "series:9001" to JsonObject(mapOf("p" to JsonPrimitive(100), "t" to JsonPrimitive(5_000L))),
            ),
            lastEpisode = mapOf(
                "50" to JsonObject(mapOf("episode_id" to JsonPrimitive("9001"), "when" to JsonPrimitive(4_000L))),
                "60" to JsonObject(mapOf("episode_id" to JsonPrimitive("9002"), "when" to JsonPrimitive(2_000L))),
            ),
        )
        val movie = resp(HomeRail(T_CONTINUE, 2, items = listOf(HomeItem(2, "m2"), HomeItem(1, "m1"))))
        val series = resp(HomeRail(T_CONTINUE, 2, items = listOf(HomeItem(50, "s50"), HomeItem(60, "s60"))))
        val c = buildMixedHome(movie, series, homeRecency(state)).continueRail!!
        assertEquals(listOf("series" to 50L, "movie" to 2L, "series" to 60L, "movie" to 1L), c.items.map { it.srcMode to it.id })
        assertEquals(5_000L, homeRecency(state)(HomeItem(50, "s", srcMode = "series")))
        assertEquals(0L, homeRecency(state)(HomeItem(70, "s", srcMode = "series")))
    }

    @Test fun undatableSideAlternatesInsteadOfSinkingBelowTheCap() {
        val movie = items(30, base = 100).reversed()  // all dated
        val series = items(3, base = 0)               // recency unknown (0)
        val out = mergeByRecency(movie.map { it.copy(srcMode = "movie") }, series.map { it.copy(srcMode = "series") }, 6) {
            if (it.srcMode == "movie") it.id else 0L
        }
        assertEquals(3, out.count { it.srcMode == "series" })
    }

    @Test fun continueSameIdInBothModesIsNotDeduped() {
        val m = buildMixedHome(resp(HomeRail(T_CONTINUE, 2, items = items(2))), resp(HomeRail(T_CONTINUE, 2, items = items(2))), { it.id })
        assertEquals(4, m.continueRail!!.items.size)
    }

    @Test fun continueCappedWithoutSeeAllTile() {
        val m = buildMixedHome(resp(HomeRail(T_CONTINUE, 30, items = items(30))), null, { it.id })
        assertEquals(PHONE_CONTINUE_CAP, m.continueRail!!.items.size)
        assertTrue(m.continueRail!!.items.all { it.srcMode == "movie" })
    }

    @Test fun missingPayloadsAreFine() {
        val m = buildMixedHome(null, null, recency = { 0 })
        assertTrue(m.heroes.isEmpty()); assertNull(m.continueRail); assertNull(m.forYou)
        assertTrue(m.rails.isEmpty()); assertEquals(0, m.liveNowSlot)
    }

    @Test fun emptyRailsAreHidden() {
        val movie = resp(HomeRail(T_CONTINUE, 0), HomeRail(T_FORYOU, 0), HomeRail("Mood A", 0))
        assertTrue(buildMixedHome(movie, movie, { 0 }).rails.isEmpty())
    }

    @Test fun railOrderAndLiveSlot() {
        val movie = resp(
            HomeRail("Mood A", 1, items = items(1, 100)),
            HomeRail(T_FAVS, 1, items = items(1, 200)),
            HomeRail(T_LATER, 1, items = items(1, 300)),
            HomeRail(T_FORYOU, 1, items = items(1, 400)),
            HomeRail(T_PICK, 1, items = items(1, 500)),
            HomeRail(T_RECENT, 1, items = items(1, 600)),
            HomeRail(T_CONTINUE, 1, items = items(1, 700)),
            HomeRail("New trailers", categoryId = "__rail-new-trailers", items = listOf(HomeItem(id = 9, name = "x", trailerKey = "aaaaaaaaaaa"))),
        )
        val m = buildMixedHome(movie, null, { 0 })
        assertEquals(
            listOf(T_CONTINUE, T_RECENT, T_PICK, T_FORYOU, "New trailers", T_LATER, T_FAVS, "Mood A"),
            m.rails.map { it.title },
        )
        assertEquals(1, m.liveNowSlot)
        assertEquals(0, buildMixedHome(resp(HomeRail(T_FORYOU, 1, items = items(1))), null, { 0 }).liveNowSlot)
    }

    @Test fun recentDropsTitlesAlreadyInContinue() {
        val movie = resp(HomeRail(T_CONTINUE, 2, items = items(2)), HomeRail(T_RECENT, 3, items = items(3)))
        val series = resp(HomeRail(T_RECENT, 1, items = items(1)))  // series:1 is a different title
        val r = buildMixedHome(movie, series, { 0 }).recent!!
        assertEquals(setOf("movie" to 3L, "series" to 1L), r.items.map { it.srcMode to it.id }.toSet())
        assertNull(buildMixedHome(resp(HomeRail(T_CONTINUE, 1, items = items(1)), HomeRail(T_RECENT, 1, items = items(1))), null, { 0 }).recent)
    }

    @Test fun forYouInterleavesAndSkipsTonightsPick() {
        val movie = resp(HomeRail(T_PICK, 1, items = items(1)), HomeRail(T_FORYOU, 3, items = items(3)))
        val series = resp(HomeRail(T_FORYOU, 2, items = items(2, base = 10)))
        val m = buildMixedHome(movie, series, { 0 })
        assertEquals(listOf("movie" to 1L), m.tonightsPick!!.items.map { it.srcMode to it.id })
        assertEquals(
            listOf("series" to 11L, "movie" to 2L, "series" to 12L, "movie" to 3L),
            m.forYou!!.items.map { it.srcMode to it.id },
        )
    }

    @Test fun extrasSkipPersonalCategoryAndTrailerRails() {
        val movie = resp(
            HomeRail(T_LATER, 1, items = items(1)),
            HomeRail("Mood A", 2, items = items(2)),
            HomeRail("Provider cat", 2, categoryId = "12", items = items(2)),
            HomeRail("Because you watched X", 2, categoryId = "__rail-byw", items = items(2)),
            HomeRail("Mood C", 2, items = items(2)),
            HomeRail("Mood D", 2, items = items(2)),
        )
        val series = resp(HomeRail("Series mood", 1, items = items(1)), HomeRail("Series mood 2", 1, items = items(1)))
        val m = buildMixedHome(movie, series, { 0 })
        assertEquals(listOf("Mood A", "Because you watched X", "Mood C", "Series mood"), m.extras.map { it.title })
        assertEquals("series", m.extras.last().items.first().srcMode)
    }

    @Test fun extrasKeepHousePlusThreeMoviePlusOneSeries() {
        val movie = resp(HomeRail(T_HOUSE, 1, items = items(1)), HomeRail("M1", 1, items = items(1)),
            HomeRail("M2", 1, items = items(1)), HomeRail("M3", 1, items = items(1)), HomeRail("M4", 1, items = items(1)))
            .copy(houseTop10 = HomeRail(T_HOUSE, 1, items = items(1)))
        val series = resp(HomeRail("S1", 1, items = items(1)), HomeRail("S2", 1, items = items(1)))
        assertEquals(listOf(T_HOUSE, "M1", "M2", "M3", "S1"), buildMixedHome(movie, series, { 0 }).extras.map { it.title })
    }

    @Test fun railKeysUniqueWhenTitlesRepeatAcrossModes() {
        val movie = resp(HomeRail("Trending", 1, categoryId = "__rail-t", items = items(1)))
        val series = resp(HomeRail("Trending", 1, categoryId = "__rail-t", items = items(1)))
        val keys = buildMixedHome(movie, series, { 0 }).railKeys
        assertEquals(2, keys.toSet().size)
    }

    @Test fun duplicateTilesWithinARailAreDropped() {
        val movie = resp(HomeRail("Mood", 2, items = listOf(HomeItem(1, "a"), HomeItem(1, "a"))))
        assertEquals(1, buildMixedHome(movie, null, { 0 }).extras.single().items.size)
    }

    @Test fun onNowRailFromLivePayload() {
        val live = resp(HomeRail("Tonight", 1, items = items(1)), HomeRail("On now", 2, items = listOf(
            HomeItem(7, "c7", pickReason = "Match · until 9 PM"), HomeItem(7, "c7"), HomeItem(8, "c8"))))
        assertEquals(listOf(7L, 8L), onNowRail(live).map { it.id })
        assertTrue(onNowRail(resp()).isEmpty()); assertTrue(onNowRail(null).isEmpty())
    }

    @Test fun houseTop10ComesFromTheServerListNotTheTabRails() {
        val list = HomeRail(T_HOUSE, 2, items = listOf(HomeItem(1, "a", rank = 1, mode = "series"), HomeItem(1, "b", rank = 2, mode = "movie")), numbered = true)
        val movie = resp(HomeRail("Mood A", 1, items = items(1)), HomeRail(T_HOUSE, 1, items = items(1))).copy(houseTop10 = list)
        val series = resp(HomeRail(T_HOUSE, 1, items = items(1)))
        val m = buildMixedHome(movie, series, { 0 })
        assertEquals(listOf(T_HOUSE, "Mood A"), m.extras.map { it.title })
        assertEquals(listOf("series", "movie"), m.extras.first().items.map { it.srcMode })
        assertEquals(listOf(1, 2), m.extras.first().items.map { it.rank })
        assertTrue(m.extras.first().numbered)
        assertEquals(listOf("Mood A"), buildMixedHome(movie.copy(houseTop10 = null), series, { 0 }).extras.map { it.title })
    }

    @Test fun interleaveDedupesPerMode() {
        val a = items(3).map { it.copy(srcMode = "movie") }
        val b = items(3).map { it.copy(srcMode = "series") }
        assertEquals(6, interleave(a, b, 10).size)
        assertEquals(4, interleave(a, b, 4).size)
        assertEquals(3, interleave(a, a, 10).size)
    }

    @Test fun heroesAlternateSkipCamAndCap() {
        val movie = resp(hero = listOf(HeroItem(1, "Film (HDCAM)"), HeroItem(2, "Film 2"), HeroItem(3, "Film 3")))
        val series = resp(hero = listOf(HeroItem(1, "Show")))
        val h = mixedHeroes(movie, series)
        assertEquals(listOf("movie" to 2L, "series" to 1L, "movie" to 3L), h.map { it.mode to it.item.id })
        assertEquals(2, mixedHeroes(movie, series, cap = 2).size)
        // Only camera copies: still show one rather than nothing.
        assertEquals(1, mixedHeroes(resp(hero = listOf(HeroItem(1, "A [CAM]"), HeroItem(2, "B (TS)"))), null).size)
        assertTrue(mixedHeroes(null, null).isEmpty())
    }

    @Test fun mergeRailTotalsAndNull() {
        val movie = resp(HomeRail(T_FAVS, 7, items = items(2)))
        assertEquals(7, mergeRail(T_FAVS, movie, null, 5)!!.total)
        assertNull(mergeRail(T_FAVS, null, null, 5))
        assertNotNull(mergeRail(T_FAVS, null, movie, 5))
    }
}

class TrailerMixTest {
    private fun tile(id: Long, key: String?) = HomeItem(id = id, name = "t$id", trailerKey = key)
    private fun resp(vararg rails: HomeRail) = HomeResponse(rails = rails.toList())
    private fun trailers(vararg items: HomeItem) = HomeRail(title = "New trailers", categoryId = "__rail-new-trailers", items = items.toList())

    @Test fun mergesMovieAndSeriesDedupedByKeyAndTagsMode() {
        val movie = resp(trailers(tile(1, "aaaaaaaaaaa"), tile(2, "bbbbbbbbbbb")))
        val series = resp(trailers(tile(9, "aaaaaaaaaaa"), tile(10, "ccccccccccc")))
        val r = trailerRail(movie, series)!!
        assertEquals(listOf("aaaaaaaaaaa", "bbbbbbbbbbb", "ccccccccccc"), r.items.map { it.trailerKey })
        assertEquals(listOf("movie", "movie", "series"), r.items.map { it.srcMode })
        assertTrue(r.isTrailerRail())
    }

    @Test fun dropsUnplayableTilesAndHidesWhenEmpty() {
        assertNull(trailerRail(resp(trailers(tile(1, null), tile(2, "no good"))), null))
        assertNull(trailerRail(null, null))
        assertEquals(1, trailerRail(resp(trailers(tile(1, null), tile(2, "bbbbbbbbbbb"))), null)!!.items.size)
    }

    @Test fun trailersShownOnceNotAsAMoodRail() {
        val movie = resp(HomeRail(title = "Mood A", items = listOf(tile(5, null))), trailers(tile(1, "aaaaaaaaaaa")))
        val m = buildMixedHome(movie, null, recency = { it.id })
        assertNotNull(m.trailers)
        assertTrue(m.extras.none { it.isTrailerRail() })
        assertEquals(listOf("Mood A"), m.extras.map { it.title })
    }
}

class LiveNowPicksTest {
    private fun ch(id: Long, epg: String? = "e$id", tags: List<String> = emptyList()) =
        Stream(id = id, name = "c$id", epgChannelId = epg, tags = tags)

    @Test fun guideChannelsOnlyFavouritesFirstCapped() {
        val all = listOf(ch(1), ch(2, epg = null), ch(3), ch(4), ch(5))
        assertEquals(listOf(4L, 1L, 3L), liveNowPicks(all, favs = setOf(4L, 2L), filter = null, max = 3).map { it.id })
    }

    @Test fun onboardedGroupsNarrowThePool() {
        val all = listOf(ch(1, tags = listOf("hindi")), ch(2, tags = listOf("tamil")))
        val f = FilterState(onboarded = true, groups = mapOf("live" to listOf("hindi")))
        assertEquals(listOf(1L), liveNowPicks(all, emptySet(), f).map { it.id })
        // No channel in the chosen groups: fall back to everything.
        val none = FilterState(onboarded = true, groups = mapOf("live" to listOf("urdu")))
        assertEquals(2, liveNowPicks(all, emptySet(), none).size)
        // Not onboarded: groups ignored.
        assertEquals(2, liveNowPicks(all, emptySet(), f.copy(onboarded = false)).size)
    }

    @Test fun surroundRailIsAddedAfterExtrasNotDuplicated() {
        fun items(n: Int, base: Long) = (1..n).map { HomeItem(id = base + it, name = "t$it") }
        val sur = HomeRail("Surround sound", 30, categoryId = SURROUND_RAIL_ID, items = items(3, 500))
        val curated = (1..5).map { HomeRail("Mood $it", 4, items = items(4, it * 10L)) }
        val movie = HomeResponse(rails = listOf(sur) + curated) // first: would be curated without the exclusion
        val home = buildMixedHome(movie, null, { 0L })
        val titles = home.extras.map { it.title }
        assertEquals("Surround sound", titles.last())
        assertEquals(1, titles.count { it == "Surround sound" })
        assertTrue(home.extras.last().items.all { it.srcMode == "movie" })
        assertNull(surroundRail(HomeResponse(rails = listOf(sur.copy(items = emptyList())))))
        assertNull(surroundRail(null))
    }
}
