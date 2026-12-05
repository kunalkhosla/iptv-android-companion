package com.khouch.core.home

import com.khouch.core.data.model.FilterState
import com.khouch.core.data.model.HeroItem
import com.khouch.core.data.model.HomeItem
import com.khouch.core.data.model.HomeRail
import com.khouch.core.data.model.HomeResponse
import com.khouch.core.data.model.Stream
import com.khouch.core.data.model.UserState
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import com.khouch.core.playback.Trailers
import com.khouch.core.playback.isTrailerRail
import com.khouch.core.playback.playableTrailerKey

// Pure logic for the phone's mixed Home tab: merges the movie and series
// /api/home payloads into one landing. Same merge / dedupe / ordering rules
// as the TV app's MixedHome (app/.../ui/home/HomeMix.kt); the phone has no
// Library hub, so Recently Watched, Tonight's pick and My List rails live
// on Home too.

const val PHONE_CONTINUE_CAP = 20
const val HERO_CAP = 8

const val T_CONTINUE = "Continue Watching"
const val T_RECENT = "Recently Watched"
const val T_LATER = "Watch Later"
const val T_FAVS = "Favorites"
const val T_PICK = "Tonight's pick"
const val T_FORYOU = "For You"
const val T_HOUSE = "Top 10 in your house"
private val PERSONAL = setOf(T_CONTINUE, T_RECENT, T_LATER, T_FAVS, T_PICK, T_FORYOU, T_HOUSE)

data class MixedHero(val mode: String, val item: HeroItem)

data class MixedHome(
    val heroes: List<MixedHero>,
    val continueRail: HomeRail?,
    // Followed series with new episodes (server rail, series payload).
    val newEpisodes: HomeRail? = null,
    // Notify-me titles that arrived ("Now on Khouch", movie + series merged).
    val nowOnKhouch: HomeRail? = null,
    val recent: HomeRail?,
    val tonightsPick: HomeRail?,
    val forYou: HomeRail?,
    // "New trailers", merged across movie + series (playable tiles only).
    val trailers: HomeRail?,
    val myList: List<HomeRail>,
    val extras: List<HomeRail>,
) {
    /** Rails top to bottom. The Live now row goes at [liveNowSlot]. */
    val rails: List<HomeRail>
        get() = listOfNotNull(continueRail, newEpisodes, nowOnKhouch, recent, tonightsPick, forYou, trailers) + myList + extras

    /** Stable, unique LazyColumn keys for [rails] (titles can repeat across movie / series). */
    val railKeys: List<String>
        get() {
            val seen = HashSet<String>()
            return rails.mapIndexed { i, r ->
                val modes = r.items.mapNotNull { it.srcMode }.distinct().sorted().joinToString("+")
                val k = "rail|${r.title}|${r.categoryId.orEmpty()}|$modes"
                if (seen.add(k)) k else "$k|$i"
            }
        }

    /** Index in [rails] before which Live now sits: right under Continue Watching, or first. */
    val liveNowSlot: Int get() = if (continueRail != null) 1 else 0
}

/** Provider panel category rails carry a numeric category id; curated rails have none or a synthetic id. */
fun isPanelCategory(r: HomeRail): Boolean = r.categoryId?.let { id -> id.isNotEmpty() && id.all { it.isDigit() } } == true

private val CAM_TITLE = Regex(
    """[(\[]\s*(?:hd[\s-]?)?(?:cam|ts|tc|telesync|telecine|cam[\s-]?rip|scr|screener)\s*[)\]]|\bhd[\s-]?cam\b|\bcam[\s-]?rip\b|\bhd[\s-]?ts\b""",
    RegexOption.IGNORE_CASE,
)

/** True for titles that look like camera-recorded releases (CAM / HDCAM / TS in brackets, etc). */
fun isCamTitle(name: String): Boolean = CAM_TITLE.containsMatchIn(name)

/** Tag every tile with its source mode; a tile repeated within one rail is dropped (stable LazyRow keys). */
fun HomeRail.tagged(mode: String): HomeRail = copy(items = items.distinctBy { it.id }.map { it.copy(srcMode = mode) })

