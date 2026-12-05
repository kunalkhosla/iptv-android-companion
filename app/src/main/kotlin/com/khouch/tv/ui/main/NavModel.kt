package com.khouch.tv.ui.main

import com.khouch.tv.data.model.Profile

// Pure navigation model for the top bar and the Library hub (unit-tested).

data class NavTab(val id: String, val label: String)

fun isKidProfile(p: Profile?): Boolean = p?.kidsBirthYear != null

/** Top bar tabs. Kids never see Live. */
fun navTabs(kid: Boolean): List<NavTab> = buildList {
    add(NavTab("home", "Home"))
    add(NavTab("movie", "Movies"))
    add(NavTab("series", "Series"))
    if (!kid) add(NavTab("live", "Live"))
    add(NavTab("library", "Library"))
}

/** Library sections. Downloads (on disk) is adult-only and needs the disk feature. */
fun libraryTabs(kid: Boolean, diskEnabled: Boolean): List<NavTab> = buildList {
    add(NavTab("mylist", "My List"))
    if (!kid && diskEnabled) add(NavTab("downloads", "Downloads"))
    add(NavTab("history", "History"))
}

/** BACK from Home exits (null); from any other tab goes to Home. */
fun backTarget(current: String): String? = if (current == "home") null else "home"

/** A saved tab id may no longer exist (e.g. kid profile after "live"); fall back to Home. */
fun resolveTab(saved: String, tabs: List<NavTab>): String =
    if (tabs.any { it.id == saved }) saved else "home"
