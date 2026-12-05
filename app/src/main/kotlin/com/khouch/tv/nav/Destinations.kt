package com.khouch.tv.nav

import com.khouch.tv.data.repo.KhouchRepository

object Routes {
    // Splash is the initial route — renders an empty themed background
    // while a LaunchedEffect runs startDestinationFor() off the main
    // thread. Avoids blocking the activity start on a network /api/login
    // round trip (which used to add ~5-7 seconds to cold-launch on a
    // first-install device whose session had expired).
    const val Splash = "splash"
    const val ServerUrl = "server-url"
    const val Login = "login"
    const val Profile = "profile"
    const val Main = "main"
    // startAt (ms, -1 = none): an exact start that wins over the saved progress (a tile
    // preview handed over to the player at its current spot).
    const val Player = "player/{mode}/{streamId}/{ext}?parentId={parentId}&fromStart={fromStart}&startAt={startAt}"
    fun player(mode: String, streamId: Long, ext: String, parentId: Int = 0, fromStart: Boolean = false, startAtMs: Long = -1L) =
        "player/$mode/$streamId/$ext?parentId=$parentId&fromStart=$fromStart&startAt=$startAtMs"
    const val MovieDetail = "movie/{id}"
    fun movieDetail(id: Int) = "movie/$id"
    const val SeriesDetail = "series/{id}"
    fun seriesDetail(id: Int) = "series/$id"
    const val DiskSeriesDetail = "disk-series/{id}"
    fun diskSeriesDetail(id: Long) = "disk-series/$id"
    const val Search = "search"
    const val MovieNight = "movie-night"
    const val Settings = "settings"
    const val Person = "person/{name}"
    const val Collection = "collection/{id}?name={name}"
    fun collection(id: Long, name: String) = "collection/$id?name=${java.net.URLEncoder.encode(name, "UTF-8")}"
    fun person(name: String) = "person/${java.net.URLEncoder.encode(name, "UTF-8")}"
}

suspend fun startDestinationFor(repo: KhouchRepository): String {
    // Sign in with what this device has (a saved or build-embedded login) so a
    // family TV never sees the username/password screen again.
    if (!repo.hasSession()) repo.autoLogin()
    val serverConfigured = repo.currentServerUrl().isNotBlank()
    if (!serverConfigured) return Routes.ServerUrl
    if (!repo.hasSession()) return Routes.Login
    if (!repo.hasProfile()) return Routes.Profile
    // A fresh launch locks parent profiles again.
    if (!com.khouch.tv.data.api.ProfileLock.somethingPlaying()) repo.lockProfile()
    if (repo.profileLocked()) return Routes.Profile
    // Those calls may have found the session dead and unrenewable.
    if (!repo.hasSession()) return Routes.Login
    return Routes.Main
}
