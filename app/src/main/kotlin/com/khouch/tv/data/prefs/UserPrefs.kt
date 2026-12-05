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
private val DEVICE_ID = stringPreferencesKey("remote_device_id")
private val DEVICE_NAME = stringPreferencesKey("remote_device_name")
private val REMOTE_RESTORE_PROFILE = stringPreferencesKey("remote_restore_profile")
// Per-device audio mode: "surround" → server transcodes to E-AC3 384 k
// so AVR-connected TVs get 5.1/7.1 native; "stereo" → AAC 192 k stereo
// (max compatibility, lower CPU on the server). Defaults to "stereo"
// because some MKVs with exotic source codecs (DTS-HD MA, FLAC) ended
// up silent through the E-AC3 transcode path on certain AVR setups.
// Opt into surround via Settings → Audio once you've confirmed your
// AVR / TV chain accepts E-AC3.
private val AUDIO_MODE = stringPreferencesKey("audio_mode")
private val TRANSCODE_VOD = booleanPreferencesKey("transcode_vod_v1")
// Focused-tile previews (TilePreviewController): on/off, sound, focus dwell.
private val TILE_PREVIEWS = booleanPreferencesKey("tile_previews")
private val PREVIEW_SOUND = booleanPreferencesKey("preview_sound")
private val TILE_PREVIEW_DWELL_MS = androidx.datastore.preferences.core.longPreferencesKey("tile_preview_dwell_ms")
// Per-device subtitle look (playback/SubtitleStyle).
private val SUB_SIZE_IDX = androidx.datastore.preferences.core.intPreferencesKey("sub_size_idx")
private val SUB_BG = stringPreferencesKey("sub_bg")
private val SUB_COLOR = stringPreferencesKey("sub_color")

// Build-variant-dependent default — debug points at 10.0.2.2 (the
// Android emulator's host alias) so a local `node server.js` is one
// keystroke away; release ships the public URL.
val DEFAULT_SERVER_URL: String = com.khouch.tv.BuildConfig.DEFAULT_SERVER_URL

class UserPrefs(context: Context) {
    private val appContext = context.applicationContext
    private val store = appContext.prefsStore

    companion object {
        // Pure decision so the surround/stereo choice is unit-testable
        // without Android AudioCapabilities / DataStore. Surround (the
        // server's E-AC3 transcode) is used ONLY when: the user opted in,
        // the device advertises E-AC3 output, AND this device hasn't
        // already proven it can't actually play our E-AC3 HLS transcode.
        // Any other combination → stereo AAC, which every device decodes.
        fun resolveAudioMode(
            pref: String,
            deviceSupportsEac3: Boolean,
            surroundBroken: Boolean,
        ): String =
            if (pref == "surround" && deviceSupportsEac3 && !surroundBroken) "surround" else "stereo"
    }

    val serverUrl: Flow<String> = store.data.map { it[SERVER_URL].orEmpty().ifBlank { DEFAULT_SERVER_URL } }

    suspend fun serverUrlOnce(): String = serverUrl.first()

    /** Stable id of this install for the phone remote / continue-here. */
    suspend fun deviceId(): String = store.edit {
        if (it[DEVICE_ID] == null) it[DEVICE_ID] = java.util.UUID.randomUUID().toString()
    }[DEVICE_ID]!!

    /** User-chosen name of this device ("" = the system's). */
    val deviceName: Flow<String> = store.data.map { it[DEVICE_NAME].orEmpty() }

    suspend fun setDeviceName(name: String) {
        store.edit { it[DEVICE_NAME] = name.trim().take(40) }
    }

    /** Profile to go back to after a title sent from another profile's phone. */
    suspend fun remoteRestoreProfile(): String? = store.data.first()[REMOTE_RESTORE_PROFILE]

