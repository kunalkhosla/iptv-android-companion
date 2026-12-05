package com.khouch.tv.ui.matches

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Card
import androidx.tv.material3.CardDefaults
import androidx.tv.material3.Text
import com.khouch.tv.data.model.MatchAlertsResponse
import com.khouch.tv.data.model.UpcomingMatch
import com.khouch.tv.data.repo.KhouchRepository
import com.khouch.tv.ui.common.focusBorder
import com.khouch.tv.ui.common.trapHorizontalFocus
import com.khouch.tv.ui.notify.ActionCard
import com.khouch.tv.ui.notify.DialogFrame
import com.khouch.tv.ui.notify.FocusOnOpen
import com.khouch.tv.ui.theme.KhouchColors
import com.khouch.tv.ui.theme.TvDimens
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
fun UpcomingMatchesRow(onPlay: (Int) -> Unit) {
    val repo: KhouchRepository = koinInject()
    var list by remember { mutableStateOf<List<UpcomingMatch>>(emptyList()) }
    var open by remember { mutableStateOf<UpcomingMatch?>(null) }
    var focusedKey by remember { mutableStateOf<String?>(null) }
    var rowHasFocus by remember { mutableStateOf(false) }
    val firstTile = remember { FocusRequester() }
    val rowState = androidx.compose.foundation.lazy.rememberLazyListState()
    val focusManager = androidx.compose.ui.platform.LocalFocusManager.current
    // The match played from this row: BACK from the player returns to its tile.
    var playedKey by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf<String?>(null) }
    val playedTile = remember { FocusRequester() }
    LaunchedEffect(list.isNotEmpty()) {
        val key = playedKey ?: return@LaunchedEffect
        if (list.isEmpty()) return@LaunchedEffect
        val index = list.indexOfFirst { it.key == key }.coerceAtLeast(0)
        rowState.scrollToItem(index)
        // After the guide has restored its own last channel.
        delay(700)
        playedKey = null
        runCatching { (if (list.getOrNull(index)?.key == key) playedTile else firstTile).requestFocus() }
    }
    LaunchedEffect(Unit) {
        while (true) {
            try {
                val next = repo.matchAlerts().upcoming
                val lost = rowHasFocus && next.none { it.key == focusedKey }
                // The row is leaving altogether: step down to the guide first.
                if (lost && next.isEmpty()) focusManager.moveFocus(androidx.compose.ui.focus.FocusDirection.Down)
                list = next
                if (lost && next.isNotEmpty()) {
                    rowState.scrollToItem(0)
                    androidx.compose.runtime.withFrameNanos {}
                    runCatching { firstTile.requestFocus() }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
            }
            delay(60_000L)
        }
    }
    // Never starts by itself: OK on a tile asks first.
    open?.let { m ->
        val first = remember { FocusRequester() }
        androidx.compose.ui.window.Dialog(onDismissRequest = { open = null }) {
            DialogFrame(m.title) {
                Text("${if (m.live) "Live now" else matchWhen(m.startTs)} · ${m.channel}", color = KhouchColors.FgDim, fontSize = 16.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    ActionCard("Watch channel", Modifier.focusRequester(first), primary = true) {
                        open = null
                        playedKey = m.key
                        onPlay(m.streamId.toInt())
                    }
                    ActionCard("Close") { open = null }
                }
            }
        }
        FocusOnOpen(first, m.key)
    }
    if (list.isEmpty()) return
    Column(Modifier.fillMaxWidth()) {
        Text(
            "Upcoming matches", color = KhouchColors.Fg, fontSize = 17.sp, style = com.khouch.tv.ui.theme.KhouchDisplay,
            modifier = Modifier.padding(start = TvDimens.SafeH),
        )
        LazyRow(
            contentPadding = PaddingValues(horizontal = TvDimens.SafeH, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            state = rowState,
            modifier = Modifier.onFocusChanged { rowHasFocus = it.hasFocus }.trapHorizontalFocus(),
        ) {
            itemsIndexed(list, key = { _, m -> m.key }) { i, m ->
                Card(
                    onClick = { open = m },
                    colors = CardDefaults.colors(containerColor = KhouchColors.Bg2, contentColor = KhouchColors.Fg, focusedContainerColor = KhouchColors.Bg3, focusedContentColor = KhouchColors.Fg),
                    border = com.khouch.tv.ui.common.KhouchCardBorder(),
                    scale = com.khouch.tv.ui.common.KhouchCardScale(1.04f),
                    modifier = Modifier.width(232.dp)
                        .then(if (i == 0) Modifier.focusRequester(firstTile) else Modifier)
                        .then(if (m.key == playedKey) Modifier.focusRequester(playedTile) else Modifier)
                        .onFocusChanged { if (it.isFocused) focusedKey = m.key },
                ) {
                    Column(Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
                        Text(if (m.live) "Live now" else matchWhen(m.startTs), color = KhouchColors.Accent, fontSize = 12.sp, maxLines = 1)
                        Text(m.title, color = KhouchColors.Fg, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(m.channel, color = KhouchColors.FgDim, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}

/** Settings > Match alerts: this profile's follows, suggestions and free text. */
@Composable
fun MatchAlertsDialog(onDismiss: () -> Unit) {
    val repo: KhouchRepository = koinInject()
    val scope = rememberCoroutineScope()
    val context = androidx.compose.ui.platform.LocalContext.current
    var data by remember { mutableStateOf<MatchAlertsResponse?>(null) }
    var failed by remember { mutableStateOf(false) }
    var text by remember { mutableStateOf("") }
    val first = remember { FocusRequester() }
    val field = remember { FocusRequester() }
    val followButton = remember { FocusRequester() }
    val suggestions = remember { FocusRequester() }
    var changes by remember { mutableStateOf(0) }
    // After a follow focus stays among the suggestions (a second OK must not unfollow).
    var lastWasFollow by remember { mutableStateOf(false) }
    val followRow = androidx.compose.foundation.lazy.rememberLazyListState()
    val suggestionRow = androidx.compose.foundation.lazy.rememberLazyListState()
    val focusManager = androidx.compose.ui.platform.LocalFocusManager.current
    LaunchedEffect(Unit) {
        try { data = repo.matchAlerts() } catch (e: CancellationException) { throw e } catch (_: Exception) { failed = true }
    }
    fun change(follow: Boolean, call: suspend () -> MatchAlertsResponse) {
        scope.launch {
            try {
                data = call()
                lastWasFollow = follow
                followRow.scrollToItem(0)
                suggestionRow.scrollToItem(0)
                changes++ // the focused chip may be gone: FocusOnOpen lands on a chip again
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
        change(true) { repo.followMatch(label) }
    }
    androidx.compose.ui.window.Dialog(onDismissRequest = onDismiss) {
        DialogFrame("Match alerts") {
            val d = data
            if (d == null || !d.available) {
                Text(
                    when {
                        failed -> "Couldn't load match alerts."
                        d == null -> "Loading…"
                        else -> "Match alerts need the live guide, which this account doesn't have."
                    },
                    color = KhouchColors.FgDim, fontSize = 16.sp,
                )
                ActionCard("Close", Modifier.focusRequester(first), onClick = onDismiss)
                return@DialogFrame
            }
            Column(Modifier.heightIn(max = 380.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Following", color = KhouchColors.FgDim, fontSize = 14.sp)
                if (d.follows.isEmpty()) Text("Not following anything yet.", color = KhouchColors.FgDim, fontSize = 15.sp)
                else LazyRow(state = followRow, horizontalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(4.dp)) {
                    itemsIndexed(d.follows, key = { _, f -> f.id }) { i, f ->
                        ActionCard("${f.label}  ✕", if (i == 0) Modifier.focusRequester(first) else Modifier, primary = true) {
                            change(false) { repo.unfollowMatch(f.id) }
                        }
                    }
                }
                Text("Suggestions", color = KhouchColors.FgDim, fontSize = 14.sp)
                LazyRow(state = suggestionRow, horizontalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(4.dp)) {
                    itemsIndexed(d.suggestions, key = { _, s -> s }) { i, s ->
                        val mod = if (i != 0) Modifier else Modifier.focusRequester(suggestions)
                            .then(if (d.follows.isEmpty()) Modifier.focusRequester(first) else Modifier)
                        ActionCard("+ $s", mod) { change(true) { repo.followMatch(s) } }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    BasicTextField(
                        value = text,
                        onValueChange = { text = it.take(40) },
                        singleLine = true,
                        textStyle = TextStyle(color = KhouchColors.Fg, fontSize = 18.sp, fontFamily = com.khouch.tv.ui.theme.Manrope),
                        cursorBrush = SolidColor(KhouchColors.Accent),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = { addTyped() }),
                        decorationBox = { inner ->
                            if (text.isEmpty()) Text("Team or event", color = KhouchColors.FgDim, fontSize = 18.sp)
                            inner()
                        },
                        modifier = Modifier.weight(1f).focusRequester(field)
                            // A focused text field keeps the D-pad: route the ways out.
                            .onPreviewKeyEvent { e ->
                                if (e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                                when (e.key) {
                                    Key.DirectionUp -> focusManager.moveFocus(androidx.compose.ui.focus.FocusDirection.Up)
                                    Key.DirectionDown, Key.DirectionRight -> runCatching { followButton.requestFocus() }.isSuccess
                                    else -> false
                                }
                            }
                            .focusBorder(corner = 8.dp)
                            .background(KhouchColors.Bg3).padding(horizontal = 14.dp, vertical = 10.dp),
                    )
                    ActionCard("Follow", Modifier.focusRequester(followButton)) { addTyped() }
                }
            }
            Spacer(Modifier.height(2.dp))
            ActionCard("Close", onClick = onDismiss)
        }
    }
    // With nothing followed, [first] and [suggestions] share the first suggestion.
    val target = if (lastWasFollow && !data?.suggestions.isNullOrEmpty() && !data?.follows.isNullOrEmpty()) suggestions else first
    FocusOnOpen(target, Triple(data != null, failed, changes))
}
