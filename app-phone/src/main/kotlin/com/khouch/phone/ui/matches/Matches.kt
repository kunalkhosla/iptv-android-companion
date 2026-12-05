package com.khouch.phone.ui.matches

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.khouch.core.data.model.MatchAlertsResponse
import com.khouch.core.data.model.UpcomingMatch
import com.khouch.core.data.repo.KhouchRepository
import com.khouch.fonts.display
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.koin.compose.koinInject

/** "Today 9:30 PM" / "Tomorrow 4:50 AM" / "Sat 3:00 PM". */
fun matchWhen(startTs: Long, nowMs: Long = System.currentTimeMillis()): String {
    val start = Date(startTs * 1000)
    fun dayOf(ms: Long) = Calendar.getInstance().apply { timeInMillis = ms }.let { it.get(Calendar.YEAR) * 400 + it.get(Calendar.DAY_OF_YEAR) }
    val day = when (dayOf(start.time)) {
        dayOf(nowMs) -> "Today"
        dayOf(nowMs + 86_400_000L) -> "Tomorrow"
        else -> SimpleDateFormat("EEE", Locale.getDefault()).format(start)
    }
    return "$day ${SimpleDateFormat("h:mm a", Locale.getDefault()).format(start)}"
}

/** "Upcoming matches" above the guide. Nothing (no space) when there are none. */
@Composable
fun UpcomingMatchesRow(onWatch: (UpcomingMatch) -> Unit) {
    val repo: KhouchRepository = koinInject()
    var list by remember { mutableStateOf<List<UpcomingMatch>>(emptyList()) }
    var open by remember { mutableStateOf<UpcomingMatch?>(null) }
    LaunchedEffect(Unit) {
        while (true) {
            try { list = repo.matchAlerts().upcoming } catch (e: CancellationException) { throw e } catch (_: Exception) {}
            delay(60_000L)
        }
    }
    // Never starts by itself: a tap asks first.
    open?.let { m ->
        AlertDialog(
            onDismissRequest = { open = null },
            title = { Text(m.title) },
            text = { Text("${if (m.live) "Live now" else matchWhen(m.startTs)} · ${m.channel}") },
            confirmButton = { TextButton(onClick = { open = null; onWatch(m) }) { Text("Watch channel") } },
            dismissButton = { TextButton(onClick = { open = null }) { Text("Close") } },
        )
    }
    if (list.isEmpty()) return
    Column(Modifier.fillMaxWidth()) {
        Text(
            "Upcoming matches", style = MaterialTheme.typography.titleMedium.display(), fontSize = 17.sp,
            color = MaterialTheme.colorScheme.onBackground, modifier = Modifier.padding(start = 12.dp, top = 2.dp),
        )
        LazyRow(
            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(list, key = { it.key }) { m ->
                Surface(
                    onClick = { open = m },
                    color = MaterialTheme.colorScheme.surface,
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.width(200.dp),
                ) {
                    Column(Modifier.padding(horizontal = 10.dp, vertical = 8.dp)) {
                        Text(if (m.live) "Live now" else matchWhen(m.startTs), color = MaterialTheme.colorScheme.primary,
                            fontSize = 12.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                        Text(m.title, color = MaterialTheme.colorScheme.onSurface, fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(m.channel, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}

/** Settings > Match alerts: this profile's follows, suggestions and free text. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun MatchAlertsSheet(onDismiss: () -> Unit) {
    val repo: KhouchRepository = koinInject()
    val scope = rememberCoroutineScope()
    val context = androidx.compose.ui.platform.LocalContext.current
    var data by remember { mutableStateOf<MatchAlertsResponse?>(null) }
    var failed by remember { mutableStateOf(false) }
    var text by remember { mutableStateOf("") }
    LaunchedEffect(Unit) {
        try { data = repo.matchAlerts() } catch (e: CancellationException) { throw e } catch (_: Exception) { failed = true }
    }
    fun change(call: suspend () -> MatchAlertsResponse) {
        scope.launch {
            try {
                data = call()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                android.widget.Toast.makeText(context, "Couldn't update match alerts.", android.widget.Toast.LENGTH_SHORT).show()
            }
        }
    }
    fun addTyped() {
        val label = text.trim()
        if (label.length < 2) return
        text = ""
        change { repo.followMatch(label) }
    }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).imePadding().padding(horizontal = 16.dp).padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text("Match alerts", style = MaterialTheme.typography.titleLarge.display())
            val d = data
            if (d == null || !d.available) {
                Text(
                    when {
                        failed -> "Couldn't load match alerts."
                        d == null -> "Loading…"
                        else -> "Match alerts need the live guide, which this account doesn't have."
                    },
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                return@Column
            }
            Text("Following", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (d.follows.isEmpty()) Text("Not following anything yet.", color = MaterialTheme.colorScheme.onSurfaceVariant)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (f in d.follows) InputChip(selected = true, onClick = { change { repo.unfollowMatch(f.id) } }, label = { Text("${f.label}  ✕") })
            }
            OutlinedTextField(
                value = text,
                onValueChange = { text = it.take(40) },
                singleLine = true,
                label = { Text("Team or event") },
                trailingIcon = { TextButton(onClick = { addTyped() }) { Text("Follow") } },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { addTyped() }),
                modifier = Modifier.fillMaxWidth(),
            )
            Text("Suggestions", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (s in d.suggestions) SuggestionChip(onClick = { change { repo.followMatch(s) } }, label = { Text("+ $s") })
            }
        }
    }
}
