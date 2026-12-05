package com.khouch.core.disk

import com.khouch.core.series.SeriesEp
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

// Save to Disk: the owner queues a highest-quality (stream-copy, no
// re-encode) copy of an IPTV title onto the home server's Disk library.
// NOT the phone's offline "Download" (a 720p file on this phone): this file
// lands on the server and shows up in the Disk tab.
//
// Server contract (iptv-webui, owner only):
//   POST /api/disk-download  {mode:"movie", id, title, year}
//                            {mode:"series", episodes:[{id, seriesTitle, season, episodeNum, episodeTitle, year}]}
//     -> {ok, jobIds, jobs?, window?} | 4xx {ok:false, error} / {error}
//   GET  /api/disk-download/jobs -> {jobs:[...newest first, max 100], window?}
// Jobs run one at a time, start as soon as nobody is watching (older servers:
// only inside an overnight window), and pause while anyone
// watches (the household has one IPTV stream). `jobs`, `window`, `pct`,
// `totalBytes`, `waiting_for` are newer fields: every one is optional here.

@Serializable
data class DiskJob(
    val id: String = "",
    val mode: String = "",
    val sourceId: Long? = null,
    // queued | downloading | paused | done | failed
    val status: String = "",
    val title: String? = null,
    val seriesTitle: String? = null,
    val season: Int? = null,
    val episodeNum: Int? = null,
    val bytesWritten: Long = 0,
    val totalBytes: Long? = null,
    val pct: Int? = null,
    val error: String? = null,
    val createdAt: Long = 0,
    // window | queue | viewer | null
    @SerialName("waiting_for") val waitingFor: String? = null,
)

@Serializable
data class DiskWindow(
    val open: Boolean = false,
    val startHour: Int? = null,
    val endHour: Int? = null,
    val tz: String? = null,
)

@Serializable
data class DiskJobsResponse(
    val jobs: List<DiskJob> = emptyList(),
    val window: DiskWindow? = null,
)

@Serializable
data class DiskQueueResponse(
    val ok: Boolean = false,
    val jobIds: List<String> = emptyList(),
    val jobs: List<DiskJob> = emptyList(),
    val window: DiskWindow? = null,
    val error: String? = null,
)

@Serializable
data class DiskEpisodeRequest(
    val id: String,
    val seriesTitle: String,
    val season: Int,
    val episodeNum: Int,
    val episodeTitle: String? = null,
    val year: String? = null,
)

@Serializable
data class DiskQueueRequest(
    val mode: String,
    val id: Long? = null,
    val title: String? = null,
    val year: String? = null,
    val episodes: List<DiskEpisodeRequest>? = null,
)

/** What the detail page shows for one title (a movie or one episode). */
sealed interface DiskState {
    data object None : DiskState
    data class Queued(val waitingFor: String?) : DiskState
    data class Saving(val pct: Int?) : DiskState
    data object Paused : DiskState
    data object Saved : DiskState
    data class Failed(val error: String?) : DiskState

    /** A job exists that will (or did) produce the file: never queue it again. */
    val blocksRequeue: Boolean get() = this is Queued || this is Saving || this is Paused || this is Saved
    val isActive: Boolean get() = this is Queued || this is Saving || this is Paused
}

/** Outcome of POST /api/disk-download. */
sealed interface DiskQueueResult {
    data class Queued(val count: Int, val jobs: List<DiskJob>, val window: DiskWindow?) : DiskQueueResult
    data class Error(val message: String) : DiskQueueResult
}

object SaveToDisk {
    const val ACTION_LABEL = "Save to home server (Disk)"
    const val QUALITY_NOTE = "Highest quality — no re-encode"
    // Up to 20 bytes per id: 300 keeps the jobs GET URL near 6 KB, far under 16 KB.
    const val IDS_PER_REQUEST = 300

    private val json = Json { ignoreUnknownKeys = true; coerceInputValues = true; isLenient = true }

    /** Owner account, adult profile, and the server has a Disk folder. */
    fun canSave(isOwner: Boolean, diskPath: String?, kidsBirthYear: Int?): Boolean =
        isOwner && !diskPath.isNullOrBlank() && kidsBirthYear == null

