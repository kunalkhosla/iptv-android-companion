package com.khouch.core.playback

import com.khouch.core.data.model.Episode
import com.khouch.core.playback.CastSessionModel.IDLE_CANCELED
import com.khouch.core.playback.CastSessionModel.IDLE_ERROR
import com.khouch.core.playback.CastSessionModel.IDLE_FINISHED
import com.khouch.core.playback.CastSessionModel.IDLE_NONE
import com.khouch.core.playback.CastSessionModel.PLAYER_BUFFERING
import com.khouch.core.playback.CastSessionModel.PLAYER_IDLE
import com.khouch.core.playback.CastSessionModel.PLAYER_PAUSED
import com.khouch.core.playback.CastSessionModel.PLAYER_PLAYING
import com.khouch.core.playback.CastSessionModel.reduce
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CastSessionTest {
    private val url = "https://k.example.com/api/transcode/movie/7/index.m3u8?s=ab&t=600"
    private val item = CastItem("movie", 7, "mkv", url = url, anchorMs = 600_000L, durationMs = 7_200_000L, title = "Lucy")
    private val connected = reduce(CastHubState(), CastEvent.SessionStarted("Living Room TV"))
    private val loading = reduce(connected, CastEvent.LoadStarted(item, 600_000L))

    private fun remote(state: Int, pos: Long, content: String? = url, idle: Int = IDLE_NONE, dur: Long = 0L) =
        CastEvent.Remote(state, idle, content, pos, dur)

    // --- connection ---------------------------------------------------------

    @Test fun castStateMapping() {
        assertEquals(CastConn.NO_DEVICES, CastSessionModel.connFromCastState(1))
        assertEquals(CastConn.NOT_CONNECTED, CastSessionModel.connFromCastState(2))
        assertEquals(CastConn.CONNECTING, CastSessionModel.connFromCastState(3))
        assertEquals(CastConn.CONNECTED, CastSessionModel.connFromCastState(4))
        assertEquals(CastConn.UNAVAILABLE, CastSessionModel.connFromCastState(99))
    }

    @Test fun castStateDoesNotEndALiveSession() {
        val s = reduce(connected, CastEvent.Conn(CastConn.NOT_CONNECTED))
        assertTrue(s.connected)
        assertEquals("Living Room TV", s.device)
    }

    @Test fun castStateUpdatesAvailabilityWithoutSession() {
        assertEquals(CastConn.NO_DEVICES, reduce(CastHubState(), CastEvent.Conn(CastConn.NO_DEVICES)).conn)
        assertEquals(CastConn.NOT_CONNECTED, reduce(CastHubState(), CastEvent.Conn(CastConn.NOT_CONNECTED)).conn)
    }

    @Test fun sessionStartIsConnectedAndEmpty() {
        assertTrue(connected.connected)
        assertNull(connected.item)
        assertEquals(CastPhase.IDLE, connected.phase)
        assertFalse(connected.busyWithOurs)
    }

    @Test fun suspendAndResumeKeepTheItem() {
        val playing = reduce(loading, remote(PLAYER_PLAYING, 5_000L))
        val sus = reduce(playing, CastEvent.SessionSuspended)
        assertFalse(sus.connected)
        assertEquals(item, sus.item)
        assertEquals(CastSessionModel.MSG_RECONNECTING, sus.message)
        val res = reduce(sus, CastEvent.SessionResumed(null))
        assertTrue(res.connected)
        assertEquals(item, res.item)
        assertEquals("Living Room TV", res.device)
        assertNull(res.message)
    }

    @Test fun sessionEndRemembersItemAndPosition() {
        val playing = reduce(loading, remote(PLAYER_PLAYING, 60_000L))
        val ended = reduce(playing, CastEvent.SessionEnded(lastAbsMs = 700_000L))
        assertFalse(ended.connected)
        assertNull(ended.item)
        assertEquals(item, ended.lastItem)
        assertEquals(700_000L, ended.lastPositionAbsMs)
        assertEquals("Stopped casting to Living Room TV", ended.message)
    }

    @Test fun sessionEndFallsBackToLastKnownPosition() {
        val playing = reduce(loading, remote(PLAYER_PLAYING, 60_000L))
        val ended = reduce(playing, CastEvent.SessionEnded(lastAbsMs = null))
        assertEquals(660_000L, ended.lastPositionAbsMs)
    }

    @Test fun sessionEndWithoutItemHasNoMessage() {
        val ended = reduce(connected, CastEvent.SessionEnded(null))
        assertNull(ended.message)
        assertNull(ended.lastItem)
    }

    // --- media status -------------------------------------------------------

    @Test fun loadStartsAtResumePoint() {
        assertEquals(CastPhase.LOADING, loading.phase)
        assertEquals(600_000L, loading.positionAbsMs)
        assertTrue(loading.busyWithOurs)
    }

    @Test fun playingPositionIsAbsolute() {
        val s = reduce(loading, remote(PLAYER_PLAYING, 12_000L, dur = 30_000L))
        assertEquals(CastPhase.PLAYING, s.phase)
        assertEquals(612_000L, s.positionAbsMs)
        assertEquals(30_000L, s.remoteDurationMs)
        assertTrue(s.playedSinceLoad)
    }

    @Test fun bufferingBeforeFirstPlayKeepsResumePoint() {
        val s = reduce(loading, remote(PLAYER_BUFFERING, 0L))
        assertEquals(CastPhase.BUFFERING, s.phase)
        assertEquals(600_000L, s.positionAbsMs)
    }

    @Test fun pausedTracksPosition() {
        val s = reduce(reduce(loading, remote(PLAYER_PLAYING, 1_000L)), remote(PLAYER_PAUSED, 9_000L))
        assertEquals(CastPhase.PAUSED, s.phase)
        assertEquals(609_000L, s.positionAbsMs)
    }

    @Test fun staleMediaWhileLoadingIsNotATakeover() {
        var s = loading
        repeat(20) { s = reduce(s, remote(PLAYER_PLAYING, 1_000L, content = "https://other/x.m3u8")) }
        assertEquals(item, s.item)
        assertEquals(0, s.foreignTicks)
        s = reduce(loading, remote(PLAYER_IDLE, 0L, content = null))
        assertEquals(CastPhase.LOADING, s.phase)
    }

    @Test fun foreignMediaReleasesAfterGrace() {
        var s = reduce(loading, remote(PLAYER_PLAYING, 1_000L))
        repeat(CastSessionModel.FOREIGN_TICKS_TO_RELEASE - 1) { s = reduce(s, remote(PLAYER_PLAYING, 1L, content = "https://yt/x")) }
        assertEquals(item, s.item)
        s = reduce(s, remote(PLAYER_PLAYING, 1L, content = "https://yt/x"))
        assertNull(s.item)
        assertEquals(item, s.lastItem)
        assertEquals(CastSessionModel.MSG_TAKEN_OVER, s.message)
    }

    @Test fun foreignTicksResetWhenOursComesBack() {
        var s = reduce(loading, remote(PLAYER_PLAYING, 1_000L))
        repeat(5) { s = reduce(s, remote(PLAYER_PLAYING, 1L, content = "https://yt/x")) }
        s = reduce(s, remote(PLAYER_PLAYING, 2_000L))
        assertEquals(0, s.foreignTicks)
    }

    @Test fun idleErrorIsErrorAndRetriesOnce() {
        val s = reduce(reduce(loading, remote(PLAYER_PLAYING, 1_000L)), remote(PLAYER_IDLE, 0L, idle = IDLE_ERROR))
        assertEquals(CastPhase.ERROR, s.phase)
        assertEquals(CastSessionModel.MSG_PLAYBACK_FAILED, s.message)
        assertTrue(CastSessionModel.shouldRetryLoad(s, alreadyRetried = false))
        assertFalse(CastSessionModel.shouldRetryLoad(s, alreadyRetried = true))
    }

    @Test fun idleErrorWithNoMediaIsError() {
        val s = reduce(reduce(loading, remote(PLAYER_PLAYING, 1_000L)), remote(PLAYER_IDLE, 0L, content = null, idle = IDLE_ERROR))
        assertEquals(CastPhase.ERROR, s.phase)
    }

    @Test fun finishedIsEnded() {
        val s = reduce(reduce(loading, remote(PLAYER_PLAYING, 1_000L)), remote(PLAYER_IDLE, 0L, idle = IDLE_FINISHED))
        assertEquals(CastPhase.ENDED, s.phase)
        assertFalse(s.busyWithOurs)
    }

    @Test fun canceledReleasesItem() {
        val s = reduce(reduce(loading, remote(PLAYER_PLAYING, 1_000L)), remote(PLAYER_IDLE, 0L, idle = IDLE_CANCELED))
        assertNull(s.item)
        assertEquals(item, s.lastItem)
    }

    @Test fun remoteIgnoredWithoutItem() {
        assertEquals(connected, reduce(connected, remote(PLAYER_PLAYING, 5L)))
    }

    @Test fun adoptOnlyWhenEmpty() {
        val other = item.copy(streamId = 8, url = "u2")
        val adopted = reduce(connected, CastEvent.Adopted(other))
        assertEquals(other, adopted.item)
        assertTrue(adopted.playedSinceLoad)
        assertEquals(item, reduce(loading, CastEvent.Adopted(other)).item)
    }

    @Test fun stoppedRemembersPosition() {
        val s = reduce(reduce(loading, remote(PLAYER_PLAYING, 4_000L)), CastEvent.Stopped)
        assertNull(s.item)
        assertEquals(item, s.lastItem)
        assertEquals(604_000L, s.lastPositionAbsMs)
        assertTrue(s.connected)
    }

    @Test fun volumeClamped() {
        val s = reduce(connected, CastEvent.Volume(1.7, true))
        assertEquals(1.0, s.volume, 0.0)
        assertTrue(s.muted)
    }

    // --- progress -----------------------------------------------------------

    @Test fun noProgressBeforeFirstPlay() {
        val s = reduce(loading, remote(PLAYER_BUFFERING, 0L))
        assertFalse(CastSessionModel.shouldPostProgress(s, 600_000L))
    }

    @Test fun progressWhilePlayingOrPaused() {
        val p = reduce(loading, remote(PLAYER_PLAYING, 30_000L))
        assertTrue(CastSessionModel.shouldPostProgress(p, 600_000L))
        val z = reduce(p, remote(PLAYER_PAUSED, 31_000L))
        assertTrue(CastSessionModel.shouldPostProgress(z, 600_000L))
    }

    @Test fun noProgressForLiveOrTinyPositions() {
        val liveItem = item.copy(mode = "live", anchorMs = 0L)
        val live = reduce(reduce(connected, CastEvent.LoadStarted(liveItem, 0L)), remote(PLAYER_PLAYING, 60_000L))
        assertFalse(CastSessionModel.shouldPostProgress(live, 0L))
        val fresh = item.copy(anchorMs = 0L)
        val tiny = reduce(reduce(connected, CastEvent.LoadStarted(fresh, 0L)), remote(PLAYER_PLAYING, 2_000L))
        assertFalse(CastSessionModel.shouldPostProgress(tiny, 0L))
    }

    // --- routing ------------------------------------------------------------

    @Test fun routeCastsWhenConnectedAndAllowed() {
        assertEquals(PlayRoute.CAST, CastRouting.route(connected, castAllowedForTitle = true))
    }

    @Test fun routeLocalWhenNotConnected() {
        assertEquals(PlayRoute.LOCAL, CastRouting.route(CastHubState(conn = CastConn.NOT_CONNECTED), true))
    }

    @Test fun routeLocalWhenConnectedIdleButNotAllowed() {
        assertEquals(PlayRoute.LOCAL, CastRouting.route(connected, castAllowedForTitle = false))
    }

    @Test fun routeStopsReceiverBeforeLocalSecondStream() {
        val playing = reduce(loading, remote(PLAYER_PLAYING, 1_000L))
        assertEquals(PlayRoute.LOCAL_STOP_REMOTE, CastRouting.route(playing, castAllowedForTitle = false))
        // Suspended (reconnecting) but the receiver still holds our stream.
        val sus = reduce(playing, CastEvent.SessionSuspended)
        assertEquals(PlayRoute.LOCAL_STOP_REMOTE, CastRouting.route(sus, castAllowedForTitle = true))
    }

    @Test fun localReasons() {
        assertTrue(CastRouting.localReason("live", null).startsWith("Live TV"))
        assertTrue(CastRouting.localReason("movie", 2017).contains("kids"))
        assertTrue(CastRouting.localReason("movie", null).contains("reached"))
    }

    @Test fun buttonVisibility() {
        val srv = "https://khouch.example.com"
        // Shown before any device is discovered (the button drives discovery).
        assertTrue(CastRouting.buttonVisible(true, null, srv))
        assertFalse(CastRouting.buttonVisible(false, null, srv))
        assertFalse(CastRouting.buttonVisible(true, 2016, srv))
        assertFalse(CastRouting.buttonVisible(true, null, "http://100.101.1.2:3000"))
        assertFalse(CastRouting.buttonVisible(true, null, ""))
    }

    @Test fun startPosition() {
        assertEquals(754_500L, CastRouting.startAbsMs(754.5, fromStart = false))
        assertEquals(0L, CastRouting.startAbsMs(754.5, fromStart = true))
        assertEquals(0L, CastRouting.startAbsMs(3.0, fromStart = false))
        assertEquals(0L, CastRouting.startAbsMs(null, fromStart = false))
        assertEquals(42_000L, CastRouting.startAbsMs(754.5, fromStart = true, explicitAbsMs = 42_000L))
    }

    // --- seek ---------------------------------------------------------------

    @Test fun seekInsideEncodedWindowIsInPlace() {
        assertEquals(CastSeek.InPlace(20_000L), CastSeek.plan(item, 620_000L, remoteDurationMs = 60_000L, currentAbsMs = 610_000L))
    }

    @Test fun seekBehindAnchorOrPastEdgeReanchors() {
        assertEquals(CastSeek.Reanchor(100_000L), CastSeek.plan(item, 100_000L, 60_000L, 610_000L))
        assertEquals(CastSeek.Reanchor(900_000L), CastSeek.plan(item, 900_000L, 60_000L, 610_000L))
    }

    @Test fun seekWithUnknownWindowReanchors() {
        // Ahead of where the receiver is: may not be encoded yet.
        assertEquals(CastSeek.Reanchor(620_000L), CastSeek.plan(item, 620_000L, 0L, 610_000L))
        // Behind the anchor: never in this playlist.
        assertEquals(CastSeek.Reanchor(500_000L), CastSeek.plan(item, 500_000L, 0L, 610_000L))
    }

    @Test fun seekClampedToRuntime() {
        assertEquals(CastSeek.Reanchor(7_200_000L), CastSeek.plan(item, 9_999_999L, 60_000L, 610_000L))
        assertEquals(CastSeek.Reanchor(0L), CastSeek.plan(item, -5L, 60_000L, 610_000L))
    }

    // --- episodes -----------------------------------------------------------

    private fun ep(id: String, num: Int, info: JsonObject? = null) =
        Episode(id = id, episodeNum = JsonPrimitive(num), info = info, container = "mkv")

    @Test fun episodeOrderAcrossSeasons() {
        val eps = mapOf(
            "2" to listOf(ep("21", 1)),
            "1" to listOf(ep("11", 1, JsonObject(mapOf("duration_secs" to JsonPrimitive(1500)))), ep("12", 2, JsonObject(mapOf("duration" to JsonPrimitive("00:42:10"))))),
        )
        val list = EpisodeOrder.flatten(eps)
        assertEquals(listOf(11L, 12L, 21L), list.map { it.id })
        assertEquals("S1E2", EpisodeOrder.label(list[1]))
        assertEquals(1500, list[0].durationSecs)
        assertEquals(2530, list[1].durationSecs)
        assertEquals(21L, EpisodeOrder.next(list, 12L)?.id)
        assertNull(EpisodeOrder.next(list, 21L))
        assertNull(EpisodeOrder.next(list, 999L))
    }
}

