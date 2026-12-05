package com.khouch.tv.ui.live

import android.view.KeyEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ChannelSurfTest {
    private val all: (Long) -> Boolean = { true }

    @Test fun favouritesFirstThenRecentsWithoutDuplicates() {
        val list = zapList(listOf(5L, 2L, 9L), listOf(7L, 2L, 8L, 7L, 5L), all)
        assertEquals(listOf(5L, 2L, 9L, 7L, 8L), list)
    }

    @Test fun dropsUnknownIdsAndCapsRecents() {
        val known = setOf(1L, 2L, 3L, 4L, 5L, 6L)
        val list = zapList(listOf(1L, 99L, 2L), listOf(3L, 98L, 4L, 5L, 6L), { it in known }, recentsMax = 2)
        assertEquals(listOf(1L, 2L, 3L, 4L), list)
    }

    @Test fun duplicateFavouritesCollapse() {
        assertEquals(listOf(1L, 2L), zapList(listOf(1L, 2L, 1L), emptyList(), all))
    }

    @Test fun stepWrapsBothWays() {
        val l = listOf(10L, 20L, 30L)
        assertEquals(20L, zapStep(l, 10L, +1))
        assertEquals(10L, zapStep(l, 30L, +1))
        assertEquals(30L, zapStep(l, 10L, -1))
        assertEquals(20L, zapStep(l, 30L, -1))
    }

    @Test fun currentOutsideListEntersAtTheEnds() {
        val l = listOf(10L, 20L, 30L)
        assertEquals(10L, zapStep(l, 99L, +1))
        assertEquals(30L, zapStep(l, 99L, -1))
    }

    @Test fun nowhereToGo() {
        assertNull(zapStep(emptyList(), 1L, +1))
        assertNull(zapStep(listOf(1L), 1L, +1))
        assertNull(zapStep(listOf(1L, 2L), 1L, 0))
        assertEquals(1L, zapStep(listOf(1L), 5L, -1))
    }

    @Test fun neighboursAreNextAndPrevious() {
        assertEquals(listOf(20L, 40L), zapNeighbours(listOf(10L, 20L, 30L, 40L), 10L))
        assertEquals(listOf(20L), zapNeighbours(listOf(10L, 20L), 10L))
        assertEquals(emptyList<Long>(), zapNeighbours(listOf(10L), 10L))
    }

    @Test fun digitsPickNthFavourite() {
        val favs = listOf(4L, 8L, 15L)
        assertEquals(4L, favouriteForDigit(favs, 1))
        assertEquals(15L, favouriteForDigit(favs, 3))
        assertNull(favouriteForDigit(favs, 4))
        assertNull(favouriteForDigit(favs, 0))
        assertNull(favouriteForDigit(favs, 10))
    }

    @Test fun favouriteSlotIsOneBased() {
        assertEquals(2, favouriteSlot(listOf(4L, 8L), 8L))
        assertNull(favouriteSlot(listOf(4L, 8L), 9L))
    }

    @Test fun keyCodesMapToDigits() {
        assertEquals(1, digitForKeyCode(KeyEvent.KEYCODE_1))
        assertEquals(9, digitForKeyCode(KeyEvent.KEYCODE_9))
        assertEquals(0, digitForKeyCode(KeyEvent.KEYCODE_0))
        assertEquals(5, digitForKeyCode(KeyEvent.KEYCODE_NUMPAD_5))
        assertNull(digitForKeyCode(KeyEvent.KEYCODE_DPAD_UP))
    }

    @Test fun digitsAndSlotsIgnoreDuplicateFavourites() {
        val favs = listOf(4L, 4L, 8L)
        assertEquals(8L, favouriteForDigit(favs, 2))
        assertEquals(2, favouriteSlot(favs, 8L))
    }

    private fun s(id: Long, cat: String?) = com.khouch.tv.data.model.Stream(id = id, name = "c$id", categoryId = cat)

    @Test fun categoryFallbackStaysInCategory() {
        val all = listOf(s(1, "a"), s(2, "b"), s(3, "a"), s(4, "a"), s(5, null))
        assertEquals(listOf(1L, 3L, 4L), categoryFallback(all, 3L))
        assertEquals(emptyList<Long>(), categoryFallback(all, 5L))
        assertEquals(emptyList<Long>(), categoryFallback(all, 99L))
    }

    @Test fun categoryFallbackCapsAroundCurrent() {
        val all = (1L..200L).map { s(it, "a") }
        val w = categoryFallback(all, 100L, cap = 50)
        assertEquals(50, w.size)
        assertEquals(true, 100L in w)
        assertEquals(1L, categoryFallback(all, 1L, cap = 50).first())
        assertEquals(200L, categoryFallback(all, 200L, cap = 50).last())
    }

    @Test fun pickPrefersCoreAndOnlyCachesUsableLists() {
        assertEquals(ZapPick(listOf(1L, 2L), true), pickZapList(listOf(1L, 2L)) { error("not needed") })
        assertEquals(ZapPick(listOf(7L, 8L, 9L), true), pickZapList(listOf(1L)) { listOf(7L, 8L, 9L) })
        // Index not loaded yet: nothing usable, must not be cached.
        assertEquals(false, pickZapList(emptyList()) { emptyList() }.cacheable)
        assertEquals(ZapPick(listOf(1L), false), pickZapList(listOf(1L)) { emptyList() })
    }

    @Test fun epgCacheTtlAndRetry() {
        val c = com.khouch.tv.ui.guide.GuideEpgCache
        assertEquals(true, c.needsFetch(null, 0L))
        assertEquals(false, c.needsFetch(1_000L to true, 1_000L + c.EPG_TTL_MS - 1))
        assertEquals(true, c.needsFetch(1_000L to true, 1_000L + c.EPG_TTL_MS))
        assertEquals(false, c.needsFetch(1_000L to false, 1_000L + c.EPG_RETRY_MS - 1))
        assertEquals(true, c.needsFetch(1_000L to false, 1_000L + c.EPG_RETRY_MS))
    }
}