private fun HomeResponse?.rail(title: String, mode: String): HomeRail? =
    this?.rails?.firstOrNull { it.title == title }?.takeIf { it.items.isNotEmpty() }?.tagged(mode)

private fun HomeItem.key(): Pair<String?, Long> = srcMode to id

/** Alternate items from [a] and [b], dropping duplicates (same mode + id), capped at [cap]. */
fun interleave(a: List<HomeItem>, b: List<HomeItem>, cap: Int): List<HomeItem> {
    val out = ArrayList<HomeItem>()
    val seen = HashSet<Pair<String?, Long>>()
    var i = 0
    while ((i < a.size || i < b.size) && out.size < cap) {
        for (src in listOf(a, b)) {
            val it = src.getOrNull(i) ?: continue
            if (out.size < cap && seen.add(it.key())) out += it
        }
        i++
    }
    return out
}

/**
 * Merge two newest-first lists into one by [recency], keeping each list's own
 * (server) order. When either head has no known time (0), the two alternate
 * instead, so a side the client can't date never sinks below the cap.
 */
fun mergeByRecency(a: List<HomeItem>, b: List<HomeItem>, cap: Int, recency: (HomeItem) -> Long): List<HomeItem> {
    val out = ArrayList<HomeItem>()
    val seen = HashSet<Pair<String?, Long>>()
    var i = 0; var j = 0
    var lastFromA = false
    while ((i < a.size || j < b.size) && out.size < cap) {
        val takeA = when {
            i >= a.size -> false
            j >= b.size -> true
            else -> {
                val ra = recency(a[i]); val rb = recency(b[j])
                if (ra == 0L || rb == 0L) !lastFromA else ra >= rb
            }
        }
        val it = if (takeA) a[i++] else b[j++]
        lastFromA = takeA
        if (seen.add(it.key())) out += it
    }
    return out
}

private fun JsonElement?.longField(name: String): Long =
    runCatching { this?.jsonObject?.get(name)?.jsonPrimitive?.content?.toLongOrNull() }.getOrNull() ?: 0L

/**
 * When a Home tile was last watched (ms), from the profile state. Movies: the
 * progress entry `movie:<id>`. Series: progress is keyed by EPISODE id, so use
 * the series' lastEpisode pointer (its `when`, and the progress `t` of that
 * episode) as well as any `series:<seriesId>` entry. 0 = unknown.
 */
fun homeRecency(state: UserState): (HomeItem) -> Long = { item ->
    val mode = item.srcMode ?: "movie"
    val own = state.progress["$mode:${item.id}"].longField("t")
    if (mode != "series") own
    else {
        val le = state.lastEpisode[item.id.toString()]
        val ep = runCatching { le?.jsonObject?.get("episode_id")?.jsonPrimitive?.content }.getOrNull()
        val epT = ep?.let { state.progress["series:$it"].longField("t") } ?: 0L
        maxOf(own, le.longField("when"), epT)
    }
}

/** Merge rails with the same title from movie + series, newest-first by [recency] when given. */
fun mergeRail(
    title: String, movie: HomeResponse?, series: HomeResponse?, cap: Int,
    recency: ((HomeItem) -> Long)? = null,
): HomeRail? {
    val m = movie.rail(title, "movie")
    val s = series.rail(title, "series")
    if (m == null && s == null) return null
    val items = if (recency != null) {
        mergeByRecency(m?.items.orEmpty(), s?.items.orEmpty(), cap, recency)
    } else interleave(m?.items.orEmpty(), s?.items.orEmpty(), cap)
    val total = (m?.total ?: 0).coerceAtLeast(m?.items?.size ?: 0) + (s?.total ?: 0).coerceAtLeast(s?.items?.size ?: 0)
    return HomeRail(title = title, total = total, items = items)
}

/**
 * Merge the trailer rails of the movie + series payloads: only tiles with a
 * playable key, deduped by key (the same trailer can be in both), alternating
 * movie/series, capped at [cap]. Null when there's nothing to show.
 */
