package com.khouch.core.data.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

// Match alerts + movie night (iptv-webui docs/MATCH_ALERTS.md, docs/MOVIE_NIGHT.md).

@Serializable
data class MatchFollow(val id: String, val label: String)

@Serializable
data class UpcomingMatch(
    val key: String,
    val title: String,
    @SerialName("start_ts") val startTs: Long,
    @SerialName("stop_ts") val stopTs: Long = 0,
    val live: Boolean = false,
    @SerialName("stream_id") val streamId: Long,
    val channel: String = "",
)

@Serializable
data class MatchAlertsResponse(
    val available: Boolean = false,
    val follows: List<MatchFollow> = emptyList(),
    val suggestions: List<String> = emptyList(),
    val upcoming: List<UpcomingMatch> = emptyList(),
)

@Serializable
data class FollowRequest(val label: String)

@Serializable
data class NightProfile(val id: String, val nick: String = "", val kid: Boolean = false)

@Serializable
data class NightLanguage(val code: String, val label: String)

@Serializable
data class MovieNightOptions(
    val profiles: List<NightProfile> = emptyList(),
    val active: String? = null,
    val languages: List<NightLanguage> = emptyList(),
    val runtimes: List<Int> = emptyList(),
)

@Serializable
data class MovieNightRequest(
    @SerialName("profile_ids") val profileIds: List<String>,
    @SerialName("max_runtime") val maxRuntime: Int? = null,
    val language: String? = null,
    val exclude: List<Long> = emptyList(),
)

@Serializable
data class NightPick(
    val id: Long,
    val name: String,
    val poster: String? = null,
    val year: String? = null,
    val runtime: Int? = null,
    val rating: Double? = null,
    @SerialName("us_cert") val usCert: String? = null,
    val genres: List<String> = emptyList(),
)

@Serializable
data class MovieNightResponse(val picks: List<NightPick> = emptyList(), val wrapped: Boolean = false)
