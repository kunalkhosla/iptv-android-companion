package com.khouch.core.series

import com.khouch.core.data.model.DiskEpisode
import com.khouch.core.data.model.DiskSeason
import com.khouch.core.data.model.DiskSeriesInfo
import com.khouch.core.data.model.Episode
import com.khouch.core.data.model.ProgressEntry
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SeriesEpisodesTest {
    private fun ep(id: String, num: Int?) =
        Episode(id = id, episodeNum = num?.let { JsonPrimitive(it.toString()) })

    // S1: 101,102,103 · S2: 201,202 (panel order scrambled) · S0 special 1
    private val tree = mapOf(
        "2" to listOf(ep("202", 2), ep("201", 1)),
        "1" to listOf(ep("101", 1), ep("102", 2), ep("103", 3)),
        "0" to listOf(ep("1", 1)),
    )
    private val eps = orderedEpisodes(tree)

    private fun next(last: String?, progress: Map<String, ProgressEntry> = emptyMap(), dur: Double? = null) =
        nextUp(eps, last, { progress[it] }, { dur })

    @Test fun ordersSeasonsWithSpecialsLastAndEpisodesByNumber() {
        assertEquals(listOf("101", "102", "103", "201", "202", "1"), eps.map { it.id })
        assertEquals(listOf(1, 2, 3, 1, 2, 1), eps.map { it.num })
        assertEquals(listOf(1, 2, 0), orderedSeasons(tree.keys))
        assertEquals("Specials E1", episodeCode(eps.last()))
        assertEquals("Specials", seasonLabel(0))
        assertEquals("Season 4", seasonLabel(4))
    }

    @Test fun paddedSeasonKeysResolve() {
        assertEquals(listOf("7"), seasonEpisodes(mapOf(" 3" to listOf(ep("7", 1))), 3).map { it.id })
    }

    @Test fun dropsNonNumericIds() {
        assertEquals(listOf("7"), orderedEpisodes(mapOf("1" to listOf(ep("abc", 1), ep("7", 2)))).map { it.id })
    }

    @Test fun neverPlayedIsFirstEpisode() {
        val n = next(null)!!
        assertEquals("101", n.ep.id)
        assertTrue(n.fromStart)
        assertEquals("Play S1 E1", nextUpLabel(n))
    }

    @Test fun unknownPointerFallsBackToFirst() {
        assertEquals("101", next("999")!!.ep.id)
    }

    @Test fun resumesUnfinishedWithTimeLeft() {
        val n = next("201", mapOf("201" to ProgressEntry(p = 600.0, d = 2590.0)))!!
        assertEquals("201", n.ep.id)
        assertEquals(600.0, n.resumeSeconds!!, 0.0)
        assertFalse(n.fromStart)
        assertEquals("Resume S2 E1 · 33:10 left", nextUpLabel(n))
    }

    @Test fun resumeWithoutDurationUsesEpisodeInfoThenPosition() {
        assertEquals("Resume S2 E1 · 40:00 left", nextUpLabel(next("201", mapOf("201" to ProgressEntry(p = 600.0)), dur = 3000.0)!!))
        assertEquals("Resume S2 E1 at 10:00", nextUpLabel(next("201", mapOf("201" to ProgressEntry(p = 600.0)))!!))
    }

    @Test fun hourLongRemainingFormatsWithHours() {
        assertEquals("Resume S1 E1 · 1:00:00 left", nextUpLabel(next("101", mapOf("101" to ProgressEntry(p = 600.0, d = 4200.0)))!!))
    }

    @Test fun finishedEpisodeAdvancesToNextAcrossSeasons() {
        val n = next("103", mapOf("103" to ProgressEntry(p = 2400.0, d = 2600.0)))!!
        assertEquals("201", n.ep.id)
        assertTrue(n.fromStart)
        assertEquals("Play S2 E1", nextUpLabel(n))
    }

    @Test fun finishedEpisodeResumesAPartlyWatchedNextOne() {
        val prog = mapOf(
            "103" to ProgressEntry(p = 2400.0, d = 2600.0),
            "201" to ProgressEntry(p = 300.0, d = 2000.0),
        )
        assertEquals("Resume S2 E1 · 28:20 left", nextUpLabel(next("103", prog)!!))
    }

    @Test fun finishedFinaleKeepsPointerOnFinale() {
        // Real server: progress deleted at 95%, pointer stays on the finale.
        assertEquals("Play S2 E2", nextUpLabel(next("202")!!))
    }

    @Test fun ninetyPercentFinaleGoesToSpecialsThenWraps() {
        val n = next("202", mapOf("202" to ProgressEntry(p = 92.0, d = 100.0)))!!
        assertEquals("Play Specials E1", nextUpLabel(n))
        assertEquals("101", next("1", mapOf("1" to ProgressEntry(p = 92.0, d = 100.0)))!!.ep.id)
    }

    @Test fun wrapToAFinishedFirstEpisodePlaysItFromTheStart() {
        val prog = mapOf("1" to ProgressEntry(p = 92.0, d = 100.0), "101" to ProgressEntry(p = 95.0, d = 100.0))
        val n = next("1", prog)!!
        assertEquals("101", n.ep.id)
        assertTrue(n.fromStart)
    }

    @Test fun pointerWithNoProgressPlaysThatEpisode() {
        val n = next("102")!!
        assertEquals("102", n.ep.id)
        assertEquals("Play S1 E2", nextUpLabel(n))
    }

    @Test fun tinyProgressIsNotAResumePoint() {
        assertNull(next("102", mapOf("102" to ProgressEntry(p = 3.0, d = 2000.0)))!!.resumeSeconds)
    }

    @Test fun numericPointerMatchesPaddedId() {
        val e = orderedEpisodes(mapOf("1" to listOf(ep("0042", 1))))
        assertEquals("0042", nextUp(e, "42", { null })!!.ep.id)
    }

    @Test fun emptyIsNull() {
        assertNull(nextUp(emptyList(), "1", { null }))
        assertNull(diskNextUp(emptyList(), listOf(1L), { null }))
    }

    @Test fun lastEpisodeIdParsesServerEntry() {
        assertEquals("42", lastEpisodeId(JsonObject(mapOf("episode_id" to JsonPrimitive("42"), "when" to JsonPrimitive(1)))))
        assertEquals("42", lastEpisodeId(JsonObject(mapOf("episode_id" to JsonPrimitive(42)))))
        assertNull(lastEpisodeId(JsonObject(mapOf("episode_id" to JsonPrimitive(" ")))))
        assertNull(lastEpisodeId(JsonPrimitive(42)))
        assertNull(lastEpisodeId(null))
    }

    // --- Disk ---

    @Test fun diskNoHistoryIsFirstEpisode() {
        assertEquals("Play S1 E1", nextUpLabel(diskNextUp(eps, emptyList(), { null })!!))
    }

    @Test fun diskResumesLastPlayedWithPosition() {
        val prog = mapOf("102" to ProgressEntry(p = 500.0, d = 2000.0))
        val n = diskNextUp(eps, listOf(102L), { prog[it] })!!
        assertEquals("Resume S1 E2 · 25:00 left", nextUpLabel(n))
    }

    @Test fun diskMissingPositionStaysOnThatEpisode() {
        // No position (finished OR barely started) → that same episode, from the start.
        val n = diskNextUp(eps, listOf(102L), { null })!!
        assertEquals("Play S1 E2", nextUpLabel(n))
        assertTrue(n.fromStart)
    }

    @Test fun diskFinishedEpisodeAdvances() {
        // A known 90%+ position → the next episode, from the start.
        val prog = mapOf("102" to ProgressEntry(p = 1840.0, d = 2000.0))
        val n = diskNextUp(eps, listOf(102L), { prog[it] })!!
        assertEquals("103", n.ep.id)
        assertEquals("Play S1 E3", nextUpLabel(n))
        assertTrue(n.fromStart)
        // Duration only from the episode info (server stored none) still counts.
        val p2 = mapOf("103" to ProgressEntry(p = 1900.0))
        assertEquals("201", diskNextUp(eps, listOf(103L), { p2[it] }, { 2000.0 })!!.ep.id)
    }

    @Test fun diskLastPlayedPrefersRecentsThenNewestPosition() {
        val prog = mapOf("101" to ProgressEntry(p = 50.0, t = 10), "201" to ProgressEntry(p = 60.0, t = 20))
        assertEquals("102", diskLastPlayed(eps, listOf(999L, 102L, 101L)) { prog[it] })
        assertEquals("201", diskLastPlayed(eps, listOf(999L)) { prog[it] })
        assertNull(diskLastPlayed(eps, emptyList()) { null })
    }

    @Test fun diskGroupsBecomeOrderedEpisodesWithHashIds() {
        val big = 3357477446856853L
        val info = DiskSeriesInfo(
            seasons = listOf(
                DiskSeason(2, listOf(DiskEpisode(id = 5, episodeNum = 1))),
                DiskSeason(1, listOf(DiskEpisode(id = big, episodeNum = 2), DiskEpisode(id = 3, episodeNum = 1, durationSecs = 1200))),
            ),
        )
        val e = diskAsEpisodes(info)
        assertEquals(listOf("3", big.toString(), "5"), e.map { it.id })
        assertEquals(1200.0, episodeDurationSecs(e.first().episode.info)!!, 0.0)
    }

    // --- Primary button state ---

    @Test fun primaryPlayStates() {
        assertEquals(PrimaryPlay.Loading, primaryPlay(loaded = false, failed = false, next = null))
        assertEquals(PrimaryPlay.Unavailable, primaryPlay(loaded = false, failed = true, next = null))
        assertEquals(PrimaryPlay.Unavailable, primaryPlay(loaded = true, failed = false, next = null))
        val r = primaryPlay(loaded = true, failed = false, next = next(null))
        assertTrue(r is PrimaryPlay.Ready)
        assertEquals("Play S1 E1", (r as PrimaryPlay.Ready).label)
    }

    @Test fun watchedIsNinetyPercentOnly() {
        assertTrue(episodeDone(ProgressEntry(p = 92.0, d = 100.0)))
        assertTrue(episodeDone(ProgressEntry(p = 92.0), fallbackDurationSecs = 100.0))
        assertFalse(episodeDone(ProgressEntry(p = 50.0, d = 100.0)))
        assertFalse(episodeDone(ProgressEntry(p = 500.0)))
        assertFalse(episodeDone(null))
    }

    @Test fun resumeDecisionDoesNotNeedADuration() {
        assertTrue(hasResumePoint(ProgressEntry(p = 600.0)))
        assertFalse(hasResumePoint(ProgressEntry(p = 3.0)))
        assertFalse(hasResumePoint(ProgressEntry(p = 1950.0, d = 2000.0)))
        assertFalse(hasResumePoint(null))
    }

    @Test fun durationParsing() {
        assertEquals(2700.0, episodeDurationSecs(JsonObject(mapOf("duration" to JsonPrimitive("00:45:00"))))!!, 0.0)
        assertEquals(1500.0, episodeDurationSecs(JsonObject(mapOf("duration_secs" to JsonPrimitive(1500))))!!, 0.0)
        assertNull(episodeDurationSecs(JsonObject(mapOf("duration" to JsonPrimitive("0")))))
        assertNull(episodeDurationSecs(null))
    }
}
