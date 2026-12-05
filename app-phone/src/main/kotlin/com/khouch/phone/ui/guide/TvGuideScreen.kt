package com.khouch.phone.ui.guide

import androidx.compose.runtime.mutableStateOf
import com.khouch.fonts.tabular
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import coil3.compose.AsyncImage
import com.khouch.core.data.model.EpgEntry
import com.khouch.core.data.model.Stream
import com.khouch.core.data.repo.KhouchRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import org.koin.androidx.compose.koinViewModel
import java.util.Calendar
import java.util.Locale

private const val EPG_TTL_MS = 1000L * 60 * 30
private const val GUIDE_HOURS = 3   // 3-hour window shown to the right of "now"
private val DP_PER_HOUR = 260.dp
private val ROW_HEIGHT = 72.dp
private val CHANNEL_COL_WIDTH = 168.dp
private val TIME_RULER_HEIGHT = 28.dp

class TvGuideViewModel(private val repo: KhouchRepository) : ViewModel() {
    private val _channels = MutableStateFlow<List<Stream>>(emptyList())
    val channels = _channels.asStateFlow()
    private val _loading = MutableStateFlow(false)
    val loading = _loading.asStateFlow()
    private val _error = MutableStateFlow<String?>(null)
    val error = _error.asStateFlow()

    private val _epg = MutableStateFlow<Map<Int, EpgRow>>(emptyMap())
    val epg = _epg.asStateFlow()

    private val _activeFilters = MutableStateFlow<Set<String>>(emptySet())
    val activeFilters = _activeFilters.asStateFlow()
    fun toggleFilter(key: String) {
        val cur = _activeFilters.value
        _activeFilters.value = if (key in cur) cur - key else cur + key
    }

    // Per-profile chip list — comes from /api/home/live response so
    // we don't surface chips that have no matching items for this
    // profile (e.g. "Tamil" on a kid's profile).
    private val _chips = MutableStateFlow<List<com.khouch.core.data.model.ChipDef>>(emptyList())
    val chips = _chips.asStateFlow()

    val favorites = repo.userState
    val filterConfig = repo.filterConfig

    fun toggleFavorite(id: Int) {
        viewModelScope.launch { runCatching { repo.toggleFavorite("live", id.toLong()) } }
    }

    data class EpgRow(val fetchedAt: Long, val programs: List<EpgEntry>)

    val reminders = repo.reminders
    // One-shot messages (a reminder that couldn't be set / removed).
    private val _toast = kotlinx.coroutines.flow.MutableSharedFlow<String>(extraBufferCapacity = 4)
    val toast = _toast.asSharedFlow()
    fun toggleReminder(ch: Stream, p: EpgEntry) {
        val start = p.startTs ?: return
        val existing = com.khouch.core.reminders.ReminderLogic.find(reminders.value.reminders, ch.id, start, p.title)
        viewModelScope.launch {
            runCatching {
                if (existing != null) repo.deleteReminder(existing.id)
                else repo.addReminder(
                    ch.id, com.khouch.core.reminders.ReminderLogic.titleFor(p.title, com.khouch.core.util.normalizeChannelName(ch.name)),
                    start, p.stopTs ?: (start + 1800),
                )
            }.onFailure { e ->
                if (e is kotlinx.coroutines.CancellationException) throw e
                val code = com.khouch.core.playback.PlaybackErrorPolicy.apiErrorStatus(e)
                _toast.tryEmit(
                    if (existing != null) "Couldn't remove the reminder."
                    else com.khouch.core.reminders.ReminderLogic.createErrorMessage(code)
                )
            }
        }
    }

    fun load() {
        viewModelScope.launch { runCatching { repo.refreshReminders() } }
        if (_channels.value.isNotEmpty()) return
        viewModelScope.launch {
            _loading.value = true
            _error.value = null
            runCatching { repo.loadIndex("live") }
                .onSuccess { r -> _channels.value = r.streams }
                .onFailure { _error.value = com.khouch.core.util.friendlyError(it) }
            // Server-side per-profile chips for the live mode.
            runCatching { repo.home("live") }
                .onSuccess { _chips.value = it.chips }
            _loading.value = false
        }
    }

