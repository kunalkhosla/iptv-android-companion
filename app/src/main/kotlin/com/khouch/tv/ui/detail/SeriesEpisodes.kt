package com.khouch.tv.ui.detail

import com.khouch.tv.data.model.Episode
import com.khouch.tv.data.model.ProgressEntry
import com.khouch.tv.ui.common.formatPlaybackPos
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

// Pure episode/season logic for the series detail screens. No Android or
// Compose types, so all of it is unit-testable (SeriesEpisodesTest).

/** Progress at or past this fraction counts as watched. */
const val WATCHED_FRACTION = 0.9

/** A saved position below this many seconds is "just opened it", not a resume point. */
const val RESUME_MIN_SECONDS = 5.0

/** One playable episode with its season, in series order. */
data class SeriesEp(val season: Int, val num: Int, val episode: Episode) {
    val id: String get() = episode.id
}

fun episodeNumber(ep: Episode): Int? =
    (ep.episodeNum as? JsonPrimitive)?.contentOrNull?.trim()?.toIntOrNull()

/** Season keys in display order: 1, 2, 3 … with 0 (specials) last. */
fun orderedSeasons(keys: Collection<String>): List<Int> =
    keys.mapNotNull { it.trim().toIntOrNull() }.distinct()
        .sortedWith(compareBy<Int>({ it == 0 }, { it }))

/**
 * Every episode in viewing order: seasons per [orderedSeasons], episodes by
 * number (panel order breaks ties / missing numbers). Non-numeric ids are
 * dropped — the player can't open them.
 */
fun orderedEpisodes(episodes: Map<String, List<Episode>>): List<SeriesEp> =
    orderedSeasons(episodes.keys).flatMap { s ->
        val list = episodes[s.toString()] ?: episodes.entries.firstOrNull { it.key.trim().toIntOrNull() == s }?.value.orEmpty()
        list.withIndex()
            .filter { it.value.id.trim().toLongOrNull() != null }
            .sortedWith(compareBy({ episodeNumber(it.value) ?: Int.MAX_VALUE }, { it.index }))
            .map { (i, e) -> SeriesEp(s, episodeNumber(e) ?: (i + 1), e) }
    }

/** Fraction played, using [fallbackDurationSecs] when the server stored no duration. */
fun progressFraction(p: ProgressEntry?, fallbackDurationSecs: Double? = null): Float? {
    if (p == null || p.p <= RESUME_MIN_SECONDS) return null
    val d = p.d.takeIf { it > 0 } ?: fallbackDurationSecs?.takeIf { it > 0 } ?: return null
    return (p.p / d).coerceIn(0.0, 1.0).toFloat()
}

/** Watched = 90%+ of the episode played. (The server keeps no per-episode done flag.) */
fun episodeDone(progress: ProgressEntry?, fallbackDurationSecs: Double? = null): Boolean =
    (progressFraction(progress, fallbackDurationSecs) ?: 0f) >= WATCHED_FRACTION

/** A saved position worth resuming from — independent of whether the duration is known. */
fun hasResumePoint(progress: ProgressEntry?, fallbackDurationSecs: Double? = null): Boolean =
    progress != null && progress.p > RESUME_MIN_SECONDS && !episodeDone(progress, fallbackDurationSecs)

/** What the primary button plays. */
data class NextUp(
    val ep: SeriesEp,
    /** Saved position to resume from; null = play from the start. */
    val resumeSeconds: Double?,
    /** Seconds left when the duration is known (resume only). */
    val remainingSeconds: Double?,
)

/**
 * The episode the primary button should play, from the last-played episode:
 *  - saved (unfinished) position → resume it;
 *  - 90%+ played → the next one (after the last episode: back to the first);
 *  - no position → play it from the start (for panel series the server has
 *    already advanced its continue pointer after a finish; a missing position
 *    is never read as "finished" — the server also drops positions < 30 s);
 *  - never played → the first episode.
 * Null only when there is nothing playable.
 */
fun nextUp(
    episodes: List<SeriesEp>,
    lastEpisodeId: String?,
    progressOf: (String) -> ProgressEntry?,
    durationOf: (SeriesEp) -> Double? = { null },
): NextUp? {
    if (episodes.isEmpty()) return null
    val lastNum = lastEpisodeId?.trim()?.toLongOrNull()
    val at = if (lastEpisodeId == null) -1 else episodes.indexOfFirst { e ->
        e.id == lastEpisodeId || (lastNum != null && e.id.trim().toLongOrNull() == lastNum)
    }
    if (at < 0) return NextUp(episodes.first(), null, null)
    val last = episodes[at]
    val prog = progressOf(last.id)
    val dur = durationOf(last)
    val following = NextUp(episodes.getOrNull(at + 1) ?: episodes.first(), null, null)
    if (episodeDone(prog, dur)) return following
    if (prog != null && prog.p > RESUME_MIN_SECONDS) {
        val d = prog.d.takeIf { it > 0 } ?: dur?.takeIf { it > 0 }
        return NextUp(last, prog.p, d?.let { (it - prog.p).coerceAtLeast(0.0) })
    }
    return NextUp(last, null, null)
}

