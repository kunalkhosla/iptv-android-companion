package com.khouch.tv.playback

/**
 * Pure rules for Netflix-style focused-tile previews (Home / Movies / Series rails).
 *
 * A poster tile that keeps focus for [dwellMs] expands into a 16:9 card and plays,
 * in order: the title's cached trailer clip (with sound when enabled), else a short
 * preview of the title stream itself (server GET /api/preview, lowest priority on the
 * household's one provider connection), else a slow pan over the backdrop. A title with
 * resume progress ([hasResume]) plays the stream FIRST (the server starts it at the resume
 * point), then the trailer, then the pan. Any focus
 * move collapses it and stops playback at once.
 *
 * The UI feeds [reduce] events; it returns the next [TilePreviewState] plus the
 * [TilePreviewEffect]s to run (start / stop a player, tell the server). No Android
 * types here, so the dwell / debounce / fallback rules are JVM-tested.
 */
object TilePreviewLogic {
    const val DEFAULT_DWELL_MS = 2_500L
    val DWELL_CHOICES_MS = listOf(1_500L, 2_500L, 4_000L)
    /** No first frame this long after a source starts: give up on it (backdrop pan). */
    const val FIRST_FRAME_TIMEOUT_MS = 8_000L
    /** After the server said "busy" (someone is watching), don't ask again for this long. */
    const val STREAM_BUSY_BACKOFF_MS = 60_000L
    /**
     * GET /api/preview answer wait (the server may legitimately take several seconds: min
     * gap, series info, the previous ffmpeg exiting). The call is cancelled on timeout / blur
     * so the server sees the client gone and never spawns ffmpeg.
     */
    const val STREAM_REQUEST_TIMEOUT_MS = 15_000L
    /** One slow pan over the backdrop (-1 -> 1), then it holds still: never an endless animation. */
    const val PAN_DURATION_MS = 16_000
    /** Handoff overlay: tile -> full screen, then held for the real player's first frame (capped), then faded. */
    const val HANDOFF_EXPAND_MS = 300
    const val HANDOFF_HOLD_MAX_MS = 4_000L
    const val HANDOFF_FADE_MS = 200
    private val EXT_RE = Regex("^[a-z0-9]{1,8}$")

    /** Time left of the one pan from [value] (in -1..1): it resumes where a video interrupted it. */
    fun panRemainingMs(value: Float): Int = ((1f - value.coerceIn(-1f, 1f)) / 2f * PAN_DURATION_MS).toInt()
    /** Expanded card: 16:9 at the poster tile's height (poster = 2:3). */
    fun expandedWidthDp(tileWidthDp: Float): Float = tileWidthDp * 1.5f * 16f / 9f

    /** A 409 whose reason means someone is watching / downloading: stop asking for a while. */
    fun backOffOn(code: Int, reason: String?): Boolean =
        code == 409 && reason !in setOf("provider", "play", "preview", "cooldown", "superseded")

    fun dwellOrDefault(ms: Long?): Long = ms?.takeIf { it in DWELL_CHOICES_MS } ?: DEFAULT_DWELL_MS

    /** Tiles that can preview: a real movie / series title (not a collection, "See all", disk or live tile). */
    fun eligibleMode(mode: String?): Boolean = mode == "movie" || mode == "series"

    /**
     * The sources to try, in order; a failed one falls through to the next. [trailerUsable] =
     * a valid trailer key that hasn't failed recently; [streamUsable] = the stream preview
     * isn't backing off (busy / disabled); [resume] = the title has resume progress: the
     * stream (from the resume point) comes before the trailer. The backdrop pan is always
     * last (it needs no network).
     */
    fun plan(trailerUsable: Boolean, streamUsable: Boolean, resume: Boolean = false): List<PreviewSource> = buildList {
        if (resume && streamUsable) add(PreviewSource.STREAM)
        if (trailerUsable) add(PreviewSource.TRAILER)
        if (!resume && streamUsable) add(PreviewSource.STREAM)
        add(PreviewSource.BACKDROP)
    }

    /**
     * Resume progress, as the server resumes it. Movie: a saved position [moviePos] >= 60 s
     * and short of 90 % of [movieDur] (when known). Series: the user state's lastEpisode has
     * the series ([lastEpisodeIds], keys matched as strings and as parsed ints).
     */
    fun hasResume(mode: String, id: Long, moviePos: Double?, movieDur: Double?, lastEpisodeIds: Set<String>): Boolean = when (mode) {
        "movie" -> {
            val p = moviePos ?: 0.0
            val d = movieDur ?: 0.0
            p >= 60.0 && (d <= 0.0 || p < 0.9 * d)
        }
        "series" -> id.toString() in lastEpisodeIds || lastEpisodeIds.any { it.trim().toLongOrNull() == id }
        else -> false
    }

