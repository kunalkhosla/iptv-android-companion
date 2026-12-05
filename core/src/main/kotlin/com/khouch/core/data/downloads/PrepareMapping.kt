package com.khouch.core.data.downloads

import com.khouch.core.data.model.PrepareResponse

// Maps the server's prepare/status `state` string to what the client does.
enum class PreparePhase { NONE, QUEUED, PREPARING, READY, FAILED }

fun PrepareResponse.phase(): PreparePhase = when (state) {
    "queued" -> PreparePhase.QUEUED
    "waiting", "running" -> PreparePhase.PREPARING
    "ready" -> PreparePhase.READY
    "failed" -> PreparePhase.FAILED
    else -> PreparePhase.NONE
}

// Stage the client stores while the server holds a job until the single
// provider connection is free (someone is watching).
const val STAGE_WAITING_FOR_VIEWER = "waiting-for-viewer"

// The server is holding the job because someone is watching. New servers
// say so with `waiting_for: "viewer"`; older ones only with the stage.
fun PrepareResponse.waitingForViewer(): Boolean =
    waitingFor == "viewer" || stage == STAGE_WAITING_FOR_VIEWER

// Stage to store on the entry (the waiting reason wins over a stale stage).
fun PrepareResponse.entryStage(): String? =
    if (waitingForViewer()) STAGE_WAITING_FOR_VIEWER else stage

const val QUEUED_BEHIND_TEXT = "starts after the downloads ahead of it"

const val WAITING_FOR_VIEWER_TEXT = "Waiting for the TV to finish (one stream at a time)"

// "160 MB" / "1.2 GB" style size for progress text.
fun humanBytes(b: Long): String = when {
    b >= 1L shl 30 -> "%.1f GB".format(b / (1024.0 * 1024 * 1024))
    b >= 1L shl 20 -> "${b shr 20} MB"
    else -> "${b shr 10} KB"
}

// Row label for a PREPARING entry (also used for the not-yet-started
// "Queued" case, where stage is null and pct is 0). `bytes` is what the
// server has fetched so far: providers often send no Content-Length, so
// pct stays 0 during "fetching" and bytes is the only progress signal.
fun prepareLabel(stage: String?, pct: Int, queuePos: Int?, bytes: Long = 0L): String = when {
    stage == STAGE_WAITING_FOR_VIEWER -> WAITING_FOR_VIEWER_TEXT
    stage == "fetching" && pct <= 0 ->
        if (bytes > 0) "Downloading from provider… ${humanBytes(bytes)}" else "Downloading from provider…"
    stage == "fetching" -> "Preparing… ${pct.coerceIn(0, 100)}%"
    stage == "encoding" -> "Shrinking… ${pct.coerceIn(0, 100)}%"
    queuePos != null && queuePos > 0 -> "Queued (#$queuePos), $QUEUED_BEHIND_TEXT"
    pct > 0 -> "Preparing… ${pct.coerceIn(0, 100)}%"
    else -> "Queued"
}

// Entries that failed before failures carried a reason (downloads v1).
const val LEGACY_FAILED_TEXT = "Failed (older download, no reason saved)"

// Status line for a row on the Downloads screen.
fun downloadRowLabel(e: DownloadEntry): String = when (e.status) {
    DownloadEntry.Status.COMPLETED -> humanBytes(e.sizeBytes.coerceAtLeast(0L))
    DownloadEntry.Status.PREPARING -> prepareLabel(e.stage, e.pct, e.queuePos, e.sizeBytes)
    DownloadEntry.Status.PENDING -> "Starting download…"
    DownloadEntry.Status.RUNNING ->
        if (e.sizeBytes > 0) "Downloading… ${humanBytes(e.sizeBytes)}" else "Downloading…"
    DownloadEntry.Status.FAILED -> failedLabel(e.error)
}

fun failedLabel(error: String?): String =
    error?.trim()?.takeIf { it.isNotEmpty() }?.let { "Failed: $it" } ?: LEGACY_FAILED_TEXT

// Short label for the Download button on a detail page.
fun detailButtonLabel(e: DownloadEntry?): String = when (e?.status) {
    null -> "Download 720p"
    DownloadEntry.Status.COMPLETED -> "Saved"
    DownloadEntry.Status.PREPARING ->
        if (e.stage == STAGE_WAITING_FOR_VIEWER) "Waiting for TV…" else "Preparing…"
    DownloadEntry.Status.PENDING, DownloadEntry.Status.RUNNING -> "Saving…"
    DownloadEntry.Status.FAILED -> "Download failed — tap to retry"
}

// Toast for a tap on Download, or null when the tap queued (or retried) a
// download: its first server answer is announced instead (one toast per tap).
fun enqueueToast(name: String, before: DownloadEntry.Status?): String? = when (before) {
    null, DownloadEntry.Status.FAILED -> null
    DownloadEntry.Status.COMPLETED -> "Already downloaded: $name"
    else -> "Already in Downloads: $name"
}

// First message for a download held back by the phone's own queue (at most
// two prepares in flight, series episodes one at a time).
fun localQueueToast(name: String): String = "$name: queued, $QUEUED_BEHIND_TEXT"

// Toast for the server's first answer to a new download, or null when the
// answer needs no message (a failure is announced by its own path).
fun firstAnswerToast(name: String, r: PrepareResponse): String? = when (r.phase()) {
    PreparePhase.READY -> "Downloading: $name"
    PreparePhase.FAILED, PreparePhase.NONE -> null
    else -> when {
        r.waitingForViewer() -> "$name: ${WAITING_FOR_VIEWER_TEXT.replaceFirstChar { it.lowercase() }}"
        (r.queuePosition ?: 0) > 0 -> "$name: queued (#${r.queuePosition}), $QUEUED_BEHIND_TEXT"
        else -> "$name: preparing on the server"
    }
}

// Name in parentheses: titles often end in dots ("Dil Se..").
fun failedToast(name: String, error: String?): String =
    "Download failed ($name)" + (error?.trim()?.takeIf { it.isNotEmpty() }?.let { ": $it" } ?: "")

// DownloadManager COLUMN_REASON for a failed row: an HTTP status (4xx/5xx)
// or one of its ERROR_* codes (literal values so this stays JVM-testable).
fun dmReasonText(reason: Int): String = when (reason) {
    401, 403 -> "The server refused the download link (it may have expired). Retry."
    404, 410 -> "The prepared file is gone from the server. Retry."
    in 400..499 -> "The server rejected the download (HTTP $reason). Retry."
    in 500..599 -> "The server had an error (HTTP $reason). Retry."
    1006 -> "Not enough space on the phone"
    1007 -> "Storage not available"
    1008 -> "The download couldn't resume. Retry."
    1001 -> "Couldn't write the file on the phone"
    1004 -> "The connection dropped. Retry."
    1005 -> "Too many redirects on the download link. Retry."
    else -> "Download failed (code $reason). Retry."
}
