package com.khouch.tv.ui.home

import com.khouch.tv.data.model.HeroItem
import com.khouch.tv.data.model.HomeItem
import com.khouch.tv.data.model.HomeRail
import com.khouch.tv.data.model.HomeResponse
import com.khouch.tv.data.model.UserState
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeMixTest {
    private fun items(n: Int, base: Long = 0) = (1..n).map { HomeItem(id = base + it, name = "t$it") }
    private fun resp(vararg rails: HomeRail, hero: List<HeroItem> = emptyList()) =
        HomeResponse(rails = rails.toList(), hero = hero)

    @Test fun seriesRecencyComesFromLastEpisodeNotTheSeriesId() {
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
        val movie = resp(HomeRail("Continue Watching", 2, items = listOf(HomeItem(2, "m2"), HomeItem(1, "m1"))))
        val series = resp(HomeRail("Continue Watching", 2, items = listOf(HomeItem(50, "s50"), HomeItem(60, "s60"))))
        val c = buildMixedHome(movie, series, homeRecency(state)).continueRail!!
        assertEquals(listOf("series" to 50L, "movie" to 2L, "series" to 60L, "movie" to 1L), c.items.map { it.srcMode to it.id })
        assertEquals(5_000L, homeRecency(state)(HomeItem(50, "s", srcMode = "series")))
        assertEquals(0L, homeRecency(state)(HomeItem(70, "s", srcMode = "series")))
    }

    @Test fun undatableSideAlternatesInsteadOfSinkingBelowTheCap() {
        val movie = items(30, base = 100).reversed().map { it.copy(srcMode = "movie") }
        val series = items(3).map { it.copy(srcMode = "series") }
        val out = mergeByRecency(movie, series, 6) { if (it.srcMode == "movie") it.id else 0L }
        assertEquals(3, out.count { it.srcMode == "series" })
    }

    @Test fun continueMergedCappedWithSeeAll() {
        val movie = resp(HomeRail("Continue Watching", 8, items = items(8)))
        val series = resp(HomeRail("Continue Watching", 8, items = items(8)))  // same ids as movies: must not dedupe
        val m = buildMixedHome(movie, series, recency = { it.id })
        val c = m.continueRail!!
        assertEquals(CONTINUE_CAP + 1, c.items.size)
        assertEquals(MORE_MODE, c.items.last().srcMode)
        assertEquals(setOf("movie", "series"), c.items.dropLast(1).mapNotNull { it.srcMode }.toSet())
    }

    @Test fun historyStartsWithHomesContinueTilesInOrder() {
        fun payload(n: Int) = resp(HomeRail("Continue Watching", n, items = items(n)))
        val recency = { it: com.khouch.tv.data.model.HomeItem -> 100 - it.id }
        val home = buildMixedHome(payload(12), payload(12), recency = recency).continueRail!!.items.dropLast(1)
        // See all fetches the uncapped lists.
        val all = libraryHistory(payload(30), payload(30), recency).first()
        assertEquals(60, all.items.size)
        assertEquals(home.map { it.srcMode to it.id }, all.items.take(home.size).map { it.srcMode to it.id })
    }

    @Test fun underCapNoSeeAll() {
        val m = buildMixedHome(resp(HomeRail("Continue Watching", 3, items = items(3))), null, recency = { it.id })
        assertEquals(3, m.continueRail!!.items.size)
        assertTrue(m.continueRail!!.items.none { it.srcMode == MORE_MODE })
    }

    @Test fun missingPayloadsAreFine() {
        val m = buildMixedHome(null, null, recency = { 0 })
        assertNull(m.hero); assertNull(m.continueRail); assertNull(m.forYou); assertTrue(m.extras.isEmpty())
    }

    @Test fun heroPrefersMovieElseSeries() {
        val h = HeroItem(id = 5, name = "x")
        assertEquals("movie", buildMixedHome(resp(hero = listOf(h)), resp(hero = listOf(h)), { 0 }).heroMode)
        assertEquals("series", buildMixedHome(resp(), resp(hero = listOf(h)), { 0 }).heroMode)
    }

    @Test fun extrasSkipPersonalAndCategoryRails() {
        val movie = resp(
            HomeRail("Watch Later", 1, items = items(1)),
            HomeRail("Mood A", 2, items = items(2)),
            HomeRail("Provider cat", 2, categoryId = "12", items = items(2)),
            HomeRail("Mood B", 2, items = items(2)),
            HomeRail("Mood C", 2, items = items(2)),
            HomeRail("Mood D", 2, items = items(2)),
        )
        val m = buildMixedHome(movie, null, { 0 })
        assertEquals(listOf("Mood A", "Mood B", "Mood C"), m.extras.map { it.title })
    }

    @Test fun interleaveDedupesPerMode() {
        val a = items(3).map { it.copy(srcMode = "movie") }
        val b = items(3).map { it.copy(srcMode = "series") }
        assertEquals(6, interleave(a, b, 10).size)
        assertEquals(4, interleave(a, b, 4).size)
        assertEquals(3, interleave(a, a, 10).size)
    }

    @Test fun libraryRails() {
        val movie = resp(HomeRail("Watch Later", 1, items = items(1)), HomeRail("Favorites", 2, items = items(2)),
            HomeRail("Recently Watched", 1, items = items(1)))
        assertEquals(listOf("Watch Later", "Favorites"), libraryMyList(movie, null).map { it.title })
        assertEquals(1, libraryHistory(movie, null) { 0 }.size)
        assertTrue(libraryMyList(null, null).isEmpty())
        assertNotNull(mergeRail("Favorites", movie, null, 5))
    }
}

class TrailerRailTest {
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

    @Test fun mixedHomeShowsTrailersOnceNotAsAMoodRail() {
        val movie = resp(
            HomeRail(title = "Mood A", items = listOf(tile(5, null))),
            trailers(tile(1, "aaaaaaaaaaa")),
        )
        val m = buildMixedHome(movie, null, recency = { it.id })
        assertNotNull(m.trailers)
        assertTrue(m.extras.none { it.isTrailerRail() })
        assertEquals(listOf("Mood A"), m.extras.map { it.title })
    }

    @Test fun titleFallbackWhenServerSendsNoId() {
        val movie = resp(HomeRail(title = "New trailers", items = listOf(tile(1, "aaaaaaaaaaa"))))
        assertEquals("New trailers", trailerRail(movie, null)!!.title)
    }

    @Test fun perModeHomeDropsUnplayableTilesAndEmptyTrailerRail() {
        val rails = listOf(
            HomeRail(title = "Recently Added", items = listOf(tile(1, null))),
            trailers(tile(2, "aaaaaaaaaaa"), tile(3, null)),
        )
        val out = rails.withPlayableTrailers()
        assertEquals(listOf(listOf(1L), listOf(2L)), out.map { r -> r.items.map { it.id } })
        assertTrue(listOf(trailers(tile(4, null))).withPlayableTrailers().isEmpty())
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
