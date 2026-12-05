package com.khouch.core.data.api

import com.khouch.core.data.model.BootstrapResponse
import com.khouch.core.data.model.EpgResponse
import com.khouch.core.data.model.HealthResponse
import com.khouch.core.data.model.IndexResponse
import com.khouch.core.data.model.LoginRequest
import com.khouch.core.data.model.LoginResponse
import com.khouch.core.data.model.MovieInfoResponse
import com.khouch.core.data.model.OkResponse
import com.khouch.core.data.model.PosterResponse
import com.khouch.core.data.model.ProfilePatch
import com.khouch.core.data.model.ProfilePatchResponse
import com.khouch.core.data.model.ProfilesResponse
import com.khouch.core.data.model.ProgressUpdate
import com.khouch.core.data.model.SelectProfileRequest
import com.khouch.core.data.model.SeriesInfoResponse
import com.khouch.core.data.model.StillsResponse
import com.khouch.core.data.model.StreamUrls
import com.khouch.core.data.model.UserStatePatch
import kotlinx.serialization.json.JsonElement
import retrofit2.http.Body
import retrofit2.http.DELETE
import retrofit2.http.GET
import retrofit2.http.Headers
import retrofit2.http.PATCH
import retrofit2.http.POST
import retrofit2.http.PUT
import retrofit2.http.Path
import retrofit2.http.Query

// Full /api/* surface consumed by the TV app. Keep in lockstep with
// iptv-webui/server.js — any added or changed endpoint over there
// must be reflected here in the same PR (per the CLAUDE.md rule).
interface KhouchApi {

    @GET("healthz")
    suspend fun health(): HealthResponse

    // --- Auth ---

    @Headers("Accept: application/json")
    @POST("api/login")
    suspend fun login(@Body body: LoginRequest): LoginResponse

    @Headers("Accept: application/json")
    @POST("api/logout")
    suspend fun logout(): OkResponse

    // Parental PIN: lock again, ask whether it lapsed, keep it alive while playing.
    @POST("api/profile/lock")
    suspend fun lockProfile()

    @GET("api/profile/status")
    suspend fun profileStatus(): ProfileStatus

    @POST("api/profile/keepalive")
    suspend fun profileKeepalive()

    // Open a locked profile with this phone's fingerprint key.
    @POST("api/profile/fingerprint")
    suspend fun profileAddKey(@Body body: ProfileKeyRequest): UnlockKeyResponse

    @POST("api/profile/fingerprint/challenge")
    suspend fun profileChallenge(@Body body: ProfileChallengeRequest): ProfileChallenge

    @Headers("Accept: application/json")
    @POST("api/profile/fingerprint/unlock")
    suspend fun profileFingerprintUnlock(@Body body: ProfileFingerprintUnlock): OkResponse

    // Approve a TV's PIN screen from here.
    @GET("api/unlock/pending")
    suspend fun unlockPending(@Query("id") id: String? = null): UnlockPending

    @POST("api/unlock/approve")
    suspend fun unlockApprove(@Body body: UnlockApproval)

    @POST("api/unlock/devices")
    suspend fun unlockAddKey(@Body body: UnlockKeyRequest): UnlockKeyResponse

    @DELETE("api/unlock/devices/{keyId}")
    suspend fun unlockRemoveKey(@Path("keyId") keyId: String)

    @GET("api/profiles")
    suspend fun profiles(): ProfilesResponse

    // Per-profile settings (autoplay); the profile must be owned by this account.
    @PATCH("api/profiles/{id}")
    suspend fun updateProfile(@Path("id") id: String, @Body body: ProfilePatch): ProfilePatchResponse

    @Headers("Accept: application/json")
    @POST("api/profile/select")
    suspend fun selectProfile(@Body body: SelectProfileRequest): OkResponse

    // --- Catalog ---

    @GET("api/bootstrap")
    suspend fun bootstrap(): BootstrapResponse

