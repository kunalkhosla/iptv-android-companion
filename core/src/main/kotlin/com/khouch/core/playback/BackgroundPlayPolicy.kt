package com.khouch.core.playback

// Pure decisions for phone background audio / media notification. Kept free of
// Android types so they can be unit tested.
object BackgroundPlayPolicy {
    /** Activity stopped (home, screen off): pause unless the user opted in to background play. */
    fun pauseOnStop(backgroundEnabled: Boolean): Boolean = !backgroundEnabled

    /**
     * The media notification service is kept up for the whole player-screen
     * lifetime while background play is on (independent of transient
     * Loading / re-anchor states). PiP has its own controls.
     */
    fun serviceWanted(backgroundEnabled: Boolean): Boolean = backgroundEnabled

    /**
     * Headset / media-key / notification play must not resume audio unless
     * the user is actually watching (activity started), PiP is up, or
     * background play is on; never while a Cast session owns playback.
     */
    fun playAllowed(backgroundEnabled: Boolean, inPip: Boolean, activityStarted: Boolean, casting: Boolean): Boolean =
        !casting && (backgroundEnabled || inPip || activityStarted)

    /** Seeking from outside controllers: same gate, and never for live. */
    fun seekAllowed(playAllowed: Boolean, live: Boolean): Boolean = playAllowed && !live

    /** Stop the background session after this long paused behind the notification. */
    const val BACKGROUND_PAUSE_TIMEOUT_MS = 30L * 60_000L

    fun shouldAutoStop(pausedMs: Long): Boolean = pausedMs >= BACKGROUND_PAUSE_TIMEOUT_MS

    /** POST_NOTIFICATIONS is a runtime permission from Android 13 (API 33). */
    fun needsNotificationPermission(sdkInt: Int, granted: Boolean): Boolean =
        sdkInt >= 33 && !granted

    /** Ask for the permission only at the moment the user turns the preference on. */
    fun shouldRequestPermissionOnEnable(enabling: Boolean, sdkInt: Int, granted: Boolean): Boolean =
        enabling && needsNotificationPermission(sdkInt, granted)

    /** Seek step used by the notification / lock-screen buttons. */
    const val SEEK_STEP_MS = 10_000L
}
