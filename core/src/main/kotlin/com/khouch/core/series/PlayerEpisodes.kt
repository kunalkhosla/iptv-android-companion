package com.khouch.core.series

import com.khouch.core.data.model.EpisodeMeta
import com.khouch.core.data.model.ProgressEntry
import com.khouch.core.data.model.SeriesInfoResponse
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** One row of the phone player's Episodes sheet. */
data class PanelEpisode(
    val id: Long,
    val ext: String,
    val season: Int,
    val num: Int,
    val title: String,
    /** "E3 · 52m · ★ 8.4" (EpisodeInfoLogic.metaLine). */
    val meta: String,
    val still: String?,
    val progress: Float?,
    val watched: Boolean,
)

/**
 * The player's Episodes sheet: every playable episode in viewing order with
 * the series-detail rules for title / meta / still / progress (same as the TV
 * copy in com.khouch.tv.ui.player.PlayerEpisodes). Tests: PlayerEpisodesTest.
 */
object PlayerEpisodes {
    fun build(
        info: SeriesInfoResponse,
        meta: Map<String, EpisodeMeta>,
        progressOf: (Long) -> ProgressEntry?,
    ): List<PanelEpisode> = orderedEpisodes(info.episodes).mapNotNull { e ->
        val id = e.id.trim().toLongOrNull() ?: return@mapNotNull null
        val m = meta[e.id.trim()]
        val dur = episodeDurationSecs(e.episode.info)
        val panelStill = (e.episode.info as? JsonObject)
            ?.let { (it["movie_image"] as? JsonPrimitive)?.contentOrNull?.takeIf { u -> u.startsWith("https://") } }
        val mark = EpisodeMetaLogic.mark(m, progressOf(id), dur, panelStill)
        PanelEpisode(
            id = id,
            ext = e.episode.container ?: "mp4",
            season = e.season,
            num = e.num,
            title = EpisodeInfoLogic.title(m, e.episode.title?.trim()?.takeIf { it.isNotEmpty() } ?: "Episode ${e.num}"),
            meta = EpisodeInfoLogic.metaLine(e.num, m, dur),
            still = mark.still,
            progress = mark.fraction,
            watched = mark.watched || episodeDone(progressOf(id), dur),
        )
    }

    fun seasons(list: List<PanelEpisode>): List<Int> = list.map { it.season }.distinct()

    fun inSeason(list: List<PanelEpisode>, season: Int): List<PanelEpisode> = list.filter { it.season == season }

    /** The season to open on: the playing episode's, else the first. */
    fun openingSeason(list: List<PanelEpisode>, currentId: Long): Int? =
        list.firstOrNull { it.id == currentId }?.season ?: list.firstOrNull()?.season
}
