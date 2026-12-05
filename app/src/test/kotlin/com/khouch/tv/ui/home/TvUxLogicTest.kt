package com.khouch.tv.ui.home

import com.khouch.tv.data.model.HeroItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TvUxLogicTest {
    @Test fun languageTilesDefaultIsAllFour() {
        assertEquals(listOf("hindi", "punjabi", "urdu", "english"), languageTiles(false, emptySet(), null).map { it.key })
    }

    @Test fun languageTilesRespectOnboardingAndServer() {
        assertEquals(listOf("hindi", "english"), languageTiles(true, setOf("hindi", "english", "tamil"), null).map { it.key })
        assertEquals(listOf("hindi", "urdu"), languageTiles(false, emptySet(), setOf("hindi", "urdu")).map { it.key })
        // Onboarded with no stored groups = no restriction.
        assertEquals(4, languageTiles(true, emptySet(), emptySet()).size)
        assertTrue(languageTiles(true, setOf("tamil"), null).isEmpty())
    }

    @Test fun kidsTilesAreLarger() {
        assertEquals(176, posterTileWidthDp(true))
        assertEquals(136, posterTileWidthDp(false))
    }

    @Test fun camTitles() {
        assertTrue(isCamTitle("Some Movie (CAM)"))
        assertTrue(isCamTitle("Some Movie [HDCAM]"))
        assertTrue(isCamTitle("Some Movie (TS)"))
        assertTrue(isCamTitle("Some Movie (HD-TS) 2024"))
        assertFalse(isCamTitle("Camelot"))
        assertFalse(isCamTitle("The Cam Girl"))
        assertFalse(isCamTitle("Tsunami (2020)"))
    }

    @Test fun heroSkipsCamAndPrefersBackdrop() {
        val cam = HeroItem(1, "A (CAM)", backdrop = "x")
        val noBd = HeroItem(2, "B")
        val bd = HeroItem(3, "C", backdrop = "y")
        assertEquals(3L, pickHero(listOf(cam, noBd, bd))?.id)
        assertEquals(2L, pickHero(listOf(cam, noBd))?.id)
        assertEquals(1L, pickHero(listOf(cam))?.id)
        assertNull(pickHero(emptyList()))
    }

    @Test fun restoreTileKey() {
        val keys = listOf("movie:1", "movie:2", "movie:3")
        assertEquals("movie:2", restoreTileKey("a", "movie:2", 0, "a", keys)) // by key, not the stale index
        assertEquals("movie:3", restoreTileKey("a", "movie:9", 30, "a", keys)) // gone: clamped index
        assertEquals("movie:1", restoreTileKey("a", null, 0, "a", keys))
        assertNull(restoreTileKey("a", "movie:2", 1, "b", keys))
        assertNull(restoreTileKey(null, "movie:2", 1, "a", keys))
        assertNull(restoreTileKey("a", "movie:2", 1, "a", emptyList()))
    }

    @Test fun keepRowPositionHoldsTheFocusedTileInItsColumn() {
        val old = listOf("a", "b", "c", "d", "e", "f")
        // Rotated by one (the server's per-visit shuffle): "d" was 2 columns right of the first
        // visible tile ("b"), so the row starts 2 before d's new index.
        val rotated = listOf("b", "c", "d", "e", "f", "a")
        assertEquals(RowAnchor(0, true), keepRowPosition(old, rotated, "d", oldFirst = 1))
        assertEquals(RowAnchor(1, true), keepRowPosition(old, rotated, "e", oldFirst = 2))
        assertEquals(RowAnchor(4, true), keepRowPosition(old, listOf("x", "y", "z") + old, "d", oldFirst = 1)) // 3 tiles inserted in front
        // Moved to the front: can't keep the column, start at 0 with no offset.
        assertEquals(RowAnchor(0, false), keepRowPosition(old, listOf("e", "a", "b", "c", "d", "f"), "e", oldFirst = 3))
        // Unfocused row: keep the index position (clamped), not the first tile's key.
        assertEquals(RowAnchor(2, true), keepRowPosition(old, rotated, null, oldFirst = 2))
        assertEquals(RowAnchor(2, true), keepRowPosition(old, listOf("a", "b", "c"), null, oldFirst = 4))
        // Unchanged or empty: LazyRow's own behaviour.
        assertNull(keepRowPosition(old, old, "d", 1))
        assertNull(keepRowPosition(old, emptyList(), "d", 1))
    }

    @Test fun keepRowPositionRefocusesTheTileAtTheOldIndexWhenTheFocusedOneLeft() {
        val old = listOf("a", "b", "c", "d", "e", "f")
        // "d" (index 3) dropped out (watched, removed from My List): "e" takes its slot.
        assertEquals(RowAnchor(1, true, "e"), keepRowPosition(old, listOf("a", "b", "c", "e", "f"), "d", oldFirst = 1))
        // The row shrank past it: the last tile.
        assertEquals(RowAnchor(0, true, "b"), keepRowPosition(old, listOf("a", "b"), "d", oldFirst = 2))
    }

    @Test fun revealDeltaMovesTheLeastToShowTheWholeRow() {
        assertEquals(0, revealDelta(100, 400, 0, 1000))
        assertEquals(150, revealDelta(800, 1150, 0, 1000)) // half under the bottom edge
        assertEquals(-40, revealDelta(-40, 260, 0, 1000)) // clipped at the top
        assertEquals(-40, revealDelta(-40, 1100, 0, 1000)) // taller than the screen: top first
    }

    @Test fun resolveTileIndexFollowsTheKey() {
        val keys = listOf("movie:3", "movie:1", "movie:2")
        assertEquals(2, resolveTileIndex(keys, "movie:2", 1)) // the tile moved: follow it
        assertEquals(1, resolveTileIndex(keys, "movie:9", 1)) // gone: the old index
        assertEquals(2, resolveTileIndex(keys, null, 7)) // clamped
        assertEquals(0, resolveTileIndex(keys, null, -1))
        assertNull(resolveTileIndex(emptyList(), "movie:1", 0))
    }
}
