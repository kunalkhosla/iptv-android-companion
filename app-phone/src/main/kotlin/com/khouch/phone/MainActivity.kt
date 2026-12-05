package com.khouch.phone

import android.app.PictureInPictureParams
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.os.Bundle
import android.util.Log
import android.util.Rational
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import com.khouch.core.data.prefs.UserPrefs
import kotlinx.coroutines.launch
import org.koin.android.ext.android.inject
import androidx.compose.runtime.mutableStateOf
import com.khouch.phone.ui.theme.KhouchPhoneTheme
import com.khouch.phone.ui.player.hideSystemBars
import com.khouch.phone.nav.PhoneNavHost

// Exposed to Composables (player + nav) so they can trigger PiP and
// observe whether the activity is currently in PiP mode. Set by
// MainActivity via CompositionLocalProvider in setContent.
class PipController(
    val enter: () -> Unit,
    val isInPip: () -> Boolean,
)
val LocalPipController = compositionLocalOf<PipController> {
    error("PipController not provided — wrap content in MainActivity's setContent")
}

private const val STATE_LANDSCAPE_LOCK = "landscapeLock"

// AppCompatActivity, NOT ComponentActivity: MediaRouteButton.showDialog()
// resolves the host activity's support FragmentManager and throws unless
// the activity is a FragmentActivity — pressing Cast crashed on exactly
// that. The chooser dialog also needs an AppCompat theme (themes.xml).
class MainActivity : AppCompatActivity() {

    // The player screen flips this to true while playback is active.
    // Used to decide whether onUserLeaveHint should auto-enter PiP
    // (we never want PiP for the home / login / settings screens).
    @Volatile var pipEnabled: Boolean = false

    // Recomposes the player when PiP state flips so it can hide its
    // controls overlay (controls aren't interactive in PiP anyway).
    private val pipState = mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val pip = PipController(
            enter = ::tryEnterPip,
            isInPip = { pipState.value },
        )
        val prefs: UserPrefs by inject()
        // Cast first: start the Cast framework now so a session is discovered /
        // auto-resumed (app restart while casting) before any screen needs it.
        val castHub: com.khouch.phone.cast.CastHub by inject()
        castHub.init(this)
        if (BuildConfig.RESCUE_TEST_HOOK) registerRescueTestReceiver()
        // Not on a restore (the saved back stack already has the page) and not
        // when relaunched from Recents (the intent would replay the old link).
        if (savedInstanceState == null &&
            intent.flags and android.content.Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY == 0
        ) com.khouch.phone.nav.DeepLinks.offer(intent)
        savedInstanceState?.let { com.khouch.phone.nav.DeepLinks.restore(it) }
        restoredLock = savedInstanceState?.getBoolean(STATE_LANDSCAPE_LOCK) == true
        setContent {
            val mult by prefs.fontScaleMultiplier.collectAsState(initial = 1.0f)
            val d = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(d.density, d.fontScale * mult)) {
                KhouchPhoneTheme {
                    CompositionLocalProvider(
                        LocalPipController provides pip,
                        com.khouch.phone.ui.common.LocalWidthClass provides com.khouch.phone.ui.common.widthClassOf(this),
                    ) {
                        PhoneNavHost()
                    }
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
                i.getStringExtra("event")?.let { com.khouch.core.playback.RescueTestHooks.emit(it) }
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

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(STATE_LANDSCAPE_LOCK, landscapeLock || restoredLock)
        com.khouch.phone.nav.DeepLinks.save(outState)
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        com.khouch.phone.nav.DeepLinks.offer(intent)
    }

    override fun onDestroy() {
        rescueTestReceiver?.let { runCatching { unregisterReceiver(it) } }
        rescueTestReceiver = null
        super.onDestroy()
    }

    // Player surfaces on screen (a count: auto-next composes the new player
    // before the old one leaves). While > 0 the system bars stay hidden;
    // anything that can re-show them (enableEdgeToEdge on a config change,
    // focus returning from a dialog, resume, PiP return) re-applies the hide.
    private var immersiveOwners = 0
    private var cutoutModeBefore = 0

    fun playerUp(): Boolean = immersiveOwners > 0

    fun acquireImmersive() {
        if (immersiveOwners++ == 0 && android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P) {
            cutoutModeBefore = window.attributes.layoutInDisplayCutoutMode
        }
        applyImmersive()
        if (restoredLock) {
            restoredLock = false
            setLandscapeLock(true)
        }
    }

    fun releaseImmersive() {
        if (--immersiveOwners > 0) return
        setLandscapeLock(false)
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P) {
            window.attributes = window.attributes.apply { layoutInDisplayCutoutMode = cutoutModeBefore }
        }
        WindowInsetsControllerCompat(window, window.decorView).show(WindowInsetsCompat.Type.systemBars())
        // Back to the theme's bar icon colours.
        enableEdgeToEdge()
    }

