package com.khouch.phone.playback

import androidx.media3.common.C
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LivePlaybackTest {
    @Test fun retryDelayRampsAndCaps() {
        assertEquals(1_000L, LivePlayback.retryDelayMs(1, 0))
        assertEquals(3_000L, LivePlayback.retryDelayMs(3, 503))
        assertEquals(5_000L, LivePlayback.retryDelayMs(5, 0))
        assertEquals(5_000L, LivePlayback.retryDelayMs(8, 0))
        assertEquals(1_000L, LivePlayback.retryDelayMs(0, 0))
    }

    @Test fun fourXxIsNeverRetriedInLoader() {
        for (s in listOf(400, 401, 403, 410, 429, 458)) {
            assertEquals(C.TIME_UNSET, LivePlayback.retryDelayMs(1, s))
        }
        assertEquals(1_000L, LivePlayback.retryDelayMs(1, 500))
        assertEquals(1_000L, LivePlayback.retryDelayMs(1, 404))
        assertEquals(2_000L, LivePlayback.retryDelayMs(2, 408))
    }

    @Test fun hlsDetection() {
        assertTrue(LivePlayback.isHls("https://x/api/transcode/live/1.m3u8?s=abc"))
        assertTrue(LivePlayback.isHls("http://p/live/u/p/123.M3U8"))
        assertFalse(LivePlayback.isHls("http://p/live/u/p/123.ts"))
        assertFalse(LivePlayback.isHls("http://p/movie/1.mp4?f=x.m3u8"))
    }

    @Test fun offsetsAreOrdered() {
        assertTrue(LivePlayback.MIN_OFFSET_MS < LivePlayback.TARGET_OFFSET_MS)
        assertTrue(LivePlayback.TARGET_OFFSET_MS < LivePlayback.MAX_OFFSET_MS)
        assertEquals(8, LivePlayback.LOAD_RETRIES)
    }
}
