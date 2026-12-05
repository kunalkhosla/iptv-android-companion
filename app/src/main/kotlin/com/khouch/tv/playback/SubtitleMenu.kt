package com.khouch.tv.playback

// One row of the TV Subtitles sub-list.
sealed class SubItem {
    object Off : SubItem()
    data class Server(val entry: SubtitleEntry) : SubItem()
    data class Embedded(val index: Int) : SubItem()
    // Sync row: LEFT/RIGHT shift the server subtitles, OK resets.
    object Sync : SubItem()
    // Speed row: LEFT/RIGHT cycle the frame-rate presets, OK back to Normal.
    object Speed : SubItem()
}

/** Frame-rate mismatch presets: subtitle file times are multiplied by [scale] (see SubtitleTiming). */
data class SubtitleSpeedPreset(val label: String, val scale: Double)

object SubtitleSpeed {
    val PRESETS = listOf(
        SubtitleSpeedPreset("Normal", 1.0),
        SubtitleSpeedPreset("23.976 → 25 fps", 23.976 / 25.0),
        SubtitleSpeedPreset("25 → 23.976 fps", 25.0 / 23.976),
        SubtitleSpeedPreset("24 → 25 fps", 24.0 / 25.0),
        SubtitleSpeedPreset("25 → 24 fps", 25.0 / 24.0),
    )
    const val PPM = 1_000_000L

    /** Persisted form: parts per million (1.0 -> 1_000_000). */
    fun toPpm(scale: Double): Long = Math.round(scale * PPM)

    /** A stored ppm back to a known preset's scale; unknown / missing / bad -> 1.0. */
    fun fromPpm(ppm: Long?): Double = PRESETS[indexOf(ppm?.let { it.toDouble() / PPM } ?: 1.0)].scale

    /** Preset nearest to [scale] (within 0.0005), else Normal. */
    fun indexOf(scale: Double): Int {
        val i = PRESETS.indices.minByOrNull { Math.abs(PRESETS[it].scale - scale) } ?: 0
        return if (Math.abs(PRESETS[i].scale - scale) <= 0.0005) i else 0
    }

    /** Next/previous preset, clamped at both ends (no wrap). */
    fun cycle(scale: Double, direction: Int): Double =
        PRESETS[(indexOf(scale) + direction).coerceIn(0, PRESETS.lastIndex)].scale

    fun isNormal(scale: Double): Boolean = indexOf(scale) == 0

    /** "Speed  ◂ 23.976 → 25 fps (×0.95904) ▸   OK resets". */
    fun rowLabel(scale: Double): String {
        val p = PRESETS[indexOf(scale)]
        return "Speed  ◂ " + p.label + (if (isNormal(scale)) "" else "  (×" + factor(p.scale) + ")") + " ▸" +
            if (isNormal(scale)) "" else "   OK resets"
    }

    fun factor(scale: Double): String = "%.5f".format(java.util.Locale.US, scale)

    /** Short tag for the Options row value; "" for Normal. */
    fun shortLabel(scale: Double): String = if (isNormal(scale)) "" else PRESETS[indexOf(scale)].label
}

object SubtitleMenu {
    /** Debug readout is on for debuggable builds and the sideload `.debug` variant (non-debuggable, so BuildConfig.DEBUG is false). */
    // TODO: remove once subtitle sync is resolved
    fun debugReadoutEnabled(): Boolean = debugReadoutEnabled(com.khouch.tv.BuildConfig.APPLICATION_ID, com.khouch.tv.BuildConfig.DEBUG)

    fun debugReadoutEnabled(applicationId: String, buildDebug: Boolean): Boolean =
        buildDebug || applicationId.endsWith(".debug")

