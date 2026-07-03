package com.khouch.tv.data.model

import androidx.compose.runtime.Immutable
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement

// Compose stability story:
// These models are deserialized once per network response and never
// mutated in place — `data class` with `val` fields. We annotate the
// frequently-rendered ones @Immutable so Compose's smart-skipping can
// avoid recomposition when reference equality holds. `List<X>` fields
// would otherwise mark the whole class @Unstable (List is mutable in
// Kotlin's eyes) and force re-render on every parent recomposition.
//
// `@Immutable` is a contract — these classes promise their values
// (and the values inside any List) never change after construction.
// We do honor it: the home payload and rail items are replaced via
// new instances rather than mutated.

@Serializable
data class LoginRequest(val user: String, val pass: String)

@Serializable
data class LoginResponse(val ok: Boolean, val next: String? = null, val error: String? = null)

@Serializable
data class ProfilesResponse(
    val profiles: List<Profile>,
    val avatars: List<String> = emptyList(),
)

@Serializable
data class Profile(
    val id: String,
    val nick: String,
    val avatar: String? = null,
    val kidsBirthYear: Int? = null,
)

@Serializable
data class SelectProfileRequest(val id: String)

@Serializable
data class OkResponse(val ok: Boolean)

@Serializable
@Immutable
data class Category(
    @SerialName("category_id") val categoryId: String,
    @SerialName("category_name") val categoryName: String,
    @SerialName("parent_id") val parentId: Int? = null,
)

@Serializable
data class IndexStatus(
    val total: Int = 0,
    val done: Int = 0,
    val ready: Boolean = false,
)

@Serializable
data class UserState(
    // Long, not Int: the Disk media library uses hash-based ids that
    // overflow Int32 (e.g. 3357477446856853). The web client writes
    // those into recents/favorites; a List<Int> here throws during
    // bootstrap deser and takes the WHOLE userState (and the live
    // index load gated behind it) down with it.
    val favorites: Map<String, List<Long>> = emptyMap(),
    val myList: Map<String, List<Long>> = emptyMap(),
    val recents: Map<String, List<Long>> = emptyMap(),
    val watched: List<String> = emptyList(),
    // Server's lastEpisode is `{ seriesId: { episode_id, season, … } }`,
    // not a flat int. Held as raw JSON; readers parse on demand.
    val lastEpisode: Map<String, JsonElement> = emptyMap(),
    // Progress is `{ "mode:id": { p, d, t } }`. We hold it as raw JSON
    // because the server's `t` field is sometimes a long, sometimes a
    // string, and kotlinx-serialization with strict types breaks the
    // whole bootstrap deser otherwise. ProgressEntry is the projected
    // view that downstream consumers should use via `progressFor`.
    val progress: Map<String, JsonElement> = emptyMap(),
    val filter: FilterState? = null,
    val theme: String = "netflix",
    val remoteEnabled: Boolean = false,
)

@Serializable
@Immutable
data class ProgressEntry(
    val p: Double = 0.0,       // position in seconds
    val d: Double = 0.0,       // duration in seconds
    val t: Long = 0,           // updated-at ms
)

@Serializable
data class FilterState(
    val onboarded: Boolean = false,
    val groups: Map<String, List<String>> = emptyMap(),
)

@Serializable
data class BootstrapResponse(
    val account: JsonElement? = null,
    val categories: Map<String, List<Category>> = emptyMap(),
    val index: Map<String, IndexStatus> = emptyMap(),
    val profile: Profile? = null,
    val userState: UserState? = null,
    // Server's lastPlayed has mixed-type leaves — kept as raw JSON.
    val lastPlayed: JsonElement? = null,
    // Authoritative chip-filter + kids-cert configuration. When
    // present, this is the source of truth — the client's hardcoded
    // GROUPS / cert thresholds become fallback-only. Adding a new
    // language / region / genre or shifting an age threshold is then
    // a server-only change.
    val filterConfig: FilterConfig? = null,
)

@Serializable
@Immutable
data class FilterConfig(
    val groups: List<FilterGroup> = emptyList(),
    val syntheticTags: List<String> = emptyList(),
    val nonEntertainmentTags: List<String> = emptyList(),
    val kidsCertTiers: List<KidsCertTier> = emptyList(),
)

@Serializable
@Immutable
data class FilterGroup(
    val key: String,
    val label: String,
    // "language" | "country" | "genre" | "other"
    val kind: String = "other",
)

@Serializable
data class KidsCertTier(
    val minAge: Int = 0,
    val add: List<String> = emptyList(),
)

