package com.khouch.core.series

import com.khouch.core.data.model.EpisodeMeta
import com.khouch.core.data.model.EpisodesResponse

/**
 * Text for the richer episode row (GET /api/episodes, iptv-webui
 * docs/NETFLIX_FEATURES.md "Richer episode info"). Pure and regex-free; the
 * TV app keeps the same rules in com.khouch.tv.ui.detail.EpisodeMetaLogic.
 */
object EpisodeInfoLogic {
    /** Season number -> TMDB season overview (non-blank only). */
    fun seasonOverviews(r: EpisodesResponse?): Map<Int, String> =
        r?.seasons.orEmpty().mapNotNull { s -> s.overview?.trim()?.takeIf { it.isNotEmpty() }?.let { s.season to it } }.toMap()

    /** Server's short title ("Pilot"), else [fallback]. */
    fun title(meta: EpisodeMeta?, fallback: String): String =
        meta?.displayTitle?.trim()?.takeIf { it.isNotEmpty() } ?: fallback

    /** "52m" / "1h 5m" from TMDB runtime, else the file / panel duration; "" when unknown. */
    fun runtime(meta: EpisodeMeta?, fallbackDurationSec: Double?): String {
        val mins = meta?.runtimeMins?.takeIf { it > 0 && it < 600 }?.let { Math.round(it).toInt() }
            ?: (meta?.durationSecs ?: fallbackDurationSec)?.takeIf { it > 0 }?.let { Math.round(it / 60.0).toInt() }
            ?: return ""
        if (mins <= 0) return ""
        return if (mins >= 60) "${mins / 60}h ${mins % 60}m" else "${mins}m"
    }

    /** "E3 · 52m · ★ 8.4" (parts omitted when unknown). */
    fun metaLine(num: Int?, meta: EpisodeMeta?, fallbackDurationSec: Double?): String = listOfNotNull(
        num?.let { "E$it" },
        runtime(meta, fallbackDurationSec).takeIf { it.isNotEmpty() },
        meta?.rating?.takeIf { it > 0 }?.let { "★ ${String.format(java.util.Locale.US, "%.1f", it)}" },
    ).joinToString(" · ")

    /** The server's chosen synopsis, else the panel's. */
    fun synopsis(meta: EpisodeMeta?, panelPlot: String?): String? =
        meta?.plot?.trim()?.takeIf { it.isNotEmpty() } ?: panelPlot?.trim()?.takeIf { it.isNotEmpty() }

    /** "Name (Character), Name" for the top 3 guest stars; "" when none. */
    fun guests(meta: EpisodeMeta?): String =
        meta?.guestStars.orEmpty().filter { it.name.isNotBlank() }.take(3).joinToString(", ") { g ->
            val c = g.character?.trim().orEmpty()
            if (c.isNotEmpty()) "${g.name.trim()} ($c)" else g.name.trim()
        }

    /** "Directed by X · Written by Y, Z"; "" when unknown. */
    fun crew(meta: EpisodeMeta?): String {
        fun names(l: List<String>?) = l.orEmpty().map { it.trim() }.filter { it.isNotEmpty() }.take(3)
        val d = names(meta?.directors)
        val w = names(meta?.writers)
        return listOfNotNull(
            d.takeIf { it.isNotEmpty() }?.let { "Directed by ${it.joinToString(", ")}" },
            w.takeIf { it.isNotEmpty() }?.let { "Written by ${it.joinToString(", ")}" },
        ).joinToString(" · ")
    }

    /** Air date as yyyy-mm-dd, or null. */
    fun airDate(meta: EpisodeMeta?): String? =
        meta?.airDate?.trim()?.take(10)?.takeIf { it.length == 10 && it[4] == '-' && it[7] == '-' }

    /** Whether the expanded row has details beyond the synopsis (a cut-off synopsis is measured by the UI). */
    fun hasMore(meta: EpisodeMeta?): Boolean =
        guests(meta).isNotEmpty() || crew(meta).isNotEmpty() || airDate(meta) != null
}
