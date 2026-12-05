package com.khouch.tv.nav

import androidx.lifecycle.repeatOnLifecycle
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.runtime.Composable
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.navArgument
import com.khouch.tv.ui.detail.MovieDetailScreen
import com.khouch.tv.ui.detail.SeriesDetailScreen
import com.khouch.tv.ui.login.LoginScreen
import com.khouch.tv.ui.login.ServerUrlScreen
import com.khouch.tv.ui.main.MainScreen
import com.khouch.tv.ui.player.PlayerScreen
import com.khouch.tv.ui.profile.ProfilePickerScreen
import com.khouch.tv.ui.search.SearchScreen
import com.khouch.tv.ui.settings.SettingsScreen

// Guards against a TV remote queuing 2-3 OK/CENTER presses before the
// first PlayerScreen composition lands — ExoPlayer init + codec/surface
// setup is not free on this silicon (see CLAUDE.md's TV-specific perf
// notes), so a rapid press stacked that many redundant Player back-stack
// entries: one BACK didn't return to the caller, it landed on another
// Player instance. NavController.navigate() has no built-in de-dupe by
// route equality — every call unconditionally pushes. The standard fix:
// only navigate while the CURRENT entry is still RESUMED; it drops out
// of RESUMED the instant navigate() is called, so a same-frame repeat
// press no-ops instead of stacking.
private fun NavHostController.navigateOnce(route: String): Boolean {
    if (currentBackStackEntry?.lifecycle?.currentState != androidx.lifecycle.Lifecycle.State.RESUMED) return false
    navigate(route)
    return true
}

private fun androidx.navigation.NavBackStackEntry.key(): String? {
    val t = destination.route ?: return null
    val args = HashMap<String, Any?>()
    arguments?.keySet()?.forEach { k -> args[k] = arguments?.get(k) }
    return NavPolicy.resolveKey(t, args)
}

// De-duped navigate for Search/Detail/Person/Settings: ignores repeats while
// the current entry is not RESUMED or is already the target, and pops back to
// an existing entry instead of stacking a second copy (kills the
// Search <-> Detail BACK ping-pong).
private fun NavHostController.navigateUnique(route: String) {
    val stack = currentBackStack.value.mapNotNull { it.key() }
    val resumed = currentBackStackEntry?.lifecycle?.currentState ==
        androidx.lifecycle.Lifecycle.State.RESUMED
    when (val a = NavPolicy.plan(stack, route, resumed)) {
        NavPolicy.Action.Ignore ->
            android.util.Log.d("KhouchNav", "ignored navigate($route) resumed=$resumed top=${stack.lastOrNull()}")
        // plan() guarantees the target is not on top, so a plain push is right;
        // launchSingleTop would replace the top entry when ids match (movie/{id}).
        NavPolicy.Action.Push -> navigate(route)
        is NavPolicy.Action.PopTo -> {
            // Destination ids are shared (movie/{id}), so pop a fixed count from the snapshot.
            repeat(a.pops) { if (previousBackStackEntry != null) popBackStack() }
            if (currentBackStackEntry?.key()?.let(NavPolicy::normalize) != a.key)
                android.util.Log.w("KhouchNav", "PopTo(${a.key}) landed on ${currentBackStackEntry?.key()}")
        }
    }
}

// Programme reminders due now (not on the sign-in / profile screens). Only
// the viewer's Watch tunes; a reminder never opens a stream itself. Its own
// composable so the back-stack read doesn't recompose the NavHost.
@Composable
private fun ReminderHostForNav(navController: NavHostController) {
    val repo: com.khouch.tv.data.repo.KhouchRepository = org.koin.compose.koinInject()
    val profile by repo.profile.collectAsState()
    val entry by navController.currentBackStackEntryAsState()
    val route = entry?.destination?.route
    com.khouch.tv.ui.reminders.TvReminderHost(
        enabled = profile != null && route != null &&
            route !in setOf(Routes.Splash, Routes.ServerUrl, Routes.Login, Routes.Profile),
        onWatch = { r ->
            val id = r.streamId.toLongOrNull() ?: return@TvReminderHost
            val cur = navController.currentBackStackEntry
            val onPlayer = cur?.destination?.route == Routes.Player
            // Already on that channel: nothing to do (don't restart the stream).
            if (onPlayer && cur?.arguments?.getString("mode") == "live" &&
                com.khouch.tv.ui.player.LiveHistory.cur == id) return@TvReminderHost
            navController.navigate(Routes.player("live", id, "m3u8")) {
                if (onPlayer) popUpTo(Routes.Player) { inclusive = true }
            }
        },
    )
}

