package com.khouch.phone.nav

import com.khouch.phone.ui.player.KeepImmersive
import android.content.Intent
import android.widget.Toast
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.navigation.NavController
import com.khouch.core.data.api.unlockLinkId
import com.khouch.core.data.model.OpenTitle
import com.khouch.core.data.model.TitleLink
import com.khouch.core.data.repo.KhouchRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** The title link waiting to be opened. It survives sign-in and the profile pick. */
object DeepLinks {
    private val _pending = MutableStateFlow<TitleLink?>(null)
    val pending: StateFlow<TitleLink?> = _pending

    fun offer(intent: Intent?) {
        if (intent?.action != Intent.ACTION_VIEW) return
        TitleLink.parse(intent.data?.path)?.let { _pending.value = it }
        unlockLinkId(intent.data?.path)?.let { _unlock.value = it }
    }

    // A scanned TV unlock code (unlock/UnlockPrompt.kt). Short-lived: not saved.
    private val _unlock = MutableStateFlow<String?>(null)
    val unlock: StateFlow<String?> = _unlock
    fun unlockDone(id: String) { _unlock.compareAndSet(id, null) }

    /** A link still waiting (at sign-in) when the process is killed. */
    fun save(out: android.os.Bundle) {
        _pending.value?.let { out.putString(KEY, "/open/${it.type}/${it.id}") }
    }

    fun restore(state: android.os.Bundle) {
        if (_pending.value == null) TitleLink.parse(state.getString(KEY))?.let { _pending.value = it }
    }

    private const val KEY = "khouch.pendingTitleLink"

    fun done(link: TitleLink) { _pending.compareAndSet(link, null) }
}

private val SIGN_IN_ROUTES = setOf(Routes.ServerUrl, Routes.Login, Routes.Profile)

/**
 * Opens the pending link's title page once signed in with a profile. The server
 * decides what the profile may see. Never starts playback by itself.
 */
@Composable
fun DeepLinkHandler(navController: NavController, currentRoute: String?, repo: KhouchRepository) {
    val pending by DeepLinks.pending.collectAsState()
    val context = LocalContext.current
    val ready = currentRoute != null && currentRoute !in SIGN_IN_ROUTES
    // A disk film or live channel has no detail screen (tapping plays): ask first.
    var diskFilm by remember { mutableStateOf<OpenTitle?>(null) }

    LaunchedEffect(pending, ready) {
        // A prompt from before a sign-out / profile switch, or an older link, is void.
        if (!ready || pending != null) diskFilm = null
        val link = pending ?: return@LaunchedEffect
        if (!ready) return@LaunchedEffect
        var title: OpenTitle? = null
        var error = "Couldn't open that link."
        // A just-restarted server answers 503 until its index is loaded. A 401
        // sends the app to Login, which cancels this; the link stays pending.
        for (attempt in 1..3) {
            try {
                title = repo.openTitle(link)
                if (title == null) error = if (link.type == "live") "That channel isn't available in Khouch on this profile."
                    else "That title isn't available in Khouch on this profile."
                break
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                delay(2_000L * attempt)
            }
        }
        val t = title
        if (t == null) {
            Toast.makeText(context, error, Toast.LENGTH_LONG).show()
        } else {
            val route = when {
                // A live channel opens its page (dialog below): playing is a tap there.
                t.type == "live" -> null
                t.type == "series" -> Routes.seriesDetail(t.id.toInt(), t.name)
                t.type == "movie" -> Routes.movieDetail(t.id.toInt(), t.name)
                t.isSeriesGroup -> Routes.diskSeriesDetail(t.id, t.name)
                else -> null
            }
            // A running player is left behind, not kept under the new page.
            // Read now: playback may have started while we were retrying.
            if (navController.currentDestination?.route == Routes.Player) navController.popBackStack()
            if (route == null) diskFilm = t else navController.navigate(route)
        }
        DeepLinks.done(link)
    }

    diskFilm?.let { film ->
        if (!ready) return@let
        AlertDialog(
            onDismissRequest = { diskFilm = null },
            title = { Text(film.name) },
            text = film.nowNextLines()?.let { lines -> { Text(lines) } },
            confirmButton = {
                KeepImmersive()
                TextButton(onClick = {
                    diskFilm = null
                    val live = film.type == "live"
                    navController.navigate(
                        Routes.player(if (live) "live" else "disk", film.id, film.container ?: if (live) "m3u8" else "mp4")
                    )
                }) { Text(if (film.type == "live") "Watch" else "Play") }
            },
            dismissButton = { TextButton(onClick = { diskFilm = null }) { Text("Close") } },
        )
    }
}

/** A live channel page's "now / next" lines; null for titles or without a guide. */
private fun OpenTitle.nowNextLines(): String? {
    val time = java.text.SimpleDateFormat("h:mm a", java.util.Locale.getDefault())
    return listOfNotNull(
        now?.let { "Now: ${it.title}" },
        next?.let { "${time.format(java.util.Date(it.startTs * 1000))}: ${it.title}" },
    ).joinToString("\n").ifEmpty { null }
}