class CastAutoNextAndAudioTest {
    private val url = "https://k.example.com/api/transcode/series/31/index.m3u8?s=ab&t=600"
    private val ep = CastItem("series", 31, "mkv", parentId = 9, url = url, anchorMs = 600_000L, durationMs = 2_700_000L)
    private val started = CastSessionModel.reduce(CastHubState(), CastEvent.SessionStarted("TV"))

    private fun ended(item: CastItem, lastPos: Long): CastHubState {
        var s = CastSessionModel.reduce(started, CastEvent.LoadStarted(item, item.anchorMs))
        s = CastSessionModel.reduce(s, CastEvent.Remote(CastSessionModel.PLAYER_PLAYING, 0, item.url, lastPos - item.anchorMs))
        return CastSessionModel.reduce(s, CastEvent.Remote(CastSessionModel.PLAYER_IDLE, CastSessionModel.IDLE_FINISHED, item.url, 0L))
    }

    @Test fun autoNextNearTheEnd() {
        val s = ended(ep, 2_690_000L)
        assertEquals(CastPhase.ENDED, s.phase)
        assertTrue(CastSessionModel.shouldAutoNext(s, alreadyAdvanced = false))
        assertFalse(CastSessionModel.shouldAutoNext(s, alreadyAdvanced = true))
    }