    suspend fun setRemoteRestoreProfile(id: String?) {
        store.edit { if (id == null) it.remove(REMOTE_RESTORE_PROFILE) else it[REMOTE_RESTORE_PROFILE] = id }
    }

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
        return resolveAudioMode(
            pref = "surround",
            deviceSupportsEac3 = caps.supportsEncoding(androidx.media3.common.C.ENCODING_E_AC3),
            surroundBroken = surroundBrokenOnce(),
        )
    }

    suspend fun setAudioMode(mode: String) {
        val v = if (mode == "stereo") "stereo" else "surround"
        store.edit { it[AUDIO_MODE] = v }
        // Explicit opt-in is a fresh attempt: clear the learned "this
        // device can't play E-AC3" verdict so surround gets one more try
        // (e.g. after the user fixes their AVR / HDMI-audio chain).
        if (v == "surround") surroundBrokenThisSession = false
    }

    // Per-device, PER-SESSION verdict: surround (E-AC3 HLS transcode) failed
    // to play here. Deliberately in-memory, not DataStore — the failure mode
    // is an intermittent HDMI/AVR handshake (see PlayerScreen.kt), not a
    // hard incapability, so remembering it PERMANENTLY (surviving app
    // restarts) meant one bad handshake could disable surround forever,
    // requiring the user to manually re-opt in from Settings even after the
    // handshake would have worked fine again. Resets naturally on process
    // restart — worst case, one more bad title before it's re-learned for
    // this sitting; best case, most sessions get a working handshake.
    @Volatile
    private var surroundBrokenThisSession = false
    suspend fun surroundBrokenOnce(): Boolean = surroundBrokenThisSession
    suspend fun setSurroundBroken(v: Boolean) {
        surroundBrokenThisSession = v
    }

    // Set once this device has proven (via a decode-driven transcode
    // fallback — dropped frames or an unsupported codec) that it can't
    // play the panel's native streams. The whole movie library is 10-bit
    // HEVC, so a device that can't decode it would otherwise eat the
    // ~1s direct-then-fallback hitch on EVERY title; once we've learned
    // it, the stream layer starts movies/series straight on the
    // transcoder. Per-device (lives in this device's DataStore), so a
    // capable TV is never affected.
    val tilePreviews: Flow<Boolean> = store.data.map { it[TILE_PREVIEWS] ?: true }
    suspend fun setTilePreviews(v: Boolean) { store.edit { it[TILE_PREVIEWS] = v } }
    // Sound for previews (tiles + the Home hero).
    val previewSound: Flow<Boolean> = store.data.map { it[PREVIEW_SOUND] ?: true }
    suspend fun setPreviewSound(v: Boolean) { store.edit { it[PREVIEW_SOUND] = v } }
    val tilePreviewDwellMs: Flow<Long> = store.data.map { com.khouch.tv.playback.TilePreviewLogic.dwellOrDefault(it[TILE_PREVIEW_DWELL_MS]) }
    suspend fun setTilePreviewDwellMs(v: Long) { store.edit { it[TILE_PREVIEW_DWELL_MS] = com.khouch.tv.playback.TilePreviewLogic.dwellOrDefault(v) } }

    val subtitleStyle: Flow<com.khouch.tv.playback.SubtitleStyle> = store.data.map {
        com.khouch.tv.playback.SubtitleStyle.of(it[SUB_SIZE_IDX], it[SUB_BG], it[SUB_COLOR])
    }
    suspend fun setSubtitleSize(idx: Int) { store.edit { it[SUB_SIZE_IDX] = idx } }
    suspend fun setSubtitleBackground(key: String) { store.edit { it[SUB_BG] = key } }
    suspend fun setSubtitleColor(key: String) { store.edit { it[SUB_COLOR] = key } }

    val transcodeVod: Flow<Boolean> = store.data.map { it[TRANSCODE_VOD] ?: false }
    suspend fun transcodeVodOnce(): Boolean = transcodeVod.first()
    suspend fun setTranscodeVod(v: Boolean) {
        store.edit { it[TRANSCODE_VOD] = v }
    }

    // Last subtitle language chosen, per profile. A hint only (never fetched on its own).
    suspend fun subtitleLang(profileId: String): String? =
        store.data.first()[stringPreferencesKey("sub_lang_$profileId")]

    suspend fun setSubtitleLang(profileId: String, lang: String) {
        store.edit { it[stringPreferencesKey("sub_lang_$profileId")] = lang }
    }

    // Manual subtitle sync per profile + title + language; 0 removes it.
    suspend fun subtitleOffset(profileId: String, key: String): Long? =
        store.data.first()[androidx.datastore.preferences.core.longPreferencesKey("sub_off_${profileId}_$key")]

    // Frame-rate speed factor (ppm, see SubtitleSpeed) per profile + title + language.
    suspend fun subtitleScalePpm(profileId: String, key: String): Long? =
        store.data.first()[androidx.datastore.preferences.core.longPreferencesKey("sub_spd_${profileId}_$key")]

    /** Offset and speed are written together (one edit); 0 / Normal removes each. */
    suspend fun setSubtitleSync(profileId: String, key: String, ms: Long, scalePpm: Long) {
        val k = androidx.datastore.preferences.core.longPreferencesKey("sub_off_${profileId}_$key")
        val ks = androidx.datastore.preferences.core.longPreferencesKey("sub_spd_${profileId}_$key")
        store.edit {
            if (ms == 0L) it.remove(k) else it[k] = ms
            if (scalePpm == com.khouch.tv.playback.SubtitleSpeed.PPM) it.remove(ks) else it[ks] = scalePpm
        }
    }
}
