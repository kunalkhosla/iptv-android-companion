package com.khouch.tv.playback

import kotlinx.serialization.Serializable

// One entry of GET /api/subtitles/{mode}/{id}: a language the server can
// serve as WebVTT (languages with a fresh "none found" marker are hidden).
@Serializable
data class SubtitleEntry(
    val lang: String,
    val label: String = "",
    val url: String = "",
    // True when the server already holds this VTT (fetching costs no quota).
    val cached: Boolean = false,
)

data class SubtitleCue(val startMs: Long, val endMs: Long, val text: String)

// Outcome of fetching one .vtt through the authenticated HTTP client.
sealed class SubtitleResult {
    data class Ok(val cues: List<SubtitleCue>, val chars: Int = 0) : SubtitleResult()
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
    const val UNAUTHORIZED = "Please sign in again"
    const val OFFLINE = "Subtitles need a network connection"
    const val TIMEOUT = "Still fetching, try again in a moment"

    fun busy(retryAfterSecs: Int) = "Subtitles are busy, try again in a minute"

    fun forResult(r: SubtitleResult): String? = when (r) {
        is SubtitleResult.Ok -> null
        SubtitleResult.NotFound -> NOT_FOUND
        is SubtitleResult.Busy -> busy(r.retryAfterSecs)
        SubtitleResult.Unauthorized -> UNAUTHORIZED
        SubtitleResult.Offline -> OFFLINE
        SubtitleResult.Timeout -> TIMEOUT
        is SubtitleResult.Failed -> "Couldn't load subtitles (error ${r.code})"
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

/**
 * Mapping between the picture clock and subtitle-file time.
 *
 * A subtitle at file time `sub` is shown at picture time
 *     video = sub * scale + offset
 * (scale about 0 first, then the offset, like most players). So the overlay
 * looks up the file time
 *     sub = (clock - offset) / scale.
 * offset > 0 shows subtitles later; scale < 1 compresses the file timeline
 * (23.976 -> 25 fps: scale 23.976/25), scale > 1 stretches it.
 */
object SubtitleTiming {
    fun toSubMs(clockMs: Long, offsetMs: Long, scale: Double = 1.0): Long {
        val s = if (scale > 0.0 && scale.isFinite()) scale else 1.0
        return Math.round((clockMs - offsetMs).toDouble() / s)
    }

    fun toVideoMs(subMs: Long, offsetMs: Long, scale: Double = 1.0): Long {
        val s = if (scale > 0.0 && scale.isFinite()) scale else 1.0
        return Math.round(subMs * s) + offsetMs
    }

    /** A file-time duration as picture time. */
    fun durToVideoMs(subDurMs: Long, scale: Double = 1.0): Long =
        Math.round(subDurMs * (if (scale > 0.0 && scale.isFinite()) scale else 1.0))
}

object SubtitleCues {
    // Max cues that may overlap at one instant (dual-line / sign + dialogue).
    private const val MAX_OVERLAP = 16

    /** Index of the last cue with start <= [t] (file time), or -1. */
    fun lastStartedIndex(cues: List<SubtitleCue>, t: Long): Int {
        var lo = 0
        var hi = cues.size - 1
        var idx = -1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (cues[mid].startMs <= t) { idx = mid; lo = mid + 1 } else hi = mid - 1
        }
        return idx
    }

    /** Indices of the cues active at file time [t] (ascending). */
    fun activeIndices(cues: List<SubtitleCue>, t: Long): List<Int> {
        val idx = lastStartedIndex(cues, t)
        if (idx < 0) return emptyList()
        val out = ArrayList<Int>(2)
        var i = idx
        var scanned = 0
        while (i >= 0 && scanned < MAX_OVERLAP) {
            if (t < cues[i].endMs) out.add(0, i)
            i--; scanned++
        }
        return out
    }

    /**
     * Text of the cue(s) active at picture time [timeMs], or null. [cues] must be
     * sorted by start (WebVtt.parse guarantees it). [offsetMs] > 0 shows
     * subtitles later, < 0 earlier; [scale] see [SubtitleTiming].
     */
    fun activeText(cues: List<SubtitleCue>, timeMs: Long, offsetMs: Long = 0L, scale: Double = 1.0): String? {
        if (cues.isEmpty()) return null
        val t = SubtitleTiming.toSubMs(timeMs, offsetMs, scale)
        return activeIndices(cues, t).map { cues[it].text }.takeIf { it.isNotEmpty() }?.joinToString("\n")
    }

    /**
     * Previous / next cue relative to picture time [timeMs] (offset + scale applied
     * like [activeText]); the distances are in picture time. Stateless.
     */
    fun neighbours(cues: List<SubtitleCue>, timeMs: Long, offsetMs: Long = 0L, scale: Double = 1.0): CueNeighbours {
        if (cues.isEmpty()) return CueNeighbours()
        val t = SubtitleTiming.toSubMs(timeMs, offsetMs, scale)
        val idx = lastStartedIndex(cues, t)
        val next = cues.getOrNull(idx + 1)
        // Latest end among cues already started (bounded scan, like activeText).
        var prevEnd: Long? = null
        var i = idx
        var scanned = 0
        while (i >= 0 && scanned < MAX_OVERLAP) {
            val e = cues[i].endMs
            if (e <= t && (prevEnd == null || e > prevEnd)) prevEnd = e
            i--; scanned++
        }
        return CueNeighbours(
            prevAgoMs = prevEnd?.let { SubtitleTiming.durToVideoMs(t - it, scale) },
            nextInMs = next?.let { SubtitleTiming.durToVideoMs(it.startMs - t, scale) },
            nextText = next?.text,
            nextIndex = next?.let { idx + 1 },
        )
    }
}

// Cues around a gap: how long since the last one ended and until the next starts.
data class CueNeighbours(
    val prevAgoMs: Long? = null,
    val nextInMs: Long? = null,
    val nextText: String? = null,
    val nextIndex: Int? = null,
)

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