    // Channels with an EPG fetch in flight (main thread only).
    private val epgInFlight = HashSet<Int>()

    fun fetchEpg(streamId: Int) {
        val cur = _epg.value[streamId]
        if (cur != null && (System.currentTimeMillis() - cur.fetchedAt) < EPG_TTL_MS) return
        if (!epgInFlight.add(streamId)) return
        viewModelScope.launch {
            try {
                runCatching { repo.epgShort(streamId) }
                    .onSuccess { r ->
                        _epg.value = _epg.value + (streamId to EpgRow(System.currentTimeMillis(), r.programs))
                    }
            } finally { epgInFlight.remove(streamId) }
        }
    }
}

@Composable
fun TvGuideScreen(onPlay: (Stream) -> Unit, onReplay: (Stream, Long) -> Unit = { _, _ -> }) {
    val vm: TvGuideViewModel = koinViewModel()
    val channels by vm.channels.collectAsState()
    val loading by vm.loading.collectAsState()
    val error by vm.error.collectAsState()
    val epg by vm.epg.collectAsState()
    val userState by vm.favorites.collectAsState()
    val activeFilters by vm.activeFilters.collectAsState()
    val serverChips by vm.chips.collectAsState()
    val filterConfig by vm.filterConfig.collectAsState()
    val reminders by vm.reminders.collectAsState()
    var programme by remember { mutableStateOf<Pair<Stream, EpgEntry>?>(null) }
    var remindersOpen by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { vm.load() }
    val toastContext = androidx.compose.ui.platform.LocalContext.current
    LaunchedEffect(Unit) {
        vm.toast.collect { android.widget.Toast.makeText(toastContext, it, android.widget.Toast.LENGTH_SHORT).show() }
    }
    programme?.let { (pch, p) ->
        val start = p.startTs ?: 0L
        val set = com.khouch.core.reminders.ReminderLogic.find(reminders.reminders, pch.id, start, p.title) != null
        com.khouch.phone.ui.reminders.ProgrammeDialog(
            channel = pch.name,
            title = com.khouch.core.reminders.ReminderLogic.titleFor(p.title, com.khouch.core.util.normalizeChannelName(pch.name)),
            description = p.description,
            startTs = start,
            stopTs = p.stopTs ?: start,
            future = com.khouch.core.reminders.ReminderLogic.isFuture(p.startTs, System.currentTimeMillis() / 1000),
            reminderSet = set,
            onToggleReminder = { vm.toggleReminder(pch, p); programme = null },
            onWatch = { programme = null; onPlay(pch) },
            // A finished programme on a catch-up channel.
            onReplay = if (pch.tvArchive > 0 && (p.stopTs ?: Long.MAX_VALUE) <= System.currentTimeMillis() / 1000) {
                { programme = null; onReplay(pch, start) }
            } else null,
            onDismiss = { programme = null },
        )
    }
    if (remindersOpen) com.khouch.phone.ui.reminders.RemindersDialog(onDismiss = { remindersOpen = false })

    // "favs" is a pseudo-chip, not a tag: a channel passes it iff it's
    // in the profile's live-favorites set. Mirrors the web client's
    // `_guideQuickFilter` favs special-case. AND-combines with tags.
    val favLive = remember(userState.favorites) {
        userState.favorites["live"].orEmpty().toSet()
    }
    val filtered = remember(channels, activeFilters, favLive) {
        channels.filter { ch ->
            activeFilters.isEmpty() || activeFilters.all { key ->
                if (key == "favs") favLive.contains(ch.id.toLong()) else key in ch.tags
            }
        }
    }

    // Window starts at "now" rounded down to the half-hour, spans
    // GUIDE_HOURS hours of programming to the right. Same model as
    // the web TV Guide. nowMs / windowStart re-tick once a minute so
    // the now-line slides.
    val nowMs = remember { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            nowMs.value = System.currentTimeMillis()
            kotlinx.coroutines.delay(60_000L)
        }
    }
    val windowStart = remember(nowMs.value) {
        val cal = Calendar.getInstance().apply {
            timeInMillis = nowMs.value
            set(Calendar.MINUTE, if (get(Calendar.MINUTE) < 30) 0 else 30)
            set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
        }
        cal.timeInMillis / 1000
    }
    val windowEnd = windowStart + GUIDE_HOURS * 3600L

    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        com.khouch.phone.ui.matches.UpcomingMatchesRow { m ->
            channels.firstOrNull { it.id.toLong() == m.streamId }?.let(onPlay)
                ?: onPlay(Stream(id = m.streamId, name = m.channel))
        }
        // Chip strip — server ships per-profile chips on /api/home/live
        // so kid profiles don't get irrelevant chips like "Tamil". Older
        // servers fall back to a coarse default; this won't show on the
        // current server build.
        val liveChips = remember(serverChips, filterConfig) {
            buildList {
                add("favs" to "★ Favorites")
                if (serverChips.isNotEmpty()) {
                    serverChips.forEach { add(it.key to it.label) }
                } else {
                    add("sports" to "Sports")
                    add("news" to "News")
                    add("kids" to "Kids")
                    add("music" to "Music")
                    filterConfig?.groups?.forEach { add(it.key to it.label) }
                }
            }
        }
        if (liveChips.isNotEmpty()) {
            LazyRow(
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                item(key = "__reminders") {
                    Surface(
                        onClick = { remindersOpen = true },
                        color = MaterialTheme.colorScheme.surface,
                        shape = RoundedCornerShape(14.dp),
                    ) {
                        Row(Modifier.padding(horizontal = 10.dp, vertical = 7.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Default.Notifications, contentDescription = null, modifier = Modifier.size(14.dp),
                                tint = MaterialTheme.colorScheme.onSurface)
                            Spacer(Modifier.width(4.dp))
                            Text("Reminders", color = MaterialTheme.colorScheme.onSurface, fontSize = 13.sp)
                        }
                    }
                }
                items(liveChips) { (key, label) ->
                    val on = key in activeFilters
                    Surface(
                        onClick = { vm.toggleFilter(key) },
                        color = if (on) MaterialTheme.colorScheme.primary
                                else MaterialTheme.colorScheme.surface,
                        shape = RoundedCornerShape(14.dp),
                    ) {
                        Text(
                            label,
                            color = if (on) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface,
                            fontSize = 13.sp,
                            fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                        )
                    }
                }
            }
        }

        if (loading && channels.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
            }
            return@Column
        }
        if (channels.isEmpty() && error != null) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                com.khouch.phone.ui.common.ErrorState(error!!, onRetry = vm::load)
            }
            return@Column
        }
        if (filtered.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text("No channels match", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            return@Column
        }

        // Time ruler row (sticky-ish: scrolls vertically with content
        // would be cleaner, but for now it lives above the LazyColumn
        // and shares the horizontal scroll position via a remember).
        val hScroll = rememberScrollState()
        TimeRulerRow(windowStart, hScroll)

        val listState = rememberLazyListState()
        // Lazy-fetch EPG for visible rows.
        LaunchedEffect(listState, filtered) {
            snapshotFlow { listState.layoutInfo.visibleItemsInfo.map { it.index } }
                .distinctUntilChanged()
                .collect { idxs ->
                    for (i in idxs) filtered.getOrNull(i)?.let { vm.fetchEpg(it.id.toInt()) }
                }
        }

        LazyColumn(state = listState, modifier = Modifier.weight(1f)) {
            items(filtered, key = { it.id }) { ch ->
                ChannelGridRow(
                    ch = ch,
                    programs = epg[ch.id.toInt()]?.programs.orEmpty(),
                    windowStart = windowStart,
                    windowEnd = windowEnd,
                    nowSec = nowMs.value / 1000,
                    isFavorite = userState.favorites["live"]?.contains(ch.id) == true,
                    hScroll = hScroll,
                    onPlay = { onPlay(ch) },
                    onToggleFavorite = { vm.toggleFavorite(ch.id.toInt()) },
                    // Kids never get Live, so no check here (the server refuses it too).
                    tvTitle = com.khouch.core.remote.RemoteTitle("live", ch.id.toString(), ch.container ?: "m3u8", title = ch.name),
                    hasReminder = { p -> com.khouch.core.reminders.ReminderLogic.find(reminders.reminders, ch.id, p.startTs, p.title) != null },
                    onProgramme = { p -> programme = ch to p },
                )
                HorizontalDivider(color = Color(0xFF1F2440), thickness = 0.5.dp)
            }
        }
    }
}

