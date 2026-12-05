package com.khouch.phone.ui.player

import android.os.Build
import android.view.ViewTreeObserver
import android.view.Window
import android.view.WindowInsets as PlatformInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.mandatorySystemGestures
import androidx.compose.foundation.layout.union
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.khouch.phone.MainActivity

/** Where player controls may sit while the bars are hidden: clear of the cutout and the gesture edges. */
val playerSafeInsets: WindowInsets
    @Composable get() = WindowInsets.displayCutout.union(WindowInsets.mandatorySystemGestures)

/** Hide status + navigation bars on [window] (swipe shows them briefly) and draw into the cutout. */
fun Window.hideSystemBars() {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        attributes = attributes.apply {
            layoutInDisplayCutoutMode =
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                else WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
    }
    WindowCompat.setDecorFitsSystemWindows(this, false)
    WindowInsetsControllerCompat(this, decorView).apply {
        systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        // The bars come back over black video.
        isAppearanceLightStatusBars = false
        isAppearanceLightNavigationBars = false
        hide(WindowInsetsCompat.Type.systemBars())
    }
}

/** A player surface is on screen: the activity stays immersive until the last one leaves. */
@Composable
fun ImmersivePlayer() {
    val activity = LocalContext.current as? MainActivity ?: return
    DisposableEffect(activity) {
        activity.acquireImmersive()
        onDispose { activity.releaseImmersive() }
    }
}

/**
 * Call inside the content of a dialog, bottom sheet or menu that can open over
 * a player: its window takes focus and would otherwise bring the bars back.
 * No-op when no player is up.
 */
@Composable
fun KeepImmersive() {
    val activity = LocalContext.current.findMainActivity() ?: return
    if (!activity.playerUp()) return
    val view = LocalView.current
    val orientation = LocalConfiguration.current.orientation
    DisposableEffect(view, orientation) {
        fun apply() {
            val window = generateSequence<Any>(view) { (it as? android.view.View)?.parent }
                .filterIsInstance<DialogWindowProvider>().firstOrNull()?.window
            if (window != null) {
                window.hideSystemBars()
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                // Menus are popups without a Window of their own.
                view.windowInsetsController?.let {
                    it.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                    it.hide(PlatformInsets.Type.systemBars())
                }
            }
        }
        val onFocus = ViewTreeObserver.OnWindowFocusChangeListener { if (it) apply() }
        val observer = view.viewTreeObserver
        observer.addOnWindowFocusChangeListener(onFocus)
        apply()
        view.post { apply() }
        onDispose {
            if (observer.isAlive) observer.removeOnWindowFocusChangeListener(onFocus)
        }
    }
}

private fun android.content.Context.findMainActivity(): MainActivity? =
    generateSequence(this) { (it as? android.content.ContextWrapper)?.baseContext }
        .filterIsInstance<MainActivity>().firstOrNull()
