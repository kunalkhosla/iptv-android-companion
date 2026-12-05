package com.khouch.core.remote

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.math.abs

// Phone as remote + continue on another device (iptv-webui lib/remote.js,
// docs/REMOTE.md). Ids are strings on the wire (disk ids overflow Int32).

@Serializable
data class RemotePlaying(
    // Blank when the title is hidden from this profile.
    val mode: String = "",
    val id: String = "",
    val ext: String = "mp4",
    val seriesId: String? = null,
    val title: String = "",
    val positionMs: Long = 0,
    val durationMs: Long = 0,
    val paused: Boolean = false,
    val canNext: Boolean = false,
    val profileId: String? = null,
    // The server hides the title from a kid profile that may not watch it.
    val hidden: Boolean = false,
)

@Serializable
data class RemoteCommand(
    val seq: Long,
    val type: String,
    val mode: String? = null,
    val id: String? = null,
    val ext: String? = null,
    val seriesId: String? = null,
    val profileId: String? = null,
    val startMs: Long? = null,
    val fromStart: Boolean = false,
    val positionMs: Long? = null,
    val deltaMs: Long? = null,
    val message: String? = null,
)

@Serializable data class RemoteSyncResponse(val commands: List<RemoteCommand> = emptyList())

@Serializable
data class RemoteDevice(
    val deviceId: String,
    val name: String,
    val kind: String = "tv",
    val profileId: String? = null,
    val playing: RemotePlaying? = null,
)

@Serializable data class RemoteDevicesResponse(val devices: List<RemoteDevice> = emptyList())

/** What to play on a TV. */
@Serializable
data class RemoteTitle(
    val mode: String,
    val id: String,
    val ext: String = "mp4",
    val seriesId: String? = null,
    val title: String = "",
    val fromStart: Boolean = false,
)

@Serializable
data class RemotePlayRequest(
    val deviceId: String,
    val mode: String,
    val id: String,
    val ext: String,
    val seriesId: String? = null,
    val fromStart: Boolean = false,
    val replace: Boolean = false,
)

@Serializable data class RemoteErrorBody(val error: String = "", val device: String? = null, val title: String? = null, val onTarget: Boolean = false)

@Serializable data class RemoteCommandRequest(val deviceId: String, val type: String, val positionMs: Long? = null, val deltaMs: Long? = null)

@Serializable data class RemoteByeRequest(val deviceId: String)

@Serializable
data class Handoff(
    val deviceId: String,
    val device: String,
    val playing: Boolean = false,
    val mode: String,
    val id: String,
    val ext: String = "mp4",
    val seriesId: String? = null,
    val title: String = "",
    val positionMs: Long = 0,
) {
    val prompt: String get() = "${if (playing) "Watching" else "Just watched"} on $device: ${title.ifBlank { "a title" }}. Continue here?"
    val key: String get() = "$mode:$id"
}

@Serializable data class HandoffResponse(val handoff: Handoff? = null)
@Serializable data class HandoffTakeRequest(val deviceId: String, val fromDeviceId: String, val name: String)
@Serializable data class HandoffTaken(val mode: String, val id: String, val ext: String = "mp4", val seriesId: String? = null, val positionMs: Long = 0)

sealed class RemotePlayResult {
    data class Started(val device: String) : RemotePlayResult()
    /** Something is being watched: ask before replacing it. */
    data class Busy(val message: String) : RemotePlayResult()
    data class Failed(val message: String) : RemotePlayResult()

    companion object {
        fun ofError(code: Int, body: RemoteErrorBody?): RemotePlayResult = when {
            body?.error == "busy" -> Busy(
                when {
                    body.device == null -> "Someone is already watching something."
                    body.title == null -> "${body.device} is already playing something."
                    else -> "${body.device} is playing ${body.title}."
                },
            )
            body?.error == "pin_on_tv" -> Failed("Open your profile on ${body.device ?: "that TV"} with your PIN first, then try again.")
            body?.error == "stop_failed" -> Failed("Couldn't stop ${body.device ?: "the other device"}. Stop it there first.")
            code == 403 -> Failed("This profile can't play that title.")
            code == 404 -> Failed("That TV is no longer available.")
            else -> Failed("Couldn't send it to the TV.")
        }
    }
}

/** The player on screen, as the agent sees it. All calls on the main thread. */
interface RemoteSource {
    /** Null only when nothing is being played (an error screen). */
    fun snapshot(): RemotePlaying?
    /** pause / resume / seek / skip / next */
    fun command(c: RemoteCommand)
    /** Leave the player and release the stream. */
    fun close()
}

/**
 * Check-in loop of one device. It reports what the source plays and long-polls
 * for commands while it has a source, or (TV) while [receiver] and in the
 * foreground. [scope] must be single-threaded (main).
 */