/**
 * Disk groups have no continue pointer. The last-played episode is the newest
 * entry of `recents.disk` that belongs to this group (the player pushes the
 * episode id there on every play); without one, the most recently saved
 * position. Null = no history.
 */
fun diskLastPlayed(episodes: List<SeriesEp>, recentIds: List<Long>, progressOf: (String) -> ProgressEntry?): String? {
    val ids = episodes.mapNotNull { it.id.trim().toLongOrNull() }.toSet()
    recentIds.firstOrNull { it in ids }?.let { return it.toString() }
    return episodes.mapNotNull { e -> progressOf(e.id)?.takeIf { it.p > RESUME_MIN_SECONDS }?.let { e.id to it.t } }
        .maxByOrNull { it.second }?.first
}

/** `S2 E5`, or `Specials E1` for season 0. */
fun episodeCode(ep: SeriesEp): String = if (ep.season == 0) "Specials E${ep.num}" else "S${ep.season} E${ep.num}"

/** `Resume S2 E5 · 23:10 left` / `Resume S2 E5 at 12:04` / `Play S2 E6`. */
fun nextUpLabel(n: NextUp): String {
    val se = episodeCode(n.ep)
    val resume = n.resumeSeconds ?: return "Play $se"
    val left = n.remainingSeconds
    return if (left != null && left > 0) "Resume $se · ${formatPlaybackPos(left)} left"
    else "Resume $se at ${formatPlaybackPos(resume)}"
}

data class SeasonProgress(val watched: Int, val total: Int) {
    val fraction: Float get() = if (total == 0) 0f else watched.toFloat() / total
}

fun seasonProgress(episodes: List<Episode>, isWatched: (Episode) -> Boolean): SeasonProgress =
    SeasonProgress(episodes.count(isWatched), episodes.size)

fun seasonLabel(season: Int): String = if (season == 0) "Specials" else "Season $season"

private val EP_CODE = Regex("""\b(?:[Ss]\d{1,3}\s*[Ee]\s*\d{1,4}|\d{1,2}[Xx]\d{1,3})\b""")
private val SEP = Regex("""^[\s\-–—:|.·_]+""")

/**
 * Panel titles look like `Breaking Bad - S02E05 - Breakage` (sometimes with a
 * language prefix, or `2x05`). Everything up to and including the episode code
 * is dropped; a title with no code is kept as is (a series-name prefix is
 * only stripped when the code follows it). Falls back to `Episode N`.
 */
fun cleanEpisodeTitle(raw: String?, num: Int?): String {
    var t = raw?.trim().orEmpty()
    val code = EP_CODE.find(t)
    if (code != null && code.range.first <= 80) t = t.substring(code.range.last + 1).replace(SEP, "")
    return t.trim().ifEmpty { if (num != null) "Episode $num" else "Untitled" }
}

private fun JsonElement?.field(vararg names: String): String? {
    val o = this as? JsonObject ?: return null
    for (n in names) {
        val v = (o[n] as? JsonPrimitive)?.contentOrNull?.trim()
        if (!v.isNullOrEmpty() && v != "0" && v != "null") return v
    }
    return null
}

/** Runtime in seconds from the panel's episode info (`duration_secs` or `HH:MM:SS`). */
fun episodeDurationSecs(info: JsonElement?): Double? {
    info.field("duration_secs")?.toDoubleOrNull()?.takeIf { it > 0 }?.let { return it }
    val hms = info.field("duration") ?: return null
    val parts = hms.split(":").map { it.trim().toIntOrNull() ?: return null }
    val secs = parts.fold(0L) { acc, x -> acc * 60 + x }
    return secs.takeIf { it > 0 }?.toDouble()
}

fun episodeAirDate(info: JsonElement?): String? =
    info.field("air_date", "releasedate", "releaseDate", "release_date")?.take(10)

fun episodePlot(info: JsonElement?): String? = info.field("plot", "overview", "description")

/** `47m · 2008-01-20`, empty when neither is known. */
fun episodeMeta(info: JsonElement?): String = listOfNotNull(
    episodeDurationSecs(info)?.let { "${(it / 60).toInt().coerceAtLeast(1)}m" },
    episodeAirDate(info),
).joinToString(" · ")

/** First non-empty string among [names] in the panel's series `info` (arrays → first element). */
fun seriesInfoText(info: JsonElement?, vararg names: String): String? {
    val o = info as? JsonObject ?: return null
    for (n in names) {
        val v = when (val e = o[n]) {
            is JsonPrimitive -> e.contentOrNull
            is kotlinx.serialization.json.JsonArray -> (e.firstOrNull() as? JsonPrimitive)?.contentOrNull
            else -> null
        }?.trim()
        if (!v.isNullOrEmpty() && v != "null") return v
    }
    return null
}
