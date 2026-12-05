package com.khouch.core.data.outbox

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class OutboxLogicTest {
    private fun prog(mode: String = "movie", id: Long = 1, p: Double = 100.0, t: Long = 1000, pid: String = "u1") =
        PendingProgress(pid, mode, id, p, 7200.0, t)

    private fun server(p: Double, t: Long) = JsonObject(mapOf(
        "p" to JsonPrimitive(p), "d" to JsonPrimitive(7200.0), "t" to JsonPrimitive(t)))

    @Test fun newestProgressWinsPerKey() {
        var d = OutboxData()
        d = OutboxLogic.addProgress(d, prog(p = 100.0, t = 1000))
        d = OutboxLogic.addProgress(d, prog(p = 900.0, t = 2000))
        d = OutboxLogic.addProgress(d, prog(p = 50.0, t = 1500)) // older: ignored
        assertEquals(1, d.progress.size)
        assertEquals(900.0, d.progress[0].p, 0.0)
    }

    @Test fun liveAndTinyPositionsAreDropped() {
        var d = OutboxLogic.addProgress(OutboxData(), prog(mode = "live"))
        d = OutboxLogic.addProgress(d, prog(p = 3.0))
        assertTrue(d.isEmpty)
    }

    @Test fun separateKeysAndProfilesCoexist() {
        var d = OutboxData()
        d = OutboxLogic.addProgress(d, prog(id = 1))
        d = OutboxLogic.addProgress(d, prog(id = 2))
        d = OutboxLogic.addProgress(d, prog(id = 1, pid = "u2"))
        assertEquals(3, d.progress.size)
        assertEquals(2, OutboxLogic.forProfile(d, "u1").progress.size)
    }

    private val MIN = 60_000L

    @Test fun skewToleranceKeepsSlightlyOlderLocalValues() {
        val srv = mapOf("movie:1" to server(2000.0, t = 5_000_000))
        // pending is 5 min "older" than the server stamp: within tolerance -> post
        assertEquals(PostDecision.POST, OutboxLogic.decide(prog(t = 5_000_000 - 5 * MIN), srv))
        // newer than server: post
        assertEquals(PostDecision.POST, OutboxLogic.decide(prog(t = 5_000_000 + 1), srv))
        // clearly older (> 10 min): server wins, entry dropped
        assertEquals(PostDecision.DROP, OutboxLogic.decide(prog(t = 5_000_000 - 11 * MIN), srv))
    }

    @Test fun alreadyPostedThisSessionIsDropped() {
        val srv = mapOf("movie:1" to server(2000.0, t = 1))
        assertEquals(PostDecision.DROP, OutboxLogic.decide(prog(t = 6000), srv, postedT = 6000))
    }

    @Test fun absentServerKeyOnlyPostedInsideKeepRange() {
        val none = emptyMap<String, kotlinx.serialization.json.JsonElement>()
        // < 30 s: server would delete it anyway
        assertEquals(PostDecision.DROP, OutboxLogic.decide(prog(p = 20.0), none))
        // normal mid-movie position
        assertEquals(PostDecision.POST, OutboxLogic.decide(prog(p = 3600.0), none))
        // >= 95% of d: finished; server would delete
        assertEquals(PostDecision.DROP, OutboxLogic.decide(prog(p = 7000.0), none))
        // unknown duration: allowed
        assertEquals(PostDecision.POST, OutboxLogic.decide(prog(p = 3600.0).copy(d = 0.0), none))
    }

    @Test fun mergeKeepsLocalProgressUntilFlushed() {
        val box = OutboxLogic.addProgress(OutboxData(), prog(p = 3600.0, t = 9000))
        val merged = OutboxLogic.mergeProgress(mapOf("movie:1" to server(988.0, t = 1000)), box, "u1")
        assertEquals(3600.0, merged["movie:1"]!!.jsonObject["p"]!!.jsonPrimitive.content.toDouble(), 0.0)
        // a newer server entry (watched elsewhere) is not overridden
        val merged2 = OutboxLogic.mergeProgress(mapOf("movie:1" to server(5000.0, t = 20000)), box, "u1")
        assertEquals(5000.0, merged2["movie:1"]!!.jsonObject["p"]!!.jsonPrimitive.content.toDouble(), 0.0)
    }

    @Test fun mergeIgnoresOtherProfiles() {
        val box = OutboxLogic.addProgress(OutboxData(), prog(p = 3600.0, t = 9000))
        assertTrue(OutboxLogic.mergeProgress(emptyMap(), box, "u2", setOf("movie:1")).isEmpty())
    }

    @Test fun mergeDoesNotResurrectServerDeletedEntries() {
        val box = OutboxLogic.addProgress(OutboxData(), prog(p = 3600.0, t = 9000))
        // absent on server and NOT queued this process: not resurrected
        assertTrue(OutboxLogic.mergeProgress(emptyMap(), box, "u1").isEmpty())
        // queued this process and inside the keep range: overlaid
        assertEquals(1, OutboxLogic.mergeProgress(emptyMap(), box, "u1", setOf("movie:1")).size)
        // queued this process but finished (>= 95%): not overlaid
        val fin = OutboxLogic.addProgress(OutboxData(), prog(p = 7100.0, t = 9000))
        assertTrue(OutboxLogic.mergeProgress(emptyMap(), fin, "u1", setOf("movie:1")).isEmpty())
    }

    @Test fun profileMismatchEntriesAreNotSelected() {
        var d = OutboxLogic.addProgress(OutboxData(), prog(pid = "u1"))
        d = OutboxLogic.addEvent(d, PendingEvent("u1", OutboxLogic.KIND_PLAY, "movie", 1, 5))
        val other = OutboxLogic.forProfile(d, "u2")
        assertTrue(other.isEmpty)
        assertFalse(OutboxLogic.forProfile(d, "u1").isEmpty)
    }

    @Test fun successfulPostClearsOlderPendingOnly() {
        var d = OutboxLogic.addProgress(OutboxData(), prog(t = 1000))
        assertTrue(OutboxLogic.clearProgressUpTo(d, "u1", "movie", 1, 1000).isEmpty)
        // a newer value queued while the post was in flight survives
        d = OutboxLogic.addProgress(d, prog(p = 500.0, t = 3000))
        assertEquals(1, OutboxLogic.clearProgressUpTo(d, "u1", "movie", 1, 2000).progress.size)
    }

    @Test fun eventsDedupeAndMergeIntoRecents() {
        var d = OutboxData()
        d = OutboxLogic.addEvent(d, PendingEvent("u1", OutboxLogic.KIND_RECENT, "movie", 10, 100))
        d = OutboxLogic.addEvent(d, PendingEvent("u1", OutboxLogic.KIND_RECENT, "movie", 11, 200))
        d = OutboxLogic.addEvent(d, PendingEvent("u1", OutboxLogic.KIND_RECENT, "movie", 10, 300)) // replaces t=100
        d = OutboxLogic.addEvent(d, PendingEvent("u1", OutboxLogic.KIND_RECENT, "movie", 10, 250)) // older dup: ignored
        assertEquals(2, d.events.size)
        val rec = OutboxLogic.mergeRecents(mapOf("movie" to listOf(5L, 11L)), d, "u1")
        assertEquals(listOf(10L, 11L, 5L), rec["movie"])
    }

    @Test fun lastEpisodeMerges() {
        val d = OutboxLogic.addEvent(OutboxData(),
            PendingEvent("u1", OutboxLogic.KIND_LAST_EPISODE, "42", 777, 1))
        val m = OutboxLogic.mergeLastEpisode(emptyMap(), d, "u1")
        assertEquals("777", m["42"]!!.jsonObject["episode_id"]!!.jsonPrimitive.content)
    }

    @Test fun onlyBadRequestIsPermanent() {
        assertTrue(OutboxLogic.isPermanentFailure(400))
        assertTrue(OutboxLogic.isPermanentFailure(422))
        for (c in listOf(401, 403, 404, 408, 413, 429, 500, 502, 503, 0)) {
            assertFalse("$c", OutboxLogic.isPermanentFailure(c))
        }
    }

    @Test fun attemptsCapDropsEntry() {
        var d = OutboxLogic.addProgress(OutboxData(), prog(t = 1000))
        val e = d.progress.single()
        repeat(OutboxLogic.MAX_ATTEMPTS - 1) { d = OutboxLogic.bumpProgress(d, d.progress.single()) }
        assertEquals(OutboxLogic.MAX_ATTEMPTS - 1, d.progress.single().attempts)
        d = OutboxLogic.bumpProgress(d, d.progress.single())
        assertTrue(d.isEmpty)
        assertEquals(1000L, e.t)
    }

    @Test fun ttlPrunesOldEntriesOfAnyProfile() {
        val now = 100L * 24 * 3_600_000
        var d = OutboxLogic.addProgress(OutboxData(), prog(t = now - OutboxLogic.TTL_MS - 1, pid = "u1"))
        d = OutboxLogic.addProgress(d, prog(id = 2, t = now - 1000, pid = "u2"))
        d = OutboxLogic.addEvent(d, PendingEvent("u3", OutboxLogic.KIND_PLAY, "movie", 9, now - OutboxLogic.TTL_MS - 5))
        val pruned = OutboxLogic.prune(d, now)
        assertEquals(1, pruned.progress.size)
        assertEquals("u2", pruned.progress[0].profileId)
        assertTrue(pruned.events.isEmpty())
    }

    @Test fun stalePlayEventsAreDropped() {
        val now = 10L * 24 * 3_600_000
        assertTrue(OutboxLogic.isStalePlay(PendingEvent("u", OutboxLogic.KIND_PLAY, "movie", 1, now - 25 * 3_600_000L), now))
        assertFalse(OutboxLogic.isStalePlay(PendingEvent("u", OutboxLogic.KIND_PLAY, "movie", 1, now - 3_600_000L), now))
        assertFalse(OutboxLogic.isStalePlay(PendingEvent("u", OutboxLogic.KIND_RECENT, "movie", 1, now - 99 * 3_600_000L), now))
    }

    @Test fun storeKeepsBackupOfCorruptFile() {
        val f = File.createTempFile("outbox", ".json").also { it.deleteOnExit() }
        f.writeText("{not json")
        val errors = mutableListOf<Throwable>()
        val store = OutboxStore(f, onError = { errors += it })
        assertTrue(store.load().isEmpty)
        assertEquals(1, errors.size)
        assertEquals("{not json", File(f.parentFile, f.name + ".bak").also { it.deleteOnExit() }.readText())
    }

    @Test fun storePersistsAcrossInstances() {
        val f = File.createTempFile("outbox", ".json").also { it.delete(); it.deleteOnExit() }
        OutboxStore(f).update { OutboxLogic.addProgress(it, prog(p = 321.0, t = 7)) }
        val reloaded = OutboxStore(f).load()
        assertEquals(321.0, reloaded.progress.single().p, 0.0)
    }

    private fun lastPlayed(mode: String, id: Long, ts: Long) = JsonObject(mapOf(
        mode to JsonObject(mapOf(id.toString() to JsonPrimitive(ts)))))

    @Test fun absentKeyDroppedWhenServerPlayedLaterOrWatched_decideAndMergeAgree() {
        val none = emptyMap<String, kotlinx.serialization.json.JsonElement>()
        val e = prog(p = 3600.0, t = 5000)
        val box = OutboxLogic.addProgress(OutboxData(), e)
        val queued = setOf("movie:1")
        // server lastPlayed newer than our entry: both say no
        val lp = lastPlayed("movie", 1, 5000 + 20 * 60_000)
        assertEquals(PostDecision.DROP, OutboxLogic.decide(e, none, lastPlayed = lp))
        assertTrue(OutboxLogic.mergeProgress(none, box, "u1", queued, lp).isEmpty())
        // server lastPlayed older: both say yes
        val old = lastPlayed("movie", 1, 1000)
        assertEquals(PostDecision.POST, OutboxLogic.decide(e, none, lastPlayed = old))
        assertEquals(1, OutboxLogic.mergeProgress(none, box, "u1", queued, old).size)
        // watched contains it: both say no
        assertEquals(PostDecision.DROP, OutboxLogic.decide(e, none, watched = listOf("movie:1")))
        assertTrue(OutboxLogic.mergeProgress(none, box, "u1", queued, null, listOf("movie:1")).isEmpty())
        // tolerant of garbage lastPlayed
        assertEquals(PostDecision.POST, OutboxLogic.decide(e, none, lastPlayed = JsonPrimitive("x")))
    }

    @Test fun selfBootstrapGateThrottlesAndBacksOff() {
        val g = SelfBootstrapGate(minIntervalMs = 30_000, maxIntervalMs = 120_000)
        assertTrue(g.tryAcquire(0))
        assertFalse(g.tryAcquire(10_000))       // within 30 s
        g.report(false)                          // failure doubles the interval to 60 s
        assertFalse(g.tryAcquire(40_000))
        assertTrue(g.tryAcquire(70_000))
        g.report(false); g.report(false)         // capped at 120 s
        assertFalse(g.tryAcquire(70_000 + 119_000))
        assertTrue(g.tryAcquire(70_000 + 120_000))
        g.report(true)                           // success resets to 30 s
        assertTrue(g.tryAcquire(190_000 + 30_000))
    }

    @Test fun lastEpisodeReplayCarriesWhenAndSeason() {
        val d = OutboxLogic.addEvent(OutboxData(),
            PendingEvent("u1", OutboxLogic.KIND_LAST_EPISODE, "42", 777, 1234, season = 3))
        val e = OutboxLogic.mergeLastEpisode(emptyMap(), d, "u1")["42"]!!.jsonObject
        assertEquals("777", e["episode_id"]!!.jsonPrimitive.content)
        assertEquals("1234", e["when"]!!.jsonPrimitive.content)
        assertEquals("3", e["season"]!!.jsonPrimitive.content)
        // unknown season is omitted
        assertFalse(OutboxLogic.lastEpisodeEntry(1, 0, 5).containsKey("season"))
    }

    @Test fun pendingRecentModesOnlyForProfileAndKind() {
        var d = OutboxData()
        d = OutboxLogic.addEvent(d, PendingEvent("u1", OutboxLogic.KIND_RECENT, "movie", 1, 1))
        d = OutboxLogic.addEvent(d, PendingEvent("u1", OutboxLogic.KIND_PLAY, "series", 2, 2))
        d = OutboxLogic.addEvent(d, PendingEvent("u2", OutboxLogic.KIND_RECENT, "live", 3, 3))
        assertEquals(setOf("movie"), OutboxLogic.pendingRecentModes(d, "u1"))
    }

    @Test fun ownReplayedPlayEventDoesNotDropFirstWatchOfflineProgress() {
        // Watched offline at t=1h, play event replayed at 3h (server lastPlayed ~3h);
        // the progress post then failed and the next flush re-reads the snapshot.
        val hour = 3_600_000L
        val e = prog(p = 3600.0, t = 1 * hour)
        val none = emptyMap<String, kotlinx.serialization.json.JsonElement>()
        val lp = lastPlayed("movie", 1, 3 * hour)
        // without knowing the play was ours the progress is (rightly) treated as stale
        assertEquals(PostDecision.DROP, OutboxLogic.decide(e, none, lastPlayed = lp))
        // our own play post at local 3h masks it
        val own = mapOf("movie:1" to 3 * hour)
        assertEquals(PostDecision.POST, OutboxLogic.decide(e, none, lastPlayed = lp, ownPlayPostedAt = own))
        val box = OutboxLogic.addProgress(OutboxData(), e)
        assertEquals(1, OutboxLogic.mergeProgress(none, box, "u1", setOf("movie:1"), lp, emptyList(), own).size)
        // another device's later play (well after ours) still blocks
        val other = lastPlayed("movie", 1, 3 * hour + 2 * hour)
        assertEquals(PostDecision.DROP, OutboxLogic.decide(e, none, lastPlayed = other, ownPlayPostedAt = own))
    }

    @Test fun lastPlayedWithinSkewToleranceDoesNotDrop() {
        val none = emptyMap<String, kotlinx.serialization.json.JsonElement>()
        val e = prog(p = 3600.0, t = 1_000_000)
        assertEquals(PostDecision.POST, OutboxLogic.decide(e, none, lastPlayed = lastPlayed("movie", 1, 1_000_000 + 5 * 60_000)))
        assertEquals(PostDecision.DROP, OutboxLogic.decide(e, none, lastPlayed = lastPlayed("movie", 1, 1_000_000 + 11 * 60_000)))
    }
}
