package com.khouch.core.data.downloads

import com.khouch.core.data.model.PrepareResponse
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadFeedbackTest {
    private fun entry(status: DownloadEntry.Status, stage: String? = null, error: String? = null,
                      size: Long = 0L, pct: Int = 0, queuePos: Int? = null) = DownloadEntry(
        mode = "movie", id = 7, name = "Dil Se..", sourceUrl = "", localPath = "/x/movie_7.mp4",
        sizeBytes = size, status = status, stage = stage, error = error, pct = pct, queuePos = queuePos,
    )

    @Test fun waitingForViewerFromNewFieldOrOldStage() {
        assertTrue(PrepareResponse(state = "waiting", waitingFor = "viewer").waitingForViewer())
        assertTrue(PrepareResponse(state = "waiting", stage = "waiting-for-viewer").waitingForViewer())
        assertFalse(PrepareResponse(state = "running", stage = "fetching").waitingForViewer())
        // The reason wins over a stale stage when stored on the entry.
        assertEquals(STAGE_WAITING_FOR_VIEWER, PrepareResponse(state = "waiting", stage = "fetching", waitingFor = "viewer").entryStage())
        assertEquals("encoding", PrepareResponse(state = "running", stage = "encoding").entryStage())
    }

    @Test fun waitingForParsesFromServerJson() {
        val json = Json { ignoreUnknownKeys = true }
        val r = json.decodeFromString(PrepareResponse.serializer(),
            """{"state":"waiting","pct":0,"stage":"waiting-for-viewer","bytes":0,"error":null,"queue_position":0,"waiting_for":"viewer"}""")
        assertEquals("viewer", r.waitingFor)
        // Older server: no field.
        assertNull(json.decodeFromString(PrepareResponse.serializer(), """{"state":"queued"}""").waitingFor)
    }

    @Test fun rowLabels() {
        assertEquals("Waiting for the TV to finish (one stream at a time)",
            downloadRowLabel(entry(DownloadEntry.Status.PREPARING, stage = STAGE_WAITING_FOR_VIEWER)))
        assertEquals("Queued", downloadRowLabel(entry(DownloadEntry.Status.PREPARING)))
        // Row copy matches the toast for the ordinary queued-behind case.
        assertEquals("Queued (#2), starts after the downloads ahead of it",
            downloadRowLabel(entry(DownloadEntry.Status.PREPARING, stage = "queued", queuePos = 2)))
        assertEquals("Downloading from provider… 45 MB",
            downloadRowLabel(entry(DownloadEntry.Status.PREPARING, stage = "fetching", size = 45L shl 20)))
        assertEquals("Starting download…", downloadRowLabel(entry(DownloadEntry.Status.PENDING)))
        assertEquals("Downloading… 45 MB", downloadRowLabel(entry(DownloadEntry.Status.RUNNING, size = 45L shl 20)))
        assertEquals("Downloading…", downloadRowLabel(entry(DownloadEntry.Status.RUNNING)))
        assertEquals("1.5 GB", downloadRowLabel(entry(DownloadEntry.Status.COMPLETED, size = 3L shl 29)))
        assertEquals("Failed: server disk almost full",
            downloadRowLabel(entry(DownloadEntry.Status.FAILED, error = "server disk almost full")))
        // v1-era sidecars have no error: say so instead of "Delete to remove".
        assertEquals(LEGACY_FAILED_TEXT, downloadRowLabel(entry(DownloadEntry.Status.FAILED)))
        assertEquals(LEGACY_FAILED_TEXT, downloadRowLabel(entry(DownloadEntry.Status.FAILED, error = "  ")))
    }

    @Test fun legacySidecarWithoutErrorDecodes() {
        val json = Json { ignoreUnknownKeys = true }
        val e = json.decodeFromString(DownloadEntry.serializer(),
            """{"mode":"series","id":5,"name":"Hijack S1E1","source_url":"u","local_path":"/p","status":"FAILED"}""")
        assertEquals(LEGACY_FAILED_TEXT, downloadRowLabel(e))
    }

    @Test fun detailButton() {
        assertEquals("Download 720p", detailButtonLabel(null))
        assertEquals("Waiting for TV…", detailButtonLabel(entry(DownloadEntry.Status.PREPARING, stage = STAGE_WAITING_FOR_VIEWER)))
        assertEquals("Preparing…", detailButtonLabel(entry(DownloadEntry.Status.PREPARING, stage = "fetching")))
        assertEquals("Saving…", detailButtonLabel(entry(DownloadEntry.Status.RUNNING)))
        assertEquals("Saved", detailButtonLabel(entry(DownloadEntry.Status.COMPLETED)))
        assertEquals("Download failed — tap to retry", detailButtonLabel(entry(DownloadEntry.Status.FAILED)))
    }

    @Test fun tapToasts() {
        // New/retry: the server's first answer is the one toast for the tap.
        assertNull(enqueueToast("Dil Se..", null))
        assertNull(enqueueToast("Dil Se..", DownloadEntry.Status.FAILED))
        assertEquals("Dil Se..: queued, starts after the downloads ahead of it", localQueueToast("Dil Se.."))
        assertEquals("Already in Downloads: Dil Se..", enqueueToast("Dil Se..", DownloadEntry.Status.PREPARING))
        assertEquals("Already downloaded: Dil Se..", enqueueToast("Dil Se..", DownloadEntry.Status.COMPLETED))
    }

    @Test fun firstAnswerToasts() {
        assertEquals("Dil Se..: waiting for the TV to finish (one stream at a time)",
            firstAnswerToast("Dil Se..", PrepareResponse(state = "waiting", stage = "waiting-for-viewer")))
        assertEquals("Dil Se..: waiting for the TV to finish (one stream at a time)",
            firstAnswerToast("Dil Se..", PrepareResponse(state = "running", stage = "fetching", waitingFor = "viewer")))
        assertEquals("Dil Se..: queued (#3), starts after the downloads ahead of it",
            firstAnswerToast("Dil Se..", PrepareResponse(state = "queued", stage = "queued", queuePosition = 3)))
        assertEquals("Dil Se..: preparing on the server",
            firstAnswerToast("Dil Se..", PrepareResponse(state = "running", stage = "fetching")))
        assertEquals("Downloading: Dil Se..", firstAnswerToast("Dil Se..", PrepareResponse(state = "ready", url = "/u")))
        // Failures are announced by the failure path; "none" waits for the next answer.
        assertNull(firstAnswerToast("Dil Se..", PrepareResponse(state = "failed", error = "x")))
        assertNull(firstAnswerToast("Dil Se..", PrepareResponse(state = "none")))
    }

    @Test fun failureToastsAndReasons() {
        assertEquals("Download failed (Dil Se..): server disk almost full", failedToast("Dil Se..", "server disk almost full"))
        assertEquals("Download failed (X)", failedToast("X", null))
        assertTrue(dmReasonText(1005).contains("redirects"))
        assertEquals("Not enough space on the phone", dmReasonText(1006))
        assertTrue(dmReasonText(403).contains("refused"))
        assertTrue(dmReasonText(502).contains("HTTP 502"))
        assertTrue(dmReasonText(1234).contains("code 1234"))
    }
}