// Parental PIN: keep the unlock alive while something plays; once nothing does
// and it has lapsed, show the profile picker. Never interrupts playback.
@Composable
private fun ProfileLockWatch(navController: NavHostController) {
    val repo: com.khouch.tv.data.repo.KhouchRepository = org.koin.compose.koinInject()
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    suspend fun check() {
        if (com.khouch.tv.data.api.ProfileLock.somethingPlaying()) { repo.profileKeepalive(); return }
        if (!lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)) return
        fun elsewhere() = navController.currentBackStackEntry?.destination?.route
            ?.let { it !in setOf(Routes.Splash, Routes.ServerUrl, Routes.Login, Routes.Profile) } == true
        if (elsewhere() && repo.profileLocked() && elsewhere() &&
            !com.khouch.tv.data.api.ProfileLock.somethingPlaying()
        ) navController.navigate(Routes.Profile) { popUpTo(0) }
    }
    androidx.compose.runtime.LaunchedEffect(Unit) {
        while (true) { kotlinx.coroutines.delay(60_000); check() }
    }
    androidx.compose.runtime.LaunchedEffect(Unit) {
        // While something plays, a refusal changes nothing (and calling
        // keepalive here would answer each 401 with another).
        com.khouch.tv.data.api.ProfileLock.locked.collect {
            if (!com.khouch.tv.data.api.ProfileLock.somethingPlaying()) check()
        }
    }
    // Coming back to the app after a while.
    androidx.compose.runtime.LaunchedEffect(lifecycle) {
        lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.STARTED) { check() }
    }
}