    @GET("api/index/{mode}")
    suspend fun modeIndex(@Path("mode") mode: String): IndexResponse

    // Server-prebuilt home payload: hero + rails for the active
    // profile. Replaces the giant index download on Movies / Series.
    @GET("api/home/{mode}")
    suspend fun home(@Path("mode") mode: String): com.khouch.core.data.model.HomeResponse

    // One rail's full "See all" list (rail order), as a home payload with only
    // that rail; empty rails = no such rail.
    @GET("api/home/{mode}")
    suspend fun homeRail(@Path("mode") mode: String, @Query("rail") rail: String): com.khouch.core.data.model.HomeResponse

    // Server-prebuilt per-language collection (rails scoped to one
    // title language, e.g. lang=hindi, mode=movie|series). Same rail
    // shape as /api/home/{mode}.
    @GET("api/collection/{lang}/{mode}")
    suspend fun collection(
        @Path("lang") lang: String,
        @Path("mode") mode: String,
    ): com.khouch.core.data.model.CollectionResponse

    @GET("api/{mode}/info/{id}")
    suspend fun movieOrSeriesInfo(
        @Path("mode") mode: String,
        @Path("id") id: Int,
    ): MovieInfoResponse

    // Per-category stream list, used by phone's "See all" view.
    // Server already applies kid-cert + title-language filtering for
    // the active profile, so the response is safe to render directly.
    @GET("api/{mode}/streams")
    suspend fun streamsByCategory(
        @Path("mode") mode: String,
        @Query("category_id") categoryId: String,
    ): List<com.khouch.core.data.model.Stream>

    @GET("api/series/info/{id}")
    suspend fun seriesInfo(@Path("id") id: Int): SeriesInfoResponse

    // Title link target for the active profile; 404 = unknown or not allowed.
    @GET("api/open/{type}/{id}")
    suspend fun openTitle(@Path("type") type: String, @Path("id") id: Long): com.khouch.core.data.model.OpenTitle

    // Episode list for a disk series-group tile (HomeItem.isSeriesGroup).
    @GET("api/disk/series/{id}")
    suspend fun diskSeriesInfo(@Path("id") id: Long): com.khouch.core.data.model.DiskSeriesInfo

    // Server wraps the array as `{ q, count, results }` — receive the
    // raw envelope and pull the `results` field in the repo. Declaring
    // JsonArray here failed deserialization silently and made every
    // search return zero matches.
    @GET("api/search/{mode}")
    suspend fun search(
        @Path("mode") mode: String,
        @Query("q") q: String,
    ): JsonElement

    // Cross-mode unified search. Returns three lists of HomeItem-shaped
    // results (with TMDB poster URLs inline). Same endpoint the web
    // header search box calls.
    @GET("api/search/all")
    suspend fun searchAll(
        @Query("q") q: String,
        @Query("limit") limit: Int = 30,
        // 1 = one tile per title with its language/quality `variants`
        // (docs/VARIANTS.md). Older servers ignore it.
        @Query("group") group: Int = 1,
    ): com.khouch.core.data.model.SearchAllResponse

    // --- TMDB enrichment ---

    @GET("api/poster/{mode}/{id}")
    suspend fun poster(@Path("mode") mode: String, @Path("id") id: Int): PosterResponse

    @GET("api/poster/series/{id}/season/{n}")
    suspend fun seasonStills(@Path("id") id: Int, @Path("n") seasonNum: Int): StillsResponse

    // "More from <actor/director>" — resolves the name to a TMDB
    // person_id and returns their filmography intersected with the
    // local catalog. Used by the cast strip on detail screens.
    @GET("api/person/credits")
    suspend fun personCredits(
        @retrofit2.http.Query("name") name: String,
    ): com.khouch.core.data.model.PersonCreditsResponse

