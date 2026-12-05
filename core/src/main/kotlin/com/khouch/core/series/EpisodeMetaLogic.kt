package com.khouch.core.series

import com.khouch.core.data.model.EpisodeMeta
import com.khouch.core.data.model.EpisodesResponse
import com.khouch.core.data.model.ProgressEntry
import kotlinx.serialization.json.JsonPrimitive

/** What an episode row shows beside its still: a progress bar and/or a watched check. */
data class EpisodeMark(val still: String?, val fraction: Float?, val watched: Boolean)

object EpisodeMetaLogic {
    /** Episode id (panel string or disk number) -> meta, from GET /api/episodes. */
    fun byId(r: EpisodesResponse?): Map<String, EpisodeMeta> {
        if (r == null) return emptyMap()
        val out = HashMap<String, EpisodeMeta>()
        for (s in r.seasons) for (e in s.episodes) {
            val id = (e.id as? JsonPrimitive)?.content?.trim().orEmpty()
            if (id.isNotEmpty()) out[id] = e
        }
        return out
    }

    /**
     * The row's mark. Server meta wins (still, progress, watched); without it
     * the locally known progress (userState mirror) still draws a bar.
     * [fallbackDurationSec] = the panel / disk runtime when the progress entry has none.
     */
    fun mark(meta: EpisodeMeta?, local: ProgressEntry?, fallbackDurationSec: Double?, fallbackStill: String?): EpisodeMark {
        val still = meta?.still?.takeIf { it.startsWith("https://") } ?: fallbackStill
        val watched = meta?.watched == true
        val fromServer = meta?.progress?.let { p ->
            p.pct?.takeIf { it > 0 }?.let { (it / 100.0) }
                ?: fraction(p.position, p.duration ?: meta.durationSecs ?: fallbackDurationSec)
        }
        // A watched episode the server dropped progress for: no stale local bar.
        val f = fromServer ?: if (watched && meta?.progress == null) null else local?.let { fraction(it.p, it.d.takeIf { d -> d > 0 } ?: meta?.durationSecs ?: fallbackDurationSec) }
        return EpisodeMark(still, f?.toFloat()?.coerceIn(0.02f, 1f), watched)
    }

    private fun fraction(pos: Double?, dur: Double?): Double? {
        if (pos == null || dur == null || pos <= 0 || dur <= 0) return null
        return (pos / dur).coerceAtMost(1.0)
    }
}
