package com.khouch.phone.ui.detail

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EpisodesUnavailableTest {
    @Test fun failedFetchShowsMessage() {
        assertTrue(episodesUnavailable(InfoLoad.FAILED, hasAnyEpisode = false))
        assertTrue(episodesUnavailable(InfoLoad.FAILED, hasAnyEpisode = true))
    }

    @Test fun loadedButEmptyShowsMessage() {
        assertTrue(episodesUnavailable(InfoLoad.LOADED, hasAnyEpisode = false))
    }

    @Test fun normalAndInFlightStatesDoNot() {
        assertFalse(episodesUnavailable(InfoLoad.LOADED, hasAnyEpisode = true))
        assertFalse(episodesUnavailable(InfoLoad.LOADING, hasAnyEpisode = false))
    }
}