    // "More Like This" rails for a movie/series detail screen. Server
    // returns a uniform { ready, rails: [{kind, title, items}] } shape
    // — rails are already ordered, deduped, filtered, capped. Client
    // iterates rails[] and renders each.
    @GET("api/similar/{mode}/{id}")
    suspend fun similar(
        @Path("mode") mode: String,
        @Path("id") id: Int,
    ): com.khouch.core.data.model.SimilarResponse

    // --- Netflix-style extras (iptv-webui docs/NETFLIX_FEATURES.md) ---

    // Seek-bar preview frames; ids: movie stream / series EPISODE / disk file.
    @GET("api/trickplay/{mode}/{id}")
    suspend fun trickplay(@Path("mode") mode: String, @Path("id") id: Long): com.khouch.core.playback.TrickplayInfo

    // Skip intro / credits markers (same ids as trickplay).
    @GET("api/markers/{mode}/{id}")
    suspend fun markers(@Path("mode") mode: String, @Path("id") id: Long): com.khouch.core.playback.SkipMarkers

    // One TMDB collection's titles, release order.
    @GET("api/collections/{id}")
    suspend fun collectionDetail(@Path("id") id: Long): com.khouch.core.data.model.CollectionDetail

    // Episode stills + this profile's per-episode progress (series id / disk series-group id).
    @GET("api/episodes/{mode}/{id}")
    suspend fun episodes(@Path("mode") mode: String, @Path("id") id: Long): com.khouch.core.data.model.EpisodesResponse

    // --- Stream URLs ---

    @GET("api/stream/{mode}/{id}.{ext}")
    suspend fun streamUrls(
        @Path("mode") mode: String,
        @Path("id") id: Long,
        @Path("ext") ext: String,
        // Source-side anchor in seconds: the server starts the HLS transcode
        // at this offset (playlist 0:00 == source t). Null = from the start.
        @retrofit2.http.Query("t") t: Int? = null,
        // Series episodes: the parent series id, so the server can pick the
        // show's original-language audio track (docs/AUDIO_TRACKS.md).
        @retrofit2.http.Query("series") series: Int? = null,
    ): StreamUrls

    // Language/quality copies of one title, for a detail page's "Watch in"
    // picker (iptv-webui docs/VARIANTS.md). Kids: empty list.
    @GET("api/variants/{mode}/{id}")
    suspend fun variants(
        @Path("mode") mode: String,
        @Path("id") id: Long,
    ): com.khouch.core.variants.VariantsResponse

    // Languages the server can serve as WebVTT for a title (empty = none
    // known). Series pass the series id plus ?season=&episode=.
    @GET("api/subtitles/{mode}/{id}")
    suspend fun subtitles(
        @Path("mode") mode: String,
        @Path("id") id: Long,
        @retrofit2.http.Query("season") season: Int? = null,
        @retrofit2.http.Query("episode") episode: Int? = null,
    ): List<com.khouch.core.playback.SubtitleEntry>

    // Stops the server's transcoder(s) for one title (every quality /
    // anchor variant). Used when a cast ends so the receiver's ffmpeg stops
    // holding the provider's single connection before the phone plays.
    @POST("api/transcode/stop")
    suspend fun transcodeStop(@Body body: com.khouch.core.data.model.TranscodeStopRequest): com.khouch.core.data.model.TranscodeStopResponse

    // Pause keep-alive (PauseKeepalive): refreshes this caller's EXISTING
    // session for a paused movie/episode/disk title. Response, not a body, so
    // a 410 (displaced) / 400 is a status, not an exception.
    @POST("api/stream/heartbeat")
    suspend fun streamHeartbeat(@Body body: com.khouch.core.data.model.HeartbeatRequest): retrofit2.Response<com.khouch.core.data.model.HeartbeatResponse>

    // Save to Disk (owner only): queue a stream-copy onto the server's Disk
    // library. Raw Response so a 4xx {error} body is read, not thrown away
    // (SaveToDisk.parseQueueResponse).
    @Headers("Accept: application/json")
    @POST("api/disk-download")
    suspend fun diskDownload(@Body body: com.khouch.core.disk.DiskQueueRequest): retrofit2.Response<okhttp3.ResponseBody>

