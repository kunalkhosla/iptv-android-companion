package com.khouch.tv

import android.os.Bundle
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.navigation.compose.rememberNavController
import com.khouch.tv.data.repo.KhouchRepository
import com.khouch.tv.nav.KhouchNavGraph
import com.khouch.tv.nav.Routes
import com.khouch.tv.ui.theme.KhouchTheme
import kotlinx.coroutines.flow.MutableStateFlow
import org.koin.android.ext.android.inject

class MainActivity : ComponentActivity() {

    private val repo: KhouchRepository by inject()
    private val remote: com.khouch.tv.remote.TvRemote by inject()

    // This TV shows up in "Play on TV" only while the app is on screen.
    override fun onStart() {
        super.onStart()
        remote.agent.setForeground(true)
    }

    override fun onStop() {
        super.onStop()
        remote.agent.setForeground(false)
    }

    // Activity-level BACK handler. Compose's BackHandler runs on the
    // main thread, which can be busy with recomposition during heavy
    // screens — pressing BACK there has been seen to queue up while
    // the main thread is composing rails, then fire as a burst when
    // the thread frees up (exiting the app). Catching BACK in
    // dispatchKeyEvent lets us pop nav from the input dispatcher path
    // even when the main thread is saturated.
    //
    // We let Compose's BackHandlers handle the actual pop so navigation
    // semantics stay consistent — just ensure the event lands.
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        // Drop repeat presses on BACK so a held button doesn't pop
        // back the whole nav stack in a single beat.
        if (event.keyCode == KeyEvent.KEYCODE_BACK
            && event.action == KeyEvent.ACTION_DOWN
            && event.repeatCount > 0) {
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Always start at the Splash route. The Splash composable runs
        // startDestinationFor() in a LaunchedEffect (off the main thread
        // via Dispatchers.IO inside the repo calls) and navigates to
        // the real destination once it resolves. This unblocks the
        // first frame paint — previously the activity blocked on a
        // synchronous runBlocking { startDestinationFor() } which would
        // do a full /api/login network round trip when the session
        // cookie had expired, adding ~5-7 s to cold launch.
        if (BuildConfig.RESCUE_TEST_HOOK) registerRescueTestReceiver()
        setContent {
            KhouchTheme {
                val navController = rememberNavController()
                // The session is gone and nothing saved renews it. Back from
                // Login leaves the app instead of returning to a dead screen.
                androidx.compose.runtime.LaunchedEffect(Unit) {
                    com.khouch.tv.data.api.AuthEvents.needsLogin.collect {
                        val route = navController.currentDestination?.route
                        if (route != null && route !in setOf(Routes.Splash, Routes.ServerUrl, Routes.Login)) {
                            navController.navigate(Routes.Login) { popUpTo(0) }
                        }
                    }
                }
                // One focused-tile preview controller for the whole app (one ExoPlayer).
                com.khouch.tv.ui.common.ProvideTilePreviews {
                    KhouchNavGraph(
                        navController = navController,
                        startDestination = Routes.Splash,
                    )
                }
            }
        }
    }

    // Debug builds with RESCUE_TEST_HOOK (not CI): `adb shell am broadcast -a com.khouch.debug.RESCUE_TEST
    // --es event stallstart|stallend|firstframe|reconnect` feeds fake player
    // events to the live rescue detector (no extra streams needed).
    private var rescueTestReceiver: android.content.BroadcastReceiver? = null
    private fun registerRescueTestReceiver() {
        val r = object : android.content.BroadcastReceiver() {
            override fun onReceive(c: android.content.Context, i: android.content.Intent) {
                i.getStringExtra("event")?.let { com.khouch.tv.playback.RescueTestHooks.emit(it) }
            }
        }
        // Exported (adb is another uid) but only senders holding DUMP, which
        // the adb shell has and ordinary apps can't get.
        androidx.core.content.ContextCompat.registerReceiver(
            this, r, android.content.IntentFilter("com.khouch.debug.RESCUE_TEST"),
            android.Manifest.permission.DUMP, null,
            androidx.core.content.ContextCompat.RECEIVER_EXPORTED,
        )
        rescueTestReceiver = r
    }

    override fun onDestroy() {
        rescueTestReceiver?.let { runCatching { unregisterReceiver(it) } }
        rescueTestReceiver = null
        super.onDestroy()
    }
}