class RemoteAgent(
    private val scope: CoroutineScope,
    private val kind: String,
    private val identity: suspend () -> Pair<String, String>, // deviceId to name
    private val sync: suspend (JsonObject) -> RemoteSyncResponse,
    private val bye: suspend (String) -> Unit,
    private val receiver: Boolean,
    private val now: () -> Long = System::currentTimeMillis,
) {
    /** TV: a stop arrived with nothing on screen yet: drop a title being opened. */
    var onCancel: (() -> Unit)? = null
    /** TV: a play request arrived. */
    var onPlay: ((RemoteCommand) -> Unit)? = null
    /** Show a message (playback stopped from another device). */
    var onMessage: ((String) -> Unit)? = null

    var source: RemoteSource? = null
        private set
    private var foreground = false
    private var after = 0L
    private var poll: Job? = null
    private var report: Job? = null
    private var reported: RemotePlaying? = null
    private var reportedAt = 0L
    private var stopping = false
    private val commands = Mutex()

    fun attach(s: RemoteSource) {
        source = s
        ensure()
    }

    fun detach(s: RemoteSource) {
        if (source !== s) return
        source = null
        // A replacing source (next episode) attaches within the same frame.
        if (!stopping) scope.launch {
            delay(300)
            if (source != null) return@launch
            if (reported != null) send(null)
            if (receiver && !foreground) goodbye() else ensure()
        }
    }

    fun setForeground(value: Boolean) {
        if (foreground == value) return
        foreground = value
        // The TV only receives while on screen. With a player still up it keeps
        // checking in (marked away) so it can be stopped; else it says goodbye.
        if (!value && receiver && source == null) goodbye() else {
            poll?.cancel() // re-poll so the away flag is current
            poll = null
            ensure()
        }
    }

    private fun goodbye() {
        poll?.cancel()
        report?.cancel()
        poll = null
        report = null
        reported = null
        scope.launch { runCatching { bye(identity().first) } }
    }

    private fun wanted(): Boolean = (receiver && foreground) || source != null

    private fun ensure() {
        if (!wanted()) {
            poll?.cancel()
            poll = null
            return
        }
        if (poll?.isActive != true) poll = scope.launch {
            while (isActive && wanted()) {
                val ok = send(source?.snapshot(), wait = true)
                if (!ok) delay(5_000)
            }
        }
        if (report?.isActive != true) report = scope.launch {
            while (isActive && (wanted() || reported != null)) {
                if (!stopping) tick()
                delay(1_000)
            }
        }
    }

    private suspend fun tick() {
        val snap = source?.snapshot()
        val last = reported
        if (snap == null) {
            if (last != null && source != null) send(null)
            return
        }
        val expected = if (last == null || last.paused) last?.positionMs else last.positionMs + (now() - reportedAt)
        val changed = last == null || last.id != snap.id || last.mode != snap.mode || last.paused != snap.paused ||
            last.title != snap.title || abs(snap.positionMs - (expected ?: 0)) > 4_000
        if (changed || now() - reportedAt >= 5_000) send(snap)
    }

    private suspend fun body(playing: RemotePlaying?, wait: Boolean): JsonObject {
        val (id, name) = identity()
        return buildJsonObject {
            put("deviceId", id)
            put("kind", kind)
            put("name", name)
            put("after", after)
            put("away", receiver && !foreground)
            put("wait", wait)
            if (playing == null) put("playing", JsonNull) else put(
                "playing",
                buildJsonObject {
                    put("mode", playing.mode)
                    put("id", playing.id)
                    put("ext", playing.ext)
                    playing.seriesId?.let { put("seriesId", it) }
                    put("title", playing.title)
                    put("positionMs", playing.positionMs)
                    put("durationMs", playing.durationMs)
                    put("paused", playing.paused)
                    put("canNext", playing.canNext)
                },
            )
        }
    }

    private suspend fun send(playing: RemotePlaying?, wait: Boolean = false): Boolean {
        if (!wait) {
            reported = playing
            reportedAt = now()
        }
        val res = try {
            sync(body(playing, wait))
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            // Locked (parental PIN) after the player closed: we can still say goodbye.
            if (playing == null && !wait && (e as? retrofit2.HttpException)?.code() == 401) {
                runCatching { bye(identity().first) }
            }
            return false
        }
        // Handled outside the caller: a stop sends more check-ins of its own,
        // and cancelling the poll must not cut a command short.
        if (res.commands.isNotEmpty()) scope.launch { handle(res.commands) }
        return true
    }

    private suspend fun handle(list: List<RemoteCommand>) = commands.withLock {
        for (c in list) {
            if (c.seq <= after) continue
            after = c.seq
            when (c.type) {
                "play" -> onPlay?.invoke(c)
                "stop" -> stop(c.message)
                else -> source?.command(c)
            }
        }
    }

    // Report the exact spot, release the player, then say we've stopped (the
    // other device only opens its stream after that).
    private suspend fun stop(message: String?) {
        val s = source
        if (s == null) {
            onCancel?.invoke()
            send(null)
            return
        }
        stopping = true
        try {
            s.snapshot()?.let { send(it.copy(paused = true)) }
            s.close()
            var waited = 0
            while (source === s && waited < 3_000) {
                delay(100)
                waited += 100
            }
            delay(500) // the player is released on the frame after it leaves
            send(null)
            message?.let { onMessage?.invoke(it) }
        } finally {
            stopping = false
            ensure()
        }
    }
}
