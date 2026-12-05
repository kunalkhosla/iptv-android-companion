package com.khouch.core.playback

import kotlinx.serialization.Serializable

// One entry of GET /api/subtitles/{mode}/{id}: a language the server can
// serve as WebVTT (languages with a fresh "none found" marker are hidden).
@Serializable
data class SubtitleEntry(
    val lang: String,
    val label: String = "",
    val url: String = "",
)

data class SubtitleCue(val startMs: Long, val endMs: Long, val text: String)

// Outcome of fetching one .vtt through the authenticated HTTP client.
sealed class SubtitleResult {
    data class Ok(val cues: List<SubtitleCue>) : SubtitleResult()
    object NotFound : SubtitleResult()
    data class Busy(val retryAfterSecs: Int) : SubtitleResult()
    object Unauthorized : SubtitleResult()
    object Offline : SubtitleResult()
    // Read timeout: the server is still fetching (cold OpenSubtitles queue).
    object Timeout : SubtitleResult()
    data class Failed(val code: Int) : SubtitleResult()
}

object SubtitleMessages {
    const val NOT_FOUND = "No subtitles found"
    const val UNAUTHORIZED = "Session expired, sign in again"
    const val OFFLINE = "Subtitles need a network connection"
    const val TIMEOUT = "Still fetching, try again in a moment"

    fun busy(retryAfterSecs: Int) = "Subtitle server is busy, try again in ${retryAfterSecs.coerceAtLeast(1)} s"

    fun forResult(r: SubtitleResult): String? = when (r) {
        is SubtitleResult.Ok -> null
        SubtitleResult.NotFound -> NOT_FOUND
        is SubtitleResult.Busy -> busy(r.retryAfterSecs)
        SubtitleResult.Unauthorized -> UNAUTHORIZED
        SubtitleResult.Offline -> OFFLINE
        SubtitleResult.Timeout -> TIMEOUT
        is SubtitleResult.Failed -> "Couldn't load subtitles. " + com.khouch.core.util.friendlyError(r.code)
    }
}

object SubtitleHttp {
    const val DEFAULT_RETRY_SECS = 10

    // Maps a non-2xx HTTP status (+ Retry-After header) to a result.
    fun classify(code: Int, retryAfter: String?): SubtitleResult = when (code) {
        404 -> SubtitleResult.NotFound
        503 -> SubtitleResult.Busy(retryAfter?.trim()?.toIntOrNull()?.coerceIn(1, 120) ?: DEFAULT_RETRY_SECS)
        401 -> SubtitleResult.Unauthorized
        else -> SubtitleResult.Failed(code)
    }
}

object SubtitleCues {
    // Max cues that may overlap at one instant (dual-line / sign + dialogue).
    private const val MAX_OVERLAP = 16

    /**
     * Text of the cue(s) active at [timeMs], or null. [cues] must be sorted by
     * start (WebVtt.parse guarantees it). [offsetMs] > 0 shows subtitles later
     * (use when they run ahead of the audio), < 0 earlier.
     */
    fun activeText(cues: List<SubtitleCue>, timeMs: Long, offsetMs: Long = 0L): String? {
        if (cues.isEmpty()) return null
        val t = timeMs - offsetMs
        // Last cue with start <= t.
        var lo = 0
        var hi = cues.size - 1
        var idx = -1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (cues[mid].startMs <= t) { idx = mid; lo = mid + 1 } else hi = mid - 1
        }
        if (idx < 0) return null
        val active = ArrayList<String>(2)
        var i = idx
        var scanned = 0
        while (i >= 0 && scanned < MAX_OVERLAP) {
            val c = cues[i]
            if (t < c.endMs) active.add(0, c.text)
            i--; scanned++
        }
        return active.takeIf { it.isNotEmpty() }?.joinToString("\n")
    }
}

object WebVtt {
    private val TIME = Regex("""(?:(\d+):)?(\d{1,2}):(\d{2})[.,](\d{1,3})""")
    // Only things that look like tags; a literal "<" in dialogue survives.
    private val TAG = Regex("""</?[a-zA-Z][^>]*>""")
    private val NUM_ENTITY = Regex("""&#(x[0-9a-fA-F]+|\d+);""")
    private val ASS = Regex("""\{\\[^}]*\}""")

