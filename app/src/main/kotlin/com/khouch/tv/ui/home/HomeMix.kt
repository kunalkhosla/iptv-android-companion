package com.khouch.tv.ui.home

import com.khouch.tv.data.model.HeroItem
import com.khouch.tv.data.model.HomeItem
import com.khouch.tv.data.model.HomeRail
import com.khouch.tv.data.model.HomeResponse
import com.khouch.tv.data.model.UserState
import com.khouch.tv.playback.Trailers
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

// Pure logic for the mixed Home landing and the Library hub: merges the
// movie and series /api/home payloads (unit-tested).

const val CONTINUE_CAP = 10
const val MORE_MODE = "__more"
/** srcMode of a TMDB-collection tile (opens the collection, not a title). */
const val COLLECTION_MODE = "__collection"
/** Rail id of the Collections row (client-made from HomeResponse.collections). */
const val COLLECTIONS_RAIL_ID = "__collections"
/** Collections sit before the 5th rail, as on the phone / web. */
const val COLLECTIONS_SLOT = 4

private const val T_CONTINUE = "Continue Watching"
private const val T_RECENT = "Recently Watched"
private const val T_LATER = "Watch Later"
private const val T_FAVS = "Favorites"
private const val T_PICK = "Tonight's pick"
private const val T_FORYOU = "For You"
private const val T_HOUSE = "Top 10 in your house"
private val PERSONAL = setOf(T_CONTINUE, T_RECENT, T_LATER, T_FAVS, T_PICK, T_FORYOU, T_HOUSE)

data class MixedHome(
    val hero: HeroItem?,
    val heroMode: String,
    val continueRail: HomeRail?,
    val forYou: HomeRail?,
    val extras: List<HomeRail>,
    // "New trailers" (category_id __rail-new-trailers), merged across movie + series.
    val trailers: HomeRail? = null,
    // TMDB collections (movie payload): tiles are collections, srcMode COLLECTION_MODE.
    val collections: HomeRail? = null,
    // Followed series with new episodes (server rail, series payload).
    val newEpisodes: HomeRail? = null,
    // Notify-me titles that arrived ("Now on Khouch", movie + series merged).
    val nowOnKhouch: HomeRail? = null,
) {
    /** Rails in display order: Continue, New episodes, Now on Khouch, For You, trailers, extras, Collections before the 5th. */
    fun rails(): List<HomeRail> =
        withCollections(listOfNotNull(continueRail, newEpisodes, nowOnKhouch, forYou, trailers) + extras, collections)
}

/** [rails] with [collections] inserted at [COLLECTIONS_SLOT] (or at the end when shorter). */
fun withCollections(rails: List<HomeRail>, collections: HomeRail?): List<HomeRail> {
    if (collections == null) return rails
    return rails.toMutableList().apply { add(minOf(COLLECTIONS_SLOT, size), collections) }
}

/** The movie payload's TMDB collections as a poster rail, or null when there are none. */
fun collectionsRail(movie: HomeResponse?): HomeRail? {
    val c = movie?.collections ?: return null
    val items = c.items.map { t ->
        HomeItem(
            id = t.id,
            name = t.name,
            poster = t.poster,
            year = listOfNotNull(t.firstYear, t.lastYear).distinct().joinToString("–").ifEmpty { null },
            srcMode = COLLECTION_MODE,
        )
    }
    if (items.isEmpty()) return null
    return HomeRail(title = c.title.ifBlank { "Collections" }, total = c.total, categoryId = COLLECTIONS_RAIL_ID, items = items)
}

/** Provider panel category rails carry a numeric category id; curated rails have none or a synthetic id. */
fun isPanelCategory(r: HomeRail): Boolean = r.categoryId?.let { id -> id.isNotEmpty() && id.all { it.isDigit() } } == true

/** The server's "New trailers" rail: tiles play their trailer natively instead of opening detail. */
fun HomeRail.isTrailerRail(): Boolean = Trailers.isTrailerRail(categoryId, title)

