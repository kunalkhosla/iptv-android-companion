package com.khouch.phone.ui.detail

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DownloadDone
import androidx.compose.material.icons.filled.Downloading
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.khouch.core.data.repo.KhouchRepository
import com.khouch.core.disk.DiskJob
import com.khouch.core.disk.DiskQueueRequest
import com.khouch.core.disk.DiskQueueResult
import com.khouch.core.disk.DiskState
import com.khouch.core.disk.DiskWindow
import com.khouch.core.disk.SaveToDisk
import com.khouch.core.series.SeriesEp
import com.khouch.core.series.seasonLabel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Save to Disk state for one detail page (owned by its ViewModel). Jobs come
 * from GET /api/disk-download/jobs; [pollLoop] runs only while the page is
 * resumed, fast while bytes move, slow while queued, idle otherwise.
 */
class DiskSaveController(
    private val repo: KhouchRepository,
    private val scope: CoroutineScope,
    private val mode: String,
) {
    val canSave: StateFlow<Boolean> = repo.canSaveToDisk
    private val _jobs = MutableStateFlow<List<DiskJob>>(emptyList())
    val jobs = _jobs.asStateFlow()
    private val _window = MutableStateFlow<DiskWindow?>(null)
    val window = _window.asStateFlow()
    private val _busy = MutableStateFlow(false)
    val busy = _busy.asStateFlow()
    private val wake = Channel<Unit>(Channel.CONFLATED)
    // Bumped when a queue starts and when it lands (main thread only): a jobs
    // GET that was in flight across either is older than the POST and would
    // briefly show the title as unsaved (re-queue window), so it's dropped.
    private var queueGen = 0

    fun stateFor(sourceId: Long): DiskState = SaveToDisk.stateFor(_jobs.value, mode, sourceId)

    private suspend fun refresh(ids: Collection<Long>) {
        val gen = queueGen
        try {
            val r = repo.diskJobs(mode, ids)
            if (gen != queueGen) return
            _jobs.value = r.jobs
            r.window?.let { _window.value = it }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Background refresh: keep the last known state, never a toast.
            android.util.Log.w("KhouchDisk", "disk-download jobs refresh failed", e)
        }
    }

    /** [ids]: the source ids this page cares about (the movie, or the show's episodes). */
    suspend fun pollLoop(ids: () -> Collection<Long>) {
        if (!canSave.value) return
        while (true) {
            refresh(ids())
            val jobsNow = _jobs.value
            val d = SaveToDisk.pollDelayMs(ids().map { SaveToDisk.stateFor(jobsNow, mode, it) })
            if (d == null) wake.receive() else withTimeoutOrNull(d) { wake.receive() }
        }
    }

    /** One request at a time; [onMessage] always gets a line to show. */
    fun queue(req: DiskQueueRequest, onMessage: (String) -> Unit) {
        if (_busy.value) return
        _busy.value = true
        queueGen++
        scope.launch {
            try {
                when (val r = repo.saveToDisk(req)) {
                    is DiskQueueResult.Queued -> {
                        queueGen++
                        val newIds = r.jobs.map { it.id }.toSet()
                        _jobs.value = r.jobs + _jobs.value.filter { it.id !in newIds }
                        r.window?.let { _window.value = it }
                        wake.trySend(Unit)
                        onMessage(SaveToDisk.queuedToast(r))
                    }
                    is DiskQueueResult.Error -> onMessage(r.message)
                }
            } finally {
                _busy.value = false
            }
        }
    }
}

/** The "More" sheet entry. [label] already says the state ("Saving to Disk 42%"). */
@Composable
fun saveToDiskMenuItem(state: DiskState, label: String, busy: Boolean, onClick: () -> Unit) = DetailMenuItem(
    icon = when (state) {
        DiskState.Saved -> Icons.Default.DownloadDone
        is DiskState.Failed -> Icons.Default.ErrorOutline
        is DiskState.Queued, is DiskState.Saving, DiskState.Paused -> Icons.Default.Downloading
        DiskState.None -> Icons.Default.Storage
    },
    label = if (busy) "Queueing…" else label,
    onClick = onClick,
    enabled = !busy,
    busy = busy,
    color = when (state) {
        DiskState.Saved -> MaterialTheme.colorScheme.primary
        is DiskState.Failed -> MaterialTheme.colorScheme.error
        else -> Color.Unspecified
    },
)

/** Movie: one confirm. */
@Composable
fun MovieDiskConfirmSheet(title: String, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 24.dp)) {
            Text(SaveToDisk.ACTION_LABEL, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(6.dp))
            Text(title, style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(10.dp))
            Text(
                "${SaveToDisk.QUALITY_NOTE}. The file is saved on the home server and shows up in the Disk tab. " +
                    "${SaveToDisk.STARTS_NOW}. Nothing is saved to this phone.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(20.dp))
            Button(onClick = onConfirm, modifier = Modifier.fillMaxWidth().height(52.dp)) {
                Text("Save to Disk", fontSize = 16.sp, fontWeight = FontWeight.Bold)
            }
            TextButton(onClick = onDismiss, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                Text("Cancel", fontSize = 15.sp)
            }
        }
    }
}