    const val SYNC_STEP_MS = 500L
    // Holding LEFT/RIGHT speeds up by how long the key has been held (not by
    // repeat count: remotes repeat at very different rates), applied at most
    // ~4 times a second. A different cut of the film (extra logos/intro, a
    // trimmed song) is often several minutes off.
    const val SYNC_FAST_MS = 5_000L
    const val SYNC_FASTER_MS = 30_000L
    const val SYNC_FAST_AFTER_MS = 1_500L
    const val SYNC_FASTER_AFTER_MS = 4_000L
    const val SYNC_REPEAT_INTERVAL_MS = 250L
    const val SYNC_MAX_MS = 20 * 60_000L
    // Last cue this far past the runtime: the file is for another version.
    const val CUT_MISMATCH_SLACK_MS = 3 * 60_000L
    // Same text as core SubtitleSync (the phone copy).
    const val CUT_MISMATCH_HINT = "These subtitles may be for a different version of the film: adjust Sync"

    fun langName(e: SubtitleEntry): String = when (e.lang) {
        "en" -> "English"
        "hi" -> "Hindi"
        else -> e.label.ifBlank { e.lang }
    }

    /** Off, then server languages, then embedded tracks, then the Sync + Speed rows (only while a server language is active). */
    fun items(entries: List<SubtitleEntry>, embeddedCount: Int, serverActive: Boolean): List<SubItem> = buildList {
        add(SubItem.Off)
        entries.forEach { add(SubItem.Server(it)) }
        repeat(embeddedCount) { add(SubItem.Embedded(it)) }
        if (serverActive) { add(SubItem.Sync); add(SubItem.Speed) }
    }

    /** Remembered language is auto-applied only when the server already has it cached (no quota use). */
    fun autoApplyLang(entries: List<SubtitleEntry>, remembered: String?): String? =
        remembered?.let { r -> entries.firstOrNull { it.lang == r && it.cached }?.lang }

    /**
     * Index of the embedded track that is actually on, or null when subtitles are effectively off.
     * An explicit pick wins; otherwise the track the player auto-selected counts (so the menu
     * highlights it instead of "Off"). A server subtitle or an explicit Off means no embedded track.
     */
    fun activeEmbedded(ccOff: Boolean, serverSelected: Boolean, pickedIndex: Int, autoIndex: Int): Int? = when {
        serverSelected || ccOff -> null
        pickedIndex >= 0 -> pickedIndex
        autoIndex >= 0 -> autoIndex
        else -> null
    }

    fun nudge(current: Long, delta: Long): Long = (current + delta).coerceIn(-SYNC_MAX_MS, SYNC_MAX_MS)

    /** Step for a LEFT (-1) / RIGHT (+1) event, the key held for [heldMs] (eventTime - downTime). */
    fun syncStep(direction: Int, heldMs: Long): Long {
        val size = when {
            heldMs < SYNC_FAST_AFTER_MS -> SYNC_STEP_MS
            heldMs < SYNC_FASTER_AFTER_MS -> SYNC_FAST_MS
            else -> SYNC_FASTER_MS
        }
        return if (direction < 0) -size else size
    }

    /** A fresh press always applies; key repeats at most every [SYNC_REPEAT_INTERVAL_MS]. */
    fun shouldApplySync(repeatCount: Int, eventTimeMs: Long, lastAppliedMs: Long): Boolean =
        repeatCount == 0 || eventTimeMs - lastAppliedMs >= SYNC_REPEAT_INTERVAL_MS

    /** "1:05.7", "2:40:38.5" for the debug readout (negative keeps its sign). */
    fun hms(ms: Long): String {
        val neg = ms < 0
        val a = Math.abs(ms)
        val tenths = (a % 1000L) / 100L
        val s = a / 1000L
        val body = if (s >= 3600L) "%d:%02d:%02d.%d".format(java.util.Locale.US, s / 3600, (s / 60) % 60, s % 60, tenths)
            else "%d:%02d.%d".format(java.util.Locale.US, s / 60, s % 60, tenths)
        return (if (neg) "-" else "") + body
    }