    /**
     * OK on [key] hands the preview over to the real player: only while that tile shows the
     * title stream itself (a frame is up), never a trailer or the pan.
     */
    fun canHandOff(state: TilePreviewState, key: String?): Boolean =
        key != null && state is TilePreviewState.Expanded && state.key == key &&
            state.source == PreviewSource.STREAM && state.playing

    /**
     * The real play a stream preview hands over to: the preview's own episode (series: its
     * series id is the player's parent) at the preview's current spot = its start on the
     * source + how far the clip has played. null = the server answer lacked the ids.
     */
    fun handoffTarget(info: TilePreviewStream, clipPositionMs: Long): TilePreviewPlay? {
        val id = info.streamId ?: return null
        val series = info.mode == "series"
        if (!series && info.mode != "movie") return null
        val parent = if (series) info.seriesId?.takeIf { it in 1..Int.MAX_VALUE.toLong() }?.toInt() ?: return null else 0
        // Movies play as "mp4" like every other movie entry point; an episode needs its container.
        val ext = if (series) info.ext?.takeIf { EXT_RE.matches(it) } ?: return null else "mp4"
        val startMs = (info.startSecs.coerceAtLeast(0)) * 1000L + clipPositionMs.coerceAtLeast(0L)
        return TilePreviewPlay(info.mode, id, ext, parent, startMs)
    }

    fun reduce(state: TilePreviewState, event: TilePreviewEvent): Pair<TilePreviewState, List<TilePreviewEffect>> {
        val stopCurrent = stopEffects(state)
        return when (event) {
            is TilePreviewEvent.Focus -> {
                if (!event.enabled) return TilePreviewState.Idle to stopCurrent
                if (state.key == event.key) state to emptyList()
                // A new focus (fast scrolling): only a timer, no network, no player.
                else TilePreviewState.Dwelling(event.key) to (stopCurrent + TilePreviewEffect.StartDwell(event.key))
            }
            is TilePreviewEvent.Blur ->
                if (state.key == event.key) TilePreviewState.Idle to stopCurrent else state to emptyList()
            TilePreviewEvent.Cancel -> TilePreviewState.Idle to stopCurrent
            // Handed over to the real player: stop the local player (no second audio) but leave
            // the server session to the real play request, which stops it and waits for its
            // ffmpeg to exit before the player opens the provider.
            is TilePreviewEvent.HandOff ->
                if (canHandOff(state, event.key)) TilePreviewState.Idle to listOf(TilePreviewEffect.StopPlayer)
                else state to emptyList()
            is TilePreviewEvent.DwellElapsed -> {
                if (state !is TilePreviewState.Dwelling || state.key != event.key) return state to emptyList()
                val plan = event.plan.ifEmpty { listOf(PreviewSource.BACKDROP) }
                next(TilePreviewState.Expanded(event.key, plan, 0, playing = false, sound = event.sound))
            }
            is TilePreviewEvent.SourceFailed -> {
                if (state !is TilePreviewState.Expanded || state.key != event.key || state.source != event.source) return state to emptyList()
                // The pan is the last resort: it never fails onward.
                if (state.source == PreviewSource.BACKDROP) return state to emptyList()
                val (s, fx) = next(state.copy(index = state.index + 1, playing = false))
                s to (stopCurrent + fx)
            }
            is TilePreviewEvent.FirstFrame -> {
                if (state !is TilePreviewState.Expanded || state.key != event.key || state.source != event.source) state to emptyList()
                else state.copy(playing = true) to emptyList()
            }
            is TilePreviewEvent.Ended -> {
                // Played through once: release the decoder, keep the expanded card on the pan.
                if (state !is TilePreviewState.Expanded || state.key != event.key || state.source != event.source) return state to emptyList()
                val idx = state.plan.indexOf(PreviewSource.BACKDROP).takeIf { it >= 0 } ?: state.plan.size
                state.copy(plan = if (idx < state.plan.size) state.plan else state.plan + PreviewSource.BACKDROP, index = idx, playing = false) to stopCurrent
            }
        }
    }

    // Start the source at state.index (skipping nothing: the plan is already filtered).
    private fun next(s: TilePreviewState.Expanded): Pair<TilePreviewState, List<TilePreviewEffect>> {
        val src = s.plan.getOrNull(s.index) ?: PreviewSource.BACKDROP
        val fixed = if (s.index >= s.plan.size) s.copy(plan = s.plan + PreviewSource.BACKDROP, index = s.plan.size) else s
        return fixed to listOf(TilePreviewEffect.StartSource(s.key, src))
    }