@Serializable
@Immutable
data class Stream(
    val id: Int,
    val name: String,
    val icon: String? = null,
    @SerialName("category_id") val categoryId: String? = null,
    val year: String? = null,
    val rating: String? = null,
    val plot: String? = null,
    val container: String? = null,
    @SerialName("epg_channel_id") val epgChannelId: String? = null,
    val added: String? = null,
    // Pre-computed by the server-side tagger (CHANNEL_GROUPS + regional
    // defaults + XX:-prefix layer + pre-pipe genre). Chip filtering on
    // this client reduces to a Set.contains(key) lookup against this
    // array; no client-side regex needed when populated.
    val tags: List<String> = emptyList(),
)

@Serializable
data class IndexResponse(
    val total: Int = 0,
    val done: Int = 0,
    val ready: Boolean = false,
    val streams: List<Stream> = emptyList(),
)

@Serializable
data class StreamUrls(
    val direct: String? = null,
    val proxy: String? = null,
    val transcode: String? = null,
)

// Audio tracks probed server-side for a movie / series episode. The
// player surfaces these in an "Audio" picker; selecting a non-default
// track forces the transcode with `&at=<index>` so the chosen track is
// the one ffmpeg encodes. index 0 (or absent) = the default first track.
@Serializable
@Immutable
data class AudioTrack(
    val index: Int,
    val codec: String? = null,
    val channels: Int? = null,
    val lang: String? = null,
    val label: String? = null,
    val default: Boolean = false,
)

@Serializable
data class TracksResponse(
    val audioTracks: List<AudioTrack> = emptyList(),
)

@Serializable
data class HealthResponse(val ok: Boolean = true, val sha: String? = null)

// --- Server-prebuilt home (Movies/Series rails + hero) ---
//
// Replaces the per-mode 19.7 MB index download + client-side rail
// composition with a ~180 KB payload from /api/home/{mode}. Each
// item already carries a pre-sized TMDB poster URL so the home
// view doesn't fan out one /api/poster fetch per visible tile.

@Serializable
@Immutable
data class HomeResponse(
    val mode: String = "",
    val ready: Boolean = true,
    val hero: List<HeroItem> = emptyList(),
    val rails: List<HomeRail> = emptyList(),
)

@Serializable
@Immutable
data class HomeRail(
    val title: String = "",
    val total: Int = 0,
    val items: List<HomeItem> = emptyList(),
)

// Per-language collection (e.g. Hindi) — same rail/tile shape as
// /api/home, but rails are language-scoped and pre-ordered server-side
// (New This Week, 4K, per-year, per-genre, Older). No hero billboard.
@Serializable
@Immutable
data class CollectionResponse(
    val lang: String = "",
    val mode: String = "",
    val ready: Boolean = true,
    val rails: List<HomeRail> = emptyList(),
)

@Serializable
@Immutable
data class HomeItem(
    val id: Int,
    val name: String,
    val icon: String? = null,
    val year: String? = null,
    val poster: String? = null,
    @SerialName("us_cert") val usCert: String? = null,
    val tags: List<String> = emptyList(),
    // Container ext (mp4 / mkv / avi). Used to render the small
    // "MKV" badge on tiles that will go through the server's
    // transcoder so the user knows to expect a slower start.
    val container: String? = null,
    // Source audio channel count (2 / 6 / 8) when the server has
    // probed it. Drives the "5.1" / "7.1" badge on the tile so the
    // user can spot titles that'll exercise their home-theater setup.
    @SerialName("audio_channels") val audioChannels: Int? = null,
    @SerialName("audio_codec") val audioCodec: String? = null,
)

@Serializable
@Immutable
data class HeroItem(
    val id: Int,
    val name: String,
    val icon: String? = null,
    val year: String? = null,
    val plot: String? = null,
    val poster: String? = null,
    val backdrop: String? = null,
    val rating: Double? = null,
    val runtime: Int? = null,
    @SerialName("us_cert") val usCert: String? = null,
)

// --- Movie / Series detail endpoints ---

@Serializable
data class MovieInfoResponse(
    val info: JsonElement? = null,
    @SerialName("movie_data") val movieData: JsonElement? = null,
)

@Serializable
data class SeriesInfoResponse(
    val info: JsonElement? = null,
    val episodes: Map<String, List<Episode>> = emptyMap(),
    val seasons: List<Season>? = null,
)

@Serializable
@Immutable
data class Episode(
    val id: String,
    val title: String? = null,
    @SerialName("episode_num") val episodeNum: JsonElement? = null,
    val season: Int? = null,
    val info: JsonElement? = null,
    @SerialName("container_extension") val container: String? = null,
)

@Serializable
data class Season(
    @SerialName("season_number") val seasonNumber: Int = 0,
    val name: String? = null,
    @SerialName("episode_count") val episodeCount: Int? = null,
)

// --- TMDB enrichment ---

