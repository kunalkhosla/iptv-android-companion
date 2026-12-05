package com.khouch.core.data.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement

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
    // Parental PIN: opening it takes one / it has its own.
    val locked: Boolean = false,
    val hasPin: Boolean = false,
    // Server-resolved autoplay setting (kids default to stopping after 2).
    val autoplay: AutoplaySetting? = null,
)

/**
 * Per-profile autoplay (iptv-webui docs/NETFLIX_FEATURES.md "Autoplay next
 * episode"): [next] = play the next episode on its own; [stopAfter] =
 * consecutive auto-played episodes before "Still watching?" (0 = never).
 */
@Serializable
data class AutoplaySetting(
    val next: Boolean = true,
    val stopAfter: Int = 3,
    val custom: Boolean = false,
)

@Serializable
data class AutoplayPatch(val next: Boolean, val stopAfter: Int)

@Serializable
data class ProfilePatch(val autoplay: AutoplayPatch)

@Serializable
data class ProfilePatchResponse(val ok: Boolean = false, val autoplay: AutoplaySetting? = null)

@Serializable
data class SelectProfileRequest(val id: String, val pin: String? = null)

@Serializable
data class OkResponse(val ok: Boolean)

@Serializable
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
    val feedback: Feedback = Feedback(),
)

// Explicit taste signal (tile/detail thumbs) — mutually exclusive
// per id, enforced client-side. Feeds the server's nightly "For You"
// taste-profile rebuild (up = positive signal, down = exclusion).
@Serializable
data class Feedback(
    val up: Map<String, List<Long>> = emptyMap(),
    val down: Map<String, List<Long>> = emptyMap(),
)

@Serializable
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
    // Present + enabled only for the owner's own session — regular
    // tenants never see a Disk section (server-enforced, this is just
    // what drives the tab's visibility client-side).
    val disk: DiskInfo? = null,
)

@Serializable
data class DiskInfo(
    val enabled: Boolean = false,
    val isOwner: Boolean = false,
    val count: Int = 0,
    val path: String? = null,
)

@Serializable
data class FilterConfig(
    val groups: List<FilterGroup> = emptyList(),
    val syntheticTags: List<String> = emptyList(),
    val nonEntertainmentTags: List<String> = emptyList(),
    val kidsCertTiers: List<KidsCertTier> = emptyList(),
)

@Serializable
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
data class Stream(
    // Long, not Int — disk-library media ids (SHA1-hash-derived) can be
    // up to 2^52 and overflow Int32. See HomeItem.id.
    val id: Long,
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
    // Live catch-up: tv_archive = 1 offers rewind over this many days.
    @SerialName("tv_archive") val tvArchive: Int = 0,
    @SerialName("tv_archive_duration") val tvArchiveDuration: Int = 0,
    val tags: List<String> = emptyList(),
    // Disk mode only: a synthetic tile grouping Save-to-Disk episodes
    // under one series (see HomeItem.isSeriesGroup). /api/{mode}/streams
    // (CategoryScreen's "See All") serializes the raw index entry, which
    // carries this field for disk — without it here, a category-browsed
    // disk series-group tile is indistinguishable from a plain disk movie.
    val isSeriesGroup: Boolean = false,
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
    // Server-side 720p ffmpeg pipe — preferred by the Android phone
    // downloader because the panel CDN's mid-file connection drops
    // get absorbed at the server, and the output is ~1 GB vs the
    // panel's 4–5 GB native bitrate.
    val download: String? = null,
    // Panel VOD: the audio track the transcode URL maps (the server's pick,
    // e.g. the original language; rides on the URL as &ap=N). Null on
    // servers that predate it. See AudioSelection.
    val audioTrack: Int? = null,
)

// Downloads v2: POST /api/download/prepare/{mode}/{id} and
// GET /api/download/status/{mode}/{id}. `state` is one of
// none|queued|waiting|running|failed|ready; `stage` is
// fetching|encoding|waiting-for-viewer; `url` is only set when ready.
@Serializable
data class PrepareResponse(
    val state: String = "none",
    val pct: Double = 0.0,
    val stage: String? = null,
    val bytes: Long = 0L,
    val error: String? = null,
    @SerialName("queue_position") val queuePosition: Int? = null,
    val size: Long? = null,
    val url: String? = null,
    // Why a job is not making progress: "viewer" = someone is watching and
    // the provider allows one connection. Absent on older servers (they only
    // send stage "waiting-for-viewer").
    @SerialName("waiting_for") val waitingFor: String? = null,
)

@Serializable
data class HealthResponse(val ok: Boolean = true)