    private fun stopEffects(state: TilePreviewState): List<TilePreviewEffect> = when (state) {
        is TilePreviewState.Dwelling -> listOf(TilePreviewEffect.CancelDwell)
        is TilePreviewState.Expanded -> when (state.source) {
            PreviewSource.BACKDROP -> emptyList()
            PreviewSource.STREAM -> listOf(TilePreviewEffect.StopPlayer, TilePreviewEffect.StopServerStream)
            PreviewSource.TRAILER -> listOf(TilePreviewEffect.StopPlayer)
        }
        TilePreviewState.Idle -> emptyList()
    }
}

/**
 * Which tile has focus and whether the app is started (resumed), so a preview restarts
 * when the app comes back with a tile still focused (no focus event fires then).
 */
class TilePreviewFocus {
    var focusedKey: String? = null
        private set
    var started: Boolean = true
        private set
    // The next focus of this tile is a restore (BACK from a detail / player), not the user.
    private var pendingQuiet: String? = null
    // Every focus is a restore until [releaseHold] (a fallback whose landing tile isn't known).
    private var holdQuiet = false
    // The focused tile got focus from a restore: no preview until focus moves.
    private var quiet = false

    /** Marks the next focus of [key] as a restore. Cleared by any other focus or [clearQuiet]. */
    fun armQuiet(key: String) { pendingQuiet = key }
    /** Marks every focus as a restore until [releaseHold]. */
    fun holdQuiet() { holdQuiet = true }
    fun releaseHold() { holdQuiet = false }
    /** Drops the arm for [key] only (another restore may have armed since). */
    fun clearQuiet(key: String) { if (pendingQuiet == key) pendingQuiet = null }
    /** The focused tile came from a restore (a redirect from it should stay a restore). */
    val focusedQuietly: Boolean get() = quiet && focusedKey != null

    /** Returns whether this focus may start a preview dwell (false for a restore). */
    fun focus(key: String): Boolean {
        quiet = holdQuiet || pendingQuiet == key
        pendingQuiet = null
        focusedKey = key
        return !quiet
    }
    fun blur(key: String) { if (focusedKey == key) { focusedKey = null; quiet = false } }
    /** Returns the key to re-dispatch Focus for (only on a stopped -> started change, never a restored tile). */
    fun setStarted(v: Boolean): String? {
        val was = started
        started = v
        return if (v && !was && !quiet) focusedKey else null
    }
}

enum class PreviewSource { TRAILER, STREAM, BACKDROP }

/** GET /api/preview result: a playable absolute url, or the refusal status (409 busy...). */
sealed interface TilePreviewStart {
    data class Ok(val sid: String, val url: String, val stream: TilePreviewStream? = null) : TilePreviewStart
    data class Refused(val code: Int, val reason: String? = null) : TilePreviewStart
}

/** What a stream preview plays: [streamId] = the movie / episode id, from [startSecs] on the source. */
data class TilePreviewStream(val mode: String, val streamId: Long?, val seriesId: Long?, val ext: String?, val startSecs: Int)

/** A real play handed over from a stream preview (the player route's args). */
data class TilePreviewPlay(val mode: String, val streamId: Long, val ext: String, val parentId: Int, val startMs: Long)

sealed interface TilePreviewState {
    val key: String?
    data object Idle : TilePreviewState { override val key: String? = null }
    data class Dwelling(override val key: String) : TilePreviewState
    /** The card is wide; [plan][index] is the source being tried / shown. */
    /** [sound] = Preview sound as it was at dwell time: picks the trailer clip variant (URL + fail key). */
    data class Expanded(override val key: String, val plan: List<PreviewSource>, val index: Int, val playing: Boolean, val sound: Boolean = true) : TilePreviewState {
        val source: PreviewSource get() = plan.getOrNull(index) ?: PreviewSource.BACKDROP
    }
}

sealed interface TilePreviewEvent {
    data class Focus(val key: String, val enabled: Boolean) : TilePreviewEvent
    data class Blur(val key: String) : TilePreviewEvent
    data object Cancel : TilePreviewEvent
    data class HandOff(val key: String) : TilePreviewEvent
    data class DwellElapsed(val key: String, val plan: List<PreviewSource>, val sound: Boolean = true) : TilePreviewEvent
    data class SourceFailed(val key: String, val source: PreviewSource) : TilePreviewEvent
    data class FirstFrame(val key: String, val source: PreviewSource) : TilePreviewEvent
    data class Ended(val key: String, val source: PreviewSource) : TilePreviewEvent
}

sealed interface TilePreviewEffect {
    data class StartDwell(val key: String) : TilePreviewEffect
    data object CancelDwell : TilePreviewEffect
    data class StartSource(val key: String, val source: PreviewSource) : TilePreviewEffect
    data object StopPlayer : TilePreviewEffect
    data object StopServerStream : TilePreviewEffect
}