    /** "[hh:]mm:ss.mmm" -> ms, or null if malformed. */
    fun parseTimestamp(s: String): Long? {
        val m = TIME.matchEntire(s.trim()) ?: return null
        val h = m.groupValues[1].ifEmpty { "0" }.toLong()
        val min = m.groupValues[2].toLong()
        val sec = m.groupValues[3].toLong()
        val ms = m.groupValues[4].padEnd(3, '0').toLong()
        return ((h * 60 + min) * 60 + sec) * 1000 + ms
    }

    fun parse(input: String): List<SubtitleCue> {
        val lines = input.removePrefix("﻿").replace("\r\n", "\n").replace('\r', '\n').split('\n')
        val out = ArrayList<SubtitleCue>()
        var i = 0
        while (i < lines.size) {
            val line = lines[i]
            val arrow = line.indexOf("-->")
            if (arrow < 0) { i++; continue }
            val start = parseTimestamp(line.substring(0, arrow))
            // End timestamp is followed by optional cue settings (ignored).
            val endTok = line.substring(arrow + 3).trim().substringBefore(' ').substringBefore('\t')
            val end = parseTimestamp(endTok)
            i++
            val text = StringBuilder()
            while (i < lines.size && lines[i].isNotBlank()) {
                // A new timing line without a blank separator ends this cue.
                if (lines[i].contains("-->")) break
                if (text.isNotEmpty()) text.append('\n')
                text.append(lines[i])
                i++
            }
            if (start == null || end == null || end <= start) continue
            val clean = clean(text.toString())
            if (clean.isNotEmpty()) out.add(SubtitleCue(start, end, clean))
        }
        out.sortBy { it.startMs }
        return out
    }

    private fun clean(raw: String): String = raw
        .replace(TAG, "")
        .replace(ASS, "")
        .replace("&nbsp;", " ")
        .replace("&lrm;", "")
        .replace("&rlm;", "")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .replace("&apos;", "'")
        .replace(NUM_ENTITY) { m ->
            val g = m.groupValues[1]
            val cp = if (g.startsWith("x")) g.drop(1).toIntOrNull(16) else g.toIntOrNull()
            if (cp != null && cp in 1..0x10FFFF) String(Character.toChars(cp)) else m.value
        }
        .replace("&amp;", "&")
        .lines().map { it.trim() }.filter { it.isNotEmpty() }
        .joinToString("\n")
}

// Manual subtitle sync (phone + TV): a different cut of the film (extra logos,
// a trimmed song) can put a downloaded file minutes off, so the range is wide.
object SubtitleSync {
    const val STEP_MS = 500L
    const val BIG_STEP_MS = 5_000L
    const val MAX_MS = 20 * 60_000L
    // Last cue this far past the runtime: the file is for another version.
    const val CUT_MISMATCH_SLACK_MS = 3 * 60_000L
    // Same text as the TV copy (SubtitleMenu.CUT_MISMATCH_HINT).
    const val CUT_MISMATCH_HINT = "These subtitles may be for a different version of the film: adjust Sync"

    fun nudge(current: Long, delta: Long): Long = (current + delta).coerceIn(-MAX_MS, MAX_MS)

    /** Persisted-offset key: one per title (episode) and language. */
    fun offsetKey(mode: String, streamId: Long, lang: String): String = "$mode:$streamId:$lang"

    /** A hint when the cues clearly don't fit this file's runtime ([durationMs] <= 0 = unknown). */
    fun cutMismatchHint(cues: List<SubtitleCue>, durationMs: Long): String? {
        if (durationMs <= 0L || cues.isEmpty()) return null
        return if (cues.maxOf { it.endMs } > durationMs + CUT_MISMATCH_SLACK_MS) CUT_MISMATCH_HINT else null
    }

    /** "+1.5 s", "-6:05.5"; "0.0 s" for 0. Positive = subtitles later. */
    fun label(ms: Long): String {
        val tenths = Math.round(ms / 100.0)
        if (tenths == 0L) return "0.0 s"
        val sign = if (tenths > 0) "+" else "-"
        val abs = kotlin.math.abs(tenths)
        return if (abs < 600) "$sign${abs / 10}.${abs % 10} s"
        else "$sign${abs / 600}:%02d.%d".format(java.util.Locale.US, (abs % 600) / 10, abs % 10)
    }
}