@Serializable
@Immutable
data class PosterResponse(
    @SerialName("tmdb_id") val tmdbId: Long? = null,
    @SerialName("tmdb_title") val tmdbTitle: String? = null,
    val poster: String? = null,
    val backdrop: String? = null,
    val plot: String? = null,
    val year: String? = null,
    val rating: Double? = null,
    @SerialName("vote_count") val voteCount: Long? = null,
    val popularity: Double? = null,
    val runtime: Int? = null,
    val genres: List<String> = emptyList(),
    val tagline: String? = null,
    @SerialName("original_language") val originalLanguage: String? = null,
    @SerialName("imdb_id") val imdbId: String? = null,
    @SerialName("us_cert") val usCert: String? = null,
    val collection: TmdbCollection? = null,
    val cast: List<TmdbCastMember> = emptyList(),
    val directors: List<String> = emptyList(),
    val keywords: List<String> = emptyList(),
    @SerialName("trailer_key") val trailerKey: String? = null,
    val reviews: List<TmdbReview> = emptyList(),
    val recommendations: List<Long> = emptyList(),
    val similar: List<Long> = emptyList(),
)

@Serializable
@Immutable
data class TmdbCollection(
    val id: Long,
    val name: String,
    @SerialName("poster_path") val posterPath: String? = null,
    @SerialName("backdrop_path") val backdropPath: String? = null,
)

@Serializable
@Immutable
data class TmdbCastMember(
    val name: String,
    val character: String? = null,
    val profile: String? = null,
)

@Serializable
data class TmdbReview(
    val author: String,
    val rating: Double? = null,
    val excerpt: String,
)

@Serializable
data class PersonCreditsResponse(
    val name: String,
    val person: TmdbPerson? = null,
    val items: PersonCreditsItems = PersonCreditsItems(),
)

@Serializable
data class TmdbPerson(
    val id: Long,
    val name: String,
    val profile: String? = null,
    @SerialName("known_for_department") val knownForDepartment: String? = null,
)

@Serializable
data class PersonCreditsItems(
    val movie: List<PersonCreditTile> = emptyList(),
    val series: List<PersonCreditTile> = emptyList(),
)

@Serializable
@Immutable
data class PersonCreditTile(
    val id: Int,
    val name: String,
    val icon: String? = null,
    val poster: String? = null,
    val year: String? = null,
    @SerialName("us_cert") val usCert: String? = null,
    val rating: Double? = null,
    val tags: List<String> = emptyList(),
    val container: String? = null,
    @SerialName("tmdb_id") val tmdbId: Long? = null,
    val character: String? = null,
)

@Serializable
data class StillsResponse(
    val stills: Map<String, String> = emptyMap(),
)

// --- Similar / "More Like This" ---
//
// The server returns a uniform `rails: List<SimilarRail>` for any
// movie or series detail. Each rail is already ordered, deduped,
// kid-cert / language-filtered, and capped at 20 items. UI just
// iterates rails[] and renders each. Empty rails are omitted server-
// side (min 5 items per rail per issue #45).
@Serializable
data class SimilarResponse(
    val ready: Boolean = true,
    val rails: List<SimilarRail> = emptyList(),
)

@Serializable
@Immutable
data class SimilarRail(
    // "collection" | "recommendations" | "director" | "similar".
    // Lets the client style or icon each rail differently if it wants;
    // not required for rendering.
    val kind: String = "",
    val title: String = "",
    val items: List<HomeItem> = emptyList(),
)

// --- EPG ---

// The Khouch server normalizes the panel's raw EPG into its own
// shape: `{ stream_id, programs: [ {title, description, start_ts,
// stop_ts} ] }`. Titles arrive already base64-decoded, so we don't
// need to handle that on the client.
@Serializable
data class EpgResponse(
    @SerialName("stream_id") val streamId: String? = null,
    val programs: List<EpgEntry> = emptyList(),
)

@Serializable
@Immutable
data class EpgEntry(
    val title: String? = null,
    val description: String? = null,
    @SerialName("start_ts") val startTs: Long? = null,
    @SerialName("stop_ts") val stopTs: Long? = null,
)

// --- Mutations ---

// Server expects `{position, duration}` (matches web client at
// public/app.js postProgress). Storage shape on disk uses `{p, d, t}`,
// but the request body is the verbose form. Sending `{p, d}` here
// returned a 400 silently and every series progress post was lost —
// movies happened to be saved via the web client so the bug masked
// itself until series episodes started failing to resume.
@Serializable
data class ProgressUpdate(
    val position: Double,
    val duration: Double,
)

@Serializable
data class UserStatePatch(
    val favorites: Map<String, List<Long>>? = null,
    val myList: Map<String, List<Long>>? = null,
    val recents: Map<String, List<Long>>? = null,
    val watched: List<String>? = null,
    val lastEpisode: Map<String, JsonElement>? = null,
    val theme: String? = null,
    val filter: FilterState? = null,
)
