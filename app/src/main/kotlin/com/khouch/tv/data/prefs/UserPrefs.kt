package com.khouch.tv.data.prefs

import android.content.Context
import androidx.media3.exoplayer.audio.AudioCapabilities
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.prefsStore by preferencesDataStore(name = "khouch_prefs")
private val SERVER_URL = stringPreferencesKey("server_url")
// Per-device audio mode: "surround" → server transcodes to E-AC3 384 k
// so AVR-connected TVs get 5.1/7.1 native; "stereo" → AAC 192 k stereo
// (max compatibility, lower CPU on the server). Defaults to "stereo"
// because some MKVs with exotic source codecs (DTS-HD MA, FLAC) ended
// up silent through the E-AC3 transcode path on certain AVR setups.
// Opt into surround via Settings → Audio once you've confirmed your
// AVR / TV chain accepts E-AC3.
private val AUDIO_MODE = stringPreferencesKey("audio_mode")
private val TRANSCODE_VOD = booleanPreferencesKey("transcode_vod_v1")

// Build-variant-dependent default — debug points at 10.0.2.2 (the
// Android emulator's host alias) so a local `node server.js` is one
// keystroke away; release ships the public URL.
val DEFAULT_SERVER_URL: String = com.khouch.tv.BuildConfig.DEFAULT_SERVER_URL

class UserPrefs(context: Context) {
    private val appContext = context.applicationContext
    private val store = appContext.prefsStore

    val serverUrl: Flow<String> = store.data.map { it[SERVER_URL].orEmpty().ifBlank { DEFAULT_SERVER_URL } }

    suspend fun serverUrlOnce(): String = serverUrl.first()

    suspend fun setServerUrl(url: String) {
        store.edit { it[SERVER_URL] = url.trim() }
    }

    val audioMode: Flow<String> = store.data.map {
        when (val v = it[AUDIO_MODE]) {
            "stereo", "surround" -> v
            else -> "stereo"
        }
    }

    suspend fun audioModeOnce(): String = audioMode.first()

    // Surround (E-AC3 from the transcoder) only produces sound if this
    // device can actually OUTPUT E-AC3 — a Chromecast / TV with no AVR in
    // the chain advertises no E-AC3 encoding, so honoring a stale
    // "surround" pref there yields SILENT transcoded audio (the picture
    // plays, no sound). Gate the pref on real output capability: a device
    // that can't emit E-AC3 transparently falls back to stereo AAC, which
    // every device can decode. AVR owners who opted into surround still
    // get it. This is the audio mode the stream layer must actually use.
    suspend fun effectiveAudioModeOnce(): String {
        if (audioModeOnce() != "surround") return "stereo"
        val caps = AudioCapabilities.getCapabilities(
            appContext,
            androidx.media3.common.AudioAttributes.DEFAULT,
            /* routedDevice = */ null,
        )
        return if (caps.supportsEncoding(androidx.media3.common.C.ENCODING_E_AC3)) "surround" else "stereo"
    }

    suspend fun setAudioMode(mode: String) {
        val v = if (mode == "stereo") "stereo" else "surround"
        store.edit { it[AUDIO_MODE] = v }
    }

    // Set once this device has proven (via a decode-driven transcode
    // fallback — dropped frames or an unsupported codec) that it can't
    // play the panel's native streams. The whole movie library is 10-bit
    // HEVC, so a device that can't decode it would otherwise eat the
    // ~1s direct-then-fallback hitch on EVERY title; once we've learned
    // it, the stream layer starts movies/series straight on the
    // transcoder. Per-device (lives in this device's DataStore), so a
    // capable TV is never affected.
    val transcodeVod: Flow<Boolean> = store.data.map { it[TRANSCODE_VOD] ?: false }
    suspend fun transcodeVodOnce(): Boolean = transcodeVod.first()
    suspend fun setTranscodeVod(v: Boolean) {
        store.edit { it[TRANSCODE_VOD] = v }
    }
}
