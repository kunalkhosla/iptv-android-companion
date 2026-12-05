package com.khouch.core.data.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** A shared title link, `/open/<movie|series|disk|live>/<id>` (iptv-webui docs/OPEN_LINKS.md). */
data class TitleLink(val type: String, val id: Long) {
    companion object {
        private val PATH = Regex("^/open/(movie|series|disk|live)/(\\d{1,17})/?$")

        /** [path] is the url's path; null when it is not a title link. */
        fun parse(path: String?): TitleLink? {
            val m = PATH.matchEntire(path ?: return null) ?: return null
            val (type, raw) = m.destructured
            val id = raw.toLongOrNull() ?: return null
            // Panel (movie / series) ids are Int in the detail screens.
            if (type != "disk" && id > Int.MAX_VALUE) return null
            return TitleLink(type, id)
        }
    }
}

/** `GET /api/open/{type}/{id}`: what the link points at, for the active profile. */
@Serializable
data class OpenTitle(
    val type: String,
    val id: Long,
    val name: String = "",
    val container: String? = null,
    @SerialName("isSeriesGroup") val isSeriesGroup: Boolean = false,
    // Live channel pages (/open/live/<id>): what is on and what is next.
    val now: OpenProgramme? = null,
    val next: OpenProgramme? = null,
)

@Serializable
data class OpenProgramme(val title: String = "", @SerialName("start_ts") val startTs: Long = 0)
