package com.khouch.tv.nav

import com.khouch.tv.BuildConfig
import com.khouch.tv.data.auth.CredentialStore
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
    const val Player = "player/{mode}/{streamId}/{ext}?parentId={parentId}&fromStart={fromStart}"
    fun player(mode: String, streamId: Int, ext: String, parentId: Int = 0, fromStart: Boolean = false) =
        "player/$mode/$streamId/$ext?parentId=$parentId&fromStart=$fromStart"
    const val MovieDetail = "movie/{id}"
    fun movieDetail(id: Int) = "movie/$id"
    const val SeriesDetail = "series/{id}"
    fun seriesDetail(id: Int) = "series/$id"
    const val Search = "search"
    const val Settings = "settings"
    const val Person = "person/{name}"
    fun person(name: String) = "person/${java.net.URLEncoder.encode(name, "UTF-8")}"
}

suspend fun startDestinationFor(repo: KhouchRepository, credentialStore: CredentialStore): String {
    // If we have a session cookie, no need to re-login. Otherwise,
    // silently run /api/login using whatever credentials we have —
    // cached from a previous manual Login (so returning users never
    // see the username/password screen again after a session expiry),
    // falling back to build-embedded creds for a build that bakes them
    // in. Neither present just falls through to the normal Login flow.
    if (!repo.hasSession()) {
        val cached = credentialStore.get()
        val user = cached?.user ?: BuildConfig.AUTO_LOGIN_USER
        val pass = cached?.pass ?: BuildConfig.AUTO_LOGIN_PASS
        if (user.isNotBlank() && pass.isNotBlank()) {
            runCatching { repo.login(user, pass) }
        }
    }
    val serverConfigured = repo.currentServerUrl().isNotBlank()
    if (!serverConfigured) return Routes.ServerUrl
    if (!repo.hasSession()) return Routes.Login
    if (!repo.hasProfile()) return Routes.Profile
    return Routes.Main
}