// --- Audio tracks ---
//
// GET /api/tracks/{movie|series}/{id}.{ext} → the audio streams the
// server's transcoder can target. To play a chosen track, append
// `&at=<index>` to the signed transcode URL (forces transcode; `at`
// is outside the HMAC signature like `&q`). at=0 / absent = the
// default first track.
@Serializable
data class TracksResponse(
    val audioTracks: List<AudioTrack> = emptyList(),
    // The track the running transcode maps (server pick), when known.
    val currentTrack: Int? = null,
)

@Serializable
data class AudioTrack(
    val index: Int = 0,
    val codec: String? = null,
    val channels: Int? = null,
    val lang: String? = null,
    val label: String? = null,
    val default: Boolean = false,
)

// --- Server-prebuilt home (Movies/Series rails + hero) ---
//
// Replaces the per-mode 19.7 MB index download + client-side rail
// composition with a ~180 KB payload from /api/home/{mode}. Each
// item already carries a pre-sized TMDB poster URL so the home
// view doesn't fan out one /api/poster fetch per visible tile.

@Serializable
data class HomeResponse(
    val mode: String = "",
    val ready: Boolean = true,
    val hero: List<HeroItem> = emptyList(),
    val rails: List<HomeRail> = emptyList(),
    // Server-computed chip list for THIS profile + mode. Only
    // includes chip keys that actually appear in the rail items
    // (so kid profiles don't get irrelevant chips like "Tamil").
    // Empty list on older servers; the client falls back to its
    // filterConfig fallback in that case.
    val chips: List<ChipDef> = emptyList(),
    // Movie payload only: TMDB collections (Harry Potter, MCU...). Its tiles
    // are COLLECTIONS (open /api/collections/{id}), not titles, so it is not
    // a rail. iptv-webui docs/NETFLIX_FEATURES.md section 4.
    val collections: CollectionsResponse? = null,
    // Movie payload only: the movies + series Top 10 for the mixed Home tab.
    @SerialName("house_top10") val houseTop10: HomeRail? = null,
)

// GET /api/collections and HomeResponse.collections.
@Serializable
data class CollectionsResponse(
    val title: String = "",
    val total: Int = 0,
    val items: List<CollectionTile> = emptyList(),
)

@Serializable
data class CollectionTile(
    val id: Long,
    val name: String = "",
    val poster: String? = null,
    val backdrop: String? = null,
    val count: Int = 0,
    @SerialName("first_year") val firstYear: Int? = null,
    @SerialName("last_year") val lastYear: Int? = null,
)

// GET /api/collections/{id}: the titles in release order (title tiles,
// same shape as home tiles).
@Serializable
data class CollectionDetail(
    val id: Long = 0,
    val name: String = "",
    val poster: String? = null,
    val backdrop: String? = null,
    val count: Int = 0,
    @SerialName("first_year") val firstYear: Int? = null,
    @SerialName("last_year") val lastYear: Int? = null,
    val overview: String? = null,
    val items: List<CollectionItem> = emptyList(),
)

@Serializable
data class CollectionItem(
    val id: Long,
    val name: String = "",
    val icon: String? = null,
    val poster: String? = null,
    val year: String? = null,
    val rating: Double? = null,
    @SerialName("us_cert") val usCert: String? = null,
)

// GET /api/episodes/{series|disk}/{id}: per-episode still + this profile's
// progress / watched flag.
@Serializable
data class EpisodesResponse(
    val seasons: List<EpisodesSeason> = emptyList(),
)

@Serializable
data class EpisodesSeason(
    val season: Int = 0,
    // TMDB season name / overview / poster (omitted when unknown).
    val name: String? = null,
    val overview: String? = null,
    val poster: String? = null,
    val episodes: List<EpisodeMeta> = emptyList(),
)

@Serializable
data class EpisodeMeta(
    // Panel episode ids are strings, disk ids numbers: kept raw.
    val id: JsonElement? = null,
    val still: String? = null,
    @SerialName("duration_secs") val durationSecs: Double? = null,
    val progress: EpisodeProgress? = null,
    val watched: Boolean = false,
    // Richer info (iptv-webui docs/NETFLIX_FEATURES.md "Richer episode info").
    // All optional; nullable so a null from any server never fails the parse.
    val plot: String? = null,
    @SerialName("display_title") val displayTitle: String? = null,
    @SerialName("runtime_mins") val runtimeMins: Double? = null,
    val rating: Double? = null,
    @SerialName("air_date") val airDate: String? = null,
    val directors: List<String>? = null,
    val writers: List<String>? = null,
    @SerialName("guest_stars") val guestStars: List<GuestStar>? = null,
)

