package com.khouch.tv.ui.main

import com.khouch.tv.data.model.Profile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NavModelTest {
    @Test fun adultTabs() {
        assertEquals(listOf("home", "movie", "series", "live", "library"), navTabs(false).map { it.id })
    }
    @Test fun kidsHideLive() {
        assertEquals(listOf("home", "movie", "series", "library"), navTabs(true).map { it.id })
    }
    @Test fun libraryKidsHideDownloads() {
        assertEquals(listOf("mylist", "downloads", "history"), libraryTabs(false, true).map { it.id })
        assertEquals(listOf("mylist", "history"), libraryTabs(false, false).map { it.id })
        assertEquals(listOf("mylist", "history"), libraryTabs(true, true).map { it.id })
    }
    @Test fun backBehaviour() {
        assertNull(backTarget("home"))
        assertEquals("home", backTarget("library"))
        assertEquals("home", backTarget("live"))
    }
    @Test fun kidDetectionAndResolve() {
        assertTrue(isKidProfile(Profile("a", "A", kidsBirthYear = 2016)))
        assertFalse(isKidProfile(Profile("a", "A")))
        assertFalse(isKidProfile(null))
        assertEquals("home", resolveTab("live", navTabs(true)))
        assertEquals("live", resolveTab("live", navTabs(false)))
    }
}
