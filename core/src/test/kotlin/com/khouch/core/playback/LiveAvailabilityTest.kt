package com.khouch.core.playback

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import retrofit2.HttpException
import retrofit2.Response

class LiveAvailabilityTest {
    private val json503 = """{"error":"channel_unavailable","message":"This channel isn't available right now."}"""

    private fun http(code: Int, body: String) =
        HttpException(Response.error<Any>(code, body.toResponseBody("application/json".toMediaType())))

    @Test fun mapsChannelUnavailable503() {
        assertTrue(LiveAvailability.isChannelUnavailable(http(503, json503)))
    }

    @Test fun otherServerErrorsStayTransient() {
        assertFalse(LiveAvailability.isChannelUnavailable(http(503, """{"error":"restarting"}""")))
        assertFalse(LiveAvailability.isChannelUnavailable(http(502, json503)))
        assertFalse(LiveAvailability.isChannelUnavailable(RuntimeException("x")))
        assertTrue(PlaybackErrorPolicy.isTransientApiStatus(503))
    }

    @Test fun messageIsFriendly() {
        assertEquals("This channel isn't available right now.", LiveAvailability.UNAVAILABLE_MESSAGE)
    }

    @Test fun playlistPredicate() {
        assertTrue(LiveAvailability.playlistLooksPlayable("#EXTM3U\n#EXTINF:6.0,\nseg.ts"))
        assertTrue(LiveAvailability.playlistLooksPlayable("#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=1\nv.m3u8"))
        assertFalse(LiveAvailability.playlistLooksPlayable("#EXTM3U\n#EXT-X-VERSION:3\n"))
        assertFalse(LiveAvailability.playlistLooksPlayable(""))
        assertFalse(LiveAvailability.playlistLooksPlayable(null))
        assertFalse(LiveAvailability.playlistLooksPlayable("<html>error</html>"))
    }

    @Test fun precheckDecision() {
        assertFalse(LiveAvailability.precheckAllows(200, ""))
        assertTrue(LiveAvailability.precheckAllows(200, "#EXTM3U\n#EXTINF:6,\na.ts"))
        assertFalse(LiveAvailability.precheckAllows(503, json503))
        assertTrue(LiveAvailability.precheckAllows(503, "busy"))
        assertTrue(LiveAvailability.precheckAllows(458, ""))
        assertTrue(LiveAvailability.precheckAllows(401, ""))
    }

    @Test fun precheckScope() {
        val u = "https://h/api/stream/live/147.m3u8?x=1"
        assertTrue(LiveAvailability.shouldPrecheck(true, false, 0, u))
        assertFalse(LiveAvailability.shouldPrecheck(false, false, 0, u))
        assertFalse(LiveAvailability.shouldPrecheck(true, true, 0, u))
        assertFalse(LiveAvailability.shouldPrecheck(true, false, 1, u))
        assertFalse(LiveAvailability.shouldPrecheck(true, false, 0, "https://h/x.ts"))
    }
}
