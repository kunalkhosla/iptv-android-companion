package com.khouch.core.series

import com.khouch.core.data.model.DiskSeriesInfo
import com.khouch.core.data.model.Episode
import com.khouch.core.data.model.ProgressEntry
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.util.Locale

// Pure episode/season logic for the phone series detail screens: which
// episode the primary button plays and what it says. Same semantics as the
// TV's ui/detail/SeriesEpisodes.kt (the TV module has its own copy: it does
// not depend on core). No Android or Compose types: SeriesEpisodesTest.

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

/** The panel's episode list for [season] (keys may be padded, e.g. " 1"). */
fun seasonEpisodes(episodes: Map<String, List<Episode>>, season: Int): List<Episode> =
    episodes[season.toString()]
        ?: episodes.entries.firstOrNull { it.key.trim().toIntOrNull() == season }?.value.orEmpty()

/**
 * Every episode in viewing order: seasons per [orderedSeasons], episodes by
 * number (panel order breaks ties / missing numbers). Non-numeric ids are
 * dropped: the player can't open them.
 */
fun orderedEpisodes(episodes: Map<String, List<Episode>>): List<SeriesEp> =
    orderedSeasons(episodes.keys).flatMap { s ->
        seasonEpisodes(episodes, s).withIndex()
            .filter { it.value.id.trim().toLongOrNull() != null }
            .sortedWith(compareBy({ episodeNumber(it.value) ?: Int.MAX_VALUE }, { it.index }))
            .map { (i, e) -> SeriesEp(s, episodeNumber(e) ?: (i + 1), e) }
    }

/** A disk series group as panel-shaped episodes, in viewing order. */
fun diskAsEpisodes(info: DiskSeriesInfo): List<SeriesEp> =
    orderedEpisodes(
        info.seasons.groupBy { it.season }.mapKeys { it.key.toString() }.mapValues { (_, ss) ->
            ss.flatMap { it.episodes }.map { d ->
                Episode(
                    id = d.id.toString(),
                    title = d.title,
                    episodeNum = JsonPrimitive(d.episodeNum),
                    container = d.container,
                    info = d.durationSecs?.let { JsonObject(mapOf("duration_secs" to JsonPrimitive(it))) },
                )
            }
        },
    )

/** Fraction played, using [fallbackDurationSecs] when the server stored no duration. */
fun progressFraction(p: ProgressEntry?, fallbackDurationSecs: Double? = null): Float? {
    if (p == null || p.p <= RESUME_MIN_SECONDS) return null
    val d = p.d.takeIf { it > 0 } ?: fallbackDurationSecs?.takeIf { it > 0 } ?: return null
    return (p.p / d).coerceIn(0.0, 1.0).toFloat()
}

/** Watched = 90%+ of the episode played. (The server keeps no per-episode done flag.) */
fun episodeDone(progress: ProgressEntry?, fallbackDurationSecs: Double? = null): Boolean =
    (progressFraction(progress, fallbackDurationSecs) ?: 0f) >= WATCHED_FRACTION

/** A saved position worth resuming from, independent of whether the duration is known. */
fun hasResumePoint(progress: ProgressEntry?, fallbackDurationSecs: Double? = null): Boolean =
    progress != null && progress.p > RESUME_MIN_SECONDS && !episodeDone(progress, fallbackDurationSecs)

/** What the primary button plays. */
data class NextUp(
    val ep: SeriesEp,
    /** Saved position to resume from; null = play from the start. */
    val resumeSeconds: Double?,
    /** Seconds left when the duration is known (resume only). */
    val remainingSeconds: Double?,
) {
    /** Open the player ignoring any saved position (the label says "Play"). */
    val fromStart: Boolean get() = resumeSeconds == null
}

private fun resumeOrStart(e: SeriesEp, prog: ProgressEntry?, dur: Double?): NextUp {
    if (!hasResumePoint(prog, dur)) return NextUp(e, null, null)
    val d = prog!!.d.takeIf { it > 0 } ?: dur?.takeIf { it > 0 }
    return NextUp(e, prog.p, d?.let { (it - prog.p).coerceAtLeast(0.0) })
}

private fun indexOfEpisode(episodes: List<SeriesEp>, id: String?): Int {
    if (id == null) return -1
    val n = id.trim().toLongOrNull()
    return episodes.indexOfFirst { e -> e.id == id || (n != null && e.id.trim().toLongOrNull() == n) }
}