    /** "1:05", "12:00" for the next/previous-line notes. */
    fun clock(ms: Long): String {
        val s = (ms.coerceAtLeast(0L) + 500L) / 1000L
        return "%d:%02d".format(java.util.Locale.US, s / 60, s % 60)
    }

    /** Sync-sheet note: the line on now, else when the next / previous one is. */
    fun syncNote(active: String?, near: CueNeighbours): List<String> = buildList {
        if (active != null) { add("Now: " + active.replace('\n', ' ')); return@buildList }
        if (near.nextInMs != null) add("Next line in ${clock(near.nextInMs)}: " + near.nextText.orEmpty().replace('\n', ' '))
        if (near.prevAgoMs != null) add("Previous line ${clock(near.prevAgoMs)} ago")
        if (isEmpty()) add("No subtitle lines")
    }

    /** "+1.5 s", "-6:05.5"; "" for 0. Positive = subtitles later. */
    fun offsetLabel(offsetMs: Long): String {
        if (offsetMs == 0L) return ""
        val sign = if (offsetMs < 0) "-" else "+"
        val abs = Math.abs(offsetMs)
        return if (abs < 60_000L) sign + "%.1f s".format(java.util.Locale.US, abs / 1000.0)
        else sign + "%d:%04.1f".format(java.util.Locale.US, abs / 60_000L, (abs % 60_000L) / 1000.0)
    }

    fun syncLabel(offsetMs: Long): String =
        "Sync  ◂ " + offsetLabel(offsetMs).ifEmpty { "0.0 s" } + " ▸" + if (offsetMs != 0L) "   OK resets" else ""

    /** Persisted-offset key: one per title (episode) and language. */
    fun offsetKey(mode: String, streamId: Long, lang: String): String = "$mode:$streamId:$lang"

    /** A hint when the cues clearly don't fit this file's runtime ([durationMs] <= 0 = unknown), sync applied. */
    fun cutMismatchHint(cues: List<SubtitleCue>, durationMs: Long, offsetMs: Long = 0L, scale: Double = 1.0): String? {
        if (durationMs <= 0L || cues.isEmpty()) return null
        val last = SubtitleTiming.toVideoMs(cues.maxOf { it.endMs }, offsetMs, scale)
        return if (last > durationMs + CUT_MISMATCH_SLACK_MS) CUT_MISMATCH_HINT else null
    }
}

// Last VTT fetch, for the Sync-sheet debug readout.
data class SubtitleFetchInfo(val lang: String, val status: String, val atMs: Long)

/** Inputs of the Subtitles-sheet debug readout (pure, so it is testable). */
data class SubtitleDebugInput(
    val selected: String?,
    val loading: Boolean,
    val message: String?,
    val cues: List<SubtitleCue>,
    val offsetMs: Long,
    val scale: Double,
    val exoPosMs: Long,
    val anchorMs: Long,
    val isTranscode: Boolean,
    val overlayHidden: Boolean,
    val fetch: SubtitleFetchInfo?,
    val nowWallMs: Long,
    // Precomputed by the caller (remember(cues)) so the 4 Hz readout doesn't scan every cue; null = compute here.
    val firstCueStartMs: Long? = null,
    val lastCueEndMs: Long? = null,
)

