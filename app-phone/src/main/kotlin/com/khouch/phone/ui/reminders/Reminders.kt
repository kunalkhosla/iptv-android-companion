package com.khouch.phone.ui.reminders

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.khouch.core.data.model.Reminder
import com.khouch.core.data.repo.KhouchRepository
import com.khouch.core.reminders.ReminderLogic
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.koin.compose.koinInject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

fun formatReminderTime(startTs: Long): String =
    SimpleDateFormat("EEE h:mm a", Locale.US).format(Date(startTs * 1000))

/** Programme details from the guide, with Remind me for a future programme. */
@Composable
fun ProgrammeDialog(
    channel: String,
    title: String,
    description: String?,
    startTs: Long,
    stopTs: Long,
    future: Boolean,
    reminderSet: Boolean,
    onToggleReminder: () -> Unit,
    onWatch: () -> Unit,
    onDismiss: () -> Unit,
    onReplay: (() -> Unit)? = null,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title, maxLines = 2, overflow = TextOverflow.Ellipsis) },
        text = {
            Column {
                Text("$channel  ${formatReminderTime(startTs)} - ${SimpleDateFormat("h:mm a", Locale.US).format(Date(stopTs * 1000))}",
                    color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp)
                if (!description.isNullOrBlank()) {
                    Text(description, fontSize = 14.sp, maxLines = 6, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 8.dp))
                }
            }
        },
        confirmButton = {
            if (future) {
                TextButton(onClick = onToggleReminder) { Text(if (reminderSet) "Cancel reminder" else "Remind me") }
            } else if (onReplay != null) {
                TextButton(onClick = onReplay) { Text("Replay") }
            } else {
                TextButton(onClick = onWatch) { Text("Watch") }
            }
        },
        dismissButton = {
            Row {
                if (future || onReplay != null) TextButton(onClick = onWatch) { Text("Watch channel") }
                TextButton(onClick = onDismiss) { Text("Close") }
            }
        },
    )
}

/** This profile's reminders. */
@Composable
fun RemindersDialog(onDismiss: () -> Unit) {
    val repo: KhouchRepository = koinInject()
    val state by repo.reminders.collectAsState()
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    LaunchedEffect(Unit) { runCatching { repo.refreshReminders() } }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("My reminders") },
        text = {
            if (state.reminders.isEmpty()) {
                Text("No reminders. Tap a programme in the guide to set one.", fontSize = 14.sp)
            } else {
                LazyColumn(Modifier.heightIn(max = 420.dp)) {
                    items(state.reminders, key = { it.id }) { r ->
                        Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(r.title, fontWeight = FontWeight.SemiBold, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text("${r.channel}  ${formatReminderTime(r.startTs)}", fontSize = 12.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(ReminderLogic.statusLabel(r), fontSize = 12.sp,
                                    color = if (r.status == "pending" && r.note == null) MaterialTheme.colorScheme.onSurfaceVariant
                                            else MaterialTheme.colorScheme.primary)
                            }
                            TextButton(onClick = {
                                scope.launch { runCatching { repo.deleteReminder(r.id) } }
                            }) { Text("Delete") }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Done") } },
    )
}

/**
 * Polls this profile's reminders while the app is in the foreground and shows
 * a banner for each one due. Never starts playback: only OK does (onWatch).
 */
@Composable
fun ReminderBannerHost(enabled: Boolean, onWatch: (Reminder) -> Unit, modifier: Modifier = Modifier) {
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
    var nowSec by androidx.compose.runtime.remember(r.id) { androidx.compose.runtime.mutableLongStateOf(System.currentTimeMillis() / 1000) }
    LaunchedEffect(r.id) {
        while (true) { delay(15_000L); nowSec = System.currentTimeMillis() / 1000 }
    }
    Row(
        modifier = modifier
            .padding(12.dp)
            .background(Color(0xF0111114), RoundedCornerShape(14.dp))
            .padding(start = 16.dp, top = 6.dp, bottom = 6.dp, end = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(ReminderLogic.bannerText(r, nowSec), color = Color.White, fontSize = 14.sp,
            modifier = Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis)
        TextButton(onClick = {
            queue.remove(r)
            repo.ackReminderDetached(r.id)
        }) { Text("Dismiss") }
        TextButton(onClick = {
            queue.remove(r)
            repo.ackReminderDetached(r.id)
            onWatch(r)
        }) { Text("OK") }
    }
}