@Serializable
data class GuestStar(
    val name: String = "",
    val character: String? = null,
    val profile: String? = null,
)

@Serializable
data class EpisodeProgress(
    val position: Double? = null,
    val duration: Double? = null,
    val pct: Double? = null,
)

// Server-prebuilt language collection (e.g. Hindi): the same rail
// shape as /api/home/{mode} but scoped to one title language, with a
// Movies/Series sub-mode. Rails arrive pre-ordered (New This Week, 4K,
// per-year, per-genre, Older). CAM is excluded server-side.
@Serializable
data class CollectionResponse(
    val lang: String = "",
    val mode: String = "",
    val ready: Boolean = true,
    val rails: List<HomeRail> = emptyList(),
)

@Serializable
data class ChipDef(
    val key: String = "",
    val label: String = "",
    val kind: String = "other",
)

@Serializable
data class HomeRail(
    val title: String = "",
    // Full eligible item count for this rail (after server-side
    // kid-cert + title-language filtering, before the 12-item cap).
    // Lets the UI show "My List (87)" / "Action (134)" even when only
    // 12 tiles are surfaced. Defaults to items.size for backwards
    // compatibility against older servers that don't send the field.
    val total: Int = 0,
    // Server-set for per-category rails so the client can open a
    // "See all" view backed by /api/{mode}/streams?category_id=…
    // Null for user-curated rails (Continue Watching, My List,
    // Favorites, Recently Played).
    @SerialName("category_id") val categoryId: String? = null,
    val items: List<HomeItem> = emptyList(),
    // "Top 10 in your house": tiles carry a rank, drawn as a large numeral.
    val numbered: Boolean = false,
)

@Serializable
data class HomeItem(
    // Long, not Int — disk-library media ids (SHA1-hash-derived) can be
    // up to 2^52 and overflow Int32. kotlinx.serialization throws mid-
    // parse on the first oversized id (JsonDecodingException), which
    // aborts the WHOLE /api/home/disk response and — since the caller
    // wraps this in runCatching with no error surfaced — reads as a
    // silently empty Disk tab, not a crash. Confirmed live via logcat.
    val id: Long,
    val name: String,
    val icon: String? = null,
    val year: String? = null,
    val poster: String? = null,
    @SerialName("us_cert") val usCert: String? = null,
    val container: String? = null,
    val tags: List<String> = emptyList(),
    // Live search rows only: the EPG programme whose title matched
    // the query ("2026 fifa" → channel airing a World Cup match).
    val programme: SearchProgramme? = null,
    // Disk mode only: a synthetic tile grouping Save-to-Disk episodes
    // under one series (see iptv-webui's buildDiskIndex) — tapping this
    // opens the episode picker (GET /api/disk/series/:id) instead of
    // playing the id directly.
    val isSeriesGroup: Boolean = false,
    val episodeCount: Int? = null,
    // Search only: explicit dub-language marker ("hindi", "punjabi", …)
    // parsed server-side from the title's own "(Language)" suffix, null
    // for the bare/default entry. Search can return several same-poster
    // dub variants of one title side by side now (each in a language the
    // profile onboarded) — without this there's no way to tell two
    // otherwise-identical tiles apart short of the full title text.
    val dubLang: String? = null,
    // Search only (movie/series): language/quality copies of one title are
    // grouped server-side into ONE tile; id/name are the PRIMARY copy. See
    // iptv-webui docs/VARIANTS.md and com.khouch.core.variants.
    val lang: String? = null,
    val langName: String? = null,
    val langGuess: String? = null,
    val langGuessName: String? = null,
    val quality: String? = null,
    val variantCount: Int = 0,
    val variants: List<com.khouch.core.variants.TitleVariant> = emptyList(),
    // "New trailers" rail tiles only: the YouTube video key the server
    // can proxy as an mp4 via GET /api/trailer/{key}.mp4. Null elsewhere.
    @SerialName("trailer_key") val trailerKey: String? = null,
    // Series the profile follows: episodes added since it last opened / played
    // the show (server, iptv-webui lib/new-episodes.js). Null = none.
    @SerialName("new_episodes") val newEpisodes: Int? = null,
    // Live "On now" / "Tonight" tiles: what's airing ("Match · until 9:30 PM").
    val pickReason: String? = null,
    // Surround (iptv-webui docs/SURROUND.md): max source channels when known,
    // and the server's badge ("5.1" / "7.1" / "Atmos"), null for stereo/unknown.
    @SerialName("audio_channels") val audioChannels: Int? = null,
    @SerialName("audio_badge") val audioBadge: String? = null,
    // Panel rating: only on "See all" (?rail=) tiles.
    val rating: String? = null,
    // Client-side only: which payload (movie / series) this tile came from,
    // set when the mixed Home tab merges rails from both.
    @kotlinx.serialization.Transient val srcMode: String? = null,
    // Top 10 only: place (1..10), and the tile's mode in the movies + series list.
    val rank: Int? = null,
    val mode: String? = null,
)