    @Test fun noAutoNextWhenTranscodeStopsEarly() {
        assertFalse(CastSessionModel.shouldAutoNext(ended(ep, 1_000_000L), false))
    }

    @Test fun noAutoNextForMoviesOrUnknownRuntime() {
        assertFalse(CastSessionModel.shouldAutoNext(ended(ep.copy(mode = "movie"), 2_690_000L), false))
        assertFalse(CastSessionModel.shouldAutoNext(ended(ep.copy(durationMs = 0L), 2_690_000L), false))
        assertFalse(CastSessionModel.shouldAutoNext(ended(ep.copy(parentId = 0), 2_690_000L), false))
    }

    @Test fun audioTrackReplacesServerDefault() {
        assertEquals("$url&at=2", CastPlanner.withAudioTrack("$url&at=1", 2))
        assertEquals("$url&at=0", CastPlanner.withAudioTrack("$url&at=1", 0))
        assertEquals("$url&at=3", CastPlanner.withAudioTrack(url, 3))
        assertEquals("$url&q=med&at=1", CastPlanner.withAudioTrack("$url&at=2&q=med", 1))
    }
}

class CastAudioTrackOfTest {
    @Test fun parsesTrack() {
        assertEquals(2, CastPlanner.audioTrackOf("https://h/api/transcode/movie/1/index.m3u8?s=a&t=5&at=2"))
        assertEquals(0, CastPlanner.audioTrackOf("https://h/api/transcode/movie/1/index.m3u8?s=a&t=5"))
        assertEquals(0, CastPlanner.audioTrackOf("https://h/x?s=a&format=1"))
    }
}