fun trailerRail(movie: HomeResponse?, series: HomeResponse?, cap: Int = 20): HomeRail? {
    fun pick(r: HomeResponse?, mode: String): List<HomeItem> =
        r?.rails.orEmpty().filter { it.isTrailerRail() }
            .flatMap { rail -> rail.items.filter { it.playableTrailerKey() != null }.map { it.copy(srcMode = mode) } }
    val m = pick(movie, "movie")
    val s = pick(series, "series")
    if (m.isEmpty() && s.isEmpty()) return null
    val seen = HashSet<String>()
    val items = interleave(m, s, Int.MAX_VALUE).filter { seen.add(it.trailerKey!!) }.distinctBy { it.key() }.take(cap)
    val title = (movie?.rails.orEmpty() + series?.rails.orEmpty()).first { it.isTrailerRail() }.title
    return HomeRail(title = title.ifBlank { Trailers.RAIL_TITLE }, total = items.size, categoryId = Trailers.RAIL_CATEGORY_ID, items = items)
}

/** Hero carousel: movie and series heroes alternating, camera-recorded copies skipped (unless that's all there is). */
fun mixedHeroes(movie: HomeResponse?, series: HomeResponse?, cap: Int = HERO_CAP): List<MixedHero> {
    fun list(r: HomeResponse?, mode: String): List<MixedHero> {
        val all = r?.hero.orEmpty()
        val clean = all.filter { !isCamTitle(it.name) }
        return clean.ifEmpty { all.take(1) }.map { MixedHero(mode, it) }
    }
    val m = list(movie, "movie")
    val s = list(series, "series")
    val out = ArrayList<MixedHero>()
    val seen = HashSet<Pair<String, Long>>()
    for (i in 0 until maxOf(m.size, s.size)) {
        for (src in listOf(m, s)) {
            val h = src.getOrNull(i) ?: continue
            if (out.size < cap && seen.add(h.mode to h.item.id)) out += h
        }
    }
    return out
}

/** The server's "Surround sound" rail (iptv-webui docs/SURROUND.md); kid gating is server-side. */
const val SURROUND_RAIL_ID = "__rail-surround"

/** The movie payload's Surround sound rail (tiles tagged movie), or null when absent / empty. */
fun surroundRail(movie: HomeResponse?): HomeRail? =
    movie?.rails?.firstOrNull { it.categoryId == SURROUND_RAIL_ID && it.items.isNotEmpty() }?.tagged("movie")

/** Server rail ids (iptv-webui): followed series with new episodes / Notify-me arrivals. */
const val NEW_EPISODES_RAIL_ID = "__rail-new-episodes"
const val NOW_ON_KHOUCH_RAIL_ID = "__rail-now-on-khouch"
private val NOT_CURATED = setOf(SURROUND_RAIL_ID, NEW_EPISODES_RAIL_ID, NOW_ON_KHOUCH_RAIL_ID)

/** The series payload's "New episodes" rail (tiles tagged series), or null. */
fun newEpisodesRail(series: HomeResponse?): HomeRail? =
    series?.rails?.firstOrNull { it.categoryId == NEW_EPISODES_RAIL_ID && it.items.isNotEmpty() }?.tagged("series")

/** "Now on Khouch" from the movie + series payloads, alternating, or null when neither has one. */
fun nowOnKhouchRail(movie: HomeResponse?, series: HomeResponse?): HomeRail? {
    fun pick(r: HomeResponse?, mode: String) =
        r?.rails?.firstOrNull { it.categoryId == NOW_ON_KHOUCH_RAIL_ID }?.items.orEmpty().map { it.copy(srcMode = mode) }
    val items = interleave(pick(movie, "movie"), pick(series, "series"), 40)
    if (items.isEmpty()) return null
    return HomeRail(title = "Now on Khouch", total = items.size, categoryId = NOW_ON_KHOUCH_RAIL_ID, items = items)
}

/** The Continue Watching rail (long-press a tile: "Remove from Continue Watching"). */
fun HomeRail.isContinueRail(): Boolean = title == T_CONTINUE