@Serializable
data class SearchProgramme(
    val title: String = "",
    @SerialName("start_ts") val startTs: Long = 0,
    @SerialName("stop_ts") val stopTs: Long = 0,
)

@Serializable
data class SearchAllResponse(
    val q: String = "",
    val disk: List<HomeItem> = emptyList(),
    val movie: List<HomeItem> = emptyList(),
    val series: List<HomeItem> = emptyList(),
    val live: List<HomeItem> = emptyList(),
    // People the query names ({name, profile}); tapping one opens the Person
    // screen. peopleFirst: the query strongly names that person, so the
    // People row leads (their titles also lead Movies/Series).
    val people: List<TmdbCastMember> = emptyList(),
    val peopleFirst: Boolean = false,
)

// GET /api/disk/series/:id — episode list for a disk series-group tile.
// Its own clean shape (NOT a copy of Xtream's get_series_info tree) —
// disk has no real panel season data, just what the server inferred
// from filenames.
@Serializable
data class DiskSeriesInfo(
    val id: Long = 0,
    val name: String = "",
    val year: String? = null,
    val poster: String? = null,
    val backdrop: String? = null,
    val plot: String? = null,
    @SerialName("us_cert") val usCert: String? = null,
    val seasons: List<DiskSeason> = emptyList(),
    // Title logo art (full URL) if the server provides one; null → text.
    val logo: String? = null,
)

@Serializable
data class DiskSeason(
    val season: Int = 0,
    val episodes: List<DiskEpisode> = emptyList(),
)

@Serializable
data class DiskEpisode(
    val id: Long = 0,
    val episodeNum: Int = 0,
    val title: String = "",
    val container: String? = null,
    val durationSecs: Int? = null,
    val audioChannels: Int? = null,
)

