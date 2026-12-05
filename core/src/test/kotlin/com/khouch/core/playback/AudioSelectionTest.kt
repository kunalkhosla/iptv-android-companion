package com.khouch.core.playback

import com.khouch.core.data.model.AudioTrack
import com.khouch.core.data.model.StreamUrls
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioSelectionTest {
    private val base = "https://h/api/transcode/movie/1/index.m3u8?s=abc&t=60"

    @Test fun serverPickFromFieldThenUrl() {
        assertEquals(2, AudioSelection.serverPick(2, base))
        assertEquals(3, AudioSelection.serverPick(null, "$base&ap=3"))
        assertEquals(1, AudioSelection.serverPick(null, "$base&ap=3&at=1"))
        assertEquals(0, AudioSelection.serverPick(null, "$base&at=2&at=0"))
        assertNull(AudioSelection.serverPick(null, base))
        // First play of an uncached title: audioTrack 0, nothing on the URL -> unknown.
        assertNull(AudioSelection.serverPick(0, base))
        assertNull(AudioSelection.serverPick(null, null))
    }

    @Test fun currentTrack() {
        // Explicit pick always wins.
        assertEquals(0, AudioSelection.current(explicit = 0, serverPick = 2, onTranscode = true))
        // Transcode: the server's pick; old server (null) -> 0.
        assertEquals(2, AudioSelection.current(null, 2, onTranscode = true))
        assertEquals(0, AudioSelection.current(null, null, onTranscode = true))
        // Direct play decodes the file default, not the server pick.
        assertEquals(1, AudioSelection.current(null, 2, onTranscode = false, fileDefault = 1))
    }

    @Test fun unknownPickFollowsRunningTranscode() {
        // Server restarted the first play on track 2: /api/tracks currentTrack says so.
        assertEquals(2, AudioSelection.current(null, null, onTranscode = true, transcodeCurrent = 2))
        // A known server pick wins over a (possibly stale) currentTrack.
        assertEquals(1, AudioSelection.current(null, 1, onTranscode = true, transcodeCurrent = 2))
        // Picking 0 after that is a real change.
        assertTrue(AudioSelection.isChange(0, AudioSelection.current(null, null, true, transcodeCurrent = 2)))
        assertTrue(AudioSelection.shouldAskCurrent(null, null, onTranscode = true))
        assertFalse(AudioSelection.shouldAskCurrent(null, 2, onTranscode = true))
        assertFalse(AudioSelection.shouldAskCurrent(0, null, onTranscode = true))
        assertFalse(AudioSelection.shouldAskCurrent(null, null, onTranscode = false))
    }

    @Test fun directTrackTrustsOrdinalOnlyWhenGroupsMatch() {
        // 3 audio groups, 3 listed tracks: ExoPlayer's ordinal is the file ordinal.
        assertEquals(2, AudioSelection.directTrack(2, 3, 3, fileDefault = 0))
        // A group dropped as unsupported (2 groups vs 3 tracks): file default.
        assertEquals(1, AudioSelection.directTrack(1, 2, 3, fileDefault = 1))
        assertEquals(0, AudioSelection.directTrack(1, 2, 3, fileDefault = 0))
        // Track list not in yet, or nothing selected: file default.
        assertEquals(0, AudioSelection.directTrack(1, 2, 0, fileDefault = 0))
        assertEquals(1, AudioSelection.directTrack(null, 3, 3, fileDefault = 1))
    }

    @Test fun directPlaySelectedOrdinal() {
        assertEquals(1, AudioSelection.selectedOrdinal(listOf(false, true, false)))
        assertNull(AudioSelection.selectedOrdinal(listOf(false, false)))
        assertNull(AudioSelection.selectedOrdinal(emptyList()))
    }

    @Test fun fileDefault() {
        assertEquals(0, AudioSelection.fileDefault(emptyList()))
        assertEquals(0, AudioSelection.fileDefault(listOf(AudioTrack(index = 0), AudioTrack(index = 1))))
        assertEquals(1, AudioSelection.fileDefault(listOf(AudioTrack(index = 0), AudioTrack(index = 1, default = true))))
    }

    @Test fun explicitPickSuffixIncludesZero() {
        assertEquals("", AudioSelection.suffix(null))
        assertEquals("&at=0", AudioSelection.suffix(0))
        assertEquals("&at=3", AudioSelection.suffix(3))
        // Appended after the server's &ap: the server takes the last &at.
        assertEquals(0, AudioSelection.serverPick(null, "$base&ap=2" + AudioSelection.suffix(0)))
    }

    @Test fun changeAndTranscodeRules() {
        assertTrue(AudioSelection.isChange(0, 2))
        assertFalse(AudioSelection.isChange(2, 2))
        assertTrue(AudioSelection.forcesTranscode(0))
        assertFalse(AudioSelection.forcesTranscode(null))
    }

    @Test fun streamUrlsAudioTrackOptional() {
        val json = Json { ignoreUnknownKeys = true }
        assertEquals(2, json.decodeFromString(StreamUrls.serializer(), """{"transcode":"/x?s=a&ap=2","audioTrack":2}""").audioTrack)
        assertNull(json.decodeFromString(StreamUrls.serializer(), """{"transcode":"/x?s=a"}""").audioTrack)
    }
}
