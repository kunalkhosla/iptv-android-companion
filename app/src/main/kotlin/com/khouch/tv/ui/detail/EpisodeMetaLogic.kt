package com.khouch.tv.ui.detail

import com.khouch.tv.data.model.EpisodeMeta
import com.khouch.tv.data.model.EpisodesResponse
import kotlinx.serialization.json.JsonPrimitive

/**
 * GET /api/episodes/{series|disk}/{id}: per-episode still + this profile's
 * server-side progress / watched flag (iptv-webui docs/NETFLIX_FEATURES.md
 * section 6). Same rules as :core's com.khouch.core.series.EpisodeMetaLogic,
 * except that the TV keeps its live local progress mirror first (it changes
 * the moment the player saves; the server copy is a snapshot).
 */
object EpisodeMetaLogic {
    /** Episode id (panel string or disk number) -> meta. */
    fun byId(r: EpisodesResponse?): Map<String, EpisodeMeta> {
        if (r == null) return emptyMap()
        val out = HashMap<String, EpisodeMeta>()
        for (s in r.seasons) for (e in s.episodes) {
            val id = (e.id as? JsonPrimitive)?.content?.trim().orEmpty()
            if (id.isNotEmpty()) out[id] = e
        }
        return out
    }

    /** The server still when it is https (never http: / data:), else [fallback]. */
    fun still(meta: EpisodeMeta?, fallback: String?): String? =
        meta?.still?.takeIf { it.startsWith("https://") } ?: fallback

    /**
     * Bar fraction from the server's progress, used only when the local
     * mirror has none. Null for a watched episode whose progress the server
     * dropped, and for nothing useful.
     */
    fun serverFraction(meta: EpisodeMeta?, fallbackDurationSec: Double?): Float? {
        val p = meta?.progress ?: return null
        val f = p.pct?.takeIf { it > 0 }?.let { it / 100.0 }
            ?: run {
                val pos = p.position ?: return null
                val dur = p.duration ?: meta.durationSecs ?: fallbackDurationSec ?: return null
                if (pos <= 5 || dur <= 0) return null
                pos / dur
            }
        return f.toFloat().coerceIn(0.02f, 1f)
    }

    // ---- Richer episode info (same rules as :core EpisodeInfoLogic) ----

    /** Season number -> TMDB season overview (non-blank only). */
    fun seasonOverviews(r: EpisodesResponse?): Map<Int, String> =
        r?.seasons.orEmpty().mapNotNull { s -> s.overview?.trim()?.takeIf { it.isNotEmpty() }?.let { s.season to it } }.toMap()

    /** Server's short title ("Pilot"), else [fallback]. */
    fun title(meta: EpisodeMeta?, fallback: String): String =
        meta?.displayTitle?.trim()?.takeIf { it.isNotEmpty() } ?: fallback

    /** "52m · ★ 8.4" from TMDB runtime/rating; [fallback] (panel meta) when neither is known. */
    fun metaLine(meta: EpisodeMeta?, fallback: String): String {
        val mins = meta?.runtimeMins?.takeIf { it > 0 && it < 600 }?.let { Math.round(it).toInt() }
        val parts = listOfNotNull(
            mins?.let { if (it >= 60) "${it / 60}h ${it % 60}m" else "${it}m" },
            meta?.rating?.takeIf { it > 0 }?.let { "\u2605 ${String.format(java.util.Locale.US, "%.1f", it)}" },
        )
        if (parts.isEmpty()) return fallback
        // Keep the panel's runtime when TMDB has only a rating.
        return if (mins == null && fallback.isNotEmpty()) "$fallback \u00b7 ${parts.joinToString(" \u00b7 ")}" else parts.joinToString(" \u00b7 ")
    }

    /** The server's chosen synopsis, else the panel's. */
    fun synopsis(meta: EpisodeMeta?, panelPlot: String?): String? =
        meta?.plot?.trim()?.takeIf { it.isNotEmpty() } ?: panelPlot?.trim()?.takeIf { it.isNotEmpty() }

    /** "Guest stars: A (Cop), B" / "Directed by X · Written by Y"; null when neither is known. */
    fun credits(meta: EpisodeMeta?): String? {
        fun names(l: List<String>?) = l.orEmpty().map { it.trim() }.filter { it.isNotEmpty() }.take(3)
        val guests = meta?.guestStars.orEmpty().filter { it.name.isNotBlank() }.take(3).joinToString(", ") { g ->
            val c = g.character?.trim().orEmpty()
            if (c.isNotEmpty()) "${g.name.trim()} ($c)" else g.name.trim()
        }
        val d = names(meta?.directors)
        val w = names(meta?.writers)
        val parts = listOfNotNull(
            guests.takeIf { it.isNotEmpty() }?.let { "Guest stars: $it" },
            d.takeIf { it.isNotEmpty() }?.let { "Directed by ${it.joinToString(", ")}" },
            w.takeIf { it.isNotEmpty() }?.let { "Written by ${it.joinToString(", ")}" },
        )
        return parts.takeIf { it.isNotEmpty() }?.joinToString(" \u00b7 ")
    }
}