    fun stateOf(job: DiskJob?): DiskState = when (job?.status) {
        null -> DiskState.None
        "queued" -> DiskState.Queued(job.waitingFor)
        "downloading" -> DiskState.Saving(job.pct?.coerceIn(0, 99))
        "paused" -> DiskState.Paused
        "done" -> DiskState.Saved
        "failed" -> DiskState.Failed(job.error)
        else -> DiskState.None
    }

    /**
     * Newest job per source id for one mode. The server lists newest first,
     * but createdAt decides so the order of the list never matters.
     */
    fun latestByEpisode(jobs: List<DiskJob>, mode: String): Map<Long, DiskJob> {
        val out = HashMap<Long, DiskJob>()
        for (j in jobs) {
            if (j.mode != mode) continue
            val sid = j.sourceId ?: continue
            val cur = out[sid]
            if (cur == null || j.createdAt > cur.createdAt) out[sid] = j
        }
        return out
    }

    fun stateFor(jobs: List<DiskJob>, mode: String, sourceId: Long): DiskState =
        stateOf(latestByEpisode(jobs, mode)[sourceId])

    /** Lookup in a map built once with [latestByEpisode]. */
    fun stateIn(latest: Map<Long, DiskJob>, sourceId: Long): DiskState = stateOf(latest[sourceId])

    /** Label for the detail-page button. */
    fun buttonLabel(s: DiskState): String = when (s) {
        DiskState.None -> ACTION_LABEL
        is DiskState.Queued -> if (s.waitingFor == "window") "Queued for Disk (overnight)" else "Queued for Disk"
        is DiskState.Saving -> s.pct?.let { "Saving to Disk $it%" } ?: "Saving to Disk…"
        DiskState.Paused -> "Disk save paused (someone's watching)"
        DiskState.Saved -> "Saved to Disk"
        is DiskState.Failed -> "Disk save failed. Tap to retry"
    }

    /** Short per-episode tag in the picker; null = nothing saved yet. */
    fun episodeTag(s: DiskState): String? = when (s) {
        DiskState.None -> null
        is DiskState.Queued -> "Queued"
        is DiskState.Saving -> s.pct?.let { "Saving $it%" } ?: "Saving"
        DiskState.Paused -> "Paused"
        DiskState.Saved -> "Saved"
        is DiskState.Failed -> "Failed"
    }

    /** What tapping the button says when the title is already queued / saved. */
    fun statusMessage(s: DiskState, window: DiskWindow?): String = when (s) {
        DiskState.None -> ACTION_LABEL
        // Polled state: no "starts now" promise for a job that may have sat queued.
        is DiskState.Queued -> if (s.waitingFor == null) "Queued for Disk" else queuedMessage(s.waitingFor, window, 1, what = "Queued for Disk")
        is DiskState.Saving -> (s.pct?.let { "Saving to Disk: $it% done" } ?: "Saving to Disk now")
        DiskState.Paused -> "Paused while someone's watching. It resumes on its own."
        DiskState.Saved -> "Already saved to Disk. It's in the Disk tab."
        is DiskState.Failed -> "Disk save failed" + (s.error?.takeIf { it.isNotBlank() }?.let { ": $it" } ?: "")
    }

    fun hourLabel(h: Int): String {
        val hh = ((h % 24) + 24) % 24
        return when {
            hh == 0 -> "12 AM"
            hh < 12 -> "$hh AM"
            hh == 12 -> "12 PM"
            else -> "${hh - 12} PM"
        }
    }

    private fun windowText(window: DiskWindow?): String {
        val s = window?.startHour
        val e = window?.endHour
        return if (s != null && e != null && s != e) "overnight (${hourLabel(s)}–${hourLabel(e)})" else "overnight"
    }

    const val STARTS_NOW = "Starts now (pauses while someone's watching)"

    fun queuedMessage(
        waitingFor: String?,
        window: DiskWindow?,
        count: Int,
        what: String = if (count > 1) "Queued $count episodes" else "Queued",
    ): String {
        return when (waitingFor) {
            "viewer" -> "$what — will start when nobody's watching"
            "window" -> "$what — saves ${windowText(window)} when nobody's watching"
            "queue" -> "$what — after the other Disk saves finish"
            else -> "$what — ${STARTS_NOW.replaceFirstChar { it.lowercase() }}"
        }
    }