class CastReviewFixesTest {
    private val url = "https://k.example.com/api/transcode/movie/7/index.m3u8?s=ab"
    private val mine = CastItem("movie", 7, "mkv", url = url, anchorMs = 0L, profileId = "p1")
    private fun started(s: CastHubState = CastHubState()) = CastSessionModel.reduce(s, CastEvent.SessionStarted("TV"))

    @Test fun epochIncrementsOnlyOnNewSession() {
        val a = started()
        assertEquals(1, a.sessionEpoch)
        val sus = CastSessionModel.reduce(a, CastEvent.SessionSuspended)
        val res = CastSessionModel.reduce(sus, CastEvent.SessionResumed(null))
        assertEquals(1, res.sessionEpoch)
        val ended = CastSessionModel.reduce(res, CastEvent.SessionEnded(null))
        assertEquals(1, ended.sessionEpoch)
        assertEquals(2, started(ended).sessionEpoch)
    }

    @Test fun handOffOnlyForASessionNewerThanThePlayer() {
        val up = started()
        // Player opened while this session was already up ("Play on this phone").
        assertFalse(CastSessionModel.shouldHandOff(up.sessionEpoch, up, castAllowed = true))
        // A session started after the player opened.
        assertTrue(CastSessionModel.shouldHandOff(0, up, castAllowed = true))
        assertFalse(CastSessionModel.shouldHandOff(0, up, castAllowed = false))
        val down = CastSessionModel.reduce(up, CastEvent.SessionEnded(null))
        assertFalse(CastSessionModel.shouldHandOff(0, down, castAllowed = true))
    }