    // The player's fullscreen button: the ONLY thing that may lock the
    // orientation. Never derive it from Configuration.orientation (a 16:9 PiP
    // window reads as landscape). Kept here so auto-next keeps it; dropped
    // when the last player leaves.
    var landscapeLock = false
        private set

    // A saved lock waits for a player: a restore can land on sign-in or the
    // profile picker instead, which must not be stuck in landscape.
    private var restoredLock = false

    fun setLandscapeLock(locked: Boolean) {
        landscapeLock = locked
        applyOrientation()
    }

    // While in PiP the request is dropped and made again on the way out:
    // keeping it across Home -> PiP -> return left the display in portrait
    // with the player laid out for landscape (Android 15 emulator).
    private fun applyOrientation(inPip: Boolean = isInPictureInPictureMode) {
        requestedOrientation = if (landscapeLock && !inPip) ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            else ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
    }

    private fun applyImmersive() {
        if (playerUp()) window.hideSystemBars()
    }

    override fun onResume() {
        super.onResume()
        applyImmersive()
    }

    // Outbox flush triggers: app (re)start and the network coming back.
    private val repo: com.khouch.core.data.repo.KhouchRepository by inject()
    private val flushScope = kotlinx.coroutines.CoroutineScope(
        kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO
    )
    private var netCallback: android.net.ConnectivityManager.NetworkCallback? = null

    override fun onStart() {
        super.onStart()
        flushScope.launch { runCatching { repo.flushOutbox() } }
        runCatching {
            val cm = getSystemService(android.net.ConnectivityManager::class.java)
            val cb = object : android.net.ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: android.net.Network) {
                    repo.onNetworkAvailable()
                    flushScope.launch { runCatching { repo.flushOutbox() } }
                }
            }
            cm.registerDefaultNetworkCallback(cb)
            netCallback = cb
        }
    }

    override fun onStop() {
        super.onStop()
        netCallback?.let { cb ->
            runCatching { getSystemService(android.net.ConnectivityManager::class.java).unregisterNetworkCallback(cb) }
        }
        netCallback = null
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) applyImmersive()
    }

    // uiMode is in configChanges (no recreation on a dark-mode switch), so
    // re-apply the edge-to-edge system-bar styling for the new mode.
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        enableEdgeToEdge()
        // enableEdgeToEdge() must not leave the bars showing over a player.
        applyImmersive()
    }

    private fun tryEnterPip() {
        if (!pipEnabled) {
            Log.d("KhouchPip", "skip enter: pipEnabled=false (not on player)")
            return
        }
        if (isInPictureInPictureMode) return
        val params = PictureInPictureParams.Builder()
            // 16:9 — clamps automatically if real video aspect differs.
            .setAspectRatio(Rational(16, 9))
            .build()
        val ok = runCatching { enterPictureInPictureMode(params) }
            .onFailure { Log.w("KhouchPip", "enterPiP failed", it) }
            .getOrDefault(false)
        Log.d("KhouchPip", "enterPiP returned $ok")
    }

    // Fires when the user dismisses the activity (home button, recent
    // apps gesture). Matches YouTube / Netflix behaviour — playback
    // keeps going in a floating window instead of pausing.
    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        tryEnterPip()
    }

    override fun onPictureInPictureModeChanged(
        isInPictureInPictureMode: Boolean,
        newConfig: Configuration,
    ) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        if (!isInPictureInPictureMode) applyImmersive()
        applyOrientation(isInPictureInPictureMode)
        pipState.value = isInPictureInPictureMode
    }
}
