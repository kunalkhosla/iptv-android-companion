package com.khouch.core.data.prefs

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.khouch.core.playback.TrailerPlayMode
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.prefsStore by preferencesDataStore(name = "khouch_prefs")
private val SERVER_URL = stringPreferencesKey("server_url")
private val DEVICE_ID = stringPreferencesKey("remote_device_id")
private val DEVICE_NAME = stringPreferencesKey("remote_device_name")
private val REMOTE_RESTORE_PROFILE = stringPreferencesKey("remote_restore_profile")
private val FONT_SCALE_MULT = floatPreferencesKey("display_font_scale_mult")

private val BACKGROUND_PLAY = booleanPreferencesKey("background_play")
private val TRAILER_PLAY_MODE = stringPreferencesKey("trailer_play_mode")
private val SUBTITLE_SIZE_IDX = intPreferencesKey("subtitle_size_idx")
private fun subtitleLangKey(profileId: String) = stringPreferencesKey("subtitle_lang_$profileId")

class UserPrefs(context: Context, private val defaultUrl: String = "") {
    private val store = context.applicationContext.prefsStore

    val serverUrl: Flow<String> = store.data.map { it[SERVER_URL].orEmpty().ifBlank { defaultUrl } }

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

    /** Multiplier applied on top of the system font scale: 0.9 / 1.0 / 1.15. */
    val fontScaleMultiplier: Flow<Float> = store.data.map { it[FONT_SCALE_MULT] ?: 1.0f }

    suspend fun setFontScaleMultiplier(mult: Float) {
        store.edit { it[FONT_SCALE_MULT] = mult }
    }

    /** Phone: keep playing (with a media notification) when the app is backgrounded. Default off. */
    val backgroundPlay: Flow<Boolean> = store.data.map { it[BACKGROUND_PLAY] ?: false }

    suspend fun backgroundPlayOnce(): Boolean = backgroundPlay.first()

    suspend fun setBackgroundPlay(on: Boolean) {
        store.edit { it[BACKGROUND_PLAY] = on }
    }

    /** Phone: when background trailer previews play. Per device, default Wi-Fi only. */
    val trailerPlayMode: Flow<TrailerPlayMode> = store.data.map { TrailerPlayMode.of(it[TRAILER_PLAY_MODE]) }

    suspend fun setTrailerPlayMode(mode: TrailerPlayMode) {
        store.edit { it[TRAILER_PLAY_MODE] = mode.name }
    }

    /** Last subtitle language picked on this profile ("" / null = none yet). */
    suspend fun subtitleLang(profileId: String): String? =
        store.data.first()[subtitleLangKey(profileId)]?.takeIf { it.isNotBlank() }

    suspend fun setSubtitleLang(profileId: String, lang: String) {
        store.edit { it[subtitleLangKey(profileId)] = lang }
    }

    /** Manual subtitle sync per profile + title + language (SubtitleSync.offsetKey); 0 removes it. */
    suspend fun subtitleOffset(profileId: String, key: String): Long? =
        store.data.first()[longPreferencesKey("subtitle_offset_${profileId}_$key")]

    suspend fun setSubtitleOffset(profileId: String, key: String, ms: Long) {
        val k = longPreferencesKey("subtitle_offset_${profileId}_$key")
        store.edit { if (ms == 0L) it.remove(k) else it[k] = ms }
    }

    /** Index into the player's subtitle size steps. */
    suspend fun subtitleSizeIdx(): Int = store.data.first()[SUBTITLE_SIZE_IDX] ?: 1

    suspend fun setSubtitleSizeIdx(idx: Int) {
        store.edit { it[SUBTITLE_SIZE_IDX] = idx }
    }
}
