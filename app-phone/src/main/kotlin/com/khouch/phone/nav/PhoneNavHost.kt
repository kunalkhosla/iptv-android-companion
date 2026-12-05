package com.khouch.phone.nav

import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.DisposableEffect
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.runtime.collectAsState
import androidx.navigation.compose.currentBackStackEntryAsState
import kotlinx.coroutines.launch
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.khouch.core.data.api.AuthEvents
import com.khouch.core.data.repo.KhouchRepository
import com.khouch.phone.ui.category.CategoryAction
import com.khouch.phone.ui.category.CategoryScreen
import com.khouch.phone.ui.detail.MovieDetailScreen
import com.khouch.phone.ui.detail.SeriesDetailScreen
import com.khouch.phone.ui.downloads.DownloadsScreen
import com.khouch.phone.ui.home.HomeAction
import com.khouch.phone.ui.home.HomeScreen
import com.khouch.phone.ui.login.LoginScreen
import com.khouch.phone.ui.login.ServerUrlScreen
import com.khouch.phone.cast.showsController
import com.khouch.phone.ui.profile.ProfilePickerScreen
import com.khouch.phone.ui.search.SearchScreen
import com.khouch.phone.ui.settings.SettingsScreen
import androidx.lifecycle.repeatOnLifecycle
import org.koin.compose.koinInject

object Routes {
    const val ServerUrl   = "server-url"
    const val Login       = "login"
    const val Profile     = "profile"
    const val Home        = "home"
    const val Search      = "search"
    const val MovieNight  = "movie-night"
    const val Settings    = "settings"
    const val Downloads   = "downloads"
    const val MovieDetail = "detail/movie/{id}?name={name}"
    const val SeriesDetail = "detail/series/{id}?name={name}"
    const val DiskSeriesDetail = "detail/disk-series/{id}?name={name}"
    const val Category    = "category/{mode}/{categoryId}?title={title}"
    const val Player      = "player/{mode}/{streamId}/{ext}?parentId={parentId}&fromStart={fromStart}&local={local}&at={at}&startAt={startAt}"
    const val Remote      = "remote/{deviceId}"
    fun remote(deviceId: String) = "remote/$deviceId"
    const val CastController = "cast-controller"
    const val Person      = "person/{name}"
    const val Collection  = "collection/{id}?name={name}"
    fun collection(id: Long, name: String) =
        "collection/$id?name=${java.net.URLEncoder.encode(name, "UTF-8")}"
    fun movieDetail(id: Int, name: String) =
        "detail/movie/$id?name=${java.net.URLEncoder.encode(name, "UTF-8")}"
    fun seriesDetail(id: Int, name: String) =
        "detail/series/$id?name=${java.net.URLEncoder.encode(name, "UTF-8")}"
    fun diskSeriesDetail(id: Long, name: String) =
        "detail/disk-series/$id?name=${java.net.URLEncoder.encode(name, "UTF-8")}"
    fun person(name: String) = "person/${java.net.URLEncoder.encode(name, "UTF-8")}"
    fun category(mode: String, categoryId: String, title: String) =
        "category/$mode/${java.net.URLEncoder.encode(categoryId, "UTF-8")}" +
        "?title=${java.net.URLEncoder.encode(title, "UTF-8")}"
    // local = play on the phone even while a Cast session is connected
    // ("Play on this phone" from the cast controller).
    fun player(mode: String, streamId: Long, ext: String, parentId: Int = 0, fromStart: Boolean = false, local: Boolean = false, at: Long = 0L, startAtMs: Long = -1L) =
        "player/$mode/$streamId/$ext?parentId=$parentId&fromStart=$fromStart&local=$local&at=$at&startAt=$startAtMs"
}

fun goToLogin(navController: androidx.navigation.NavController) {
    navController.navigate(Routes.Login) { popUpTo(0) { inclusive = true } }
}

