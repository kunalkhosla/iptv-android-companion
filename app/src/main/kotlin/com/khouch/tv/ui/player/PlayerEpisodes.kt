package com.khouch.tv.ui.player

import com.khouch.tv.data.model.EpisodeMeta
import com.khouch.tv.data.model.ProgressEntry
import com.khouch.tv.data.model.SeriesInfoResponse
import com.khouch.tv.ui.detail.EpisodeMetaLogic
import com.khouch.tv.ui.detail.cleanEpisodeTitle
import com.khouch.tv.ui.detail.episodeDone
import com.khouch.tv.ui.detail.episodeDurationSecs
import com.khouch.tv.ui.detail.episodeMeta
import com.khouch.tv.ui.detail.orderedEpisodes
import com.khouch.tv.ui.detail.progressFraction
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** One row of the in-player Episodes panel. */
data class PanelEpisode(
    val id: Long,
    val ext: String,
    val season: Int,
    val num: Int,
    val title: String,
    /** "52m · ★ 8.4" (TMDB), else the panel's runtime. */
    val meta: String,
    val still: String?,
    val progress: Float?,
    val watched: Boolean,
)

/**
 * Pure rules for the player's Episodes panel and its action bar (unit-tested in
 * PlayerEpisodesTest). The panel lists one season at a time; LEFT / RIGHT
 * switch seasons, UP / DOWN move inside the season.
 */
object PlayerEpisodes {
    /** Every playable episode in viewing order, with the same title / meta / still / progress rules as series detail. */
    fun build(
        info: SeriesInfoResponse,
        meta: Map<String, EpisodeMeta>,
        progressOf: (Long) -> ProgressEntry?,
    ): List<PanelEpisode> = orderedEpisodes(info.episodes).mapNotNull { e ->
        val id = e.id.trim().toLongOrNull() ?: return@mapNotNull null
        val m = meta[e.id.trim()]
        val dur = episodeDurationSecs(e.episode.info)
        val prog = progressOf(id)
        PanelEpisode(
            id = id,
            ext = e.episode.container ?: "mp4",
            season = e.season,
            num = e.num,
            title = EpisodeMetaLogic.title(m, cleanEpisodeTitle(e.episode.title, e.num)),
            meta = EpisodeMetaLogic.metaLine(m, episodeMeta(e.episode.info)),
            still = EpisodeMetaLogic.still(m, null) ?: (e.episode.info as? JsonObject)
                ?.let { (it["movie_image"] as? JsonPrimitive)?.contentOrNull?.takeIf { u -> u.startsWith("https://") } },
            progress = progressFraction(prog, dur) ?: EpisodeMetaLogic.serverFraction(m, dur),
            watched = episodeDone(prog, dur) || m?.watched == true,
        )
    }

    /** Seasons in viewing order (as [build] ordered them). */
    fun seasons(list: List<PanelEpisode>): List<Int> = list.map { it.season }.distinct()

    fun inSeason(list: List<PanelEpisode>, season: Int): List<PanelEpisode> = list.filter { it.season == season }

    /** The season to open on: the playing episode's, else the first. */
    fun openingSeason(list: List<PanelEpisode>, currentId: Long): Int? =
        list.firstOrNull { it.id == currentId }?.season ?: list.firstOrNull()?.season

    /** Row to highlight in [season]: the playing episode when it is there, else the first. */
    fun highlightFor(list: List<PanelEpisode>, season: Int, currentId: Long): Int =
        inSeason(list, season).indexOfFirst { it.id == currentId }.coerceAtLeast(0)

    /** The season [dir] (-1 / +1) away from [season]; null at either end. */
    fun stepSeason(seasons: List<Int>, season: Int, dir: Int): Int? {
        val i = seasons.indexOf(season)
        if (i < 0) return seasons.firstOrNull()
        return seasons.getOrNull(i + dir)
    }

    /** UP / DOWN inside a season of [size] rows; stops at the ends. */
    fun moveRow(index: Int, dir: Int, size: Int): Int =
        if (size <= 0) 0 else (index + dir).coerceIn(0, size - 1)

    /** "E3 · 52m · ★ 8.4" (no meta = "E3"). */
    fun caption(e: PanelEpisode): String =
        if (e.meta.isBlank()) "E${e.num}" else "E${e.num} · ${e.meta}"

    // ---- Action bar (Episodes / Next episode / Options) under the scrubber ----

    enum class Action { EPISODES, NEXT, OPTIONS }

    /** Bar items: Episodes when the series has any, Next episode when there is one, then Options. */
    fun actions(hasEpisodes: Boolean, hasNext: Boolean): List<Action> = buildList {
        if (hasEpisodes) add(Action.EPISODES)
        if (hasNext) add(Action.NEXT)
        add(Action.OPTIONS)
    }

    /** DOWN lands on Episodes (harmless), never on Next episode. */
    fun initialAction(items: List<Action>): Int =
        items.indexOf(Action.EPISODES).takeIf { it >= 0 } ?: items.indexOf(Action.OPTIONS).coerceAtLeast(0)
}
