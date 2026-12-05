package com.khouch.phone.ui.notify

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.khouch.core.data.model.CatalogRef
import com.khouch.core.data.model.TmdbCard
import com.khouch.core.data.repo.KhouchRepository
import com.khouch.core.notify.NotifyLogic
import kotlinx.coroutines.launch
import org.koin.compose.koinInject

/** "Not on Khouch yet" row (person page, search): TMDB titles the catalog lacks. Tap opens [TmdbTitleSheet]. */
@Composable
fun ElsewhereRow(title: String, cards: List<TmdbCard>, onClick: (TmdbCard) -> Unit) {
    Column {
        Text(
            "$title \u00B7 ${cards.size}",
            color = MaterialTheme.colorScheme.onBackground,
            fontWeight = FontWeight.SemiBold,
            fontSize = 18.sp,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        )
        LazyRow(
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            contentPadding = PaddingValues(horizontal = 16.dp),
        ) {
            items(cards, key = { "${it.kind}:${it.tmdbId}" }) { c ->
                Column(Modifier.width(124.dp).clickable { onClick(c) }) {
                    Box(
                        Modifier.fillMaxWidth().aspectRatio(2f / 3f).clip(RoundedCornerShape(6.dp))
                            .background(MaterialTheme.colorScheme.surface),
                    ) {
                        com.khouch.phone.ui.common.PosterImage(url = c.poster, title = c.title, modifier = Modifier.fillMaxSize())
                        if (c.notify) {
                            Text(
                                "Notifying",
                                color = Color.White,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.align(Alignment.TopStart).padding(4.dp)
                                    .background(Color(0xB8000000), RoundedCornerShape(3.dp))
                                    .padding(horizontal = 5.dp, vertical = 2.dp),
                            )
                        }
                    }
                    Spacer(Modifier.height(4.dp))
                    Text(c.title, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurface, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    val sub = listOfNotNull(c.year, c.character?.takeIf { it.isNotBlank() }?.let { "as $it" }).joinToString(" \u00B7 ")
                    if (sub.isNotEmpty()) Text(sub, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        Spacer(Modifier.height(8.dp))
    }
}

/** A title the catalog may not have: details + Notify me. In the catalog after all: Open. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TmdbTitleSheet(seed: TmdbCard, onOpen: (CatalogRef) -> Unit, onDismiss: () -> Unit) {
    val repo: KhouchRepository = koinInject()
    val list by repo.notifyMe.collectAsState()
    val context = androidx.compose.ui.platform.LocalContext.current
    val scope = rememberCoroutineScope()
    var card by remember { mutableStateOf(seed) }
    var busy by remember { mutableStateOf(false) }
    LaunchedEffect(seed.kind, seed.tmdbId) {
        runCatching { repo.tmdbTitle(seed.kind, seed.tmdbId) }.onSuccess { card = it }
        runCatching { repo.loadNotifyMe() }
    }
    val on = NotifyLogic.isOn(card, list)
    val today = remember { java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date()) }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 24.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                Box(Modifier.width(100.dp).aspectRatio(2f / 3f).clip(RoundedCornerShape(6.dp))) {
                    com.khouch.phone.ui.common.PosterImage(url = card.poster, title = card.title, modifier = Modifier.fillMaxSize())
                }
                Column(Modifier.weight(1f)) {
                    Text(
                        NotifyLogic.displayTitle(card.title, card.year),
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(NotifyLogic.metaLine(card, today), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.height(8.dp))
                    Text(
                        when {
                            card.inCatalog != null -> "This is on Khouch."
                            on -> "It shows up in Now on Khouch when it lands."
                            else -> "Not on Khouch yet."
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            card.overview?.let {
                Spacer(Modifier.height(12.dp))
                Text(
                    it,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.heightIn(max = 160.dp).verticalScroll(rememberScrollState()),
                )
            }
            Spacer(Modifier.height(16.dp))
            val ref = card.inCatalog
            if (ref != null) {
                Button(onClick = { onOpen(ref) }, modifier = Modifier.fillMaxWidth()) { Text("Open") }
            } else if (on) {
                OutlinedButton(onClick = { toggle(scope, repo, card, false, context, { busy = it }) { r -> card = card.copy(inCatalog = r) } }, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                    Text("Notifying \u2713")
                }
            } else {
                Button(onClick = { toggle(scope, repo, card, true, context, { busy = it }) { r -> card = card.copy(inCatalog = r) } }, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                    Text("Notify me")
                }
            }
        }
    }
}

private fun toggle(
    scope: kotlinx.coroutines.CoroutineScope,
    repo: KhouchRepository,
    card: TmdbCard,
    on: Boolean,
    context: android.content.Context,
    setBusy: (Boolean) -> Unit,
    onInCatalog: (CatalogRef) -> Unit,
) {
    setBusy(true)
    scope.launch {
        val res = runCatching { repo.setNotify(card, on) }
        setBusy(false)
        res.onSuccess { r -> if (r != null) onInCatalog(r) }
        res.exceptionOrNull()?.let { e ->
            if (e is kotlinx.coroutines.CancellationException) throw e
            val code = com.khouch.core.playback.PlaybackErrorPolicy.apiErrorStatus(e)
            android.widget.Toast.makeText(context, NotifyLogic.errorMessage(code), android.widget.Toast.LENGTH_SHORT).show()
        }
    }
}

/** Settings > Notify me list: waiting titles (Remove) and ones now on Khouch (Open / Remove). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NotifyListSheet(onOpen: (CatalogRef, String) -> Unit, onDismiss: () -> Unit) {
    val repo: KhouchRepository = koinInject()
    val loadedList by repo.notifyMe.collectAsState()
    val list = loadedList.orEmpty()
    val context = androidx.compose.ui.platform.LocalContext.current
    val scope = rememberCoroutineScope()
    var loaded by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        failed = runCatching { repo.loadNotifyMe() }.isFailure
        loaded = true
    }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().padding(bottom = 24.dp).verticalScroll(rememberScrollState())) {
            Text(
                "Notify me",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
            )
            when {
                !loaded -> Text("Loading\u2026", color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(20.dp))
                failed -> Text("Couldn't load your list.", color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(20.dp))
                list.isEmpty() -> Text(
                    "Nothing here yet. Titles Khouch doesn't have show up in search and on cast pages as \"Not on Khouch yet\"; open one and tap Notify me.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
                )
                else -> list.forEach { e ->
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(start = 20.dp, end = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                NotifyLogic.displayTitle(e.title, e.year),
                                style = MaterialTheme.typography.bodyLarge,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                NotifyLogic.statusLine(e),
                                style = MaterialTheme.typography.bodySmall,
                                color = if (e.landed != null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        val landed = e.landed
                        if (landed != null) TextButton(onClick = { onOpen(CatalogRef(landed.mode, landed.id), e.title) }) { Text("Open") }
                        TextButton(onClick = {
                            scope.launch {
                                runCatching { repo.removeNotify(e.kind, e.tmdbId) }.exceptionOrNull()?.let { err ->
                                    if (err is kotlinx.coroutines.CancellationException) throw err
                                    android.widget.Toast.makeText(context, "Couldn't remove it.", android.widget.Toast.LENGTH_SHORT).show()
                                }
                            }
                        }) { Text("Remove") }
                    }
                }
            }
        }
    }
}
