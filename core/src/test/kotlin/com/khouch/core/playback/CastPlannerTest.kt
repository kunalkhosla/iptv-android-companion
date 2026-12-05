package com.khouch.core.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CastPlannerTest {
    private val t = "https://k.example.com/api/transcode/movie/12/index.m3u8?s=abcd&t=600"

    @Test fun pickIsHlsWithAnchor() {
        val s = CastPlanner.pick(t, null, 600)!!
        assertEquals(t, s.url)
        assertEquals("application/x-mpegURL", s.contentType)
        assertEquals(600_000L, s.anchorMs)
    }

    @Test fun pickAppendsAudioTrackOnce() {
        assertEquals("$t&at=2", CastPlanner.pick(t, 2, 600)!!.url)
        assertEquals("$t&at=2", CastPlanner.pick("$t&at=2", 2, 600)!!.url)
    }

    @Test fun pickKeepsServerPickAndSendsExplicitZero() {
        val ap = "$t&ap=2"
        assertEquals(ap, CastPlanner.pick(ap, null, 600)!!.url)
        assertEquals("$ap&at=0", CastPlanner.pick(ap, 0, 600)!!.url)
        assertEquals(2, CastPlanner.audioTrackOf(ap))
        assertEquals(0, CastPlanner.audioTrackOf("$ap&at=0"))
    }

    @Test fun reloadKeepsServerPickUnlessExplicit() {
        // Cold first play cast with neither param; after a re-anchor seek the
        // server's new URL carries &ap=2: the reload must not force track 0.
        val cold = t
        val fresh = "https://k.example.com/api/transcode/movie/12/index.m3u8?s=efgh&t=1200&ap=2"
        assertNull(CastPlanner.explicitAudioOf(cold))
        val reloaded = CastPlanner.pick(fresh, CastPlanner.explicitAudioOf(cold), 1200)!!.url
        assertEquals(fresh, reloaded)
        assertEquals(2, CastPlanner.audioTrackOf(reloaded))
        // Server pick on the old URL is not an explicit pick either.
        assertNull(CastPlanner.explicitAudioOf("$t&ap=3"))
        // An explicit pick (0 included) survives the reload.
        assertEquals(0, CastPlanner.explicitAudioOf("$t&ap=2&at=0"))
        assertEquals("$fresh&at=0", CastPlanner.pick(fresh, CastPlanner.explicitAudioOf("$t&ap=2&at=0"), 1200)!!.url)
    }

    @Test fun castUnknownTrackTakesServerCurrent() {
        // Cold first play: no &at/&ap, item says 0, server restarted on 2.
        assertEquals(2, CastPlanner.castTrack(t, 0, 2))
        assertEquals(0, CastPlanner.castTrack(t, 0, null))
        // The URL names the track: keep it.
        assertEquals(1, CastPlanner.castTrack("$t&ap=1", 1, 2))
        assertEquals(0, CastPlanner.castTrack("$t&ap=2&at=0", 0, 2))
        // Reload without an explicit pick on a cold cast: the new URL names
        // nothing either, so the learned track (2) is carried, not reset to 0.
        val reloadUrl = "https://k.example.com/api/transcode/movie/12/index.m3u8?s=x&t=1800"
        assertEquals(2, CastPlanner.castTrack(reloadUrl, CastPlanner.audioTrackOf(reloadUrl), 2))
    }

    @Test fun pickRejectsProxyRelativeAndBlank() {
        assertNull(CastPlanner.pick(null, null, 0))
        assertNull(CastPlanner.pick("  ", null, 0))
        assertNull(CastPlanner.pick("/api/transcode/movie/1/index.m3u8?s=x", null, 0))
        assertNull(CastPlanner.pick("https://k.example.com/api/proxy?u=http%3A%2F%2Fp%2Fmovie%2Fu%2Fp%2F1.mkv&s=x", null, 0))
    }

    @Test fun castAllowedGates() {
        assertTrue(CastPlanner.castAllowed("movie", null, "https://k.example.com"))
        assertFalse(CastPlanner.castAllowed("live", null, "https://k.example.com"))
        assertFalse(CastPlanner.castAllowed("movie", 2016, "https://k.example.com"))
        assertFalse(CastPlanner.castAllowed("movie", null, "http://localhost:3000"))
    }

    @Test fun reachability() {
        assertTrue(CastPlanner.receiverCanReach("https://khouch.example.com"))
        assertTrue(CastPlanner.receiverCanReach("http://192.168.1.50:3000/"))
        assertFalse(CastPlanner.receiverCanReach("http://10.0.2.2:3000"))
        assertFalse(CastPlanner.receiverCanReach("http://127.0.0.1:3000"))
        assertFalse(CastPlanner.receiverCanReach("http://100.101.2.3:3000"))
        assertTrue(CastPlanner.receiverCanReach("http://100.63.2.3:3000"))
        assertFalse(CastPlanner.receiverCanReach("https://nas.tail1234.ts.net"))
        assertFalse(CastPlanner.receiverCanReach("http://nas:3000"))
        assertFalse(CastPlanner.receiverCanReach(""))
        assertFalse(CastPlanner.receiverCanReach("http://nas.local:3000"))
        assertFalse(CastPlanner.receiverCanReach("http://169.254.1.2"))
        assertFalse(CastPlanner.receiverCanReach("http://0.0.0.0:3000"))
        assertFalse(CastPlanner.receiverCanReach("http://[::1]:3000"))
        assertFalse(CastPlanner.receiverCanReach("http://[fe80::1]:3000"))
        assertTrue(CastPlanner.receiverCanReach("http://[fd00::5]:3000"))
    }

    @Test fun positionMath() {
        assertEquals(615_000L, CastPlanner.absFromRemote(600_000L, 15_000L))
        assertEquals(600_000L, CastPlanner.absFromRemote(600_000L, -5L))
        assertEquals(42_000L, CastPlanner.resumeAfterCast(42_000L, 10_000L))
        assertEquals(10_000L, CastPlanner.resumeAfterCast(null, 10_000L))
        assertEquals(10_000L, CastPlanner.resumeAfterCast(0L, 10_000L))
        assertTrue(CastPlanner.shouldPostRemoteProgress(true, 0L))
        assertFalse(CastPlanner.shouldPostRemoteProgress(false, 5L))
    }
}