    // mode + ids: every job for just those titles (uncapped); older servers ignore them.
    @GET("api/disk-download/jobs")
    suspend fun diskDownloadJobs(
        @Query("mode") mode: String? = null,
        @Query("ids") ids: String? = null,
    ): com.khouch.core.disk.DiskJobsResponse

    // Downloads v2 — server prepares a finished 720p MP4, then hands back
    // a signed URL for DownloadManager.
    @POST("api/download/prepare/{mode}/{id}")
    suspend fun downloadPrepare(
        @Path("mode") mode: String,
        @Path("id") id: Long,
    ): com.khouch.core.data.model.PrepareResponse

    @GET("api/download/status/{mode}/{id}")
    suspend fun downloadStatus(
        @Path("mode") mode: String,
        @Path("id") id: Long,
    ): com.khouch.core.data.model.PrepareResponse

    @DELETE("api/download/cache/{mode}/{id}")
    suspend fun downloadDeleteCache(
        @Path("mode") mode: String,
        @Path("id") id: Long,
    ): okhttp3.ResponseBody

    // Audio tracks the transcoder can select for a movie/series episode.
    // Player appends &at=<index> to the signed transcode URL to switch.
    @GET("api/tracks/{mode}/{id}.{ext}")
    suspend fun tracks(
        @Path("mode") mode: String,
        @Path("id") id: Long,
        @Path("ext") ext: String,
    ): com.khouch.core.data.model.TracksResponse

    // --- EPG ---

    // --- Rewind live TV (channels with tv_archive) ---
    @GET("api/catchup/{id}")
    suspend fun catchup(@Path("id") id: Long, @Query("start") start: Long): com.khouch.core.data.model.CatchupResponse

    @GET("api/catchup/{id}/programmes")
    suspend fun catchupProgrammes(@Path("id") id: Long): com.khouch.core.data.model.CatchupProgrammes

    @GET("api/epg/short/{streamId}")
    suspend fun epgShort(@Path("streamId") streamId: Int): EpgResponse

    // --- Live rescue + reminders ---

    @GET("api/live/alternates/{id}")
    suspend fun liveAlternates(@Path("id") id: Long, @Query("reason") reason: String): com.khouch.core.data.model.LiveAlternatesResponse

    @Headers("Accept: application/json")
    @POST("api/live/health/{id}")
    suspend fun liveHealth(@Path("id") id: Long, @Body body: com.khouch.core.data.model.LiveHealthBody): OkResponse

    @GET("api/reminders")
    suspend fun reminders(): com.khouch.core.data.model.RemindersResponse

    @POST("api/reminders")
    suspend fun createReminder(@Body body: com.khouch.core.data.model.CreateReminderRequest): com.khouch.core.data.model.RemindersResponse

    @DELETE("api/reminders/{id}")
    suspend fun deleteReminder(@Path("id") id: String): com.khouch.core.data.model.RemindersResponse

    @POST("api/reminders/{id}/ack")
    suspend fun ackReminder(@Path("id") id: String): com.khouch.core.data.model.RemindersResponse

    // --- Playback / state ---

    @Headers("Accept: application/json")
    @POST("api/play-event/{mode}/{id}")
    suspend fun playEvent(
        @Path("mode") mode: String,
        @Path("id") id: Long,
    ): OkResponse

    @Headers("Accept: application/json")
    @POST("api/progress/{mode}/{id}")
    suspend fun progress(
        @Path("mode") mode: String,
        @Path("id") id: Long,
        @Body body: ProgressUpdate,
    ): OkResponse

    @Headers("Accept: application/json")
    @PUT("api/user-state")
    suspend fun putUserState(@Body body: UserStatePatch): OkResponse

    // Remove one title from Continue Watching (recents + saved position;
    // series also lose the up-next flag). Idempotent.
    @Headers("Accept: application/json")
    @DELETE("api/user-state/recents/{mode}/{id}")
    suspend fun deleteRecentItem(@Path("mode") mode: String, @Path("id") id: Long): OkResponse