/** A tile that can play a native trailer (valid YouTube key from the server). */
fun HomeItem.playableTrailerKey(): String? = trailerKey?.takeIf { Trailers.isValidKey(it) }

/**
 * Keep only playable tiles on trailer rails and drop a trailer rail that
 * ends up empty. Other rails pass through untouched. (Same as :core's.)
 */
fun List<HomeRail>.withPlayableTrailers(): List<HomeRail> = mapNotNull { rail ->
    if (!rail.isTrailerRail()) rail
    else rail.items.filter { it.playableTrailerKey() != null }
        .takeIf { it.isNotEmpty() }
        ?.let { rail.copy(items = it, total = it.size) }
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
    val items = interleave(m, s, Int.MAX_VALUE).filter { seen.add(it.trailerKey!!) }.take(cap)
    val title = (movie?.rails.orEmpty() + series?.rails.orEmpty()).first { it.isTrailerRail() }.title
    return HomeRail(title = title.ifBlank { Trailers.RAIL_TITLE }, total = items.size, categoryId = Trailers.RAIL_CATEGORY_ID, items = items)
}

fun HomeRail.tagged(mode: String): HomeRail = copy(items = items.map { it.copy(srcMode = mode) })

private fun HomeResponse?.rail(title: String, mode: String): HomeRail? =
    this?.rails?.firstOrNull { it.title == title }?.takeIf { it.items.isNotEmpty() }?.tagged(mode)

/** Alternate items from [a] and [b], dropping duplicates (same mode + id), capped at [cap]. */
fun interleave(a: List<HomeItem>, b: List<HomeItem>, cap: Int): List<HomeItem> {
    val out = ArrayList<HomeItem>()
    val seen = HashSet<Pair<String?, Long>>()
    var i = 0
    while ((i < a.size || i < b.size) && out.size < cap) {
        for (src in listOf(a, b)) {
            val it = src.getOrNull(i) ?: continue
            if (out.size < cap && seen.add(it.srcMode to it.id)) out += it
        }
        i++
    }
    return out
}

/**
 * Merge two newest-first lists into one by [recency], keeping each list's own
 * (server) order. When either head has no known time (0), the two alternate
 * instead, so a side the client can't date never sinks below the cap.
 * (Copied from :core's HomeMix.kt; the TV app doesn't depend on :core.)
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
        if (seen.add(it.srcMode to it.id)) out += it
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
 * (Copied from :core's HomeMix.kt.)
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

fun seeAllTile(): HomeItem = HomeItem(id = -1L, name = "See all", srcMode = MORE_MODE)

/** The server's "Surround sound" rail (iptv-webui docs/SURROUND.md); kid gating is server-side. */
const val SURROUND_RAIL_ID = "__rail-surround"

/** The movie payload's Surround sound rail (tiles tagged movie), or null when absent / empty. */
fun surroundRail(movie: HomeResponse?): HomeRail? =
    movie?.rails?.firstOrNull { it.categoryId == SURROUND_RAIL_ID && it.items.isNotEmpty() }?.tagged("movie")

/** Server rail ids (iptv-webui): followed series with new episodes / Notify-me arrivals. */
const val NEW_EPISODES_RAIL_ID = "__rail-new-episodes"
const val NOW_ON_KHOUCH_RAIL_ID = "__rail-now-on-khouch"
private val NOT_CURATED = setOf(SURROUND_RAIL_ID, NEW_EPISODES_RAIL_ID, NOW_ON_KHOUCH_RAIL_ID)

/** The series payload's "New episodes" rail (tiles tagged series), or null. (Same as :core's.) */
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

/** The merged Continue Watching rail (long-press OK offers "Remove from Continue Watching"). */
fun HomeRail.isContinueRail(): Boolean = title == T_CONTINUE

/** [home] without tile [id] in its Continue Watching rail (the rail goes when it empties). */
fun HomeResponse.withoutContinue(id: Long): HomeResponse =
    copy(rails = rails.mapNotNull { r ->
        if (r.title != T_CONTINUE) r
        else r.items.filter { it.id != id }.takeIf { it.isNotEmpty() }
            ?.let { left -> r.copy(items = left, total = (r.total - (r.items.size - left.size)).coerceAtLeast(left.size)) }
    })

