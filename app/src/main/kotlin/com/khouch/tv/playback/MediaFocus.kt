package com.khouch.tv.playback

import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.os.Handler

/** Media audio focus for the player, on API 26+ and on 25 (-PminSdk=25 builds). */
class MediaFocus(
    private val audio: AudioManager,
    private val handler: Handler,
    private val listener: AudioManager.OnAudioFocusChangeListener,
) {
    private val request: AudioFocusRequest? =
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) null
        else AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
                    .build(),
            )
            .setOnAudioFocusChangeListener(listener, handler)
            .build()

    /** AUDIOFOCUS_REQUEST_*; callbacks arrive on [handler] (API 25: the main thread). */
    @Suppress("DEPRECATION")
    fun request(): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && request != null) audio.requestAudioFocus(request)
        else audio.requestAudioFocus(listener, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN)

    @Suppress("DEPRECATION")
    fun abandon() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && request != null) audio.abandonAudioFocusRequest(request)
        else audio.abandonAudioFocus(listener)
    }
}
