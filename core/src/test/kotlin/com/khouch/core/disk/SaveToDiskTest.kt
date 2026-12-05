package com.khouch.core.disk

import com.khouch.core.data.model.Episode
import com.khouch.core.series.SeriesEp
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SaveToDiskTest {
    private fun job(sid: Long, status: String, created: Long = 1, mode: String = "movie", pct: Int? = null, wf: String? = null, err: String? = null) =
        DiskJob(id = "j$sid-$created", mode = mode, sourceId = sid, status = status, createdAt = created, pct = pct, waitingFor = wf, error = err)

    @Test fun canSaveOnlyOwnerAdultWithDiskFolder() {
        assertTrue(SaveToDisk.canSave(isOwner = true, diskPath = "/media", kidsBirthYear = null))
        assertFalse(SaveToDisk.canSave(isOwner = false, diskPath = "/media", kidsBirthYear = null))
        assertFalse(SaveToDisk.canSave(isOwner = true, diskPath = "", kidsBirthYear = null))
        assertFalse(SaveToDisk.canSave(isOwner = true, diskPath = null, kidsBirthYear = null))
        assertFalse(SaveToDisk.canSave(isOwner = true, diskPath = "/media", kidsBirthYear = 2017))
    }

    @Test fun stateFromStatus() {
        assertEquals(DiskState.None, SaveToDisk.stateOf(null))
        assertEquals(DiskState.Queued("window"), SaveToDisk.stateOf(job(1, "queued", wf = "window")))
        assertEquals(DiskState.Saving(42), SaveToDisk.stateOf(job(1, "downloading", pct = 42)))
        assertEquals(DiskState.Saving(null), SaveToDisk.stateOf(job(1, "downloading")))
        assertEquals(DiskState.Paused, SaveToDisk.stateOf(job(1, "paused", wf = "viewer")))
        assertEquals(DiskState.Saved, SaveToDisk.stateOf(job(1, "done")))
        assertEquals(DiskState.Failed("boom"), SaveToDisk.stateOf(job(1, "failed", err = "boom")))
        assertEquals(DiskState.None, SaveToDisk.stateOf(job(1, "weird")))
    }

    @Test fun newestJobWinsRegardlessOfOrderAndModeIsolated() {
        val jobs = listOf(
            job(7, "failed", created = 5),
            job(7, "done", created = 9),
            job(7, "queued", created = 1),
            job(7, "downloading", created = 20, mode = "series"),
        )
        assertEquals(DiskState.Saved, SaveToDisk.stateFor(jobs, "movie", 7))
        assertEquals(DiskState.Saving(null), SaveToDisk.stateFor(jobs, "series", 7))
        assertEquals(DiskState.None, SaveToDisk.stateFor(jobs, "movie", 8))
        assertEquals(DiskState.Saved, SaveToDisk.stateIn(SaveToDisk.latestByEpisode(jobs, "movie"), 7))
    }

    @Test fun requeueBlockedWhileQueuedSavingPausedOrSaved() {
        assertFalse(DiskState.None.blocksRequeue)
        assertFalse(DiskState.Failed(null).blocksRequeue)
        assertTrue(DiskState.Queued(null).blocksRequeue)
        assertTrue(DiskState.Saving(3).blocksRequeue)
        assertTrue(DiskState.Paused.blocksRequeue)
        assertTrue(DiskState.Saved.blocksRequeue)
    }

    @Test fun labels() {
        assertEquals("Save to home server (Disk)", SaveToDisk.buttonLabel(DiskState.None))
        assertEquals("Saving to Disk 42%", SaveToDisk.buttonLabel(DiskState.Saving(42)))
        assertEquals("Saved to Disk", SaveToDisk.buttonLabel(DiskState.Saved))
        assertEquals("Queued for Disk (overnight)", SaveToDisk.buttonLabel(DiskState.Queued("window")))
        assertTrue(SaveToDisk.buttonLabel(DiskState.Failed("x")).contains("retry"))
    }

    @Test fun seriesLabelSummarises() {
        assertEquals(SaveToDisk.ACTION_LABEL, SaveToDisk.seriesLabel(listOf(DiskState.None, DiskState.None)))
        assertEquals(
            "Disk: saving 42%, 2 saved, 2 queued, 1 failed",
            SaveToDisk.seriesLabel(listOf(DiskState.Saving(42), DiskState.Saved, DiskState.Saved, DiskState.Queued(null), DiskState.Paused, DiskState.Failed(null), DiskState.None)),
        )
    }

    @Test fun queuedToastByWaitingReason() {
        val w = DiskWindow(open = false, startHour = 1, endHour = 6)
        assertEquals(
            "Queued — will start when nobody's watching",
            SaveToDisk.queuedToast(DiskQueueResult.Queued(1, listOf(job(1, "paused", wf = "viewer")), w)),
        )
        assertEquals(
            "Queued — saves overnight (1 AM–6 AM) when nobody's watching",
            SaveToDisk.queuedToast(DiskQueueResult.Queued(1, listOf(job(1, "queued", wf = "window")), w)),
        )
        assertEquals(
            "Queued 3 episodes — saves overnight (1 AM–6 AM) when nobody's watching",
            SaveToDisk.queuedToast(DiskQueueResult.Queued(3, listOf(job(1, "queued", wf = "window")), w)),
        )
        assertEquals("Saving to Disk now", SaveToDisk.queuedToast(DiskQueueResult.Queued(1, listOf(job(1, "downloading")), w)))
        // Old server: no jobs, no window in the reply.
        assertEquals("Queued for Disk", SaveToDisk.queuedToast(DiskQueueResult.Queued(1, emptyList(), null)))
        assertEquals("Queued 2 episodes for Disk", SaveToDisk.queuedToast(DiskQueueResult.Queued(2, emptyList(), null)))
        // Immediate start (no window): queued with nothing to wait for.
        assertEquals(
            "Queued — starts now (pauses while someone's watching)",
            SaveToDisk.queuedToast(DiskQueueResult.Queued(1, listOf(job(1, "queued")), null)),
        )
        assertEquals(
            "Queued — after the other Disk saves finish",
            SaveToDisk.queuedToast(DiskQueueResult.Queued(1, listOf(job(1, "queued", wf = "queue")), null)),
        )
        assertEquals(
            "Queued for Disk — will start when nobody's watching",
            SaveToDisk.statusMessage(DiskState.Queued("viewer"), null),
        )
        assertEquals("Queued for Disk", SaveToDisk.statusMessage(DiskState.Queued(null), null))
        assertEquals("Queued for Disk — after the other Disk saves finish", SaveToDisk.statusMessage(DiskState.Queued("queue"), null))
        assertEquals("Queued for Disk — saves overnight (1 AM–6 AM) when nobody's watching", SaveToDisk.statusMessage(DiskState.Queued("window"), w))
        assertEquals(
            "Queued 3 episodes — starts now (pauses while someone's watching)",
            SaveToDisk.queuedToast(DiskQueueResult.Queued(3, listOf(job(1, "queued")), null)),
        )
        assertEquals(
            "Queued — will start when nobody's watching",
            SaveToDisk.queuedToast(DiskQueueResult.Queued(1, listOf(job(1, "paused")), null)),
        )
        assertEquals("Disk save failed: boom", SaveToDisk.queuedToast(DiskQueueResult.Queued(1, listOf(job(1, "failed", err = "boom")), null)))
    }

    @Test fun hourLabels() {
        assertEquals("12 AM", SaveToDisk.hourLabel(0))
        assertEquals("1 AM", SaveToDisk.hourLabel(1))
        assertEquals("12 PM", SaveToDisk.hourLabel(12))
        assertEquals("11 PM", SaveToDisk.hourLabel(23))
    }

    @Test fun parseSuccess() {
        val body = """{"ok":true,"jobIds":["a"],"jobs":[{"id":"a","mode":"movie","sourceId":501,"status":"queued","bytesWritten":0,"error":null,"createdAt":5,"totalBytes":null,"pct":null,"waiting_for":"window","extra":1}],"window":{"open":false,"startHour":1,"endHour":6,"tz":"America/New_York"}}"""
        val r = SaveToDisk.parseQueueResponse(200, body) as DiskQueueResult.Queued
        assertEquals(1, r.count)
        assertEquals("window", r.jobs.single().waitingFor)
        assertEquals(501L, r.jobs.single().sourceId)
        assertEquals(1, r.window?.startHour)
    }

    @Test fun parseOldServerReply() {
        val r = SaveToDisk.parseQueueResponse(200, """{"ok":true,"jobIds":["a","b"]}""") as DiskQueueResult.Queued
        assertEquals(2, r.count)
        assertTrue(r.jobs.isEmpty())
        assertNull(r.window)
    }

    @Test fun parseErrorsAreNeverSilent() {
        fun msg(code: Int, body: String?) = (SaveToDisk.parseQueueResponse(code, body) as DiskQueueResult.Error).message
        assertEquals("Couldn't save to Disk: Disk saving is off on the server, or no Disk folder is set up", msg(400, """{"ok":false,"error":"disk not configured"}"""))
        assertEquals("Couldn't save to Disk: no valid episodes", msg(400, """{"ok":false,"error":"no valid episodes"}"""))
        assertEquals("Couldn't save to Disk: only the owner account can do this", msg(403, """{"error":"owner only"}"""))
        assertEquals("Couldn't save to Disk: the server is having trouble", msg(502, "<html>bad gateway</html>"))
        assertEquals("Couldn't save to Disk: unexpected reply from the server", msg(200, "not json"))
        assertEquals("Couldn't save to Disk: unexpected reply from the server", msg(200, """{"ok":false}"""))
        assertEquals("Couldn't save to Disk: the server queued nothing", msg(200, """{"ok":true,"jobIds":[]}"""))
        assertEquals("Couldn't save to Disk: unexpected reply from the server", msg(200, null))
        assertEquals("Couldn't save to Disk (error 404)", msg(404, ""))
    }

    @Test fun requestShapes() {
        val json = Json { encodeDefaults = false }
        assertEquals(
            """{"mode":"movie","id":501,"title":"Up","year":"2009"}""",
            json.encodeToString(DiskQueueRequest.serializer(), SaveToDisk.movieRequest(501, "Up", "2009-05-29")),
        )
        assertEquals(
            """{"mode":"movie","id":5,"title":"X"}""",
            json.encodeToString(DiskQueueRequest.serializer(), SaveToDisk.movieRequest(5, "X", "")),
        )
        val eps = listOf(
            SeriesEp(1, 2, Episode(id = " 9102 ", title = "Two")),
            SeriesEp(1, 3, Episode(id = "abc", title = "Bad id")),
            SeriesEp(2, 1, Episode(id = "9201", title = "")),
        )
        val reqs = SaveToDisk.episodeRequests(eps, "Show", "2020")
        assertEquals(2, reqs.size)
        assertEquals(DiskEpisodeRequest("9102", "Show", 1, 2, "Two", "2020"), reqs[0])
        assertEquals(DiskEpisodeRequest("9201", "Show", 2, 1, null, "2020"), reqs[1])
        assertEquals(
            """{"mode":"series","episodes":[{"id":"9102","seriesTitle":"Show","season":1,"episodeNum":2,"episodeTitle":"Two","year":"2020"}]}""",
            json.encodeToString(DiskQueueRequest.serializer(), SaveToDisk.seriesRequest(reqs.take(1))),
        )
    }

    @Test fun pollCadence() {
        assertEquals(5_000L, SaveToDisk.pollDelayMs(listOf(DiskState.Queued(null), DiskState.Saving(1))))
        assertEquals(30_000L, SaveToDisk.pollDelayMs(listOf(DiskState.Paused, DiskState.Saved)))
        assertEquals(30_000L, SaveToDisk.pollDelayMs(listOf(DiskState.Queued("window"))))
        assertNull(SaveToDisk.pollDelayMs(listOf(DiskState.Saved, DiskState.Failed(null), DiskState.None)))
        assertNull(SaveToDisk.pollDelayMs(emptyList()))
    }
}
