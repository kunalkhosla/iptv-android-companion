package com.khouch.tv.data.api

import com.khouch.tv.data.model.BootstrapResponse
import com.khouch.tv.data.model.EpgResponse
import com.khouch.tv.data.model.HealthResponse
import com.khouch.tv.data.model.IndexResponse
import com.khouch.tv.data.model.LoginRequest
import com.khouch.tv.data.model.LoginResponse
import com.khouch.tv.data.model.MovieInfoResponse
import com.khouch.tv.data.model.OkResponse
import com.khouch.tv.data.model.PosterResponse
import com.khouch.tv.data.model.ProfilePatch
import com.khouch.tv.data.model.ProfilePatchResponse
import com.khouch.tv.data.model.ProfilesResponse
import com.khouch.tv.data.model.ProgressUpdate
import com.khouch.tv.data.model.SelectProfileRequest
import com.khouch.tv.data.model.SeriesInfoResponse
import com.khouch.tv.data.model.StillsResponse
import com.khouch.tv.data.model.StreamUrls
import com.khouch.tv.data.model.UserStatePatch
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

    // Unlock this TV's PIN screen from a phone (iptv-webui docs/PROFILE_PIN.md).
    @POST("api/unlock/request")
    suspend fun unlockRequest(@Body body: UnlockAsk): UnlockTicket

    @POST("api/unlock/poll")
    suspend fun unlockPoll(@Body body: UnlockRef): UnlockPoll

    @POST("api/unlock/cancel")
    suspend fun unlockCancel(@Body body: UnlockRef)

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
    suspend fun home(@Path("mode") mode: String): com.khouch.tv.data.model.HomeResponse

    // One rail's full "See all" list; empty rails = no such rail.
    @GET("api/home/{mode}")
    suspend fun homeRail(@Path("mode") mode: String, @Query("rail") rail: String): com.khouch.tv.data.model.HomeResponse

    // Server-prebuilt per-language collection (rails of one language,
    // e.g. Hindi). Same tile shape as /api/home/{mode}; CAM excluded
    // server-side.
    @GET("api/collection/{lang}/{mode}")
    suspend fun collection(
        @Path("lang") lang: String,
        @Path("mode") mode: String,
    ): com.khouch.tv.data.model.CollectionResponse

    @GET("api/{mode}/info/{id}")
    suspend fun movieOrSeriesInfo(
        @Path("mode") mode: String,
        @Path("id") id: Int,
    ): MovieInfoResponse

    // Single-item lookup. Cheap (~200 B) — replaces the 15 MB index
    // download for the detail screens' title/icon seed.
    @GET("api/{mode}/item/{id}")
    suspend fun item(
        @Path("mode") mode: String,
        @Path("id") id: Long,
    ): com.khouch.tv.data.model.Stream

    @GET("api/series/info/{id}")
    suspend fun seriesInfo(@Path("id") id: Int): SeriesInfoResponse

    // Episode list for a disk series-group tile (HomeItem.isSeriesGroup).
    @GET("api/disk/series/{id}")
    suspend fun diskSeriesInfo(@Path("id") id: Long): com.khouch.tv.data.model.DiskSeriesInfo

    // Server wraps the array as `{ q, count, results }` — receive the
    // raw envelope and pull the `results` field in the repo. Declaring
    // JsonArray here failed deserialization silently and made every
    // search return zero matches.
    @GET("api/search/{mode}")
    suspend fun search(
        @Path("mode") mode: String,
        @Query("q") q: String,
    ): JsonElement

    // --- TMDB enrichment ---

    @GET("api/poster/{mode}/{id}")
    suspend fun poster(@Path("mode") mode: String, @Path("id") id: Int): PosterResponse

    @GET("api/poster/series/{id}/season/{n}")
    suspend fun seasonStills(@Path("id") id: Int, @Path("n") seasonNum: Int): StillsResponse

    // People matching a search query (the title rows come from search/{mode},
    // which already folds a strongly named person's titles in).
    @GET("api/search/people")
    suspend fun searchPeople(@Query("q") q: String): com.khouch.tv.data.model.SearchPeopleResponse

    @GET("api/person/credits")
    suspend fun personCredits(
        @retrofit2.http.Query("name") name: String,
    ): com.khouch.tv.data.model.PersonCreditsResponse

    // "More Like This" rails for a movie/series detail screen. Server
    // returns a uniform { ready, rails: [{kind, title, items}] } shape
    // — rails are already ordered, deduped, filtered, capped. Client
    // iterates rails[] and renders each.
    // --- Netflix-style extras (iptv-webui docs/NETFLIX_FEATURES.md) ---

    // Seek-bar preview frames; ids: movie stream / series EPISODE / disk file.
    @GET("api/trickplay/{mode}/{id}")
    suspend fun trickplay(@Path("mode") mode: String, @Path("id") id: Long): com.khouch.tv.playback.TrickplayInfo

    // Skip intro / credits markers (same ids as trickplay).
    @GET("api/markers/{mode}/{id}")
    suspend fun markers(@Path("mode") mode: String, @Path("id") id: Long): com.khouch.tv.playback.SkipMarkers

    // One TMDB collection's titles, release order.
    @GET("api/collections/{id}")
    suspend fun collectionDetail(@Path("id") id: Long): com.khouch.tv.data.model.CollectionDetail

    // Episode stills + this profile's per-episode progress (series id / disk series-group id).
    @GET("api/episodes/{mode}/{id}")
    suspend fun episodes(@Path("mode") mode: String, @Path("id") id: Long): com.khouch.tv.data.model.EpisodesResponse

    @GET("api/similar/{mode}/{id}")
    suspend fun similar(
        @Path("mode") mode: String,
        @Path("id") id: Int,
    ): com.khouch.tv.data.model.SimilarResponse

    // --- Stream URLs ---

    @GET("api/stream/{mode}/{id}.{ext}")
    suspend fun streamUrls(
        @Path("mode") mode: String,
        @Path("id") id: Long,
        @Path("ext") ext: String,
        // Source-side seek anchor in seconds. When > 0 the server
        // restarts ffmpeg at this offset so a fresh playlist begins
        // there — lets the client jump past the encoded edge of the
        // current transcode without waiting for ffmpeg to catch up.
        @retrofit2.http.Query("t") t: Int? = null,
        // Audio mode the transcoder should target. "surround" tells
        // the server to keep multi-channel (E-AC3 384k); omitted /
        // "stereo" → AAC 192k. See UserPrefs.audioMode.
        @retrofit2.http.Query("a") a: String? = null,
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
    ): com.khouch.tv.variants.VariantsResponse

    // Audio tracks probed for a movie / series episode. Returns
    // { audioTracks: [{ index, codec, channels, lang, label, default }] }.
    // The player offers these in an "Audio" picker; selecting one rides
    // on the signed transcode URL as `&at=<index>` (unsigned, like `&q`).
    @GET("api/tracks/{mode}/{id}.{ext}")
    suspend fun tracks(
        @Path("mode") mode: String,
        @Path("id") id: Long,
        @Path("ext") ext: String,
    ): com.khouch.tv.data.model.TracksResponse

    // --- EPG ---

    @POST("api/transcode/stop")
    suspend fun transcodeStop(@Body body: com.khouch.tv.data.model.TranscodeStopRequest): com.khouch.tv.data.model.TranscodeStopResponse

    // --- Rewind live TV (channels with tv_archive) ---
    @GET("api/catchup/{id}")
    suspend fun catchup(@Path("id") id: Long, @Query("start") start: Long): com.khouch.tv.data.model.CatchupResponse

    @GET("api/catchup/{id}/programmes")
    suspend fun catchupProgrammes(@Path("id") id: Long): com.khouch.tv.data.model.CatchupProgrammes

    @GET("api/epg/short/{streamId}")
    suspend fun epgShort(@Path("streamId") streamId: Int): EpgResponse

    // --- Live rescue + reminders ---

    @GET("api/live/alternates/{id}")
    suspend fun liveAlternates(@Path("id") id: Long, @Query("reason") reason: String): com.khouch.tv.data.model.LiveAlternatesResponse

    @Headers("Accept: application/json")
    @POST("api/live/health/{id}")
    suspend fun liveHealth(@Path("id") id: Long, @Body body: com.khouch.tv.data.model.LiveHealthBody): OkResponse

    // Tile previews (TilePreviewController): a short, lowest-priority preview of the
    // title stream. Response, so 409 busy / 403 / 503 are statuses, not exceptions.
    @GET("api/preview/{mode}/{id}")
    // A Call (not suspend): the repo awaits it cancellably and stops a sid that lands after cancel.
    // SkipCallbackExecutor: callbacks on the OkHttp thread, so a response that lands just as the
    // caller cancels is still delivered (and its sid stopped) instead of becoming "Canceled".
    @retrofit2.SkipCallbackExecutor
    fun tilePreview(@Path("mode") mode: String, @Path("id") id: Long): retrofit2.Call<com.khouch.tv.data.model.TilePreviewResponse>

    @POST("api/preview/stop")
    suspend fun stopTilePreview(@Body body: com.khouch.tv.data.model.TilePreviewStop): retrofit2.Response<okhttp3.ResponseBody>

    // Pause keep-alive (PauseKeepalive): refreshes this caller's EXISTING
    // session for a paused movie/episode/disk title. Response, not a body, so
    // a 410 (displaced) / 400 is a status, not an exception.
    @POST("api/stream/heartbeat")
    suspend fun streamHeartbeat(@Body body: com.khouch.tv.data.model.HeartbeatRequest): retrofit2.Response<com.khouch.tv.data.model.HeartbeatResponse>

    @GET("api/reminders")
    suspend fun reminders(): com.khouch.tv.data.model.RemindersResponse

    @POST("api/reminders")
    suspend fun createReminder(@Body body: com.khouch.tv.data.model.CreateReminderRequest): com.khouch.tv.data.model.RemindersResponse

    @DELETE("api/reminders/{id}")
    suspend fun deleteReminder(@Path("id") id: String): com.khouch.tv.data.model.RemindersResponse

    @POST("api/reminders/{id}/ack")
    suspend fun ackReminder(@Path("id") id: String): com.khouch.tv.data.model.RemindersResponse

    // --- Playback / state ---

    @Headers("Accept: application/json")
    @POST("api/play-event/{mode}/{id}")
    suspend fun playEvent(
        @Path("mode") mode: String,
        @Path("id") id: Long,
    ): OkResponse

    // Languages the server can serve as WebVTT (movies/series only).
    @GET("api/subtitles/{mode}/{id}")
    suspend fun subtitles(
        @Path("mode") mode: String,
        @Path("id") id: Long,
        @Query("season") season: Int? = null,
        @Query("episode") episode: Int? = null,
    ): List<com.khouch.tv.playback.SubtitleEntry>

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

    // Remove a single item from the merged Continue Watching rail
    // (#48) — wipes both recents[mode] and progress[mode:id] in one
    // call. Idempotent.
    @Headers("Accept: application/json")
    @DELETE("api/user-state/recents/{mode}/{id}")
    suspend fun deleteRecentItem(
        @Path("mode") mode: String,
        @Path("id") id: Long,
    ): OkResponse

    // Clear the whole Continue Watching list for a mode (#48). Wipes
    // recents[mode] AND every progress entry whose key starts with mode.
    @Headers("Accept: application/json")
    @DELETE("api/user-state/recents/{mode}")
    suspend fun deleteRecentsForMode(@Path("mode") mode: String): OkResponse

    // --- Match alerts + movie night ---
    @Headers("Accept: application/json")
    @GET("api/match-alerts")
    suspend fun matchAlerts(): com.khouch.tv.data.model.MatchAlertsResponse

    @Headers("Accept: application/json")
    @POST("api/match-alerts/follows")
    suspend fun followMatch(@Body body: com.khouch.tv.data.model.FollowRequest): com.khouch.tv.data.model.MatchAlertsResponse

    @Headers("Accept: application/json")
    @DELETE("api/match-alerts/follows/{id}")
    suspend fun unfollowMatch(@Path("id") id: String): com.khouch.tv.data.model.MatchAlertsResponse

    @Headers("Accept: application/json")
    @GET("api/movie-night/options")
    suspend fun movieNightOptions(): com.khouch.tv.data.model.MovieNightOptions

    @Headers("Accept: application/json")
    @POST("api/movie-night")
    suspend fun movieNight(@Body body: com.khouch.tv.data.model.MovieNightRequest): com.khouch.tv.data.model.MovieNightResponse

    // --- Notify me + TMDB titles the catalog lacks (iptv-webui lib/notify-me.js) ---
    @Headers("Accept: application/json")
    @GET("api/notify-me")
    suspend fun notifyMe(): com.khouch.tv.data.model.NotifyMeResponse

    @Headers("Accept: application/json")
    @POST("api/notify-me")
    suspend fun addNotifyMe(@Body body: com.khouch.tv.data.model.NotifyMeRequest): com.khouch.tv.data.model.NotifyMeResponse

    @Headers("Accept: application/json")
    @DELETE("api/notify-me/{kind}/{tmdbId}")
    suspend fun removeNotifyMe(@Path("kind") kind: String, @Path("tmdbId") tmdbId: Long): com.khouch.tv.data.model.NotifyMeResponse

    @Headers("Accept: application/json")
    @GET("api/tmdb-title/{kind}/{tmdbId}")
    suspend fun tmdbTitle(@Path("kind") kind: String, @Path("tmdbId") tmdbId: Long): com.khouch.tv.data.model.TmdbCard

    @Headers("Accept: application/json")
    @GET("api/search/elsewhere")
    suspend fun searchElsewhere(@Query("q") q: String): com.khouch.tv.data.model.ElsewhereResponse

    // --- Phone as remote + continue on another device (com.khouch.tv.remote) ---
    @Headers("Accept: application/json")
    @POST("api/remote/sync")
    suspend fun remoteSync(@Body body: kotlinx.serialization.json.JsonObject): com.khouch.tv.remote.RemoteSyncResponse

    @Headers("Accept: application/json")
    @POST("api/remote/bye")
    suspend fun remoteBye(@Body body: com.khouch.tv.remote.RemoteByeRequest): retrofit2.Response<Unit>

    @Headers("Accept: application/json")
    @GET("api/remote/devices")
    suspend fun remoteDevices(): com.khouch.tv.remote.RemoteDevicesResponse

    @Headers("Accept: application/json")
    @POST("api/remote/play")
    suspend fun remotePlay(@Body body: com.khouch.tv.remote.RemotePlayRequest): retrofit2.Response<Unit>

    @Headers("Accept: application/json")
    @POST("api/remote/command")
    suspend fun remoteCommand(@Body body: com.khouch.tv.remote.RemoteCommandRequest): retrofit2.Response<Unit>

    @Headers("Accept: application/json")
    @GET("api/remote/handoff")
    suspend fun handoff(@retrofit2.http.Query("deviceId") deviceId: String): com.khouch.tv.remote.HandoffResponse

    @Headers("Accept: application/json")
    @POST("api/remote/handoff/take")
    suspend fun handoffTake(@Body body: com.khouch.tv.remote.HandoffTakeRequest): retrofit2.Response<com.khouch.tv.remote.HandoffTaken>
}