@Composable
fun KhouchNavGraph(
    navController: NavHostController,
    startDestination: String,
) {
    ReminderHostForNav(navController)
    ProfileLockWatch(navController)
    com.khouch.tv.remote.RemoteHostForNav(navController)
    // Disable Compose Navigation's default fade/scale transitions. On a
    // slow TV the 300 ms transition was a noticeable stutter on every
    // back-press; user explicitly opted out of animations.
    NavHost(
        navController = navController,
        startDestination = startDestination,
        enterTransition = { EnterTransition.None },
        exitTransition = { ExitTransition.None },
        popEnterTransition = { EnterTransition.None },
        popExitTransition = { ExitTransition.None },
    ) {

        composable(Routes.Splash) {
            com.khouch.tv.ui.splash.SplashScreen(
                onResolved = { dest ->
                    // Replace the Splash entry with the actual start
                    // so BACK from the first real screen exits the app.
                    navController.navigate(dest) {
                        popUpTo(Routes.Splash) { inclusive = true }
                    }
                },
            )
        }

        composable(Routes.ServerUrl) {
            ServerUrlScreen(
                onContinue = { navController.navigate(Routes.Login) { popUpTo(0) } },
            )
        }

        composable(Routes.Login) {
            LoginScreen(
                onSuccess = { navController.navigate(Routes.Profile) { popUpTo(0) } },
                onChangeServer = { navController.navigate(Routes.ServerUrl) },
            )
        }

        composable(Routes.Profile) {
            ProfilePickerScreen(
                onPicked = { navController.navigate(Routes.Main) { popUpTo(0) } },
            )
        }

        composable(Routes.Main) {
            // OK on a tile playing the title stream: straight into the player at that spot.
            val tilePreview = com.khouch.tv.ui.common.LocalTilePreview.current
            androidx.compose.runtime.DisposableEffect(tilePreview) {
                tilePreview?.onHandoff = { t ->
                    navController.navigateOnce(Routes.player(t.mode, t.streamId, t.ext, parentId = t.parentId, startAtMs = t.startMs))
                }
                onDispose { tilePreview?.onHandoff = null }
            }
            MainScreen(
                onPlay = { mode, id ->
                    val ext = if (mode == "live") "m3u8" else "mp4"
                    navController.navigateOnce(Routes.player(mode, id, ext))
                },
                onReplayLive = { id, startSec ->
                    navController.navigateOnce(Routes.player("live", id, "m3u8", startAtMs = startSec * 1000))
                },
                onOpenDetail = { mode, id ->
                    when (mode) {
                        "movie" -> navController.navigateUnique(Routes.movieDetail(id.toInt()))
                        "series" -> navController.navigateUnique(Routes.seriesDetail(id.toInt()))
                        "live" -> {
                            val r = Routes.player("live", id, "m3u8")
                            navController.navigateOnce(r)
                        }
                    }
                },
                onOpenDiskSeries = { id -> navController.navigateUnique(Routes.diskSeriesDetail(id)) },
                onOpenCollection = { id, name -> navController.navigateUnique(Routes.collection(id, name)) },
                onSearch = { navController.navigateUnique(Routes.Search) },
                onSettings = { navController.navigateUnique(Routes.Settings) },
                onSwitchProfile = { navController.navigate(Routes.Profile) { popUpTo(0) } },
                onMovieNight = { navController.navigateUnique(Routes.MovieNight) },
            )
        }

        composable(Routes.MovieNight) {
            com.khouch.tv.ui.movienight.MovieNightScreen(
                onOpenMovie = { id -> navController.navigateUnique(Routes.movieDetail(id.toInt())) },
                onBack = { navController.popBackStack() },
            )
        }

        composable(
            route = Routes.DiskSeriesDetail,
            arguments = listOf(navArgument("id") { type = NavType.LongType }),
        ) { entry ->
            val id = entry.arguments?.getLong("id") ?: return@composable
            com.khouch.tv.ui.detail.DiskSeriesDetailScreen(
                seriesId = id,
                onPlayEpisode = { epId, ext, fromStart ->
                    navController.navigateOnce(Routes.player("disk", epId, ext, fromStart = fromStart))
                },
                onBack = { navController.popBackStack() },
            )
        }

        composable(
            route = Routes.MovieDetail,
            arguments = listOf(navArgument("id") { type = NavType.IntType }),
        ) { entry ->
            val id = entry.arguments?.getInt("id") ?: return@composable
            MovieDetailScreen(
                movieId = id,
                onPlay = { fromStart ->
                    navController.navigateOnce(Routes.player("movie", id.toLong(), "mp4", fromStart = fromStart))
                },
                onPerson = { name -> navController.navigateUnique(Routes.person(name)) },
                onOpenSimilar = { mode, simId, _ ->
                    when (mode) {
                        "movie" -> navController.navigateUnique(Routes.movieDetail(simId))
                        "series" -> navController.navigateUnique(Routes.seriesDetail(simId))
                    }
                },
                onOpenCollection = { cid, cname -> navController.navigateUnique(Routes.collection(cid, cname)) },
                onSwitchVariant = { vid ->
                    // Replace this page (Back still returns to where the title was opened from).
                    navController.navigate(Routes.movieDetail(vid)) {
                        popUpTo(entry.destination.id) { inclusive = true }
                    }
                },
                onBack = { navController.popBackStack() },
            )
        }

        composable(
            route = Routes.SeriesDetail,
            arguments = listOf(navArgument("id") { type = NavType.IntType }),
        ) { entry ->
            val id = entry.arguments?.getInt("id") ?: return@composable
            SeriesDetailScreen(
                seriesId = id,
                onPlayEpisode = { epId, ext, fromStart ->
                    navController.navigateOnce(
                        Routes.player("series", epId.toLong(), ext, parentId = id, fromStart = fromStart)
                    )
                },
                onPerson = { name -> navController.navigateUnique(Routes.person(name)) },
                onOpenSimilar = { mode, simId, _ ->
                    when (mode) {
                        "movie" -> navController.navigateUnique(Routes.movieDetail(simId))
                        "series" -> navController.navigateUnique(Routes.seriesDetail(simId))
                    }
                },
                onSwitchVariant = { vid ->
                    navController.navigate(Routes.seriesDetail(vid)) {
                        popUpTo(entry.destination.id) { inclusive = true }
                    }
                },
                onBack = { navController.popBackStack() },
            )
        }

        composable(
            route = Routes.Person,
            arguments = listOf(navArgument("name") { type = NavType.StringType }),
        ) { entry ->
            val name = entry.arguments?.getString("name")
                ?.let { java.net.URLDecoder.decode(it, "UTF-8") } ?: return@composable
            com.khouch.tv.ui.detail.PersonCreditsScreen(
                name = name,
                onOpen = { mode, tile ->
                    when (mode) {
                        "movie" -> navController.navigateUnique(Routes.movieDetail(tile.id))
                        "series" -> navController.navigateUnique(Routes.seriesDetail(tile.id))
                    }
                },
                onBack = { navController.popBackStack() },
                onOpenTitle = { mode, id ->
                    when (mode) {
                        "movie" -> navController.navigateUnique(Routes.movieDetail(id.toInt()))
                        "series" -> navController.navigateUnique(Routes.seriesDetail(id.toInt()))
                    }
                },
            )
        }

        composable(
            route = Routes.Collection,
            arguments = listOf(
                navArgument("id") { type = NavType.LongType },
                navArgument("name") { type = NavType.StringType; defaultValue = "" },
            ),
        ) { entry ->
            val id = entry.arguments?.getLong("id") ?: return@composable
            val name = entry.arguments?.getString("name")
                ?.let { runCatching { java.net.URLDecoder.decode(it, "UTF-8") }.getOrDefault(it) }.orEmpty()
            com.khouch.tv.ui.detail.CollectionScreen(
                collectionId = id,
                fallbackName = name,
                onOpenTitle = { tid -> navController.navigateUnique(Routes.movieDetail(tid)) },
                onBack = { navController.popBackStack() },
            )
        }

        composable(Routes.Search) {
            SearchScreen(
                onPlay = { mode, id ->
                    val ext = if (mode == "live") "m3u8" else "mp4"
                    navController.navigateOnce(Routes.player(mode, id.toLong(), ext))
                },
                onOpenDetail = { mode, id ->
                    when (mode) {
                        "movie" -> navController.navigateUnique(Routes.movieDetail(id))
                        "series" -> navController.navigateUnique(Routes.seriesDetail(id))
                    }
                },
                onBack = { navController.popBackStack() },
                onPerson = { name -> navController.navigateUnique(Routes.person(name)) },
            )
        }

        composable(Routes.Settings) {
            SettingsScreen(
                onSwitchProfile = {
                    navController.navigate(Routes.Profile) { popUpTo(0) }
                },
                onSignOut = {
                    navController.navigate(Routes.Login) { popUpTo(0) }
                },
                onBack = { navController.popBackStack() },
                onOpenTitle = { mode, id ->
                    when (mode) {
                        "movie" -> navController.navigateUnique(Routes.movieDetail(id.toInt()))
                        "series" -> navController.navigateUnique(Routes.seriesDetail(id.toInt()))
                    }
                },
            )
        }

        composable(
            route = Routes.Player,
            arguments = listOf(
                navArgument("mode") { type = NavType.StringType },
                navArgument("streamId") { type = NavType.LongType },
                navArgument("ext") { type = NavType.StringType },
                navArgument("parentId") { type = NavType.IntType; defaultValue = 0 },
                navArgument("fromStart") { type = NavType.BoolType; defaultValue = false },
                navArgument("startAt") { type = NavType.LongType; defaultValue = -1L },
            ),
        ) { entry ->
            val mode = entry.arguments?.getString("mode") ?: return@composable
            val id = entry.arguments?.getLong("streamId") ?: return@composable
            val ext = entry.arguments?.getString("ext") ?: "m3u8"
            val parentId = entry.arguments?.getInt("parentId") ?: 0
            val fromStart = entry.arguments?.getBoolean("fromStart") ?: false
            val startAtMs = entry.arguments?.getLong("startAt") ?: -1L
            PlayerScreen(
                mode = mode,
                streamId = id,
                ext = ext,
                parentId = parentId,
                fromStart = fromStart,
                startAtMs = startAtMs,
                onBack = { navController.popBackStack() },
                // Auto-play next episode (#11). Replace the current
                // player entry with the next one so the back stack
                // stays clean: BACK from the auto-progressed episode
                // returns to series detail, not to the prior episode's
                // player. parentId/seriesId carries over so chained
                // auto-plays continue working without an extra fetch.
                // The in-player Episodes panel uses it too (fromStart = false: resume).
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
    }
}