@Composable
private fun TimeRulerRow(windowStart: Long, hScroll: androidx.compose.foundation.ScrollState) {
    Row(
        Modifier
            .fillMaxWidth()
            .height(TIME_RULER_HEIGHT)
            .background(MaterialTheme.colorScheme.surface),
    ) {
        Spacer(Modifier.width(CHANNEL_COL_WIDTH))
        Row(Modifier.horizontalScroll(hScroll)) {
            // Half-hour ticks across the window
            val halfHours = GUIDE_HOURS * 2
            for (i in 0 until halfHours) {
                val tickTs = windowStart + i * 1800L
                Box(
                    Modifier
                        .width(DP_PER_HOUR / 2)
                        .fillMaxHeight(),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    Text(
                        formatClock(tickTs),
                        modifier = Modifier.padding(start = 4.dp),
                        style = MaterialTheme.typography.labelSmall.tabular(),
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ChannelGridRow(
    ch: Stream,
    programs: List<EpgEntry>,
    windowStart: Long,
    windowEnd: Long,
    nowSec: Long,
    isFavorite: Boolean,
    hScroll: androidx.compose.foundation.ScrollState,
    onPlay: () -> Unit,
    onToggleFavorite: () -> Unit,
    hasReminder: (EpgEntry) -> Boolean,
    // Future programmes open their details (Remind me); the rest of the row plays.
    onProgramme: (EpgEntry) -> Unit,
    tvTitle: com.khouch.core.remote.RemoteTitle,
) {
    val density = LocalDensity.current
    val pxPerSec = with(density) { DP_PER_HOUR.toPx() / 3600f }

    // Tap plays. Long-press opens "Play on TV" / favourite; the primary
    // favourite affordance is the always-visible star
    // button in the channel column below — an undiscovered long-press
    // was exactly the bug this replaces (users reported "I can't star
    // a channel" when the toggle worked fine, they just never found
    // the gesture; touch has no D-pad-focus hint to lean on the way TV
    // does, so here the star itself has to be the hint).
    val menu = remember { mutableStateOf(false) }
    com.khouch.phone.remote.TvMenu(menu, tvTitle, if (isFavorite) "Remove from favorites" else "Add to favorites", onToggleFavorite)
    Row(
        Modifier
            .fillMaxWidth()
            .height(ROW_HEIGHT)
            .combinedClickable(onClick = onPlay, onLongClick = { menu.value = true }),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // Channel column (sticky-left)
        Row(
            modifier = Modifier
                .width(CHANNEL_COL_WIDTH)
                .fillMaxHeight()
                .background(MaterialTheme.colorScheme.background)
                .padding(horizontal = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier
                    .size(44.dp)
                    .clip(RoundedCornerShape(4.dp))
                    .background(MaterialTheme.colorScheme.surface),
            ) {
                if (!ch.icon.isNullOrBlank()) {
                    AsyncImage(
                        model = ch.icon,
                        contentDescription = ch.name,
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.fillMaxSize().padding(3.dp),
                    )
                } else {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text(
                            ch.name.take(2).uppercase(),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            fontSize = 12.sp,
                        )
                    }
                }
            }
            Spacer(Modifier.width(6.dp))
            Text(
                ch.name,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onBackground,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                fontSize = 12.sp,
                lineHeight = 14.sp,
                modifier = Modifier.weight(1f),
            )
            // Always-visible tap target — dim outline when unfavorited,
            // filled + tinted when favorited. A single tap is the
            // primary gesture now; the row's long-press still works too.
            // A plain IconButton here would look 22dp but Material3
            // internally floors its touch/layout footprint at 48dp
            // (minimumInteractiveComponentSize()), which overflows this
            // tightly-budgeted column — so this is a hand-built
            // clickable circle instead, sized exactly to what it draws.
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .clip(CircleShape)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = LocalIndication.current,
                        onClick = onToggleFavorite,
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Default.Star,
                    contentDescription = if (isFavorite) "Remove from favorites" else "Add to favorites",
                    modifier = Modifier.size(18.dp),
                    tint = if (isFavorite) MaterialTheme.colorScheme.primary
                           else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
                )
            }
        }

        // Program track — horizontally scrollable, shared scroll
        // state with the time ruler so they stay in sync.
        Box(
            Modifier
                .fillMaxHeight()
                .horizontalScroll(hScroll),
        ) {
            val trackWidth = DP_PER_HOUR * GUIDE_HOURS
            Box(Modifier.width(trackWidth).fillMaxHeight()) {
                // Programs that overlap the window
                for (p in programs) {
                    val s = p.startTs ?: continue
                    val e = p.stopTs ?: continue
                    if (e <= windowStart || s >= windowEnd) continue
                    val clipS = s.coerceAtLeast(windowStart)
                    val clipE = e.coerceAtMost(windowEnd)
                    val offsetPx = (clipS - windowStart).toFloat() * pxPerSec
                    val widthPx = (clipE - clipS).toFloat() * pxPerSec
                    val offsetDp = with(density) { offsetPx.toDp() }
                    val widthDp = with(density) { widthPx.toDp() }
                    val isLive = clipS <= nowSec && clipE > nowSec
                    val future = s > nowSec
                    val reminded = future && hasReminder(p)
                    Box(
                        Modifier
                            .padding(start = offsetDp, top = 4.dp, bottom = 4.dp, end = 0.dp)
                            .width((widthDp - 2.dp).coerceAtLeast(0.dp))
                            .fillMaxHeight()
                            .clip(RoundedCornerShape(3.dp))
                            .then(if (future || (e <= nowSec && ch.tvArchive > 0)) Modifier.clickable { onProgramme(p) } else Modifier)
                            .background(
                                if (isLive) MaterialTheme.colorScheme.primary.copy(alpha = 0.85f)
                                else MaterialTheme.colorScheme.surface,
                            )
                            .padding(horizontal = 6.dp, vertical = 3.dp),
                    ) {
                        Column {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                if (reminded) {
                                    Icon(
                                        Icons.Default.Notifications,
                                        contentDescription = "Reminder set",
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(14.dp).padding(end = 2.dp),
                                    )
                                }
                                Text(
                                    p.title ?: "—",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = if (isLive) MaterialTheme.colorScheme.onPrimary
                                            else MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            Spacer(Modifier.height(1.dp))
                            Text(
                                "${formatClock(s)}–${formatClock(e)}",
                                style = LocalTextStyle.current.tabular(),
                                fontSize = 12.sp,
                                color = if (isLive) MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.85f)
                                        else MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                            )
                        }
                    }
                }
                // Now line — vertical orange marker across the row
                if (nowSec in windowStart..windowEnd) {
                    val nowOffsetPx = (nowSec - windowStart).toFloat() * pxPerSec
                    val nowOffsetDp = with(density) { nowOffsetPx.toDp() }
                    Box(
                        Modifier
                            .padding(start = nowOffsetDp)
                            .width(1.dp)
                            .fillMaxHeight()
                            .background(MaterialTheme.colorScheme.primary),
                    )
                }
            }
        }
    }
}

private fun formatClock(ts: Long): String {
    val cal = Calendar.getInstance().apply { timeInMillis = ts * 1000 }
    val h24 = cal.get(Calendar.HOUR_OF_DAY)
    val m = cal.get(Calendar.MINUTE)
    val h = ((h24 + 11) % 12) + 1
    return String.format(Locale.US, "%d:%02d", h, m)
}
