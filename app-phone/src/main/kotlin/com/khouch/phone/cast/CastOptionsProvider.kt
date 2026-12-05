package com.khouch.phone.cast

import android.content.Context
import com.google.android.gms.cast.framework.CastOptions
import com.google.android.gms.cast.framework.media.CastMediaOptions
import com.google.android.gms.cast.framework.media.MediaIntentReceiver
import com.google.android.gms.cast.framework.media.NotificationOptions
import com.google.android.gms.cast.framework.OptionsProvider
import com.google.android.gms.cast.framework.SessionProvider

/**
 * Wires the Cast SDK to the Default Media Receiver. Discovered by
 * the framework via the OPTIONS_PROVIDER_CLASS_NAME meta-data in
 * AndroidManifest. Without this, the Cast button never finds any
 * receivers.
 */
class CastOptionsProvider : OptionsProvider {
    override fun getCastOptions(context: Context): CastOptions =
        CastOptions.Builder()
            // Default Media Receiver app: no custom branding, plays
            // standard MP4 / HLS / DASH out of the box. Switching to
            // the Styled Media Receiver would let us put Khouch
            // branding on the cast screen, but it requires console
            // registration + a published web receiver.
            .setReceiverApplicationId("CC1AD845")
            // Notification + lock-screen controls (play/pause, stop casting)
            // while a session is up; tapping it returns to MainActivity.
            .setCastMediaOptions(
                CastMediaOptions.Builder()
                    .setNotificationOptions(
                        NotificationOptions.Builder()
                            .setActions(
                                listOf(
                                    MediaIntentReceiver.ACTION_TOGGLE_PLAYBACK,
                                    MediaIntentReceiver.ACTION_STOP_CASTING,
                                ),
                                intArrayOf(0, 1),
                            )
                            .setTargetActivityClassName(com.khouch.phone.MainActivity::class.java.name)
                            .build(),
                    )
                    .setMediaSessionEnabled(true)
                    .build(),
            )
            .build()

    override fun getAdditionalSessionProviders(context: Context): MutableList<SessionProvider>? = null
}