    @Test fun castStateConnectedIsIgnoredUntilSessionCallback() {
        val s = CastSessionModel.reduce(CastHubState(conn = CastConn.NOT_CONNECTED), CastEvent.Conn(CastConn.CONNECTED))
        assertFalse(s.connected)
        assertEquals(CastConn.NOT_CONNECTED, s.conn)
    }

    @Test fun profileChangeReleasesOtherProfilesCast() {
        val loaded = CastSessionModel.reduce(started(), CastEvent.LoadStarted(mine, 0L))
        val same = CastSessionModel.reduce(loaded, CastEvent.ProfileChanged("p1"))
        assertEquals(loaded, same)
        val other = CastSessionModel.reduce(loaded, CastEvent.ProfileChanged("p2"))
        assertNull(other.item)
        assertNull(other.lastItem)
        assertEquals(CastPhase.IDLE, other.phase)
        assertFalse(other.busyWithOurs)
        assertNull(CastSessionModel.reduce(loaded, CastEvent.SignedOut).item)
    }

    @Test fun profileChangeDropsLastItemOfOtherProfile() {
        val loaded = CastSessionModel.reduce(started(), CastEvent.LoadStarted(mine, 0L))
        val ended = CastSessionModel.reduce(loaded, CastEvent.SessionEnded(60_000L))
        assertEquals(mine, ended.lastItem)
        assertNull(CastSessionModel.reduce(ended, CastEvent.ProfileChanged("p2")).lastItem)
    }