    /** Toast after a successful queue. */
    fun queuedToast(r: DiskQueueResult.Queued): String {
        val first = r.jobs.firstOrNull()
        return when {
            r.count <= 0 -> "Nothing was queued"
            first?.status == "downloading" && r.count == 1 -> "Saving to Disk now"
            first?.status == "failed" && r.count == 1 -> statusMessage(DiskState.Failed(first.error), r.window)
            first?.status == "done" && r.count == 1 -> statusMessage(DiskState.Saved, r.window)
            // An old server sends neither jobs nor window: no promise about when.
            first == null -> if (r.count > 1) "Queued ${r.count} episodes for Disk" else "Queued for Disk"
            else -> queuedMessage(first.waitingFor ?: if (first.status == "paused") "viewer" else null, r.window, r.count)
        }
    }

    /**
     * Turn the POST's HTTP status + raw body into a result. Never silent: any
     * non-2xx, ok:false, empty jobIds or unreadable body is an Error with text.
     */
    fun parseQueueResponse(code: Int, body: String?): DiskQueueResult {
        val parsed = body?.takeIf { it.isNotBlank() }?.let {
            runCatching { json.decodeFromString(DiskQueueResponse.serializer(), it) }.getOrNull()
        }
        if (code !in 200..299 || parsed == null || !parsed.ok) {
            val serverText = parsed?.error?.takeIf { it.isNotBlank() }
            return DiskQueueResult.Error(errorMessage(code, serverText))
        }
        if (parsed.jobIds.isEmpty()) return DiskQueueResult.Error("Couldn't save to Disk: the server queued nothing")
        return DiskQueueResult.Queued(parsed.jobIds.size, parsed.jobs, parsed.window)
    }

    fun errorMessage(code: Int, serverText: String?): String = when {
        code == 401 -> "Couldn't save to Disk: please sign in again"
        code == 403 -> "Couldn't save to Disk: only the owner account can do this"
        serverText == "disk not configured" -> "Couldn't save to Disk: Disk saving is off on the server, or no Disk folder is set up"
        serverText != null -> "Couldn't save to Disk: $serverText"
        code in 500..599 -> "Couldn't save to Disk: the server is having trouble"
        code in 200..299 -> "Couldn't save to Disk: unexpected reply from the server"
        else -> "Couldn't save to Disk (error $code)"
    }

    fun movieRequest(id: Long, title: String, year: String?): DiskQueueRequest =
        DiskQueueRequest(mode = "movie", id = id, title = title, year = year?.take(4)?.takeIf { it.isNotBlank() })

    /** Episodes whose id or episode number is not numeric are left out (the server would drop them). */
    fun episodeRequests(eps: List<SeriesEp>, seriesTitle: String, year: String?): List<DiskEpisodeRequest> =
        eps.mapNotNull { e ->
            val id = e.episode.id.trim().takeIf { it.toLongOrNull() != null } ?: return@mapNotNull null
            DiskEpisodeRequest(
                id = id,
                seriesTitle = seriesTitle,
                season = e.season,
                episodeNum = e.num,
                episodeTitle = e.episode.title?.takeIf { it.isNotBlank() },
                year = year?.take(4)?.takeIf { it.isNotBlank() },
            )
        }

    fun seriesRequest(episodes: List<DiskEpisodeRequest>): DiskQueueRequest =
        DiskQueueRequest(mode = "series", episodes = episodes)

    /** Series button: what is on Disk across all of this show's episodes. */
    fun seriesLabel(states: Collection<DiskState>): String {
        val saving = states.filterIsInstance<DiskState.Saving>().firstOrNull()
        val saved = states.count { it is DiskState.Saved }
        val waiting = states.count { it is DiskState.Queued || it is DiskState.Paused }
        val failed = states.count { it is DiskState.Failed }
        if (saving == null && saved == 0 && waiting == 0 && failed == 0) return ACTION_LABEL
        val parts = buildList {
            if (saving != null) add(saving.pct?.let { "saving $it%" } ?: "saving")
            if (saved > 0) add("$saved saved")
            if (waiting > 0) add("$waiting queued")
            if (failed > 0) add("$failed failed")
        }
        return "Disk: " + parts.joinToString(", ")
    }

    /** Poll delay while the page is open; null = stop polling. */
    fun pollDelayMs(states: Collection<DiskState>): Long? = when {
        states.any { it is DiskState.Saving } -> 5_000L
        states.any { it.isActive } -> 30_000L
        else -> null
    }
}
