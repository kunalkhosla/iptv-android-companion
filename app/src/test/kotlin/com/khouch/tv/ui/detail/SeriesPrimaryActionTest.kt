package com.khouch.tv.ui.detail

import org.junit.Assert.assertEquals
import org.junit.Test

class SeriesPrimaryActionTest {
    private fun act(load: InfoLoad, cont: Boolean = false, first: Boolean = false, ready: Boolean = true) =
        seriesPrimaryAction(load, cont, first, ready)

    @Test fun loadingWhileInfoInFlight() {
        assertEquals(SeriesPrimary.LOADING, act(InfoLoad.LOADING))
        assertEquals(SeriesPrimary.LOADING, act(InfoLoad.LOADING, first = true))
    }

    @Test fun failedInfoIsUnavailableNotLoading() {
        // The Koffee with Karan bug: info 500 → button stuck on "Loading…".
        assertEquals(SeriesPrimary.UNAVAILABLE, act(InfoLoad.FAILED))
        assertEquals(SeriesPrimary.UNAVAILABLE, act(InfoLoad.FAILED, ready = false))
    }

    @Test fun loadedWithNoEpisodesIsUnavailable() {
        assertEquals(SeriesPrimary.UNAVAILABLE, act(InfoLoad.LOADED, first = false))
        assertEquals(SeriesPrimary.UNAVAILABLE, act(InfoLoad.LOADED, first = false, ready = false))
    }

    @Test fun continueWins() {
        assertEquals(SeriesPrimary.CONTINUE, act(InfoLoad.LOADED, cont = true, first = true))
        assertEquals(SeriesPrimary.CONTINUE, act(InfoLoad.LOADED, cont = true, first = true, ready = false))
    }

    @Test fun playFirstOnlyOnceUserStateReady() {
        assertEquals(SeriesPrimary.PLAY_FIRST, act(InfoLoad.LOADED, first = true, ready = true))
        // Bootstrap still in flight: a saved Resume may be about to land.
        assertEquals(SeriesPrimary.LOADING, act(InfoLoad.LOADED, first = true, ready = false))
    }
}
