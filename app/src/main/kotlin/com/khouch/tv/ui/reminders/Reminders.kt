package com.khouch.tv.ui.reminders

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.tv.material3.Card
import androidx.tv.material3.CardDefaults
import androidx.tv.material3.Text
import com.khouch.tv.data.model.EpgEntry
import com.khouch.tv.data.model.Reminder
import com.khouch.tv.data.model.Stream
import com.khouch.tv.data.repo.KhouchRepository
import com.khouch.tv.reminders.ReminderLogic
import com.khouch.tv.ui.theme.KhouchColors
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.koin.compose.koinInject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private fun whenLabel(startTs: Long, stopTs: Long): String {
    val d = SimpleDateFormat("EEE h:mm a", Locale.US).format(Date(startTs * 1000))
    val e = SimpleDateFormat("h:mm a", Locale.US).format(Date(stopTs * 1000))
    return "$d - $e"
}

@Composable
private fun DialogFrame(title: String, content: @Composable () -> Unit) {
    Column(
        modifier = Modifier
            .background(KhouchColors.Bg2, RoundedCornerShape(16.dp))
            .border(1.dp, KhouchColors.Line, RoundedCornerShape(16.dp))
            .padding(24.dp)
            .width(620.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(title, color = KhouchColors.Fg, fontSize = 22.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        content()
    }
}

@Composable
private fun RowCard(modifier: Modifier = Modifier, onClick: () -> Unit, content: @Composable () -> Unit) {
    Card(
        onClick = onClick,
        colors = com.khouch.tv.ui.common.chipColors(),
        border = com.khouch.tv.ui.common.KhouchChipBorder(),
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) { content() }
    }
}

/** Upcoming programmes on one channel; OK sets / cancels a reminder. A channel
 *  with catch-up also lists past programmes to replay ([onReplay], epoch s). */
@Composable
fun ChannelRemindersDialog(channel: Stream, programs: List<EpgEntry>, onDismiss: () -> Unit, onReplay: (Long) -> Unit = {}) {
    val repo: KhouchRepository = koinInject()
    val state by repo.reminders.collectAsState()
    val scope = rememberCoroutineScope()
    val context = androidx.compose.ui.platform.LocalContext.current
    val nowSec = remember { System.currentTimeMillis() / 1000 }
    // Guides can carry the same start twice (overlapping feeds): one row each.
    val upcoming = remember(programs) {
        programs.filter { ReminderLogic.isFuture(it.startTs, nowSec) && it.stopTs != null }
            .distinctBy { it.startTs }
            .sortedBy { it.startTs }.take(16)
    }
    LaunchedEffect(Unit) { runCatching { repo.refreshReminders() } }
    val archived = channel.tvArchive > 0
    var showEarlier by remember { androidx.compose.runtime.mutableStateOf(false) }
    var earlier by remember { androidx.compose.runtime.mutableStateOf<List<com.khouch.tv.data.model.CatchupProgramme>?>(null) }
    if (archived) LaunchedEffect(channel.id) {
        earlier = runCatching { repo.catchupProgrammes(channel.id) }.getOrDefault(emptyList()).asReversed()
    }
    androidx.compose.ui.window.Dialog(onDismissRequest = onDismiss) {
        val name = com.khouch.tv.ui.live.normalizeChannelName(channel.name)
        DialogFrame(if (showEarlier) "Replay: $name" else "Remind me: $name") {
            val toggle = remember { FocusRequester() }
            if (archived) RowCard(modifier = Modifier.focusRequester(toggle), onClick = { showEarlier = !showEarlier }) {
                Text(if (showEarlier) "Upcoming programmes" else "Replay earlier programmes", fontSize = 17.sp)
            }
            if (showEarlier) {
                val list = earlier
                if (list.isNullOrEmpty()) {
                    Text(if (list == null) "Loading…" else "No earlier programmes in the guide.", color = KhouchColors.FgDim, fontSize = 16.sp)
                } else LazyColumn(Modifier.heightIn(max = 440.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    itemsIndexed(list, key = { _, p -> p.startTs }) { _, p ->
                        RowCard(onClick = { onDismiss(); onReplay(p.startTs) }) {
                            Text(p.title.ifBlank { "Untitled" }, fontSize = 17.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(whenLabel(p.startTs, p.stopTs), fontSize = 14.sp, maxLines = 1)
                        }
                    }
                }
                LaunchedEffect(Unit) { runCatching { toggle.requestFocus() } }
                return@DialogFrame
            }
            if (upcoming.isEmpty()) {
                Text("No upcoming programmes in the guide.", color = KhouchColors.FgDim, fontSize = 16.sp)
                RowCard(onClick = onDismiss) { Text("Close", fontSize = 17.sp) }
                return@DialogFrame
            }
            val first = remember { FocusRequester() }
            LazyColumn(Modifier.heightIn(max = 440.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                itemsIndexed(upcoming, key = { _, p -> p.startTs ?: 0L }) { _, p ->
                    val existing = ReminderLogic.find(state.reminders, channel.id, p.startTs, p.title)
                    val mod = if (p === upcoming.first()) Modifier.focusRequester(first) else Modifier
                    RowCard(modifier = mod, onClick = {
                        scope.launch {
                            val res = runCatching {
                                if (existing != null) repo.deleteReminder(existing.id)
                                else repo.addReminder(
                                    channel.id,
                                    ReminderLogic.titleFor(p.title, com.khouch.tv.ui.live.normalizeChannelName(channel.name)),
                                    p.startTs!!, p.stopTs!!,
                                )
                            }
                            res.exceptionOrNull()?.let { e ->
                                if (e is kotlinx.coroutines.CancellationException) throw e
                                val code = com.khouch.tv.playback.PlaybackErrorPolicy.apiErrorStatus(e)
                                val msg = if (existing != null) "Couldn't remove the reminder." else ReminderLogic.createErrorMessage(code)
                                android.widget.Toast.makeText(context, msg, android.widget.Toast.LENGTH_SHORT).show()
                            }
                        }
                    }) {
                        Row {
                            Text(p.title?.takeIf { it.isNotBlank() } ?: "Untitled", fontSize = 17.sp, maxLines = 1,
                                overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                            Text(if (existing != null) "Reminder set" else "Remind me", fontSize = 15.sp,
                                modifier = Modifier.padding(start = 12.dp))
                        }
                        Text(whenLabel(p.startTs!!, p.stopTs!!), fontSize = 14.sp, maxLines = 1)
                    }
                }
            }
            LaunchedEffect(Unit) { runCatching { first.requestFocus() } }
        }
    }
}

/** This profile's reminders; OK removes one. */
@Composable
fun RemindersListDialog(onDismiss: () -> Unit) {
    val repo: KhouchRepository = koinInject()
    val context = androidx.compose.ui.platform.LocalContext.current
    val state by repo.reminders.collectAsState()
    val scope = rememberCoroutineScope()
    LaunchedEffect(Unit) { runCatching { repo.refreshReminders() } }
    // After a delete, focus moves to the row that took its place (or the one
    // above it, or Close), never off the dialog.
    val rowFocus = remember { HashMap<String, FocusRequester>() }
    var refocus by remember { androidx.compose.runtime.mutableStateOf<Pair<Int, String>?>(null) }
    androidx.compose.ui.window.Dialog(onDismissRequest = onDismiss) {
        DialogFrame("My reminders") {
            val first = remember { FocusRequester() }
            if (state.reminders.isEmpty()) {
                Text("No reminders. In the guide, press RIGHT on a channel to set one.", color = KhouchColors.FgDim, fontSize = 16.sp)
                RowCard(modifier = Modifier.focusRequester(first), onClick = onDismiss) { Text("Close", fontSize = 17.sp) }
            } else {
                LazyColumn(Modifier.heightIn(max = 440.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    itemsIndexed(state.reminders, key = { _, it -> it.id }) { i, r ->
                        val fr = rowFocus.getOrPut(r.id) { FocusRequester() }
                        val mod = (if (i == 0) Modifier.focusRequester(first) else Modifier).focusRequester(fr)
                        RowCard(modifier = mod, onClick = {
                            refocus = i to r.id
                            scope.launch {
                                runCatching { repo.deleteReminder(r.id) }.onFailure { e ->
                                    if (e is kotlinx.coroutines.CancellationException) throw e
                                    refocus = null
                                    android.widget.Toast.makeText(context, "Couldn't remove the reminder.", android.widget.Toast.LENGTH_SHORT).show()
                                }
                            }
                        }) {
                            Row {
                                Text(r.title, fontSize = 17.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                                Text("Remove", fontSize = 15.sp, modifier = Modifier.padding(start = 12.dp))
                            }
                            Text("${r.channel}  ${whenLabel(r.startTs, r.stopTs)}  ${ReminderLogic.statusLabel(r)}",
                                fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
            LaunchedEffect(state.reminders.isEmpty()) { runCatching { first.requestFocus() } }
            LaunchedEffect(state.reminders) {
                val (i, deletedId) = refocus ?: return@LaunchedEffect
                val list = state.reminders
                if (list.any { it.id == deletedId }) return@LaunchedEffect // not gone yet
                if (list.isEmpty()) { refocus = null; return@LaunchedEffect }
                val target = list[i.coerceAtMost(list.size - 1)]
                // Let the list lay out the shifted rows first.
                androidx.compose.runtime.withFrameNanos { }
                runCatching { rowFocus[target.id]?.requestFocus() }
                refocus = null
                rowFocus.keys.retainAll(list.map { it.id }.toSet())
            }
        }
    }
}

/**
 * Polls this profile's reminders while the app is in the foreground and
 * shows each due one: Watch (tunes, the viewer's choice) or Dismiss. A
 * reminder never starts playback by itself. Unanswered, it closes after a
 * minute without acknowledging (another device may still answer it).
 */
@Composable
fun TvReminderHost(enabled: Boolean, onWatch: (Reminder) -> Unit) {
    val repo: KhouchRepository = koinInject()
    val state by repo.reminders.collectAsState()
    val seen = remember { HashSet<String>() }
    val queue = remember { mutableStateListOf<Reminder>() }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(enabled, lifecycle) {
        if (!enabled) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                runCatching { repo.refreshReminders() }
                delay(ReminderLogic.POLL_MS)
            }
        }
    }
    LaunchedEffect(state.due, enabled) {
        if (!enabled) { queue.clear(); return@LaunchedEffect }
        for (r in ReminderLogic.unseenDue(state.due, seen)) {
            seen.add(r.id)
            queue.add(r)
        }
    }
    val r = queue.firstOrNull() ?: return
    LaunchedEffect(r.id) {
        delay(60_000L)
        queue.remove(r)
    }
    val dismiss = {
        queue.remove(r)
        repo.ackReminderDetached(r.id)
    }
    androidx.compose.ui.window.Dialog(onDismissRequest = dismiss) {
        DialogFrame("Reminder") {
            Text(ReminderLogic.bannerText(r, System.currentTimeMillis() / 1000), color = KhouchColors.Fg, fontSize = 18.sp)
            val watch = remember { FocusRequester() }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Card(
                    onClick = {
                        queue.remove(r)
                        repo.ackReminderDetached(r.id)
                        onWatch(r)
                    },
                    colors = com.khouch.tv.ui.common.chipColors(),
                    border = com.khouch.tv.ui.common.KhouchChipBorder(),
                    modifier = Modifier.focusRequester(watch),
                ) { Text("Watch", fontSize = 17.sp, modifier = Modifier.padding(horizontal = 20.dp, vertical = 10.dp)) }
                Card(
                    onClick = dismiss,
                    colors = com.khouch.tv.ui.common.chipColors(),
                    border = com.khouch.tv.ui.common.KhouchChipBorder(),
                ) { Text("Dismiss", fontSize = 17.sp, modifier = Modifier.padding(horizontal = 20.dp, vertical = 10.dp)) }
            }
            LaunchedEffect(r.id) { runCatching { watch.requestFocus() } }
        }
    }
}
