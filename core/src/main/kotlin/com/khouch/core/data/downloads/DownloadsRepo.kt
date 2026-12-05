package com.khouch.core.data.downloads

import android.app.DownloadManager
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.os.SystemClock
import android.util.Log
import androidx.core.content.getSystemService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import com.khouch.core.data.model.PrepareResponse
import com.khouch.core.data.repo.KhouchRepository
import retrofit2.HttpException
import java.io.File
import java.util.concurrent.ConcurrentHashMap

// Persists downloaded items to <app external files>/Movies/khouch.
//
// Why DownloadManager rather than a custom OkHttp downloader:
//   - System notification UI handled for us (paused / resumed / progress)
//   - Survives app process kill — keeps downloading in background
//   - Honors Wi-Fi-only / metered-connection prefs
//   - Auto-retries on transient failures
//
// What we maintain on top of DownloadManager:
//   - A per-item .json sidecar (name / poster / size / status) so a
//     fresh app install can re-index existing files.
//   - An in-memory StateFlow<List<DownloadEntry>> that the UI subscribes
//     to. Refreshed on file changes + on a slow poll loop while
//     downloads are running (so progress / size update on screen).
//
// Downloads v2: the server first PREPAREs a finished 720p faststart MP4
// (POST /api/download/prepare, polled via /status). Entries sit in
// PREPARING until the server reports `ready` with a signed URL, which is
// then handed to DownloadManager. Once the file lands we DELETE the
// server-side cache. Series episodes prepare one at a time.
class DownloadsRepo(
    private val context: Context,
    private val api: KhouchRepository,
) {

    private val dm: DownloadManager = context.getSystemService()!!

    // App-scoped external storage. No permissions needed, survives
    // app updates, gets wiped on uninstall — sensible for sideloaded
    // media (no media-store leakage to the photos app etc.).
    val rootDir: File = File(
        context.getExternalFilesDir(Environment.DIRECTORY_MOVIES),
        "khouch",
    ).apply { mkdirs() }

    private val json = Json { ignoreUnknownKeys = true; prettyPrint = true }

    private val _items = MutableStateFlow<List<DownloadEntry>>(emptyList())
    val items: StateFlow<List<DownloadEntry>> = _items.asStateFlow()

    // Aggregate disk usage across all on-disk media files (NOT just
    // the sidecars). Surfaces the "12.4 GB used" line on the Downloads
    // screen and in Settings.
    private val _totalBytes = MutableStateFlow(0L)
    val totalBytes: StateFlow<Long> = _totalBytes.asStateFlow()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    // One-line user messages (shown as toasts by the app): the server's first
    // answer to a new download and any failure, so a tap is never silent.
    private val _events = MutableSharedFlow<String>(extraBufferCapacity = 16)
    val events: SharedFlow<String> = _events.asSharedFlow()

    private fun tell(msg: String) {
        Log.i(TAG, msg)
        _events.tryEmit(msg)
    }

    init {
        // Initial scan of disk + start the poll loops.
        scope.launch { reindex() }
        scope.launch { pollActive() }
        scope.launch {
            _items.map { l -> l.any { it.status == DownloadEntry.Status.PREPARING } }
                .distinctUntilChanged()
                .collectLatest { any ->
                    while (any) {
                        runCatching { prepareTick() }
                            .onFailure { if (it is CancellationException) throw it }
                        delay(2000)
                    }
                }
        }
    }

    // ---- Prepare bookkeeping (concurrent: delete() runs on caller threads) ----

    // Keys whose server job is in flight (prepare POSTed, being polled).
    private val started: MutableSet<String> = ConcurrentHashMap.newKeySet()
    // Keys waiting out a backoff before (re-)POSTing: key -> earliest uptime ms.
    private val retryAt = ConcurrentHashMap<String, Long>()
    // Consecutive "server lost it" strikes (state none / status 404).
    private val strikes = ConcurrentHashMap<String, Int>()
    // How often a 409'd DownloadManager file sent us back to PREPARING.
    private val reprepares = ConcurrentHashMap<String, Int>()
    // Keys queued by a tap whose first server answer has not been announced.
    private val unannounced: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private var lastStamp = 0L

    private fun keyOf(e: DownloadEntry) = "${e.mode}_${e.id}"
    private fun keyOf(mode: String, id: Int) = "${mode}_${id}"

    private fun forget(k: String) {
        started.remove(k); retryAt.remove(k); strikes.remove(k)
    }

    // Terminal: also reset the 409 re-prepare budget.
    private fun forgetAll(k: String) { forget(k); reprepares.remove(k); unannounced.remove(k) }

    // Announce the first server answer for a tapped download, once.
    private fun announce(k: String, msg: String?) {
        if (msg != null && unannounced.remove(k)) tell(msg)
    }

    private companion object {
        const val TAG = "KhouchDownloads"
        const val MAX_INFLIGHT_PREPARES = 2
        const val BACKOFF_BUSY_MS = 15_000L
        const val BACKOFF_TRANSIENT_MS = 5_000L
        const val BACKOFF_NONE_MS = 3_000L
        const val MAX_STRIKES = 5
        const val MAX_REPREPARES = 2
    }

    // Atomically transform one entry by key (never resurrects a deleted
    // one, never overwrites with a stale snapshot). Returns the new value.
    private fun patch(mode: String, id: Int, f: (DownloadEntry) -> DownloadEntry?): DownloadEntry? {
        var old: DownloadEntry? = null
        var new: DownloadEntry? = null
        _items.update { l ->
            old = null; new = null
            val i = l.indexOfFirst { it.mode == mode && it.id == id }
            if (i < 0) l else {
                old = l[i]
                new = f(l[i])
                val n = new
                if (n == null || n == l[i]) l
                else l.toMutableList().also { it[i] = n }.sortedByDescending { it.downloadedAt }
            }
        }
        val n = new
        if (n != null && n != old) { runCatching { writeSidecar(n) }; recomputeTotal() }
        return n
    }

    private fun recomputeTotal() {
        _totalBytes.value = _items.value
            .map { runCatching { File(it.localPath).length() }.getOrDefault(0L) }.sum()
    }

    private fun failEntry(e: DownloadEntry, msg: String) {
        forgetAll(keyOf(e))
        val n = patch(e.mode, e.id) { cur ->
            if (cur.status == DownloadEntry.Status.PREPARING ||
                (cur.status == DownloadEntry.Status.PENDING && cur.downloadId <= 0))
                cur.copy(status = DownloadEntry.Status.FAILED, error = msg) else null
        }
        if (n != null) {
            Log.w(TAG, "${keyOf(e)} failed: $msg")
            tell(failedToast(e.name, msg))
            dropServerCache(e)
        }
    }

    private fun serverMessage(t: HttpException): String? {
        val body = runCatching { t.response()?.errorBody()?.string() }.getOrNull()
        return runCatching {
            val o = json.parseToJsonElement(body ?: "").jsonObject
            (o["error"] ?: o["message"])?.jsonPrimitive?.contentOrNull
        }.getOrNull()?.takeIf { it.isNotBlank() }
    }

    private fun isBusy(msg: String?) =
        msg != null && (msg.contains("too many", ignoreCase = true) ||
            msg.contains("in progress", ignoreCase = true))

    private fun backoff(k: String, ms: Long) {
        started.remove(k)
        retryAt[k] = SystemClock.elapsedRealtime() + ms
    }

    private suspend fun prepareTick() {
        val now = SystemClock.elapsedRealtime()
        val prep = _items.value
            .filter { it.status == DownloadEntry.Status.PREPARING }
            .sortedBy { it.downloadedAt }
        for (e in prep) {
            val k = keyOf(e)
            val isNew = k !in started
            if (isNew) {
                if ((retryAt[k] ?: 0L) > now) continue
                // Local queue: at most N prepares in flight across all modes.
                if (started.size >= MAX_INFLIGHT_PREPARES) { announce(k, localQueueToast(e.name)); continue }
                // Series: only one episode prepares (or is backing off) at a time.
                if (e.mode == "series" &&
                    prep.any { it.mode == "series" && it !== e &&
                        (keyOf(it) in started || retryAt.containsKey(keyOf(it))) }) {
                    announce(k, localQueueToast(e.name)); continue
                }
                if (entryFor(e.mode, e.id)?.status != DownloadEntry.Status.PREPARING) continue
                retryAt.remove(k)
                started.add(k)
            }
            val r: PrepareResponse = try {
                if (isNew) api.downloadPrepare(e.mode, e.id.toLong())
                else api.downloadStatus(e.mode, e.id.toLong())
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                Log.w(TAG, "$k ${if (isNew) "prepare" else "status"} error: ${t.javaClass.simpleName} ${t.message}")
                if (t is HttpException) {
                    val msg = serverMessage(t)
                    when {
                        isBusy(msg) || t.code() == 429 -> {
                            backoff(k, BACKOFF_BUSY_MS)
                            announce(k, "${e.name}: queued, the server is busy with other downloads")
                        }
                        t.code() == 404 && !isNew -> strike(e, "Server lost the download")
                        isNew && (t.code() == 400 || t.code() == 404) ->
                            failEntry(e, msg ?: com.khouch.core.util.friendlyError(t.code()))
                        isNew -> {
                            backoff(k, BACKOFF_TRANSIENT_MS)
                            announce(k, "${e.name}: ${msg ?: com.khouch.core.util.friendlyError(t.code())}. Will keep trying.")
                        }
                        else -> {} // transient status error: poll again
                    }
                } else if (isNew) {
                    backoff(k, BACKOFF_TRANSIENT_MS)
                    announce(k, "${e.name}: ${com.khouch.core.util.friendlyError(t)}. Will keep trying.")
                }
                continue
            }
            applyPrepare(e, r)
        }
    }

    // Server lost the job: re-prepare after a short delay, give up after a few strikes.
    private fun strike(e: DownloadEntry, msg: String) {
        val k = keyOf(e)
        val n = (strikes[k] ?: 0) + 1
        strikes[k] = n
        if (n > MAX_STRIKES) failEntry(e, msg) else backoff(k, BACKOFF_NONE_MS)
    }

    private fun applyPrepare(e: DownloadEntry, r: PrepareResponse) {
        val k = keyOf(e)
        val cur = entryFor(e.mode, e.id)?.takeIf { it.status == DownloadEntry.Status.PREPARING }
        if (cur == null) { forgetAll(k); return }
        announce(k, firstAnswerToast(cur.name, r))
        when (r.phase()) {
            PreparePhase.NONE -> strike(e, "Server lost the download")
            PreparePhase.FAILED -> {
                val msg = r.error?.takeIf { it.isNotBlank() }
                if (isBusy(msg)) {
                    backoff(k, BACKOFF_BUSY_MS)
                    announce(k, "${e.name}: queued, the server is busy with other downloads")
                } else failEntry(e, msg ?: "Preparation failed")
            }
            PreparePhase.READY -> {
                val url = r.url
                if (url.isNullOrBlank()) failEntry(e, "Server returned no download URL")
                else startDownload(cur, url)
            }
            else -> {
                strikes.remove(k)
                patch(e.mode, e.id) { c ->
                    if (c.status != DownloadEntry.Status.PREPARING) null
                    else c.copy(
                        stage = r.entryStage(),
                        pct = r.pct.toInt(),
                        queuePos = r.queuePosition,
                        sizeBytes = r.bytes.coerceAtLeast(0L),
                    )
                }
            }
        }
    }

    private fun startDownload(e: DownloadEntry, url: String) {
        val k = keyOf(e)
        try {
            // Sidecar goes PENDING (downloadId -1) before DownloadManager sees
            // anything, so a crash in between can't leave a PREPARING entry with
            // a live DM row. Clear any partial file from an earlier attempt.
            runCatching { File(e.localPath).delete() }
            val pending = patch(e.mode, e.id) { c ->
                if (c.status != DownloadEntry.Status.PREPARING) null
                else c.copy(
                    status = DownloadEntry.Status.PENDING, sourceUrl = url,
                    downloadId = -1L, sizeBytes = 0L, error = null,
                )
            } ?: run { forgetAll(k); return }
            val req = DownloadManager.Request(Uri.parse(url))
                .setTitle(e.name)
                .setDescription(if (e.seriesId != null) "Series ${e.seriesId} · S${e.seasonNum}E${e.episodeNum}" else "Khouch download")
                .setDestinationUri(Uri.fromFile(File(e.localPath)))
                .setAllowedNetworkTypes(
                    DownloadManager.Request.NETWORK_WIFI or
                    DownloadManager.Request.NETWORK_MOBILE,
                )
                .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE)
                .setMimeType(if (e.ext == "mkv") "video/x-matroska" else "video/mp4")
            val downloadId = dm.enqueue(req)
            forget(k)
            val n = patch(pending.mode, pending.id) { it.copy(downloadId = downloadId) }
            if (n == null) runCatching { dm.remove(downloadId) } // deleted meanwhile
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            failEntry(e, t.message ?: "Couldn't start download")
        }
    }

    // DownloadManager lost or failed the file (row gone, or HTTP 409 because
    // the server's prepared file expired): prepare again, a bounded number of
    // times, then give up.
    private fun isActive(c: DownloadEntry) =
        c.status == DownloadEntry.Status.PENDING || c.status == DownloadEntry.Status.RUNNING

    private fun reprepareOrFail(e: DownloadEntry, why: String) {
        val k = keyOf(e)
        runCatching { File(e.localPath).delete() }
        if ((reprepares[k] ?: 0) < MAX_REPREPARES) {
            reprepares[k] = (reprepares[k] ?: 0) + 1
            runCatching { dm.remove(e.downloadId) }
            patch(e.mode, e.id) { c ->
                if (c.downloadId != e.downloadId || !isActive(c)) null
                else c.copy(
                    status = DownloadEntry.Status.PREPARING, downloadId = -1L,
                    sizeBytes = 0L, stage = null, pct = 0, queuePos = null, error = null,
                )
            }
        } else {
            reprepares.remove(k)
            val n = patch(e.mode, e.id) { c ->
                if (c.downloadId != e.downloadId || !isActive(c)) null
                else c.copy(status = DownloadEntry.Status.FAILED, sizeBytes = 0L, error = why)
            }
            if (n != null) { tell(failedToast(e.name, why)); dropServerCache(e) }
        }
    }

    private fun dropServerCache(e: DownloadEntry) {
        scope.launch { runCatching { api.downloadDeleteCache(e.mode, e.id.toLong()) } }
    }

    // ---- Sidecar persistence ----

    private fun sidecarFor(mode: String, id: Int): File =
        File(rootDir, "${mode}_${id}.json")

    private fun mediaFor(mode: String, id: Int, ext: String): File =
        File(rootDir, "${mode}_${id}.${ext}")

    // Writes the CURRENT in-memory value for the key (not the caller's
    // snapshot) under the same lock removeLocal uses, so writes are ordered
    // with patches and a delete can't be undone by a racing writer.
    @Synchronized
    private fun writeSidecar(snapshot: DownloadEntry) {
        val e = entryFor(snapshot.mode, snapshot.id) ?: return
        val tmp = File(rootDir, "${e.mode}_${e.id}.json.tmp")
        tmp.writeText(json.encodeToString(DownloadEntry.serializer(), e))
        tmp.renameTo(sidecarFor(e.mode, e.id))
    }

    private fun readSidecar(f: File): DownloadEntry? = try {
        json.decodeFromString(DownloadEntry.serializer(), f.readText())
    } catch (_: Throwable) { null }

    // Merge on-disk sidecars into memory. Entries already live in memory
    // win (they're newer than the sidecar); the only changes applied to
    // them are a DownloadManager-confirmed flip to COMPLETED.
    suspend fun reindex() {
        val parsed = rootDir.listFiles { f -> f.name.endsWith(".json") }.orEmpty()
            .mapNotNull(::readSidecar)
        for (e in parsed) {
            val media = File(e.localPath)
            val has = media.exists() && media.length() > 0
            val live = entryFor(e.mode, e.id)
            if (live == null) {
                val fixed = when {
                    e.status == DownloadEntry.Status.COMPLETED && has -> e.copy(sizeBytes = media.length())
                    // Crashed between "PENDING" and the DM handoff: prepare again.
                    e.status == DownloadEntry.Status.PENDING && e.downloadId <= 0 ->
                        e.copy(status = DownloadEntry.Status.PREPARING, error = null)
                    (e.status == DownloadEntry.Status.PENDING || e.status == DownloadEntry.Status.RUNNING) &&
                        has && dmSucceeded(e.downloadId) -> {
                        dropServerCache(e)
                        e.copy(status = DownloadEntry.Status.COMPLETED, sizeBytes = media.length())
                    }
                    else -> e
                }
                _items.update { l ->
                    if (l.any { it.mode == e.mode && it.id == e.id }) l
                    else (l + fixed).sortedByDescending { it.downloadedAt }
                }
            } else if (live.status == DownloadEntry.Status.COMPLETED && has && live.sizeBytes != media.length()) {
                patch(e.mode, e.id) { it.copy(sizeBytes = media.length()) }
            } else if ((live.status == DownloadEntry.Status.PENDING || live.status == DownloadEntry.Status.RUNNING) &&
                live.downloadId > 0 && has && dmSucceeded(live.downloadId)) {
                val n = patch(e.mode, e.id) { c ->
                    if (c.status == DownloadEntry.Status.PENDING || c.status == DownloadEntry.Status.RUNNING)
                        c.copy(status = DownloadEntry.Status.COMPLETED, sizeBytes = media.length()) else null
                }
                if (n != null) dropServerCache(n)
            }
        }
        recomputeTotal()
    }

    private fun dmSucceeded(id: Long): Boolean {
        if (id <= 0) return false
        val c = runCatching { dm.query(DownloadManager.Query().setFilterById(id)) }.getOrNull()
            ?: return false
        return c.use {
            it.moveToFirst() &&
                it.getInt(it.getColumnIndex(DownloadManager.COLUMN_STATUS)) ==
                DownloadManager.STATUS_SUCCESSFUL
        }
    }

    // While anything is RUNNING, poll DownloadManager every 1.5s for
    // size updates. Stop polling when everything is settled to avoid
    // burning battery.
    private suspend fun pollActive() {
        while (true) {
            val active = _items.value.any {
                it.status == DownloadEntry.Status.RUNNING ||
                it.status == DownloadEntry.Status.PENDING
            }
            if (active) {
                refreshActive()
                delay(1500)
            } else {
                delay(8000)
            }
        }
    }

    private fun refreshActive() {
        for (e in _items.value.toList()) {
            if (e.downloadId < 0) continue
            if (e.status != DownloadEntry.Status.PENDING &&
                e.status != DownloadEntry.Status.RUNNING) continue
            val q = DownloadManager.Query().setFilterById(e.downloadId)
            val c = runCatching { dm.query(q) }.getOrNull() ?: continue
            c.use {
                if (!it.moveToFirst()) {
                    // DM row vanished (user cancelled the notification, etc.).
                    reprepareOrFail(e, "Download was removed")
                    return@use
                }
                val st = it.getInt(it.getColumnIndex(DownloadManager.COLUMN_STATUS))
                val reason = it.getInt(it.getColumnIndex(DownloadManager.COLUMN_REASON))
                val totalCol = it.getColumnIndex(DownloadManager.COLUMN_TOTAL_SIZE_BYTES)
                val soFarCol = it.getColumnIndex(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR)
                // Prefer bytes-so-far for running progress (the total can
                // be -1 for a streaming response); settles to on-disk size.
                val total = it.getLong(soFarCol)
                    .takeIf { v -> v > 0 }
                    ?: it.getLong(totalCol).coerceAtLeast(0L)
                // DownloadManager reports SUCCESSFUL even for a 200 with a
                // 0-byte body; surface that as a failure and wipe the placeholder.
                val onDiskSize = runCatching { File(e.localPath).length() }.getOrDefault(0L)
                val newStatus = when (st) {
                    DownloadManager.STATUS_SUCCESSFUL ->
                        if (onDiskSize <= 0L) DownloadEntry.Status.FAILED
                        else DownloadEntry.Status.COMPLETED
                    DownloadManager.STATUS_RUNNING    -> DownloadEntry.Status.RUNNING
                    DownloadManager.STATUS_PENDING    -> DownloadEntry.Status.PENDING
                    DownloadManager.STATUS_PAUSED     -> DownloadEntry.Status.RUNNING
                    DownloadManager.STATUS_FAILED     -> DownloadEntry.Status.FAILED
                    else -> e.status
                }
                if (newStatus == DownloadEntry.Status.FAILED) {
                    runCatching { File(e.localPath).delete() }
                    // 409 = the server's prepared file is gone: prepare again.
                    if (st == DownloadManager.STATUS_FAILED && reason == 409) {
                        reprepareOrFail(e, "Download expired on the server. Try again.")
                        return@use
                    }
                    val why = when {
                        st == DownloadManager.STATUS_SUCCESSFUL -> "The file arrived empty"
                        reason > 0 -> dmReasonText(reason)
                        else -> "The phone's download manager gave up"
                    }
                    val failed = patch(e.mode, e.id) { c ->
                        if (c.downloadId != e.downloadId || c.status == DownloadEntry.Status.FAILED) null
                        else c.copy(status = DownloadEntry.Status.FAILED, sizeBytes = 0L, error = why)
                    }
                    if (failed != null) tell(failedToast(e.name, why))
                    // Phone-side failure: keep the server's prepared file, so
                    // Retry re-uses it (prepare answers "ready") instead of a
                    // full re-fetch + re-encode on the single provider
                    // connection. The server's TTL prune frees it otherwise.
                    return@use
                }
                var flipped = false
                patch(e.mode, e.id) { c ->
                    // Skip if replaced/finished since our snapshot.
                    if (c.downloadId != e.downloadId ||
                        c.status == DownloadEntry.Status.COMPLETED ||
                        c.status == DownloadEntry.Status.FAILED ||
                        c.status == DownloadEntry.Status.PREPARING) null
                    else {
                        flipped = newStatus == DownloadEntry.Status.COMPLETED
                        c.copy(status = newStatus, sizeBytes = total)
                    }
                }
                if (flipped) { dropServerCache(e); forgetAll(keyOf(e)) }
            }
        }
    }

    // ---- Public ops ----

    fun isDownloaded(mode: String, id: Int): Boolean =
        _items.value.any {
            it.mode == mode && it.id == id &&
            it.status == DownloadEntry.Status.COMPLETED
        }

    fun entryFor(mode: String, id: Int): DownloadEntry? =
        _items.value.firstOrNull { it.mode == mode && it.id == id }

    /**
     * Queue a new download. The server prepares the file first; the entry
     * shows as PREPARING until it is ready, then DownloadManager takes over.
     * A FAILED entry is replaced (retry); anything else is returned as-is.
     */
    @Synchronized
    fun enqueue(
        mode: String,
        id: Int,
        name: String,
        ext: String = "mp4",
        poster: String? = null,
        year: String? = null,
        seriesId: Int? = null,
        seasonNum: Int? = null,
        episodeNum: String? = null,
        // false: the caller shows its own summary (e.g. a whole season).
        announce: Boolean = true,
    ): DownloadEntry {
        val existing = entryFor(mode, id)
        if (existing != null) {
            if (existing.status != DownloadEntry.Status.FAILED) return existing
            // Retry: drop the old row/file/sidecar. No server DELETE: it would
            // race the new prepare (and could cancel it), and a kept ready file
            // is exactly what the retry should re-use.
            removeLocal(existing)
        }
        val stamp = maxOf(System.currentTimeMillis(), lastStamp + 1).also { lastStamp = it }
        val entry = DownloadEntry(
            mode = mode,
            id = id,
            name = name,
            poster = poster,
            year = year,
            ext = ext,
            sourceUrl = "",
            localPath = mediaFor(mode, id, ext).absolutePath,
            sizeBytes = 0L,
            downloadedAt = stamp,
            downloadId = -1L,
            status = DownloadEntry.Status.PREPARING,
            seriesId = seriesId,
            seasonNum = seasonNum,
            episodeNum = episodeNum,
        )
        _items.update { l ->
            (l.filterNot { it.mode == mode && it.id == id } + entry).sortedByDescending { it.downloadedAt }
        }
        runCatching { writeSidecar(entry) }
            .onFailure { Log.w(TAG, "${keyOf(entry)} sidecar write failed: ${it.message}") }
        if (announce) unannounced.add(keyOf(entry))
        Log.i(TAG, "${keyOf(entry)} queued: $name")
        return entry
    }

    /** Retry a FAILED entry with the same title/poster/episode info. */
    fun retry(mode: String, id: Int): DownloadEntry? {
        val e = entryFor(mode, id)?.takeIf { it.status == DownloadEntry.Status.FAILED } ?: return null
        return enqueue(
            mode = e.mode, id = e.id, name = e.name, ext = e.ext, poster = e.poster, year = e.year,
            seriesId = e.seriesId, seasonNum = e.seasonNum, episodeNum = e.episodeNum,
        )
    }

    /** Remove every FAILED entry; returns how many were removed. */
    // No server DELETE for FAILED rows: the cache is keyed by mode+id only,
    // so it could cancel another phone's job for the same title or delete its
    // ready file. Failure paths already dropped (or deliberately kept) it.
    fun deleteFailed(): Int {
        val failed = _items.value.filter { it.status == DownloadEntry.Status.FAILED }
        for (e in failed) removeLocal(e, recompute = false)
        if (failed.isNotEmpty()) recomputeTotal()
        return failed.size
    }

    private fun needsServerDrop(e: DownloadEntry) =
        e.status != DownloadEntry.Status.COMPLETED && e.status != DownloadEntry.Status.FAILED

    // Drop an entry's DownloadManager row, file, sidecar, list slot and
    // prepare bookkeeping.
    private fun removeLocal(e: DownloadEntry, recompute: Boolean = true) {
        forgetAll(keyOf(e))
        // Re-read: a concurrent startDownload may have set the DM id after our snapshot.
        val id = maxOf(e.downloadId, entryFor(e.mode, e.id)?.downloadId ?: -1L, 0L)
        // Same lock as writeSidecar: once the item is gone, a racing writer
        // finds no entry and writes nothing, so the sidecar can't come back.
        synchronized(this) {
            _items.update { l -> l.filterNot { it.mode == e.mode && it.id == e.id } }
            runCatching { sidecarFor(e.mode, e.id).delete() }
            runCatching { File(rootDir, "${e.mode}_${e.id}.json.tmp").delete() }
        }
        if (id > 0) runCatching { dm.remove(id) }
        runCatching { File(e.localPath).delete() }
        if (recompute) recomputeTotal()
    }

    fun delete(mode: String, id: Int) {
        val e = entryFor(mode, id) ?: return
        removeLocal(e)
        // Cancels an active server job or frees the ready file.
        if (needsServerDrop(e)) dropServerCache(e)
    }

    fun deleteAll() {
        for (e in _items.value) {
            removeLocal(e)
            if (needsServerDrop(e)) dropServerCache(e)
        }
    }
}
