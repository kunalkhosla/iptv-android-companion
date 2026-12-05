package com.khouch.phone.playback

import android.content.Intent
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService

// Foreground (mediaPlayback) host for the media notification. It owns no
// player: the MediaSession lives in PlayerScreen next to the ExoPlayer, and is
// attached here only while background play is enabled (for the whole player-screen lifetime)
// (PlayerScreen starts / stops this service).
@OptIn(UnstableApi::class)
class PlaybackSessionService : MediaSessionService() {

    override fun onCreate() {
        super.onCreate()
        syncSession()
    }

    // Keep exactly the holder's current session attached (it is replaced when
    // the player screen is rebuilt); never let a stale/duplicate add crash us.
    private fun syncSession() {
        val cur = PlaybackSessionHolder.session
        sessions.filter { it !== cur }.forEach { runCatching { removeSession(it) } }
        if (cur != null && sessions.none { it === cur }) runCatching { addSession(cur) }
    }

    // Foreground only while actually playing: a paused session must not hold
    // a foreground service that can't be restarted from the background.
    override fun onUpdateNotification(session: MediaSession, startInForegroundRequired: Boolean) {
        super.onUpdateNotification(session, startInForegroundRequired && session.player.playWhenReady)
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? =
        PlaybackSessionHolder.session

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        syncSession()
        return super.onStartCommand(intent, flags, startId)
    }

    // Swiped away from recents: playback dies with the activity anyway.
    override fun onTaskRemoved(rootIntent: Intent?) {
        pauseAllPlayersAndStopSelf()
    }
}