    @Test fun controllerOnlyForOwnProfile() {
        val loaded = CastSessionModel.reduce(started(), CastEvent.LoadStarted(mine, 0L))
        assertTrue(CastSessionModel.showsController(loaded, "p1"))
        assertFalse(CastSessionModel.showsController(loaded, "p2"))
        assertFalse(CastSessionModel.showsController(loaded, null))
        val down = CastSessionModel.reduce(loaded, CastEvent.SessionEnded(null))
        assertFalse(CastSessionModel.showsController(down, "p1"))
    }

    @Test fun adoptRule() {
        val p = CastSessionModel.PLAYER_PLAYING
        assertTrue(CastSessionModel.shouldAdopt(p, url, "p1", "p1", emptySet()))
        assertTrue(CastSessionModel.shouldAdopt(CastSessionModel.PLAYER_PAUSED, url, "p1", "p1", emptySet()))
        assertTrue(CastSessionModel.shouldAdopt(CastSessionModel.PLAYER_BUFFERING, url, "p1", "p1", emptySet()))
        assertFalse(CastSessionModel.shouldAdopt(CastSessionModel.PLAYER_IDLE, url, "p1", "p1", emptySet()))
        assertFalse(CastSessionModel.shouldAdopt(p, url, "p2", "p1", emptySet()))
        assertFalse(CastSessionModel.shouldAdopt(p, url, null, "p1", emptySet()))
        assertFalse(CastSessionModel.shouldAdopt(p, url, "p1", null, emptySet()))
        assertFalse(CastSessionModel.shouldAdopt(p, url, "p1", "p1", setOf(url)))
        assertFalse(CastSessionModel.shouldAdopt(p, null, "p1", "p1", emptySet()))
    }

