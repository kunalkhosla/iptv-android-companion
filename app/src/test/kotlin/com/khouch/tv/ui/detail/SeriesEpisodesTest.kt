package com.khouch.tv.ui.detail

import com.khouch.tv.data.model.Episode
import com.khouch.tv.data.model.ProgressEntry
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SeriesEpisodesTest {
    private fun ep(id: String, num: Int?, title: String? = null, info: JsonObject? = null) =
        Episode(id = id, title = title, episodeNum = num?.let { JsonPrimitive(it.toString()) }, info = info)

    // S1: 101,102,103 · S2: 201,202 (panel order scrambled) · S0 special 1
    private val tree = mapOf(
        "2" to listOf(ep("202", 2), ep("201", 1)),
        "1" to listOf(ep("101", 1), ep("102", 2), ep("103", 3)),
        "0" to listOf(ep("1", 1)),
    )
    private val eps = orderedEpisodes(tree)

    private fun next(
        last: String?,
        progress: Map<String, ProgressEntry> = emptyMap(),
        dur: Double? = null,
    ) = nextUp(eps, last, { progress[it] }, { dur })

    @Test fun ordersSeasonsWithSpecialsLastAndEpisodesByNumber() {
        assertEquals(listOf("101", "102", "103", "201", "202", "1"), eps.map { it.id })
        assertEquals(listOf(1, 2, 3, 1, 2, 1), eps.map { it.num })
        assertEquals(listOf(1, 2, 0), orderedSeasons(tree.keys))
        assertEquals("Specials E1", episodeCode(eps.last()))
    }

    @Test fun dropsNonNumericIds() {
        val e = orderedEpisodes(mapOf("1" to listOf(ep("abc", 1), ep("7", 2))))
        assertEquals(listOf("7"), e.map { it.id })
    }

    @Test fun neverPlayedIsFirstEpisode() {
        val n = next(null)!!
        assertEquals("101", n.ep.id)
        assertNull(n.resumeSeconds)
        assertEquals("Play S1 E1", nextUpLabel(n))
    }

    @Test fun unknownPointerFallsBackToFirst() {
        assertEquals("101", next("999")!!.ep.id)
    }

    @Test fun resumesUnfinishedWithTimeLeft() {
        val n = next("201", mapOf("201" to ProgressEntry(p = 600.0, d = 2590.0)))!!
        assertEquals("201", n.ep.id)
        assertEquals(600.0, n.resumeSeconds!!, 0.0)
        assertEquals("Resume S2 E1 · 33:10 left", nextUpLabel(n))
    }

    @Test fun resumeWithoutDurationUsesEpisodeInfoThenPosition() {
        assertEquals("Resume S2 E1 · 40:00 left", nextUpLabel(next("201", mapOf("201" to ProgressEntry(p = 600.0)), dur = 3000.0)!!))
        assertEquals("Resume S2 E1 at 10:00", nextUpLabel(next("201", mapOf("201" to ProgressEntry(p = 600.0)))!!))
    }

    @Test fun finishedEpisodeAdvancesToNextAcrossSeasons() {
        val n = next("103", mapOf("103" to ProgressEntry(p = 2400.0, d = 2600.0)))!!
        assertEquals("201", n.ep.id)
        assertEquals("Play S2 E1", nextUpLabel(n))
    }

    @Test fun finishedFinaleKeepsPointerOnFinale() {
        // Real server: progress deleted at 95%, pointer stays on the finale.
        assertEquals("Play S2 E2", nextUpLabel(next("202")!!))
    }

    @Test fun ninetyPercentFinaleGoesToSpecialsThenWraps() {
        // 90–95%: the position is kept, so the client sees it as watched.
        val n = next("202", mapOf("202" to ProgressEntry(p = 92.0, d = 100.0)))!!
        assertEquals("Play Specials E1", nextUpLabel(n))
        assertEquals("101", next("1", mapOf("1" to ProgressEntry(p = 92.0, d = 100.0)))!!.ep.id)
    }

    @Test fun diskNextUpNeverSkipsForward() {
        // Last-played with no position (finished OR barely started) → that same episode.
        assertEquals("Play S1 E2", nextUpLabel(next("102")!!))
        assertEquals(500.0, next("102", mapOf("102" to ProgressEntry(p = 500.0, d = 2000.0)))!!.resumeSeconds!!, 0.0)
        assertEquals("Play S1 E1", nextUpLabel(next(null)!!))
    }

    @Test fun diskLastPlayedPrefersRecentsThenNewestPosition() {
        val prog = mapOf("101" to ProgressEntry(p = 50.0, t = 10), "201" to ProgressEntry(p = 60.0, t = 20))
        assertEquals("102", diskLastPlayed(eps, listOf(999L, 102L, 101L)) { prog[it] })
        assertEquals("201", diskLastPlayed(eps, listOf(999L)) { prog[it] })
        assertNull(diskLastPlayed(eps, emptyList()) { null })
    }

    @Test fun pointerWithNoProgressPlaysThatEpisode() {
        // Server advanced the pointer after a finish (auto) — play it from the start.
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
    }

    @Test fun seasonProgressCounts() {
        val s1 = tree.getValue("1")
        val p = seasonProgress(s1) { it.id != "103" }
        assertEquals(2, p.watched)
        assertEquals(3, p.total)
        assertEquals(2f / 3f, p.fraction, 0.0001f)
        assertEquals(0f, seasonProgress(emptyList()) { true }.fraction, 0f)
    }

    @Test fun watchedIsNinetyPercentOnly() {
        assertTrue(episodeDone(ProgressEntry(p = 92.0, d = 100.0)))
        assertTrue(episodeDone(ProgressEntry(p = 92.0), fallbackDurationSecs = 100.0))
        assertFalse(episodeDone(ProgressEntry(p = 50.0, d = 100.0)))
        assertFalse(episodeDone(ProgressEntry(p = 500.0)))
        assertFalse(episodeDone(null))
    }

    @Test fun resumeDecisionDoesNotNeedADuration() {
        // d == 0 (server stored no duration): still resumable.
        assertTrue(hasResumePoint(ProgressEntry(p = 600.0)))
        assertTrue(hasResumePoint(ProgressEntry(p = 600.0, d = 2000.0)))
        assertFalse(hasResumePoint(ProgressEntry(p = 3.0)))
        assertFalse(hasResumePoint(ProgressEntry(p = 1950.0, d = 2000.0)))
        assertFalse(hasResumePoint(null))
    }

    @Test fun progressFractionNeedsADuration() {
        assertNull(progressFraction(ProgressEntry(p = 50.0)))
        assertEquals(0.5f, progressFraction(ProgressEntry(p = 50.0), 100.0)!!, 0.0001f)
        assertNull(progressFraction(ProgressEntry(p = 2.0, d = 100.0)))
    }

    @Test fun cleansPanelTitles() {
        assertEquals("Breakage", cleanEpisodeTitle("Breaking Bad - S02E05 - Breakage", 5))
        assertEquals("Breakage", cleanEpisodeTitle("EN - Breaking Bad - S02E05 - Breakage", 5))
        assertEquals("Breakage", cleanEpisodeTitle("breaking bad s02 e05: Breakage", 5))
        assertEquals("Breakage", cleanEpisodeTitle("Breaking Bad 2x05 - Breakage", 5))
        assertEquals("Pilot", cleanEpisodeTitle("The Office (2005) - S01E01 - Pilot", 1))
        assertEquals("Episode 5", cleanEpisodeTitle("Breaking Bad - S02E05", 5))
        assertEquals("Episode 3", cleanEpisodeTitle(null, 3))
        assertEquals("Ozymandias", cleanEpisodeTitle("Ozymandias", 14))
        // No episode code: a leading series name is kept.
        assertEquals("Breaking Bad: The Movie", cleanEpisodeTitle("Breaking Bad: The Movie", 1))
        assertEquals("Untitled", cleanEpisodeTitle("  ", null))
    }

    @Test fun seriesInfoFallbacks() {
        val info = JsonObject(
            mapOf(
                "name" to JsonPrimitive("Fauda"),
                "backdrop_path" to kotlinx.serialization.json.JsonArray(listOf(JsonPrimitive("http://x/b.jpg"))),
            ),
        )
        assertEquals("Fauda", seriesInfoText(info, "name"))
        assertEquals("http://x/b.jpg", seriesInfoText(info, "backdrop_path", "cover"))
        assertNull(seriesInfoText(info, "plot"))
    }

    @Test fun parsesEpisodeInfo() {
        val info = JsonObject(
            mapOf(
                "duration" to JsonPrimitive("00:47:12"),
                "releasedate" to JsonPrimitive("2009-04-12"),
                "plot" to JsonPrimitive("Walt and Jesse..."),
            ),
        )
        assertEquals(2832.0, episodeDurationSecs(info)!!, 0.0)
        assertEquals("2009-04-12", episodeAirDate(info))
        assertEquals("Walt and Jesse...", episodePlot(info))
        assertEquals("47m · 2009-04-12", episodeMeta(info))
        assertEquals(1500.0, episodeDurationSecs(JsonObject(mapOf("duration_secs" to JsonPrimitive(1500))))!!, 0.0)
        assertNull(episodeDurationSecs(JsonObject(mapOf("duration_secs" to JsonPrimitive("0")))))
        assertEquals("", episodeMeta(null))
    }

    @Test fun parsesLastEpisodePointer() {
        val o = JsonObject(mapOf("episode_id" to JsonPrimitive("201"), "auto" to JsonPrimitive(true)))
        assertEquals("201" to true, parseLastEpisode(o))
        assertEquals("7" to false, parseLastEpisode(JsonObject(mapOf("episode_id" to JsonPrimitive(7)))))
        assertNull(parseLastEpisode(JsonPrimitive(5)))
    }
}
