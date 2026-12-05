package com.khouch.tv.data.prefs

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Decision table for [UserPrefs.resolveAudioMode] — the surround (server
 * E-AC3 transcode) vs stereo (AAC) choice.
 *
 * Regression anchor: a Google TV Streamer advertised E-AC3
 * output (deviceSupportsEac3 = true) so the app requested surround, but it
 * couldn't actually play our E-AC3 HLS transcode and died ~20s in. The fix
 * is the `surroundBroken` per-device verdict — once learned, surround must
 * degrade to stereo even though the device still claims E-AC3 support.
 */
class AudioModeDecisionTest {

    @Test
    fun stereoPref_alwaysStereo() {
        assertEquals("stereo", UserPrefs.resolveAudioMode("stereo", deviceSupportsEac3 = true, surroundBroken = false))
        assertEquals("stereo", UserPrefs.resolveAudioMode("stereo", deviceSupportsEac3 = false, surroundBroken = false))
        assertEquals("stereo", UserPrefs.resolveAudioMode("stereo", deviceSupportsEac3 = true, surroundBroken = true))
    }

    @Test
    fun surroundPref_avrThatSupportsEac3_getsSurround() {
        // The intended win: user opted in, real AVR chain, not yet broken.
        assertEquals("surround", UserPrefs.resolveAudioMode("surround", deviceSupportsEac3 = true, surroundBroken = false))
    }

    @Test
    fun surroundPref_deviceWithoutEac3_degradesToStereo() {
        // A bare Chromecast / TV with no AVR: never send it E-AC3.
        assertEquals("stereo", UserPrefs.resolveAudioMode("surround", deviceSupportsEac3 = false, surroundBroken = false))
    }

    @Test
    fun surroundPref_claimsEac3ButLearnedBroken_degradesToStereo() {
        // THE BUG: device claims E-AC3 but can't actually play the E-AC3 HLS
        // transcode. Once the runtime fallback learns this, we must NOT keep
        // requesting surround — this is what prevents the ~20s crash loop.
        assertEquals("stereo", UserPrefs.resolveAudioMode("surround", deviceSupportsEac3 = true, surroundBroken = true))
    }

    @Test
    fun surroundPref_bothBrokenAndNoEac3_stereo() {
        assertEquals("stereo", UserPrefs.resolveAudioMode("surround", deviceSupportsEac3 = false, surroundBroken = true))
    }

    @Test
    fun unknownPref_treatedAsStereo() {
        assertEquals("stereo", UserPrefs.resolveAudioMode("", deviceSupportsEac3 = true, surroundBroken = false))
        assertEquals("stereo", UserPrefs.resolveAudioMode("5.1", deviceSupportsEac3 = true, surroundBroken = false))
    }
}