    @Test fun retryRearmsAfterSteadyPlay() {
        assertFalse(CastSessionModel.retryRearmed(0))
        assertFalse(CastSessionModel.retryRearmed(CastSessionModel.RETRY_REARM_TICKS - 1))
        assertTrue(CastSessionModel.retryRearmed(CastSessionModel.RETRY_REARM_TICKS))
    }
}

class CastSecondReviewTest {
    private val url = "https://k.example.com/api/transcode/movie/7/index.m3u8?s=ab&t=600"
    private val item = CastItem("movie", 7, "mkv", url = url, anchorMs = 600_000L, durationMs = 7_200_000L, profileId = "p1")
    private val loading = CastSessionModel.reduce(
        CastSessionModel.reduce(CastHubState(), CastEvent.SessionStarted("TV")), CastEvent.LoadStarted(item, 600_000L),
    )

    @Test fun nullProfileDuringSwitchKeepsTheCast() {
        val s = CastSessionModel.reduce(loading, CastEvent.ProfileChanged(null))
        assertEquals(item, s.item)
        assertEquals(CastPhase.LOADING, s.phase)
        // Re-picking the same profile afterwards keeps it too.
        assertEquals(item, CastSessionModel.reduce(s, CastEvent.ProfileChanged("p1")).item)
    }

    @Test fun signOutReleasesEverything() {
        val ended = CastSessionModel.reduce(loading, CastEvent.SessionEnded(700_000L))
        val out = CastSessionModel.reduce(ended, CastEvent.SignedOut)
        assertNull(out.item)
        assertNull(out.lastItem)
        assertNull(CastSessionModel.reduce(loading, CastEvent.SignedOut).item)
    }

    @Test fun backwardSeekWithUnknownWindowIsInPlace() {
        assertEquals(CastSeek.InPlace(5_000L), CastSeek.plan(item, 605_000L, 0L, currentAbsMs = 640_000L))
        assertEquals(CastSeek.InPlace(40_000L), CastSeek.plan(item, 640_000L, 0L, currentAbsMs = 640_000L))
    }

    @Test fun interruptedWhileLoadingIsIgnored() {
        for (reason in listOf(CastSessionModel.IDLE_INTERRUPTED, CastSessionModel.IDLE_CANCELED)) {
            val s = CastSessionModel.reduce(loading, CastEvent.Remote(CastSessionModel.PLAYER_IDLE, reason, url, 0L))
            assertEquals(item, s.item)
            assertEquals(CastPhase.LOADING, s.phase)
        }
        // Once playing, an interruption does release it.
        val playing = CastSessionModel.reduce(loading, CastEvent.Remote(CastSessionModel.PLAYER_PLAYING, 0, url, 1_000L))
        assertNull(CastSessionModel.reduce(playing, CastEvent.Remote(CastSessionModel.PLAYER_IDLE, CastSessionModel.IDLE_INTERRUPTED, url, 0L)).item)
    }
}

class CastSessionEndTest {
    private val ok = CastSessionModel.CAST_STATUS_SUCCESS

    @Test fun weEndedAlwaysFrees() {
        assertTrue(CastSessionModel.shouldFreeTranscoderOnSessionEnd(true, ok, false))
        assertTrue(CastSessionModel.shouldFreeTranscoderOnSessionEnd(true, 2005, true))
    }

    @Test fun cleanEndFromSdkUiFrees() {
        // Stop casting in the route dialog / notification / receiver closed.
        assertTrue(CastSessionModel.shouldFreeTranscoderOnSessionEnd(false, ok, false))
    }

    @Test fun lostConnectionDoesNotFree() {
        // Phone left Wi-Fi: suspended, then ended with an error.
        assertFalse(CastSessionModel.shouldFreeTranscoderOnSessionEnd(false, 7, true))
        assertFalse(CastSessionModel.shouldFreeTranscoderOnSessionEnd(false, ok, true))
        assertFalse(CastSessionModel.shouldFreeTranscoderOnSessionEnd(false, 15, false))
    }
}