object SubtitleDebug {
    fun lines(d: SubtitleDebugInput): List<String> = buildList {
        val on = d.selected != null && d.cues.isNotEmpty()
        add(
            "lang=" + (d.selected ?: "-") + "  on=" + on + "  loading=" + d.loading +
                (d.message?.let { "  msg=\"$it\"" } ?: "")
        )
        add(
            if (d.cues.isEmpty()) "cues=0"
            else "cues=${d.cues.size}  first=${SubtitleMenu.hms(d.firstCueStartMs ?: d.cues.first().startMs)}  last=${SubtitleMenu.hms(d.lastCueEndMs ?: d.cues.maxOf { it.endMs })}"
        )
        add(
            "offset=" + SubtitleMenu.offsetLabel(d.offsetMs).ifEmpty { "0.0 s" } +
                "  speed=×" + SubtitleSpeed.factor(d.scale) + " (" + SubtitleSpeed.PRESETS[SubtitleSpeed.indexOf(d.scale)].label + ")"
        )
        val clock = PlaybackAnchor.absoluteMs(d.anchorMs, d.exoPosMs)
        val sub = SubtitleTiming.toSubMs(clock, d.offsetMs, d.scale)
        add(
            "clock=movie ${SubtitleMenu.hms(clock)} (exo ${SubtitleMenu.hms(d.exoPosMs)} + anchor ${SubtitleMenu.hms(d.anchorMs)}" +
                (if (d.isTranscode) ", transcode" else ", direct") + ")  -> sub ${SubtitleMenu.hms(sub)}"
        )
        if (d.cues.isNotEmpty()) {
            val act = SubtitleCues.activeIndices(d.cues, sub)
            if (act.isNotEmpty()) {
                val c = d.cues[act.last()]
                add("active #${act.last() + 1} ${SubtitleMenu.hms(c.startMs)}-${SubtitleMenu.hms(c.endMs)}" +
                    if (d.overlayHidden) "  (overlay hidden while this sheet is open)" else "")
            } else {
                val n = SubtitleCues.neighbours(d.cues, clock, d.offsetMs, d.scale)
                add(
                    "in gap: " + (n.nextInMs?.let { "next cue #${(n.nextIndex ?: 0) + 1} in ${SubtitleMenu.hms(it)}" } ?: "no next cue") +
                        (n.prevAgoMs?.let { ", prev ended ${SubtitleMenu.hms(it)} ago" } ?: "")
                )
            }
        }
        add(
            d.fetch?.let { "fetch ${it.lang}: ${it.status}, ${SubtitleMenu.hms(d.nowWallMs - it.atMs).substringBefore('.')} ago" }
                ?: "fetch: none yet"
        )
    }
}

// Server-subtitle UI state and its transitions (pure, so the VM's flow is testable).
data class SubtitleUi(
    val options: List<SubtitleEntry> = emptyList(),
    val selected: String? = null,
    val loading: Boolean = false,
    val message: String? = null,
)

object SubtitleState {
    /** A fresh option list keeps the selection and the cached marks learned this session. */
    fun withOptions(s: SubtitleUi, opts: List<SubtitleEntry>): SubtitleUi {
        val cachedHere = s.options.filter { it.cached }.map { it.lang }.toSet()
        return s.copy(options = opts.map { if (it.lang in cachedHere) it.copy(cached = true) else it })
    }

    /** Re-picking the language that is already showing is a no-op (no refetch). */
    fun isNoop(s: SubtitleUi, lang: String?, hasCues: Boolean): Boolean =
        lang != null && lang == s.selected && hasCues && !s.loading

    fun off(s: SubtitleUi): SubtitleUi = s.copy(selected = null, loading = false, message = null)

    fun loading(s: SubtitleUi): SubtitleUi = s.copy(loading = true, message = null)

    fun loaded(s: SubtitleUi, lang: String, message: String?): SubtitleUi = s.copy(
        selected = lang, loading = false, message = message,
        options = s.options.map { if (it.lang == lang) it.copy(cached = true) else it },
    )

    /** A failed fetch keeps whatever was showing before; NotFound drops that language. */
    fun failed(s: SubtitleUi, lang: String, r: SubtitleResult): SubtitleUi {
        val msg = if (r is SubtitleResult.Ok) SubtitleMessages.NOT_FOUND else SubtitleMessages.forResult(r)
        val remaining = if (r is SubtitleResult.NotFound) s.options.filter { it.lang != lang } else s.options
        return s.copy(loading = false, options = remaining, message = msg)
    }
}