/** [home] without tile [id] in its Continue Watching rail (the rail goes when it empties). */
fun HomeResponse.withoutContinue(id: Long): HomeResponse =
    copy(rails = rails.mapNotNull { r ->
        if (r.title != T_CONTINUE) r
        else r.items.filter { it.id != id }.takeIf { it.isNotEmpty() }
            ?.let { left -> r.copy(items = left, total = (r.total - (r.items.size - left.size)).coerceAtLeast(left.size)) }
    })

fun buildMixedHome(
    movie: HomeResponse?, series: HomeResponse?,
    recency: (HomeItem) -> Long,
    extraCount: Int = 3,
): MixedHome {
    val cont = mergeRail(T_CONTINUE, movie, series, PHONE_CONTINUE_CAP, recency)
    val inContinue = cont?.items.orEmpty().mapTo(HashSet()) { it.key() }
    // Recently Watched follows Continue Watching; a title already in Continue isn't repeated.
    val recent = mergeRail(T_RECENT, movie, series, 24, recency)
        ?.let { r -> r.copy(items = r.items.filter { it.key() !in inContinue }) }
        ?.takeIf { it.items.isNotEmpty() }
    val pick = mergeRail(T_PICK, movie, series, 6)
    val inPick = pick?.items.orEmpty().mapTo(HashSet()) { it.key() }
    val forYou = mergeRail(T_FORYOU, movie, series, 20)
        ?.let { r -> r.copy(items = r.items.filter { it.key() !in inPick }) }
        ?.takeIf { it.items.isNotEmpty() }
    val myList = listOfNotNull(
        mergeRail(T_LATER, movie, series, 40),
        mergeRail(T_FAVS, movie, series, 40),
    )
    // Mood / buzz / "Top 10 in your house" / "Because you watched": curated rails
    // (no panel category id), not already shown above; a few from movies, one from series.
    val curated = { r: HomeResponse?, mode: String ->
        r?.rails.orEmpty().filter { it.title !in PERSONAL && !isPanelCategory(it) && !it.isTrailerRail() && it.categoryId !in NOT_CURATED && it.items.isNotEmpty() }
            .map { it.tagged(mode) }
    }
    // One family list (movies + series, numbered by the server), not the two per-tab ones.
    val house = movie?.houseTop10?.let { r -> r.copy(items = r.items.map { it.copy(srcMode = it.mode ?: "movie") }) }
    val extras = buildList {
        if (house != null) add(house)
        addAll(curated(movie, "movie").take(extraCount))
        addAll(curated(series, "series").take(1))
        surroundRail(movie)?.let { add(it) }
    }
    return MixedHome(
        heroes = mixedHeroes(movie, series),
        continueRail = cont,
        newEpisodes = newEpisodesRail(series),
        nowOnKhouch = nowOnKhouchRail(movie, series),
        recent = recent,
        tonightsPick = pick,
        forYou = forYou,
        trailers = trailerRail(movie, series),
        myList = myList,
        extras = extras,
    )
}

/**
 * Live now tiles (adult profiles): channels with guide data, favourites first,
 * from the profile's onboarded live groups when it has any.
 */
/** The server's live "On now" rail (owner account, adult profiles; needs >= 4 matched guide channels). */
fun onNowRail(live: HomeResponse?, max: Int = 12): List<HomeItem> =
    live?.rails.orEmpty().firstOrNull { it.title == "On now" }?.items.orEmpty().distinctBy { it.id }.take(max)

/** Fallback when the server sends no "On now" rail: picks from the full live index. */
fun liveNowPicks(all: List<Stream>, favs: Set<Long>, filter: FilterState?, max: Int = 8): List<Stream> {
    val groups = filter?.groups?.get("live").orEmpty().toSet()
    val pool = if (filter?.onboarded != true || groups.isEmpty()) all
    else all.filter { s -> s.tags.any { it in groups } }.ifEmpty { all }
    val withEpg = pool.filter { !it.epgChannelId.isNullOrBlank() }
    val fav = withEpg.filter { it.id in favs }
    val rest = withEpg.filter { it.id !in favs }
    return (fav + rest).distinctBy { it.id }.take(max)
}