@Serializable
data class HeroItem(
    val id: Long,
    val name: String,
    val icon: String? = null,
    val year: String? = null,
    val plot: String? = null,
    val poster: String? = null,
    val backdrop: String? = null,
    val rating: Double? = null,
    val runtime: Int? = null,
    @SerialName("us_cert") val usCert: String? = null,
    val isSeriesGroup: Boolean = false,
    val logo: String? = null,
    // Muted hero preview: the server's cached trailer clip
    // (/api/trailer/{key}/preview.mp4). Absent when the title has none.
    @SerialName("trailer_key") val trailerKey: String? = null,
    val preview: String? = null,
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
data class PosterResponse(
    @SerialName("tmdb_id") val tmdbId: Long? = null,
    @SerialName("tmdb_title") val tmdbTitle: String? = null,
    val poster: String? = null,
    val backdrop: String? = null,
    // Title logo art (transparent PNG, full URL); null when TMDB has none.
    val logo: String? = null,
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
    val trailer: TrailerInfo? = null,
    // Surround (docs/SURROUND.md): null = stereo / unknown.
    @SerialName("audio_channels") val audioChannels: Int? = null,
    @SerialName("audio_format") val audioFormat: String? = null,
    @SerialName("audio_badge") val audioBadge: String? = null,
)

@Serializable
data class TrailerInfo(
    val key: String? = null,
    val preview: String? = null,
    // Full trailer already on the server's disk: the preview answers at once.
    val cached: Boolean = false,
)

@Serializable
data class TmdbCollection(
    val id: Long,
    val name: String,
    @SerialName("poster_path") val posterPath: String? = null,
    @SerialName("backdrop_path") val backdropPath: String? = null,
    val poster: String? = null,
    val backdrop: String? = null,
    // Titles in the whole library; url is null when fewer than 2.
    val count: Int? = null,
    val url: String? = null,
)

@Serializable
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

// /api/person/credits response — "More from <actor>" view.
@Serializable
data class PersonCreditsResponse(
    val name: String,
    val person: TmdbPerson? = null,
    val items: PersonCreditsItems = PersonCreditsItems(),
    // Credits the catalog doesn't carry (Notify me); empty for kid profiles.
    val elsewhere: PersonCreditsElsewhere = PersonCreditsElsewhere(),
)

@Serializable
data class PersonCreditsElsewhere(
    val movie: List<TmdbCard> = emptyList(),
    val series: List<TmdbCard> = emptyList(),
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
data class EpgEntry(
    val title: String? = null,
    val description: String? = null,
    @SerialName("start_ts") val startTs: Long? = null,
    @SerialName("stop_ts") val stopTs: Long? = null,
)

// --- Live rescue + reminders (iptv-webui docs/LIVE_RESCUE.md, docs/REMINDERS.md) ---

@Serializable
data class LiveAlternate(
    val id: Long,
    val name: String = "",
    val quality: String? = null,
    val score: Double = 0.0,
)

@Serializable
data class LiveAlternatesResponse(
    val id: Long = 0,
    val floor: Double = 55.0,
    val alternates: List<LiveAlternate> = emptyList(),
)

@Serializable
data class LiveHealthBody(
    val ttffMs: Long? = null,
    val stalls: Int = 0,
    val stallMs: Long = 0,
    val reconnects: Int = 0,
    val watchedMs: Long = 0,
    val failed: Boolean = false,
    val reason: String = "end",
)

@Serializable
data class Reminder(
    val id: String,
    @SerialName("stream_id") val streamId: String,
    val channel: String = "",
    val title: String = "",
    @SerialName("start_ts") val startTs: Long = 0,
    @SerialName("stop_ts") val stopTs: Long = 0,
    val status: String = "pending",
    val note: String? = null,
)

@Serializable
data class RemindersResponse(
    val reminders: List<Reminder> = emptyList(),
    val due: List<Reminder> = emptyList(),
)

@Serializable
data class CreateReminderRequest(
    @SerialName("stream_id") val streamId: Long,
    val title: String,
    @SerialName("start_ts") val startTs: Long,
    @SerialName("stop_ts") val stopTs: Long,
)

// --- Mutations ---

// POST /api/transcode/stop. mode + id are always sent: without them the
// server stops EVERY transcoder.
@Serializable
data class TranscodeStopRequest(val mode: String, val id: Long)

@Serializable
data class TranscodeStopResponse(val ok: Boolean = false, val killed: Int = 0)

@Serializable
data class HeartbeatRequest(val mode: String, val id: Long)

@Serializable
data class HeartbeatResponse(val ok: Boolean = false, val kept: Boolean? = null, val reason: String? = null)

@Serializable
data class ProgressUpdate(
    // The server reads { position, duration } (400 "bad position" otherwise).
    @SerialName("position") val p: Double,
    @SerialName("duration") val d: Double,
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
    val feedback: Feedback? = null,
)

// --- Notify me (iptv-webui lib/notify-me.js) ---

@Serializable
data class NotifyLanded(val mode: String, val id: Long, val at: Long = 0)

@Serializable
data class NotifyEntry(
    @SerialName("tmdb_id") val tmdbId: Long,
    val kind: String,
    val title: String,
    val year: String? = null,
    val poster: String? = null,
    val landed: NotifyLanded? = null,
)

@Serializable
data class NotifyMeResponse(val items: List<NotifyEntry> = emptyList())

@Serializable
data class NotifyMeRequest(
    @SerialName("tmdb_id") val tmdbId: Long,
    val kind: String,
    val title: String,
    val year: String? = null,
    val poster: String? = null,
)

@Serializable
data class CatalogRef(val mode: String, val id: Long)

/** A TMDB title ("movie" / "tv") the catalog may not carry: search / person "Not on Khouch yet", GET /api/tmdb-title. */
@Serializable
data class TmdbCard(
    @SerialName("tmdb_id") val tmdbId: Long,
    val kind: String,
    val title: String,
    val year: String? = null,
    val date: String? = null,
    val poster: String? = null,
    val backdrop: String? = null,
    val overview: String? = null,
    val rating: Double? = null,
    val character: String? = null,
    val notify: Boolean = false,
    val genres: List<String> = emptyList(),
    val runtime: Int? = null,
    val seasons: Int? = null,
    @SerialName("in_catalog") val inCatalog: CatalogRef? = null,
)

@Serializable
data class ElsewhereResponse(val q: String = "", val results: List<TmdbCard> = emptyList())

// GET /api/catchup/{id}: `live` = the asked time is the live edge.
@Serializable
data class CatchupResponse(
    val live: Boolean = false,
    val url: String? = null,
    val start: Long = 0L,
)

@Serializable
data class CatchupProgramme(
    val title: String = "",
    val description: String = "",
    @SerialName("start_ts") val startTs: Long = 0L,
    @SerialName("stop_ts") val stopTs: Long = 0L,
)

@Serializable
data class CatchupProgrammes(val programmes: List<CatchupProgramme> = emptyList())
