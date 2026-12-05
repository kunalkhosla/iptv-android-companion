package com.khouch.tv.ui.notify

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Card
import androidx.tv.material3.CardDefaults
import androidx.tv.material3.Text
import com.khouch.tv.data.model.CatalogRef
import com.khouch.tv.data.model.TmdbCard
import com.khouch.tv.data.repo.KhouchRepository
import com.khouch.tv.ui.common.KhouchCardBorder
import com.khouch.tv.ui.theme.KhouchColors
import kotlinx.coroutines.launch
import org.koin.compose.koinInject

@Composable
internal fun DialogFrame(title: String, content: @Composable () -> Unit) {
    Column(
        modifier = Modifier
            .background(KhouchColors.Bg2, RoundedCornerShape(16.dp))
            .border(1.dp, KhouchColors.Line, RoundedCornerShape(16.dp))
            .padding(24.dp)
            .width(640.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(title, color = KhouchColors.Fg, fontSize = 22.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        content()
    }
}

@Composable
internal fun ActionCard(label: String, modifier: Modifier = Modifier, primary: Boolean = false, onClick: () -> Unit) {
    Card(
        onClick = onClick,
        colors = com.khouch.tv.ui.common.chipColors(selected = primary),
        border = com.khouch.tv.ui.common.KhouchChipBorder(),
        modifier = modifier,
    ) {
        Text(label, fontSize = 17.sp, maxLines = 1, modifier = Modifier.padding(horizontal = 20.dp, vertical = 10.dp))
    }
}

/** Focus [req] once it is attached (dialogs compose a frame after they open). */
@Composable
internal fun FocusOnOpen(req: FocusRequester, key: Any? = Unit) {
    LaunchedEffect(key) {
        for (attempt in 0 until 10) {
            withFrameNanos {}
            if (runCatching { req.requestFocus() }.isSuccess) return@LaunchedEffect
        }
    }
}

/** Long-press OK on a Continue Watching tile. */
@Composable
fun ContinueTileMenu(title: String, onRemove: () -> Unit, onDismiss: () -> Unit) {
    val cancel = remember { FocusRequester() }
    // The OK that long-pressed the tile is still held when the menu opens: ignore OK
    // key-ups (and repeats) until a fresh OK press, so letting go never picks an action.
    var armed by remember { mutableStateOf(false) }
    androidx.compose.ui.window.Dialog(onDismissRequest = onDismiss) {
        Box(
            Modifier.onPreviewKeyEvent { e ->
                val ok = e.key == androidx.compose.ui.input.key.Key.DirectionCenter || e.key == androidx.compose.ui.input.key.Key.Enter ||
                    e.key == androidx.compose.ui.input.key.Key.NumPadEnter
                if (!ok) return@onPreviewKeyEvent false
                if (e.type == androidx.compose.ui.input.key.KeyEventType.KeyDown && e.nativeKeyEvent.repeatCount == 0) armed = true
                !armed
            },
        ) {
            DialogFrame(title) {
                ActionCard("Remove from Continue Watching", Modifier.fillMaxWidth(), primary = true, onClick = onRemove)
                ActionCard("Cancel", Modifier.fillMaxWidth().focusRequester(cancel), onClick = onDismiss)
            }
        }
    }
    FocusOnOpen(cancel)
}

/**
 * A title the catalog may not have (person page "Not on Khouch yet"): details from
 * GET /api/tmdb-title + Notify me (OK toggles). In the catalog after all: Open.
 */
@Composable
fun TmdbTitleDialog(seed: TmdbCard, onOpen: (CatalogRef) -> Unit, onDismiss: () -> Unit) {
    val repo: KhouchRepository = koinInject()
    val list by repo.notifyMe.collectAsState()
    val context = androidx.compose.ui.platform.LocalContext.current
    val scope = rememberCoroutineScope()
    var card by remember { mutableStateOf(seed) }
    var busy by remember { mutableStateOf(false) }
    val first = remember { FocusRequester() }
    LaunchedEffect(seed.kind, seed.tmdbId) {
        runCatching { repo.tmdbTitle(seed.kind, seed.tmdbId) }.onSuccess { card = it }
        runCatching { repo.loadNotifyMe() }
    }
    val on = NotifyLogic.isOn(card, list)
    val today = remember { java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date()) }
    androidx.compose.ui.window.Dialog(onDismissRequest = onDismiss) {
        DialogFrame(NotifyLogic.displayTitle(card.title, card.year)) {
            Row(horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                Box(
                    Modifier.width(120.dp).aspectRatio(2f / 3f).clip(RoundedCornerShape(8.dp)),
                ) {
                    com.khouch.tv.ui.common.PosterImage(url = card.poster, title = card.title, modifier = Modifier.fillMaxSize())
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(NotifyLogic.metaLine(card, today), color = KhouchColors.FgDim, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    card.overview?.let { Text(it, color = KhouchColors.Fg, fontSize = 15.sp, maxLines = 5, overflow = TextOverflow.Ellipsis) }
                    val ref = card.inCatalog
                    Text(
                        when {
                            ref != null -> "This is on Khouch."
                            on -> "It shows up in Now on Khouch when it lands."
                            else -> "Not on Khouch yet."
                        },
                        color = KhouchColors.FgDim, fontSize = 14.sp,
                    )
                }
            }
            Spacer(Modifier.width(1.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                val ref = card.inCatalog
                if (ref != null) {
                    ActionCard("Open", Modifier.focusRequester(first), primary = true) { onOpen(ref) }
                } else {
                    ActionCard(if (on) "Notifying \u2713" else "Notify me", Modifier.focusRequester(first), primary = !on) {
                        if (busy) return@ActionCard
                        busy = true
                        scope.launch {
                            val res = runCatching { repo.setNotify(card, !on) }
                            busy = false
                            res.onSuccess { r -> if (r != null) card = card.copy(inCatalog = r) }
                            res.exceptionOrNull()?.let { e ->
                                if (e is kotlinx.coroutines.CancellationException) throw e
                                val code = (e as? retrofit2.HttpException)?.code()
                                android.widget.Toast.makeText(context, NotifyLogic.errorMessage(code), android.widget.Toast.LENGTH_SHORT).show()
                            }
                        }
                    }
                }
                ActionCard("Close", onClick = onDismiss)
            }
        }
    }
    FocusOnOpen(first, card.inCatalog != null)
}

/** Settings > Notify me: this profile's list. Landed titles: Open / Remove; waiting: Remove. */
@Composable
fun NotifyListDialog(onOpen: (CatalogRef) -> Unit, onDismiss: () -> Unit) {
    val repo: KhouchRepository = koinInject()
    val loadedList by repo.notifyMe.collectAsState()
    val list = loadedList.orEmpty()
    val context = androidx.compose.ui.platform.LocalContext.current
    val scope = rememberCoroutineScope()
    var loaded by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        failed = runCatching { repo.loadNotifyMe() }.isFailure
        loaded = true
    }
    androidx.compose.ui.window.Dialog(onDismissRequest = onDismiss) {
        DialogFrame("Notify me") {
            if (!loaded) {
                Text("Loading\u2026", color = KhouchColors.FgDim, fontSize = 16.sp)
                return@DialogFrame
            }
            if (failed) {
                Text("Couldn't load your list.", color = KhouchColors.FgDim, fontSize = 16.sp)
                ActionCard("Close", Modifier.focusRequester(first), onClick = onDismiss)
                return@DialogFrame
            }
            if (list.isEmpty()) {
                Text(
                    "Nothing here yet. Titles Khouch doesn't have show up on cast pages as \"Not on Khouch yet\"; open one and pick Notify me.",
                    color = KhouchColors.FgDim, fontSize = 16.sp,
                )
                ActionCard("Close", Modifier.focusRequester(first), onClick = onDismiss)
                return@DialogFrame
            }
            LazyColumn(Modifier.heightIn(max = 420.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                itemsIndexed(list, key = { _, e -> "${e.kind}:${e.tmdbId}" }) { i, e ->
                    Row(
                        Modifier.fillMaxWidth().background(KhouchColors.Bg3, RoundedCornerShape(12.dp)).padding(horizontal = 16.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(NotifyLogic.displayTitle(e.title, e.year), color = KhouchColors.Fg, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(NotifyLogic.statusLine(e), color = if (e.landed != null) KhouchColors.Accent else KhouchColors.FgDim, fontSize = 14.sp)
                        }
                        val landed = e.landed
                        val focusMod = if (i == 0) Modifier.focusRequester(first) else Modifier
                        if (landed != null) ActionCard("Open", focusMod) { onOpen(CatalogRef(landed.mode, landed.id)) }
                        ActionCard("Remove", if (landed == null) focusMod else Modifier) {
                            scope.launch {
                                runCatching { repo.removeNotify(e.kind, e.tmdbId) }.exceptionOrNull()?.let { err ->
                                    if (err is kotlinx.coroutines.CancellationException) throw err
                                    android.widget.Toast.makeText(context, "Couldn't remove it.", android.widget.Toast.LENGTH_SHORT).show()
                                }
                            }
                        }
                    }
                }
            }
            ActionCard("Close", onClick = onDismiss)
        }
    }
    FocusOnOpen(first, loaded to list.size)
}