/**
 * Where focus goes after [removed] leaves a row whose tiles were [keys]: the tile
 * after it, else the one before; null when the row is now empty.
 */
fun neighbourAfterRemoval(keys: List<String>, removed: String): String? {
    val i = keys.indexOf(removed)
    if (i < 0) return null
    return keys.getOrNull(i + 1) ?: keys.getOrNull(i - 1)
}

/**
 * (row key, tile key) to focus after [removed] leaves row [row] of [rows] ((row key, tile
 * keys) in display order): its neighbour tile, else the first tile of the next row; null
 * when there is none (focus the top).
 */
fun focusAfterRemoval(rows: List<Pair<String, List<String>>>, row: Int, removed: String): Pair<String, String>? {
    val (key, tiles) = rows.getOrNull(row) ?: return null
    neighbourAfterRemoval(tiles, removed)?.let { return key to it }
    return rows.drop(row + 1).firstOrNull { it.second.isNotEmpty() }?.let { it.first to it.second.first() }
}

fun buildMixedHome(
    movie: HomeResponse?, series: HomeResponse?,
    recency: (HomeItem) -> Long,
    extraCount: Int = 3,
): MixedHome {
    val heroMovie = movie?.hero?.let { pickHero(it) }
    val heroSeries = series?.hero?.let { pickHero(it) }
    val hero = heroMovie ?: heroSeries
    val heroMode = if (heroMovie != null) "movie" else "series"

    val cont = mergeRail(T_CONTINUE, movie, series, Int.MAX_VALUE, recency)?.let { r ->
        if (r.items.size > CONTINUE_CAP) r.copy(items = r.items.take(CONTINUE_CAP) + seeAllTile())
        else r
    }
    val forYou = mergeRail(T_FORYOU, movie, series, 20)
    // Mood / buzz / "Top 10 in your house": curated rails (no panel category id),
    // not already shown above; a couple from movies, one from series.
    val curated = { r: HomeResponse?, mode: String ->
        r?.rails.orEmpty().filter { it.title !in PERSONAL && !isPanelCategory(it) && !it.isTrailerRail() && it.categoryId !in NOT_CURATED && it.items.isNotEmpty() }
            .map { it.tagged(mode) }
    }
    // One family list (movies + series, numbered by the server), not the two per-tab ones.
    val house = movie?.houseTop10?.let { r -> r.copy(items = r.items.map { it.copy(srcMode = it.mode ?: "movie") }) }
    val mc = curated(movie, "movie")
    val sc = curated(series, "series")
    val extras = buildList {
        if (house != null) add(house)
        addAll(mc.take(extraCount))
        addAll(sc.take(1))
    }.take(extraCount + 1) + listOfNotNull(surroundRail(movie))
    return MixedHome(
        hero, heroMode, cont, forYou, extras, trailerRail(movie, series), collectionsRail(movie),
        newEpisodes = newEpisodesRail(series), nowOnKhouch = nowOnKhouchRail(movie, series),
    )
}

/**
 * Library: My List = Watch Later + Favorites; History = Continue Watching (where
 * Home's "See all" tile leads, so the same order and everything past its cap) +
 * Recently Watched.
 */
fun libraryMyList(movie: HomeResponse?, series: HomeResponse?): List<HomeRail> =
    listOfNotNull(
        mergeRail(T_LATER, movie, series, 40),
        mergeRail(T_FAVS, movie, series, 40),
    )

fun libraryHistory(movie: HomeResponse?, series: HomeResponse?, recency: (HomeItem) -> Long): List<HomeRail> =
    listOfNotNull(
        mergeRail(T_CONTINUE, movie, series, Int.MAX_VALUE, recency),
        mergeRail(T_RECENT, movie, series, Int.MAX_VALUE, recency),
    )