/**
 * The episode the primary button should play, from the server's continue
 * pointer (last-played episode):
 *  - saved (unfinished) position → resume it;
 *  - 90%+ played → the next one (after the last episode: back to the first),
 *    resumed if it has its own saved position;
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
    val at = indexOfEpisode(episodes, lastEpisodeId)
    if (at < 0) return NextUp(episodes.first(), null, null)
    val last = episodes[at]
    val prog = progressOf(last.id)
    val dur = durationOf(last)
    if (episodeDone(prog, dur)) {
        val following = episodes.getOrNull(at + 1) ?: episodes.first()
        return resumeOrStart(following, progressOf(following.id), durationOf(following))
    }
    return resumeOrStart(last, prog, dur)
}

/**
 * Disk groups: [nextUp] from the last-played episode ([diskLastPlayed]).
 * A saved unfinished position resumes it; a known 90%+ position advances to
 * the next episode; a MISSING position stays on that episode (it can mean
 * finished OR barely started: the server drops both, and the player records
 * the play before the stream resolves). No history → the first episode.
 */
fun diskNextUp(
    episodes: List<SeriesEp>,
    recentIds: List<Long>,
    progressOf: (String) -> ProgressEntry?,
    durationOf: (SeriesEp) -> Double? = { null },
): NextUp? = nextUp(episodes, diskLastPlayed(episodes, recentIds, progressOf), progressOf, durationOf)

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

/** The continue pointer's episode id from a server `lastEpisode` entry (`{ episode_id, … }`). */
fun lastEpisodeId(entry: JsonElement?): String? =
    ((entry as? JsonObject)?.get("episode_id") as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }

/** `S2 E5`, or `Specials E1` for season 0. */
fun episodeCode(ep: SeriesEp): String = if (ep.season == 0) "Specials E${ep.num}" else "S${ep.season} E${ep.num}"

/** `1:02:03` / `4:05`. */
fun formatPlaybackPos(seconds: Double): String {
    val total = seconds.toLong().coerceAtLeast(0)
    val h = total / 3600
    val m = (total % 3600) / 60
    val s = total % 60
    return if (h > 0) String.format(Locale.US, "%d:%02d:%02d", h, m, s)
    else String.format(Locale.US, "%d:%02d", m, s)
}

/** `Resume S2 E5 · 23:10 left` / `Resume S2 E5 at 12:04` / `Play S2 E6`. */
fun nextUpLabel(n: NextUp): String {
    val se = episodeCode(n.ep)
    val resume = n.resumeSeconds ?: return "Play $se"
    val left = n.remainingSeconds
    return if (left != null && left > 0) "Resume $se · ${formatPlaybackPos(left)} left"
    else "Resume $se at ${formatPlaybackPos(resume)}"
}

fun seasonLabel(season: Int): String = if (season == 0) "Specials" else "Season $season"

/** What the series page's primary button shows. */
sealed interface PrimaryPlay {
    /** Episode list still loading: a disabled "Loading…" of the same size. */
    data object Loading : PrimaryPlay
    /** Nothing playable (fetch failed or empty): the Retry message takes its place. */
    data object Unavailable : PrimaryPlay
    data class Ready(val next: NextUp) : PrimaryPlay {
        val label: String get() = nextUpLabel(next)
    }
}

/**
 * [loaded]/[failed] describe the episode-list fetch; [next] is the computed
 * target (null = nothing playable). A loaded list with nothing playable is
 * Unavailable, never a dead button.
 */
fun primaryPlay(loaded: Boolean, failed: Boolean, next: NextUp?): PrimaryPlay = when {
    next != null -> PrimaryPlay.Ready(next)
    failed || loaded -> PrimaryPlay.Unavailable
    else -> PrimaryPlay.Loading
}

/** Runtime in seconds from the panel's episode info (`duration_secs` or `HH:MM:SS`). */
fun episodeDurationSecs(info: JsonElement?): Double? {
    val o = info as? JsonObject ?: return null
    fun f(n: String) = (o[n] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() && it != "0" && it != "null" }
    f("duration_secs")?.toDoubleOrNull()?.takeIf { it > 0 }?.let { return it }
    val hms = f("duration") ?: return null
    val parts = hms.split(":").map { it.trim().toIntOrNull() ?: return null }
    val secs = parts.fold(0L) { acc, x -> acc * 60 + x }
    return secs.takeIf { it > 0 }?.toDouble()
}
