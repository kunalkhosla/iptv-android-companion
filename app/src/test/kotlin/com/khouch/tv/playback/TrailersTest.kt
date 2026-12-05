package com.khouch.tv.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

// Mirrors :core's TrailersTest — the TV app carries its own copy of Trailers.
class TrailersTest {
    @Test fun streamUrl() {
        assertEquals("https://k.example/api/trailer/dQw4w9WgXcQ.mp4", Trailers.streamUrl("https://k.example/", "dQw4w9WgXcQ"))
        assertNull(Trailers.streamUrl("", "dQw4w9WgXcQ"))
        assertNull(Trailers.streamUrl("https://k", "../../etc"))
        assertNull(Trailers.streamUrl("https://k", null))
    }

    @Test fun railDetection() {
        assertTrue(Trailers.isTrailerRail("__rail-new-trailers", "x"))
        assertTrue(Trailers.isTrailerRail(null, "New trailers"))
        assertFalse(Trailers.isTrailerRail("__rail-for-you", "New trailers"))
    }

    @Test fun neverASpinnerPastAMinute() {
        assertFalse(Trailers.stalledOut(59_999))
        assertTrue(Trailers.stalledOut(60_000))
        assertTrue(Trailers.loadingMessage(10_000).contains("up to a minute"))
    }

    @Test fun youtubeFallbackOnlyForKnownAdultProfiles() {
        assertTrue(Trailers.youtubeFallbackAllowed(kid = false, profileKnown = true, profileIsKid = false))
        assertFalse(Trailers.youtubeFallbackAllowed(kid = true, profileKnown = true, profileIsKid = false))
        assertFalse(Trailers.youtubeFallbackAllowed(kid = false, profileKnown = true, profileIsKid = true))
        assertFalse(Trailers.youtubeFallbackAllowed(kid = false, profileKnown = false, profileIsKid = false))
    }

    @Test fun fourXxIsNeverRetried() {
        assertFalse(Trailers.shouldRetryHttp(404))
        assertFalse(Trailers.shouldRetryHttp(401))
        assertFalse(Trailers.shouldRetryHttp(400))
        assertTrue(Trailers.shouldRetryHttp(500))
        assertTrue(Trailers.shouldRetryHttp(503))
    }

    @Test fun previewFailuresAreKeyedPerClipVariant() {
        assertEquals("dQw4w9WgXcQ", Trailers.previewFailKey("dQw4w9WgXcQ", sound = false))
        assertEquals("dQw4w9WgXcQ|a", Trailers.previewFailKey("dQw4w9WgXcQ", sound = true))
        assertFalse(Trailers.previewFailKey("k", true) == Trailers.previewFailKey("k", false))
    }
}
