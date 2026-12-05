package com.khouch.phone.playback

import android.app.PendingIntent
import android.content.Context
import android.net.Uri
import android.os.Bundle
import androidx.annotation.OptIn
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.CommandButton
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.khouch.core.playback.SingleSlot
import com.khouch.phone.R
import java.util.concurrent.CopyOnWriteArraySet

// Wraps the player handed to the MediaSession so title / artwork can be
// updated in place (the ExoPlayer media item only carries the stream URL, and
// the title often resolves after playback starts). Position, duration and
// seeks all come from the wrapped AbsolutePlayer, i.e. absolute movie time.
@OptIn(UnstableApi::class)
class SessionPlayer(player: Player) : ForwardingPlayer(player) {
    private val listeners = CopyOnWriteArraySet<Player.Listener>()
    private var title: String = ""
    private var artwork: Uri? = null

    override fun addListener(listener: Player.Listener) {
        listeners.add(listener)
        super.addListener(listener)
    }

    override fun removeListener(listener: Player.Listener) {
        listeners.remove(listener)
        super.removeListener(listener)
    }

    private var playAllowed = true
    private var seekAllowed = true

    // Only play/pause and our own +/-10 s buttons are exposed to outside
    // controllers: previous/next and the plain seek commands would map to
    // meaningless single-item actions or duplicate the custom buttons.
    override fun getAvailableCommands(): Player.Commands {
        val b = super.getAvailableCommands().buildUpon()
            .remove(Player.COMMAND_SEEK_TO_PREVIOUS)
            .remove(Player.COMMAND_SEEK_TO_NEXT)
            .remove(Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM)
            .remove(Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM)
            .remove(Player.COMMAND_SEEK_BACK)
            .remove(Player.COMMAND_SEEK_FORWARD)
        if (!seekAllowed) {
            b.remove(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM)
                .remove(Player.COMMAND_SEEK_TO_DEFAULT_POSITION)
                .remove(Player.COMMAND_SEEK_TO_MEDIA_ITEM)
        }
        if (!playAllowed) b.remove(Player.COMMAND_PLAY_PAUSE).remove(Player.COMMAND_PREPARE)
        return b.build()
    }

    override fun isCommandAvailable(command: Int): Boolean = availableCommands.contains(command)

    override fun play() { if (playAllowed) super.play() }
    override fun setPlayWhenReady(playWhenReady: Boolean) {
        if (!playWhenReady || playAllowed) super.setPlayWhenReady(playWhenReady)
    }
    override fun seekBack() { if (seekAllowed) super.seekBack() }
    override fun seekForward() { if (seekAllowed) super.seekForward() }

    /** Main thread only. */
    fun setControls(playAllowed: Boolean, seekAllowed: Boolean) {
        if (playAllowed == this.playAllowed && seekAllowed == this.seekAllowed) return
        this.playAllowed = playAllowed
        this.seekAllowed = seekAllowed
        val c = availableCommands
        listeners.forEach { it.onAvailableCommandsChanged(c) }
    }

    override fun getMediaMetadata(): MediaMetadata {
        val b = super.getMediaMetadata().buildUpon()
        if (title.isNotBlank()) b.setTitle(title)
        artwork?.let { b.setArtworkUri(it) }
        return b.build()
    }

    /** Main thread only. */
    fun setDisplay(title: String, artworkUrl: String?) {
        val art = artworkUrl?.takeIf { it.startsWith("http") }?.let { Uri.parse(it) }
        if (title == this.title && art == this.artwork) return
        this.title = title
        this.artwork = art
        val md = mediaMetadata
        listeners.forEach { it.onMediaMetadataChanged(md) }
    }
}

// The session is owned by PlayerScreen (it lives exactly as long as the
// ExoPlayer instance there); PlaybackSessionService only hosts the media
// notification / foreground state for it. See PlaybackSessionService.
@OptIn(UnstableApi::class)
object PlaybackSessionHolder {
    private val slot = SingleSlot<MediaSession, Player>()
    val session: MediaSession? get() = slot.current

    private val SEEK_BACK = SessionCommand("khouch.seek_back", Bundle.EMPTY)
    private val SEEK_FWD = SessionCommand("khouch.seek_fwd", Bundle.EMPTY)

    private fun layout(): ImmutableList<CommandButton> = ImmutableList.of(
        CommandButton.Builder()
            .setDisplayName("Back 10 seconds")
            .setIconResId(R.drawable.ic_seek_back_10)
            .setSessionCommand(SEEK_BACK)
            .build(),
        CommandButton.Builder()
            .setDisplayName("Forward 10 seconds")
            .setIconResId(R.drawable.ic_seek_fwd_10)
            .setSessionCommand(SEEK_FWD)
            .build(),
    )

    /**
     * One process-wide session. A new player screen (series auto-next composes
     * the next screen before the previous one disposes) re-points the existing
     * session at its player instead of creating a second one with the same id.
     */
    fun attach(context: Context, player: Player): MediaSession = slot.attach(
        player,
        create = { create(context, player) },
        swap = { s, p -> s.player = p },
    )

    /** No-op unless [player] is still the current owner. */
    fun release(player: Player): Boolean =
        slot.release(player) { runCatching { it.release() } }

    fun setSeekButtons(on: Boolean) {
        slot.current?.setCustomLayout(if (on) layout() else ImmutableList.of())
    }

    private fun create(context: Context, player: Player): MediaSession {
        val app = context.applicationContext
        val launch = app.packageManager.getLaunchIntentForPackage(app.packageName)
        val activity = launch?.let {
            PendingIntent.getActivity(app, 0, it, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        }
        return MediaSession.Builder(app, player)
            .setId("khouch-player")
            .setCustomLayout(layout())
            .setCallback(object : MediaSession.Callback {
                override fun onConnect(
                    session: MediaSession,
                    controller: MediaSession.ControllerInfo,
                ): MediaSession.ConnectionResult {
                    val cmds = MediaSession.ConnectionResult.DEFAULT_SESSION_AND_LIBRARY_COMMANDS
                        .buildUpon().add(SEEK_BACK).add(SEEK_FWD).build()
                    return MediaSession.ConnectionResult.AcceptedResultBuilder(session)
                        .setAvailableSessionCommands(cmds)
                        .build()
                }

                override fun onCustomCommand(
                    session: MediaSession,
                    controller: MediaSession.ControllerInfo,
                    customCommand: SessionCommand,
                    args: Bundle,
                ): ListenableFuture<SessionResult> {
                    when (customCommand.customAction) {
                        SEEK_BACK.customAction -> session.player.seekBack()
                        SEEK_FWD.customAction -> session.player.seekForward()
                        else -> return Futures.immediateFuture(SessionResult(SessionResult.RESULT_ERROR_NOT_SUPPORTED))
                    }
                    return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
                }
            })
            .apply { activity?.let { setSessionActivity(it) } }
            .build()
    }
}