    // --- Match alerts + movie night ---
    @Headers("Accept: application/json")
    @GET("api/match-alerts")
    suspend fun matchAlerts(): com.khouch.core.data.model.MatchAlertsResponse

    @Headers("Accept: application/json")
    @POST("api/match-alerts/follows")
    suspend fun followMatch(@Body body: com.khouch.core.data.model.FollowRequest): com.khouch.core.data.model.MatchAlertsResponse

    @Headers("Accept: application/json")
    @DELETE("api/match-alerts/follows/{id}")
    suspend fun unfollowMatch(@Path("id") id: String): com.khouch.core.data.model.MatchAlertsResponse

    @Headers("Accept: application/json")
    @GET("api/movie-night/options")
    suspend fun movieNightOptions(): com.khouch.core.data.model.MovieNightOptions

    @Headers("Accept: application/json")
    @POST("api/movie-night")
    suspend fun movieNight(@Body body: com.khouch.core.data.model.MovieNightRequest): com.khouch.core.data.model.MovieNightResponse

    // --- Notify me + TMDB titles the catalog lacks (iptv-webui lib/notify-me.js) ---
    @Headers("Accept: application/json")
    @GET("api/notify-me")
    suspend fun notifyMe(): com.khouch.core.data.model.NotifyMeResponse

    @Headers("Accept: application/json")
    @POST("api/notify-me")
    suspend fun addNotifyMe(@Body body: com.khouch.core.data.model.NotifyMeRequest): com.khouch.core.data.model.NotifyMeResponse

    @Headers("Accept: application/json")
    @DELETE("api/notify-me/{kind}/{tmdbId}")
    suspend fun removeNotifyMe(@Path("kind") kind: String, @Path("tmdbId") tmdbId: Long): com.khouch.core.data.model.NotifyMeResponse

    @Headers("Accept: application/json")
    @GET("api/tmdb-title/{kind}/{tmdbId}")
    suspend fun tmdbTitle(@Path("kind") kind: String, @Path("tmdbId") tmdbId: Long): com.khouch.core.data.model.TmdbCard

    @Headers("Accept: application/json")
    @GET("api/search/elsewhere")
    suspend fun searchElsewhere(@Query("q") q: String): com.khouch.core.data.model.ElsewhereResponse

    // --- Phone as remote + continue on another device (com.khouch.core.remote) ---
    @Headers("Accept: application/json")
    @POST("api/remote/sync")
    suspend fun remoteSync(@Body body: kotlinx.serialization.json.JsonObject): com.khouch.core.remote.RemoteSyncResponse

    @Headers("Accept: application/json")
    @POST("api/remote/bye")
    suspend fun remoteBye(@Body body: com.khouch.core.remote.RemoteByeRequest): retrofit2.Response<Unit>

    @Headers("Accept: application/json")
    @GET("api/remote/devices")
    suspend fun remoteDevices(): com.khouch.core.remote.RemoteDevicesResponse

    @Headers("Accept: application/json")
    @POST("api/remote/play")
    suspend fun remotePlay(@Body body: com.khouch.core.remote.RemotePlayRequest): retrofit2.Response<Unit>

    @Headers("Accept: application/json")
    @POST("api/remote/command")
    suspend fun remoteCommand(@Body body: com.khouch.core.remote.RemoteCommandRequest): retrofit2.Response<Unit>

    @Headers("Accept: application/json")
    @GET("api/remote/handoff")
    suspend fun handoff(@retrofit2.http.Query("deviceId") deviceId: String): com.khouch.core.remote.HandoffResponse

    @Headers("Accept: application/json")
    @POST("api/remote/handoff/take")
    suspend fun handoffTake(@Body body: com.khouch.core.remote.HandoffTakeRequest): retrofit2.Response<com.khouch.core.remote.HandoffTaken>
}