/**
 * Series: pick episodes. Season tabs, select all / none for the season in
 * view, and episodes already saved or on their way are marked and can't be
 * picked again (a failed one can).
 */
@Composable
fun SeriesDiskPickerSheet(
    seriesTitle: String,
    episodes: List<SeriesEp>,
    initialSeason: Int?,
    stateOf: (Long) -> DiskState,
    onConfirm: (List<SeriesEp>) -> Unit,
    onDismiss: () -> Unit,
) {
    val seasons = remember(episodes) { episodes.map { it.season }.distinct().sorted() }
    var season by remember(seasons) { mutableStateOf(initialSeason?.takeIf { it in seasons } ?: seasons.firstOrNull()) }
    val selected = remember { mutableStateListOf<String>() }
    fun pickable(e: SeriesEp): Boolean {
        val id = e.episode.id.trim().toLongOrNull() ?: return false
        return !stateOf(id).blocksRequeue
    }
    val inSeason = episodes.filter { it.season == season }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().padding(bottom = 16.dp)) {
            Column(Modifier.padding(horizontal = 20.dp)) {
                Text(SaveToDisk.ACTION_LABEL, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(4.dp))
                Text(seriesTitle, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.height(6.dp))
                Text(
                    "${SaveToDisk.QUALITY_NOTE}. Saved on the home server (Disk tab). " +
                        "${SaveToDisk.STARTS_NOW}. Not saved to this phone.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.height(8.dp))
            if (seasons.size > 1) {
                ScrollableTabRow(selectedTabIndex = seasons.indexOf(season).coerceAtLeast(0), edgePadding = 12.dp) {
                    seasons.forEach { n ->
                        Tab(
                            selected = n == season,
                            onClick = { season = n },
                            modifier = Modifier.heightIn(min = 48.dp),
                            text = { Text(seasonLabel(n), fontSize = 15.sp) },
                        )
                    }
                }
            }
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(
                    onClick = {
                        inSeason.filter { pickable(it) }.forEach { e -> if (e.episode.id !in selected) selected.add(e.episode.id) }
                    },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) { Text("Select all", fontSize = 15.sp) }
                TextButton(
                    onClick = { inSeason.forEach { selected.remove(it.episode.id) } },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) { Text("Select none", fontSize = 15.sp) }
            }
            // Same height for every season tab, so the sheet (and the buttons
            // under a finger) doesn't jump when switching seasons.
            val rows = remember(episodes) { episodes.groupingBy { it.season }.eachCount().values.maxOrNull() ?: 1 }
            LazyColumn(Modifier.fillMaxWidth().heightIn(min = (52 * rows.coerceAtMost(6)).dp).weight(1f, fill = false)) {
                items(inSeason, key = { "dsk-${it.season}-${it.episode.id}" }) { e ->
                    val id = e.episode.id.trim().toLongOrNull()
                    val st = id?.let(stateOf) ?: DiskState.None
                    val canPick = pickable(e)
                    val checked = e.episode.id in selected
                    val tag = SaveToDisk.episodeTag(st)
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 52.dp)
                            .clickable(enabled = canPick) {
                                if (checked) selected.remove(e.episode.id) else selected.add(e.episode.id)
                            }
                            .padding(horizontal = 12.dp)
                            .semantics { if (tag != null) contentDescription = "Episode ${e.num}, $tag" },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(
                            checked = checked || (st.blocksRequeue),
                            onCheckedChange = null,
                            enabled = canPick,
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            "E${e.num} · ${e.episode.title?.takeIf { it.isNotBlank() } ?: "Episode ${e.num}"}",
                            style = MaterialTheme.typography.bodyLarge,
                            color = if (canPick) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        if (tag != null) {
                            Spacer(Modifier.width(8.dp))
                            Text(
                                tag,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = when (st) {
                                    DiskState.Saved -> MaterialTheme.colorScheme.primary
                                    is DiskState.Failed -> MaterialTheme.colorScheme.error
                                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                                },
                            )
                        }
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            val picked = episodes.filter { it.episode.id in selected && pickable(it) }
            Button(
                onClick = { onConfirm(picked) },
                enabled = picked.isNotEmpty(),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp).height(52.dp),
            ) {
                Text(
                    when (picked.size) {
                        0 -> "Pick episodes to save"
                        1 -> "Save 1 episode to Disk"
                        else -> "Save ${picked.size} episodes to Disk"
                    },
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold,
                )
            }
        }
    }
}
