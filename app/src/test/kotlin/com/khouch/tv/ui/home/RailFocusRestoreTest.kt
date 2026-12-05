package com.khouch.tv.ui.home

import com.khouch.tv.data.model.HomeItem
import com.khouch.tv.data.model.HomeRail
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RailFocusRestoreTest {
    private val rows = listOf(
        "cw" to listOf("movie:1", "series:2"),
        "42" to listOf("movie:10", "movie:11", "movie:12"),
        "empty" to emptyList(),
    )

    @Test fun nothingRemembered() {
        assertNull(resolveRailRestore(null, rows))
    }

    @Test fun findsRailAndTileByKey() {
        assertEquals(RailRestore(1, "42", "movie:12"), resolveRailRestore(RailFocusMemo("42", "movie:12", 2), rows))
    }

    @Test fun tileFoundByKeyAfterReorder() {
        // Continue Watching refreshed after playback: the tile moved to the front.
        val reordered = listOf("cw" to listOf("series:2", "movie:1"))
        assertEquals(RailRestore(0, "cw", "series:2"), resolveRailRestore(RailFocusMemo("cw", "series:2", 1), reordered))
    }

    @Test fun refreshedRailYieldsTheTileKeyWhereverItMoved() {
        // The server reshuffles a rail per visit: BACK after the home cache expired gets the
        // remembered tile at another index. The restore names the tile, not its old slot.
        val shuffled = listOf("cw" to listOf("movie:1"), "42" to listOf("movie:12", "movie:10", "movie:11"))
        assertEquals(RailRestore(1, "42", "movie:11"), resolveRailRestore(RailFocusMemo("42", "movie:11", 1), shuffled))
    }

    @Test fun missingTileFallsBackToClampedIndex() {
        assertEquals(RailRestore(1, "42", "movie:11"), resolveRailRestore(RailFocusMemo("42", "movie:99", 1), rows))
        assertEquals(RailRestore(1, "42", "movie:12"), resolveRailRestore(RailFocusMemo("42", "movie:99", 7), rows))
    }

    @Test fun goneOrEmptyRailMeansTop() {
        assertNull(resolveRailRestore(RailFocusMemo("gone", "movie:1", 0), rows))
        assertNull(resolveRailRestore(RailFocusMemo("empty", "movie:1", 0), rows))
    }

    @Test fun restoreRowsUseCategoryThenTitleAndSrcModeKeys() {
        val rails = listOf(
            HomeRail(title = "Action", categoryId = "42", items = listOf(HomeItem(id = 7, name = "t", srcMode = "movie"))),
            HomeRail(title = "Continue Watching", items = listOf(HomeItem(id = 8, name = "t", srcMode = "series"))),
        )
        assertEquals(
            listOf("42#0" to listOf("movie:7"), "Continue Watching#0" to listOf("series:8")),
            rails.restoreRows(),
        )
    }

    @Test fun memoryTracksTileAndHero() {
        val rail = HomeRail(title = "Action", categoryId = "42", items = listOf(HomeItem(id = 7, name = "t", srcMode = "movie"), HomeItem(id = 9, name = "t", srcMode = "movie")))
        val m = RailFocusMemory()
        m.onTileFocused("42#0", rail.items[1].tileKey(), 1)
        assertEquals(RailFocusMemo("42#0", "movie:9", 1), m.memo)
        m.onHeroFocused()
        assertNull(m.memo)
    }

    @Test fun mixedHomeLazyIndexAccountsForHeroAndLiveNow() {
        assertEquals(1, mixedRailLazyIndex(0, hasHero = true, kid = false))
        assertEquals(3, mixedRailLazyIndex(1, hasHero = true, kid = false)) // hero, rail0, live-now, rail1
        assertEquals(1, mixedRailLazyIndex(1, hasHero = false, kid = true))
        assertEquals(2, mixedRailLazyIndex(2, hasHero = false, kid = true))
    }

    @Test fun occurrenceKeysCountDuplicates() {
        assertEquals(listOf("a#0", "b#0", "a#1"), occurrenceKeys(listOf("a", "b", "a")))
    }

    @Test fun rowKeysStableAcrossInsertRemoveReorder() {
        val before = occurrenceKeys(listOf("action", "comedy", "drama"))
        // Continue Watching appears at the top: the other rows keep their keys.
        val inserted = occurrenceKeys(listOf("cw", "action", "comedy", "drama"))
        assertEquals(before, inserted.drop(1))
        // A row disappears: the rest keep theirs.
        assertEquals(listOf("action#0", "drama#0"), occurrenceKeys(listOf("action", "drama")))
        // Reordered: same set of keys, each row keeps its own.
        assertEquals(setOf("action#0", "comedy#0", "drama#0"), occurrenceKeys(listOf("drama", "action", "comedy")).toSet())
    }

    @Test fun duplicateRailKeysRestoreTheRightOccurrence() {
        val rails = listOf(
            HomeRail(title = "Picks", items = listOf(HomeItem(id = 1, name = "t", srcMode = "movie"))),
            HomeRail(title = "Picks", items = listOf(HomeItem(id = 2, name = "t", srcMode = "movie"))),
        )
        assertEquals(RailRestore(1, "Picks#1", "movie:2"), resolveRailRestore(RailFocusMemo("Picks#1", "movie:2", 0), rails.restoreRows()))
    }

    @Test fun homeRailsLazyIndexCountsHeroLanguagesAndChips() {
        assertEquals(3, homeRailLazyIndex(0, hasHero = true, hasLangTiles = true))
        assertEquals(4, homeRailLazyIndex(2, hasHero = false, hasLangTiles = true))
        assertEquals(1, homeRailLazyIndex(0, hasHero = false, hasLangTiles = false))
    }
}