@Composable
fun PhoneNavHost() {
    val repo: KhouchRepository = koinInject()
    val navController = rememberNavController()
    var startDest by remember { mutableStateOf<String?>(null) }
    // Profile is reached two ways: first login (no profile yet — Back
    // should fall through to exit-app, there's nothing to cancel back
    // to) and Settings -> Switch profile (a profile IS already active —
    // Back should cancel back to Home, not exit). This flag is only
    // ever flipped true by onSwitchProfile below, so it stays a
    // reliable proxy for "did we arrive via switch" for the rest of
    // this NavHost's lifetime. rememberSaveable (not remember) because
    // process death while sitting on the switch-profile picker is
    // common on phones (backgrounding, low-RAM reclaim) and Nav-Compose
    // restores straight back onto Routes.Profile — a plain remember
    // would silently go back to false and reintroduce the exit-app bug.
    var switchingProfile by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        // A 401 mid-switch (e.g. session expiry while the picker's own
        // GET /api/profiles is in flight) routes here too — clear the
        // flag so a subsequent genuine first-login doesn't inherit a
        // stale "came from switch" state and wire onBack when there's
        // no active profile to cancel back to.
        // A 401 from the startup bootstrap fires before the NavHost (and its
        // graph) exists; navigate() would crash then, so just start on Login.
        AuthEvents.needsLogin.collect {
            switchingProfile = false
            if (startDest == null || navController.currentBackStackEntry == null) startDest = Routes.Login
            else goToLogin(navController)
        }
    }

    // Download feedback from anywhere in the app: the server's first answer
    // ("waiting for the TV to finish", "queued (#2)") and failures with a reason.
    val downloads: com.khouch.core.data.downloads.DownloadsRepo = koinInject()
    val appCtx = androidx.compose.ui.platform.LocalContext.current.applicationContext
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(lifecycle) {
        // Only while the app is on screen (the row keeps the state otherwise).
        lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.STARTED) {
            downloads.events.collect { msg ->
                android.widget.Toast.makeText(appCtx, msg, android.widget.Toast.LENGTH_LONG).show()
            }
        }
    }

    // A fresh launch locks parent profiles again (saveable: not on rotation).
    var coldLocked by rememberSaveable { mutableStateOf(false) }
    val backScope = rememberCoroutineScope()
    LaunchedEffect(Unit) {
        val serverUrl = repo.currentServerUrl()
        if (!coldLocked && serverUrl.isNotBlank() && repo.hasSession() &&
            !com.khouch.core.data.api.ProfileLock.somethingPlaying()
        ) repo.lockProfile()
        coldLocked = true
        android.util.Log.d("KhouchNav",
            "serverUrl='$serverUrl' hasSession=${repo.hasSession()} hasProfile=${repo.hasProfile()}")
        startDest = when {
            serverUrl.isBlank()    -> Routes.ServerUrl
            !repo.hasSession()     -> Routes.Login
            else -> {
                // Attempt bootstrap, but DON'T gate routing on its success:
                // a transient network/5xx failure must not dump a validly
                // logged-in user to the Login screen. A genuine auth failure
                // (401 "auth required") is handled by the ApiFactory
                // interceptor — it clears the session and fires
                // AuthEvents.needsLogin (collected above → goToLogin). So
                // route on what we actually still hold: session + profile. (#13)
                runCatching { repo.bootstrap() }
                when {
                    !repo.hasSession() -> Routes.Login
                    !repo.hasProfile() || repo.profileLocked() -> Routes.Profile
                    else               -> Routes.Home
                }
            }
        }
    }

    val start = startDest ?: run {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            CircularProgressIndicator()
        }
        return
    }

    // Persistent cast mini controller under every screen except the player /
    // cast controller themselves and the sign-in flow.
    val hub: com.khouch.phone.cast.CastHub = koinInject()
    val castState by hub.state.collectAsState()
    val castProfile by repo.profile.collectAsState()
    val backEntry by navController.currentBackStackEntryAsState()
    val currentRoute = backEntry?.destination?.route
    val miniVisible = castState.showsController(castProfile?.id) &&
        currentRoute != null && currentRoute !in setOf(
            Routes.Player, Routes.CastController, Routes.ServerUrl, Routes.Login, Routes.Profile,
        )
    DeepLinkHandler(navController, currentRoute, repo)
    com.khouch.phone.unlock.UnlockPromptHost(
        ready = currentRoute != null && currentRoute !in setOf(Routes.ServerUrl, Routes.Login),
        repo = repo,
    )
    // Parental PIN: keep the unlock alive while something plays or casts; once
    // nothing does and it has lapsed, show the profile picker.
    run {
        val castPlaying = remember(hub) {
            { hub.state.value.let { it.item != null && it.phase.name in setOf("PLAYING", "BUFFERING", "LOADING") } }
        }
        DisposableEffect(castPlaying) {
            com.khouch.core.data.api.ProfileLock.register(castPlaying)
            onDispose { com.khouch.core.data.api.ProfileLock.unregister(castPlaying) }
        }
        val owner = androidx.compose.ui.platform.LocalLifecycleOwner.current.lifecycle
        suspend fun check() {
            if (com.khouch.core.data.api.ProfileLock.somethingPlaying()) { repo.profileKeepalive(); return }
            if (!owner.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)) return
            fun elsewhere() = navController.currentBackStackEntry?.destination?.route
                ?.let { it !in setOf(Routes.ServerUrl, Routes.Login, Routes.Profile) } == true
            if (elsewhere() && repo.profileLocked() && elsewhere() &&
                !com.khouch.core.data.api.ProfileLock.somethingPlaying()
            ) {
                switchingProfile = false
                navController.navigate(Routes.Profile) { popUpTo(0) { inclusive = true } }
            }
        }
        LaunchedEffect(Unit) { while (true) { kotlinx.coroutines.delay(60_000); check() } }
        // While something plays, a refusal changes nothing (and calling
        // keepalive here would answer each 401 with another).
        LaunchedEffect(Unit) {
            com.khouch.core.data.api.ProfileLock.locked.collect {
                if (!com.khouch.core.data.api.ProfileLock.somethingPlaying()) check()
            }
        }
        LaunchedEffect(owner) { owner.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.STARTED) { check() } }
    }
    Column(Modifier.fillMaxSize()) {
    Box(
        Modifier
            .weight(1f)
            // The bar below owns the navigation-bar inset while it shows.
            .then(if (miniVisible) Modifier.consumeWindowInsets(WindowInsets.navigationBars) else Modifier),
    ) {
    NavHost(navController = navController, startDestination = start) {
        composable(Routes.ServerUrl) {
            ServerUrlScreen(onContinue = {
                navController.navigate(Routes.Login) {
                    popUpTo(Routes.ServerUrl) { inclusive = true }
                }
            })
        }
        composable(Routes.Login) {
            LoginScreen(
                onSuccess = {
                    navController.navigate(Routes.Profile) {
                        popUpTo(Routes.Login) { inclusive = true }
                    }
                },
                onChangeServer = {
                    navController.navigate(Routes.ServerUrl) {
                        popUpTo(Routes.Login) { inclusive = true }
                    }
                },
            )
        }
        composable(Routes.Profile) {
            ProfilePickerScreen(
                onPicked = {
                    switchingProfile = false
                    navController.navigate(Routes.Home) {
                        popUpTo(Routes.Profile) { inclusive = true }
                    }
                },
                onBack = if (switchingProfile) {
                    {
                        // A PIN profile locked when the picker opened: no way back without it.
                        backScope.launch {
                            if (!repo.profileLocked()) {
                                switchingProfile = false
                                navController.navigate(Routes.Home) {
                                    popUpTo(Routes.Profile) { inclusive = true }
                                }
                            }
                        }
                    }
                } else null,
            )
        }
        composable(Routes.Home) {
            HomeScreen(
                onAction = { action ->
                    when (action) {
                        is HomeAction.OpenDetail -> {
                            // action.id is Long (HomeItem.id is shared across
                            // all modes, since disk ids can overflow Int32) —
                            // movie/series ids are always small panel ids, so
                            // narrowing to Int here is safe.
                            val route = when (action.mode) {
                                "series" -> Routes.seriesDetail(action.id.toInt(), action.name)
                                // Disk movies play directly on tap — no rich
                                // detail screen. There's nothing a detail page
                                // adds beyond what the tile already shows for
                                // content you already chose to download, and
                                // it avoids threading "mode" through
                                // MovieDetailViewModel's ~15 movie-hardcoded
                                // repo calls just for this one tile type.
                                "disk" -> { navController.navigate(Routes.player("disk", action.id, "mp4")); null }
                                else -> Routes.movieDetail(action.id.toInt(), action.name)
                            }
                            if (route != null) navController.navigate(route)
                        }
                        is HomeAction.OpenDiskSeries -> {
                            navController.navigate(Routes.diskSeriesDetail(action.id, action.name))
                        }
                        is HomeAction.OpenCollection -> {
                            navController.navigate(Routes.collection(action.id, action.name))
                        }
                        is HomeAction.ReplayLive -> {
                            val ext = action.item.container ?: "m3u8"
                            navController.navigate(Routes.player("live", action.item.id, ext, at = action.startSec))
                        }
                        is HomeAction.PlayLive -> {
                            val ext = action.item.container ?: "m3u8"
                            navController.navigate(Routes.player("live", action.item.id, ext))
                        }
                        is HomeAction.SeeAll -> {
                            navController.navigate(
                                Routes.category(action.mode, action.categoryId, action.title)
                            )
                        }
                    }
                },
                onSearch = { navController.navigate(Routes.Search) },
                onSettings = { navController.navigate(Routes.Settings) },
                onMovieNight = { navController.navigate(Routes.MovieNight) },
            )
        }
        composable(Routes.MovieNight) {
            com.khouch.phone.ui.movienight.MovieNightScreen(
                onOpenMovie = { id, name -> navController.navigate(Routes.movieDetail(id.toInt(), name)) },
                onBack = { navController.popBackStack() },
            )
        }
        composable(Routes.Search) {
            SearchScreen(
                onResult = { mode, item ->
                    when (mode) {
                        // The tile is the title's primary copy; a copy picked
                        // in "Watch in" earlier this session wins.
                        "movie", "series" -> {
                            val id = com.khouch.core.variants.VariantChoiceMemory
                                .resolve(mode, item.id, item.variants.map { it.id }).toInt()
                            val name = item.variants.firstOrNull { it.id == id.toLong() }?.name ?: item.name
                            navController.navigate(
                                if (mode == "movie") Routes.movieDetail(id, name) else Routes.seriesDetail(id, name),
                            )
                        }
                        "disk" -> if (item.isSeriesGroup) {
                            navController.navigate(Routes.diskSeriesDetail(item.id, item.name))
                        } else {
                            navController.navigate(Routes.player("disk", item.id, item.container ?: "mp4"))
                        }
                        else -> navController.navigate(Routes.player("live", item.id, item.container ?: "m3u8"))
                    }
                },
                onBack = { navController.popBackStack() },
                onOpenTitle = { mode, id, title ->
                    navController.navigate(if (mode == "series") Routes.seriesDetail(id.toInt(), title) else Routes.movieDetail(id.toInt(), title))
                },
                onPerson = { personName -> navController.navigate(Routes.person(personName)) },
            )
        }
        composable(Routes.Settings) {
            SettingsScreen(
                onSwitchProfile = {
                    switchingProfile = true
                    navController.navigate(Routes.Profile) {
                        popUpTo(0) { inclusive = false }
                    }
                },
                onChangeServer = {
                    navController.navigate(Routes.ServerUrl)
                },
                onDownloads = { navController.navigate(Routes.Downloads) },
                onOpenTitle = { mode, id, title ->
                    navController.navigate(if (mode == "series") Routes.seriesDetail(id.toInt(), title) else Routes.movieDetail(id.toInt(), title))
                },
                onSignedOut = {
                    switchingProfile = false
                    navController.navigate(Routes.Login) {
                        popUpTo(0) { inclusive = true }
                    }
                },
                onBack = { navController.popBackStack() },
            )
        }
        composable(Routes.Downloads) {
            DownloadsScreen(
                onPlay = { e ->
                    navController.navigate(
                        Routes.player(e.mode, e.id.toLong(), e.ext)
                    )
                },
                onBack = { navController.popBackStack() },
            )
        }
        composable(
            Routes.MovieDetail,
            arguments = listOf(
                navArgument("name") { type = NavType.StringType; defaultValue = "" },
            ),
        ) { back ->
            val id = back.arguments?.getString("id")?.toIntOrNull() ?: return@composable
            val name = back.arguments?.getString("name")?.let { java.net.URLDecoder.decode(it, "UTF-8") } ?: ""
            MovieDetailScreen(
                movieId = id,
                fallbackName = name,
                onPlay = { ext ->
                    navController.navigate(Routes.player("movie", id.toLong(), ext))
                },
                onPerson = { personName ->
                    navController.navigate(Routes.person(personName))
                },
                onOpenSimilar = { mode, similarId, similarName ->
                    val route = if (mode == "series")
                        Routes.seriesDetail(similarId, similarName)
                    else Routes.movieDetail(similarId, similarName)
                    navController.navigate(route)
                },
                onOpenCollection = { cid, cname -> navController.navigate(Routes.collection(cid, cname)) },
                onSwitchVariant = { vid, vname ->
                    // Replace this page (Back still returns to where the title was opened from).
                    navController.navigate(Routes.movieDetail(vid, vname)) {
                        popUpTo(back.destination.id) { inclusive = true }
                    }
                },
                onBack = { navController.popBackStack() },
            )
        }
        composable(
            Routes.SeriesDetail,
            arguments = listOf(
                navArgument("name") { type = NavType.StringType; defaultValue = "" },
            ),
        ) { back ->
            val id = back.arguments?.getString("id")?.toIntOrNull() ?: return@composable
            val name = back.arguments?.getString("name")?.let { java.net.URLDecoder.decode(it, "UTF-8") } ?: ""
            SeriesDetailScreen(
                seriesId = id,
                fallbackName = name,
                onPlayEpisode = { episodeId, ext, fromStart ->
                    navController.navigate(Routes.player("series", episodeId.toLong(), ext, parentId = id, fromStart = fromStart))
                },
                onPerson = { personName ->
                    navController.navigate(Routes.person(personName))
                },
                onOpenSimilar = { mode, similarId, similarName ->
                    val route = if (mode == "movie")
                        Routes.movieDetail(similarId, similarName)
                    else Routes.seriesDetail(similarId, similarName)
                    navController.navigate(route)
                },
                onSwitchVariant = { vid, vname ->
                    navController.navigate(Routes.seriesDetail(vid, vname)) {
                        popUpTo(back.destination.id) { inclusive = true }
                    }
                },
                onBack = { navController.popBackStack() },
            )
        }
        composable(
            Routes.DiskSeriesDetail,
            arguments = listOf(
                navArgument("name") { type = NavType.StringType; defaultValue = "" },
            ),
        ) { back ->
            val id = back.arguments?.getString("id")?.toLongOrNull() ?: return@composable
            com.khouch.phone.ui.detail.DiskSeriesDetailScreen(
                seriesId = id,
                onPlayEpisode = { episodeId, ext, fromStart ->
                    navController.navigate(Routes.player("disk", episodeId, ext, fromStart = fromStart))
                },
                onBack = { navController.popBackStack() },
            )
        }
        composable(
            Routes.Category,
            arguments = listOf(
                navArgument("title") { type = NavType.StringType; defaultValue = "" },
            ),
        ) { back ->
            val mode       = back.arguments?.getString("mode") ?: return@composable
            val categoryId = back.arguments?.getString("categoryId")
                ?.let { java.net.URLDecoder.decode(it, "UTF-8") } ?: return@composable
            val title      = back.arguments?.getString("title")
                ?.let { java.net.URLDecoder.decode(it, "UTF-8") } ?: ""
            CategoryScreen(
                mode = mode,
                categoryId = categoryId,
                title = title,
                onAction = { a ->
                    when (a) {
                        is CategoryAction.OpenDetail -> when (a.mode) {
                            "series" -> navController.navigate(Routes.seriesDetail(a.id.toInt(), a.name))
                            // Disk movies play directly on tap — no rich detail
                            // screen. Mirrors HomeScreen's HomeAction.OpenDetail
                            // "disk" branch.
                            "disk" -> navController.navigate(Routes.player("disk", a.id, "mp4"))
                            else -> navController.navigate(Routes.movieDetail(a.id.toInt(), a.name))
                        }
                        is CategoryAction.OpenDiskSeries -> navController.navigate(
                            Routes.diskSeriesDetail(a.id, a.name)
                        )
                        is CategoryAction.PlayLive -> navController.navigate(
                            Routes.player("live", a.item.id, a.item.container ?: "m3u8")
                        )
                    }
                },
                onBack = { navController.popBackStack() },
            )
        }
        composable(
            Routes.Player,
            arguments = listOf(
                navArgument("parentId") { type = NavType.IntType; defaultValue = 0 },
                navArgument("fromStart") { type = NavType.BoolType; defaultValue = false },
                navArgument("local") { type = NavType.BoolType; defaultValue = false },
                navArgument("at") { type = NavType.LongType; defaultValue = 0L },
                navArgument("startAt") { type = NavType.LongType; defaultValue = -1L },
            ),
        ) { back ->
            val mode     = back.arguments?.getString("mode") ?: return@composable
            val streamId = back.arguments?.getString("streamId")?.toLongOrNull() ?: return@composable
            val ext      = back.arguments?.getString("ext") ?: "mp4"
            val parentId = back.arguments?.getInt("parentId") ?: 0
            val fromStart = back.arguments?.getBoolean("fromStart") ?: false
            val local = back.arguments?.getBoolean("local") ?: false
            PlayerRoute(
                mode = mode,
                streamId = streamId,
                ext = ext,
                parentId = parentId,
                fromStart = fromStart,
                forceLocal = local,
                startAtSec = back.arguments?.getLong("at") ?: 0L,
                startAtMs = back.arguments?.getLong("startAt") ?: -1L,
                onBack = { navController.popBackStack() },
                onPlayOtherLocally = { item ->
                    navController.navigate(
                        Routes.player(item.mode, item.streamId, item.ext, parentId = item.parentId, local = true)
                    ) { popUpTo(Routes.Player) { inclusive = true } }
                },
                // Live rescue / undo: replace this player with another copy.
                onSwitchChannel = if (mode == "live") {
                    { newId ->
                        val newExt = repo.lookupStream("live", newId)?.container ?: ext
                        navController.navigate(Routes.player("live", newId, newExt, local = true)) {
                            popUpTo(Routes.Player) { inclusive = true }
                        }
                    }
                } else null,
                // Auto-play next episode (#11). Replace the current player
                // entry with the next one so BACK from an auto-advanced
                // episode returns to series detail, not the prior episode's
                // player. parentId carries over so chained auto-plays keep
                // resolving the next episode without re-passing the series id.
                // The in-player Episodes sheet uses it too (fromStart = false: resume).
                onAutoNext = if (mode == "series") {
                    { nextId, nextExt, fromStart ->
                        navController.navigate(
                            Routes.player("series", nextId.toLong(), nextExt, parentId = parentId, fromStart = fromStart)
                        ) {
                            popUpTo(Routes.Player) { inclusive = true }
                        }
                    }
                } else null,
            )
        }
        composable(Routes.Remote) { back ->
            val deviceId = back.arguments?.getString("deviceId") ?: return@composable
            com.khouch.phone.remote.RemoteControlScreen(deviceId = deviceId, onBack = { navController.popBackStack() })
        }
        composable(Routes.CastController) {
            val hub: com.khouch.phone.cast.CastHub = koinInject()
            val scope = androidx.compose.runtime.rememberCoroutineScope()
            com.khouch.phone.cast.CastExpandedScreen(
                onBack = { navController.popBackStack() },
                onPlayOnPhone = {
                    val st = hub.state.value
                    val item = st.item ?: st.lastItem
                    if (item == null) {
                        navController.popBackStack()
                    } else scope.launch {
                        hub.releaseServerStream(item.mode, item.streamId)
                        navController.navigate(
                            Routes.player(item.mode, item.streamId, item.ext, parentId = item.parentId, local = true)
                        ) { popUpTo(Routes.CastController) { inclusive = true } }
                    }
                },
            )
        }
        composable(
            Routes.Collection,
            arguments = listOf(
                navArgument("name") { type = NavType.StringType; defaultValue = "" },
            ),
        ) { back ->
            val id = back.arguments?.getString("id")?.toLongOrNull() ?: return@composable
            val name = back.arguments?.getString("name")?.let { java.net.URLDecoder.decode(it, "UTF-8") } ?: ""
            com.khouch.phone.ui.detail.CollectionScreen(
                collectionId = id,
                fallbackName = name,
                onOpenTitle = { tid, tname -> navController.navigate(Routes.movieDetail(tid, tname)) },
                onBack = { navController.popBackStack() },
            )
        }
        composable(Routes.Person) { back ->
            val name = back.arguments?.getString("name")
                ?.let { java.net.URLDecoder.decode(it, "UTF-8") } ?: return@composable
            com.khouch.phone.ui.detail.PersonCreditsScreen(
                name = name,
                onOpen = { mode, item ->
                    val route = if (mode == "series")
                        Routes.seriesDetail(item.id, item.name)
                    else
                        Routes.movieDetail(item.id, item.name)
                    navController.navigate(route)
                },
                onBack = { navController.popBackStack() },
                onOpenTitle = { mode, id, title ->
                    navController.navigate(if (mode == "series") Routes.seriesDetail(id.toInt(), title) else Routes.movieDetail(id.toInt(), title))
                },
            )
        }
    }
    val phoneRemote: com.khouch.phone.remote.PhoneRemote = koinInject()
    LaunchedEffect(currentRoute) {
        if (currentRoute == Routes.Profile || currentRoute == Routes.Login) phoneRemote.request.value = null
    }
    com.khouch.phone.remote.PlayOnTvHost(onStarted = { navController.navigate(Routes.remote(it)) { launchSingleTop = true } })
    com.khouch.phone.remote.HandoffHost(
        atHome = currentRoute == Routes.Home,
        onContinue = { at ->
            at.id.toLongOrNull()?.let { id ->
                navController.navigate(
                    Routes.player(at.mode, id, at.ext, parentId = at.seriesId?.toIntOrNull() ?: 0,
                        startAtMs = if (at.mode == "live") -1L else at.positionMs),
                )
            }
        },
    )
    // Programme reminders due now (any screen except login / profile pick).
    // Playback starts only from the banner's OK.
    com.khouch.phone.ui.reminders.ReminderBannerHost(
        enabled = castProfile != null && currentRoute !in setOf(Routes.ServerUrl, Routes.Login, Routes.Profile),
        onWatch = { r ->
            r.streamId.toLongOrNull()?.let { id ->
                val ext = repo.lookupStream("live", id)?.container ?: "m3u8"
                navController.navigate(Routes.player("live", id, ext)) {
                    popUpTo(Routes.Player) { inclusive = true }
                }
            }
        },
        // Still clear of the cutout over a player, where the status bar is hidden.
        modifier = Modifier.align(Alignment.TopCenter).windowInsetsPadding(
            WindowInsets.statusBars.union(com.khouch.phone.ui.player.playerSafeInsets)
                .only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal),
        ),
    )
    }
    if (currentRoute != null && currentRoute !in setOf(Routes.Player, Routes.Remote, Routes.CastController, Routes.ServerUrl, Routes.Login, Routes.Profile)) {
        com.khouch.phone.remote.RemoteMiniBar(onOpen = { navController.navigate(Routes.remote(it)) { launchSingleTop = true } })
    }
    if (miniVisible) {
        com.khouch.phone.cast.CastMiniController(onOpen = { navController.navigate(Routes.CastController) { launchSingleTop = true } })
    }
    }
}
