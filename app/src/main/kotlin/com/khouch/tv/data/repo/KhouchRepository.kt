package com.khouch.tv.data.repo

import com.khouch.tv.data.api.ApiFactory
import com.khouch.tv.data.api.KhouchApi
import com.khouch.tv.data.auth.CredentialStore
import com.khouch.tv.data.auth.Credentials
import com.khouch.tv.data.auth.PersistentCookieJar
import com.khouch.tv.data.auth.SignInRecovery
import com.khouch.tv.data.model.BootstrapResponse
import com.khouch.tv.data.model.Category
import com.khouch.tv.data.model.EpgResponse
import com.khouch.tv.data.model.Feedback
import com.khouch.tv.data.model.IndexResponse
import com.khouch.tv.data.model.LoginRequest
import com.khouch.tv.data.model.LoginResponse
import com.khouch.tv.data.model.MovieInfoResponse
import com.khouch.tv.data.model.OkResponse
import com.khouch.tv.data.model.PosterResponse
import com.khouch.tv.data.model.Profile
import com.khouch.tv.data.model.ProfilesResponse
import com.khouch.tv.data.model.ProgressUpdate
import com.khouch.tv.data.model.SelectProfileRequest
import com.khouch.tv.data.model.SeriesInfoResponse
import com.khouch.tv.data.model.StillsResponse
import com.khouch.tv.data.model.Stream
import com.khouch.tv.data.model.StreamUrls
import com.khouch.tv.data.model.UserState
import com.khouch.tv.data.model.UserStatePatch
import com.khouch.tv.data.prefs.UserPrefs
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

class KhouchRepository(
    private val apiFactory: ApiFactory,
    private val cookieJar: PersistentCookieJar,
    private val userPrefs: UserPrefs,
    private val credentialStore: CredentialStore,
) {

    private suspend fun api(): KhouchApi = apiFactory.api(userPrefs.serverUrlOnce())

    // --- Response caches (survive navigation, cleared on profile switch / logout) ---

    private data class CacheEntry<T>(val value: T, val ts: Long = System.currentTimeMillis())

    private val HOME_TTL = 5 * 60 * 1000L
    private val DETAIL_TTL = 10 * 60 * 1000L

    private val homeCache = ConcurrentHashMap<String, CacheEntry<com.khouch.tv.data.model.HomeResponse>>()
    private val collectionCache = ConcurrentHashMap<String, CacheEntry<com.khouch.tv.data.model.CollectionResponse>>()
    private val posterCache = ConcurrentHashMap<String, CacheEntry<com.khouch.tv.data.model.PosterResponse>>()
    private val similarCache = ConcurrentHashMap<String, CacheEntry<com.khouch.tv.data.model.SimilarResponse>>()
    private val seriesInfoCache = ConcurrentHashMap<Int, CacheEntry<com.khouch.tv.data.model.SeriesInfoResponse>>()
    private val itemCache = ConcurrentHashMap<String, CacheEntry<Stream>>()

    private fun clearResponseCaches() {
        homeCache.clear()
        collectionCache.clear()
        posterCache.clear()
        similarCache.clear()
        seriesInfoCache.clear()
        itemCache.clear()
    }

    // Process-lifetime scope for fire-and-forget writes (progress,
    // recents) that need to outlive the ViewModel that triggered
    // them. Otherwise BACK from the player cancels the in-flight
    // POST /api/progress before it lands and the resume position
    // is lost.
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    // --- In-memory catalog state (loaded lazily, shared across screens) ---

    private val _categories = MutableStateFlow<Map<String, List<Category>>>(emptyMap())
    val categories: StateFlow<Map<String, List<Category>>> = _categories.asStateFlow()

    private val _streams = MutableStateFlow<Map<String, List<Stream>>>(emptyMap())
    val streams: StateFlow<Map<String, List<Stream>>> = _streams.asStateFlow()

    // Per-mode {streamId → Stream} lookup, derived from streams map.
    private val _byId = MutableStateFlow<Map<String, Map<Long, Stream>>>(emptyMap())
    val byId: StateFlow<Map<String, Map<Long, Stream>>> = _byId.asStateFlow()

    // Per-mode {category_id → List<Stream>} bucket. Built once when
    // the index loads so home rails don't have to scan all 58k movies
    // every time the user toggles a favorite. Without this the rebuild
    // cost is O(categories × streams) on every userState change, which
    // is what was making the TV browsing feel choppy.
    private val _byCategory = MutableStateFlow<Map<String, Map<String, List<Stream>>>>(emptyMap())
    val byCategory: StateFlow<Map<String, Map<String, List<Stream>>>> = _byCategory.asStateFlow()

    private val _profile = MutableStateFlow<Profile?>(null)
    val profile: StateFlow<Profile?> = _profile.asStateFlow()

    /** This device's subtitle look (Settings > Subtitles). */
    val subtitleStyle: kotlinx.coroutines.flow.Flow<com.khouch.tv.playback.SubtitleStyle> get() = userPrefs.subtitleStyle

    /** The active profile's autoplay setting (the server resolves kid defaults). */
    fun autoplay(): com.khouch.tv.data.model.AutoplaySetting =
        _profile.value?.autoplay ?: com.khouch.tv.data.model.AutoplaySetting()

    /** Saves the active profile's autoplay setting and mirrors the server's answer. */
    suspend fun setAutoplay(next: Boolean, stopAfter: Int) {
        val p = _profile.value ?: return
        val r = api().updateProfile(
            p.id,
            com.khouch.tv.data.model.ProfilePatch(com.khouch.tv.data.model.AutoplayPatch(next, stopAfter)),
        )
        val a = r.autoplay ?: com.khouch.tv.data.model.AutoplaySetting(next, stopAfter, custom = true)
        // Only if the profile is still the active one (no switch in between).
        _profile.update { cur -> if (cur?.id == p.id) cur.copy(autoplay = a) else cur }
    }

    private val _userState = MutableStateFlow(UserState())
    val userState: StateFlow<UserState> = _userState.asStateFlow()

    // Server-supplied chip catalog + kids-cert thresholds. Null until
    // bootstrap lands; null on older servers that don't emit the field.
    // UI code prefers this when present, falls back to the hardcoded
    // tables in GroupFilters.kt / KidsFilter.kt otherwise — so the app
    // keeps working even when the deployed server is older than the APK.
    private val _filterConfig = MutableStateFlow<com.khouch.tv.data.model.FilterConfig?>(null)
    val filterConfig: StateFlow<com.khouch.tv.data.model.FilterConfig?> = _filterConfig.asStateFlow()

    // Disk tab visibility — enabled + present only for the owner's own
    // session (server-enforced; this just drives whether the tab shows).
    private val _diskEnabled = MutableStateFlow(false)
    val diskEnabled: StateFlow<Boolean> = _diskEnabled.asStateFlow()

    // --- Auth ---

    suspend fun probeHealth() = api().health()

    /** A sign-in someone typed: it replaces whatever was saved. */
    suspend fun login(user: String, pass: String): LoginResponse {
        val server = userPrefs.serverUrlOnce()
        val r = apiFactory.api(server).login(LoginRequest(user, pass))
        if (r.ok) {
            // The build's own login needs no copy.
            if (user == com.khouch.tv.BuildConfig.AUTO_LOGIN_USER && pass == com.khouch.tv.BuildConfig.AUTO_LOGIN_PASS) {
                credentialStore.clear()
            } else {
                SignInRecovery.origin(server)?.let { credentialStore.save(it, Credentials(user, pass)) }
            }
        }
        return r
    }

    /** Sign in without asking, if this device can. */
    suspend fun autoLogin() {
        val server = userPrefs.serverUrlOnce()
        // No server yet (first run): nothing to sign in to.
        val origin = SignInRecovery.origin(server) ?: return
        val saved = credentialStore.get(origin)
        val baked = Credentials(com.khouch.tv.BuildConfig.AUTO_LOGIN_USER, com.khouch.tv.BuildConfig.AUTO_LOGIN_PASS)
        for (c in SignInRecovery.candidates(saved, baked)) {
            try {
                if (apiFactory.api(server).login(LoginRequest(c.user, c.pass)).ok) return
                return
            } catch (e: retrofit2.HttpException) {
                // Only a rejected password moves on to the next one.
                if (e.code() != 401) return
                if (c == saved) credentialStore.forget(c)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                // Offline, or something other than the server answering.
                return
            }
        }
    }

    suspend fun logout(): OkResponse {
        // First, so a failed sign-out call still forgets the password.
        credentialStore.clear()
        com.khouch.tv.variants.VariantChoiceMemory.onProfile(null)
        return logoutRemote()
    }

    private suspend fun logoutRemote(): OkResponse = api().logout().also {
        cookieJar.clear()
        _categories.value = emptyMap()
        _streams.value = emptyMap()
        _byId.value = emptyMap()
        _profile.value = null
        _userState.value = UserState()
        _filterConfig.value = null
        _diskEnabled.value = false
        resetReminders()
        clearResponseCaches()
    }

    suspend fun listProfiles(): ProfilesResponse = api().profiles()

    /** Re-lock this device ("switch profile"). An older server has no such call. */
    suspend fun lockProfile() { runCatching { api().lockProfile() } }

    /** True when the current profile needs its PIN again; false if unknown. */
    suspend fun profileLocked(): Boolean = runCatching { api().profileStatus().locked }.getOrDefault(false)

    suspend fun profileKeepalive() { runCatching { api().profileKeepalive() } }

    suspend fun unlockRequest(profileId: String, tvName: String) =
        api().unlockRequest(com.khouch.tv.data.api.UnlockAsk(profileId, tvName))
    suspend fun unlockPoll(t: com.khouch.tv.data.api.UnlockTicket) =
        api().unlockPoll(com.khouch.tv.data.api.UnlockRef(t.requestId, t.pollSecret))
    suspend fun unlockCancel(t: com.khouch.tv.data.api.UnlockTicket) {
        runCatching { api().unlockCancel(com.khouch.tv.data.api.UnlockRef(t.requestId, t.pollSecret)) }
    }

    suspend fun selectProfile(id: String, pin: String? = null): OkResponse {
        // "Watch in" picks are per profile.
        com.khouch.tv.variants.VariantChoiceMemory.onProfile(id)
        val r = api().selectProfile(SelectProfileRequest(id, pin))
        // Profile cookie just changed on the server. Drop every piece of
        // in-memory state from the previous profile (favorites, recents,
        // progress, byCategory snapshot, …) and re-fetch bootstrap so
        // the next render reflects the new profile. Without this the
        // ViewModel layer would keep serving the previous profile's
        // "Continue Watching" after switching to a kids profile, even
        // though the cookie did switch correctly.
        _categories.value = emptyMap()
        _streams.value = emptyMap()
        _byId.value = emptyMap()
        _byCategory.value = emptyMap()
        _profile.value = null
        _userState.value = UserState()
        _filterConfig.value = null
        _diskEnabled.value = false
        resetReminders()
        clearResponseCaches()
        runCatching { bootstrap() }
        return r
    }

    // --- Catalog hydration ---

    suspend fun bootstrap(): BootstrapResponse {
        val b = api().bootstrap()
        _categories.value = b.categories
        _profile.value = b.profile
        b.userState?.let { _userState.value = it }
        _filterConfig.value = b.filterConfig
        _diskEnabled.value = b.disk?.enabled == true && b.disk.isOwner
        return b
    }

    /**
     * Fire-and-forget bootstrap on the repo's process-lifetime ioScope.
     * Lets the Splash screen kick off userState/profile/categories
     * hydration without blocking the navigation to Main. Survives the
     * caller's composition / lifecycle going away.
     */
    fun bootstrapAsync() {
        ioScope.launch { runCatching { bootstrap() } }
    }

    // Fetch the server-prebuilt home payload (rails + hero, with
    // pre-sized TMDB poster URLs inline). Cached 5 min so navigating
    // Movies → detail → back doesn't re-fetch the whole rail set.
    // Match alerts + movie night: never cached (they depend on the guide and the clock).
    suspend fun matchAlerts(): com.khouch.tv.data.model.MatchAlertsResponse = api().matchAlerts()
    suspend fun followMatch(label: String) = api().followMatch(com.khouch.tv.data.model.FollowRequest(label))
    suspend fun unfollowMatch(id: String) = api().unfollowMatch(id)
    suspend fun movieNightOptions() = api().movieNightOptions()
    suspend fun movieNight(request: com.khouch.tv.data.model.MovieNightRequest) = api().movieNight(request)

    /** Library > History: the full Continue Watching + Recently Watched lists (uncached). */
    suspend fun homeHistory(mode: String): com.khouch.tv.data.model.HomeResponse {
        val rails = listOf("__rail-continue-watching", "__recents")
            .flatMap { id -> api().homeRail(mode, id).rails.filter { it.categoryId == id } }
        return com.khouch.tv.data.model.HomeResponse(mode = mode, rails = rails)
    }

    suspend fun home(mode: String): com.khouch.tv.data.model.HomeResponse {
        homeCache[mode]?.let { if (System.currentTimeMillis() - it.ts < HOME_TTL) return it.value }
        val r = api().home(mode)
        homeCache[mode] = CacheEntry(r)
        return r
    }

    // Fetch the server-prebuilt per-language collection (rails for one
    // language, e.g. Hindi). Cached 5 min keyed by "$lang:$mode" so the
    // Movies↔Series sub-toggle and detail→back don't re-fetch.
    suspend fun collection(lang: String, mode: String): com.khouch.tv.data.model.CollectionResponse {
        val key = "$lang:$mode"
        collectionCache[key]?.let { if (System.currentTimeMillis() - it.ts < HOME_TTL) return it.value }
        val r = api().collection(lang, mode)
        collectionCache[key] = CacheEntry(r)
        return r
    }

    suspend fun loadIndex(mode: String): IndexResponse {
        val r = api().modeIndex(mode)
        // Update all three derived structures atomically. Each is
        // O(N) over the streams once; downstream consumers do O(1)
        // lookups thereafter.
        val byIdMap = HashMap<Long, Stream>(r.streams.size)
        val byCatMap = HashMap<String, ArrayList<Stream>>()
        for (s in r.streams) {
            byIdMap[s.id] = s
            val cid = s.categoryId.orEmpty()
            byCatMap.getOrPut(cid) { ArrayList() }.add(s)
        }
        _streams.value = _streams.value + (mode to r.streams)
        _byId.value = _byId.value + (mode to byIdMap)
        _byCategory.value = _byCategory.value + (mode to byCatMap)
        return r
    }

    fun streamsForMode(mode: String): List<Stream> = _streams.value[mode].orEmpty()

    fun lookupStream(mode: String, id: Long): Stream? = _byId.value[mode]?.get(id)

    // Single-item lookup. Backed by the new /api/{mode}/item/{id} endpoint
    // (cheap, ~200 B) so the detail screen no longer has to download the
    // 15 MB movie index just to seed a title. Live mode still consults
    // the loaded index first since the live index is small (~5-8 MB) and
    // already in memory whenever the Guide / Live Browse is open.
    suspend fun getItem(mode: String, id: Long): Stream? {
        _byId.value[mode]?.get(id)?.let { return it }
        val key = "$mode:$id"
        itemCache[key]?.let { if (System.currentTimeMillis() - it.ts < DETAIL_TTL) return it.value }
        return runCatching { api().item(mode, id) }
            .onSuccess { itemCache[key] = CacheEntry(it) }
            .getOrNull()
    }

    fun categoriesForMode(mode: String): List<Category> = _categories.value[mode].orEmpty()

    // --- Detail ---

    suspend fun movieInfo(id: Int): MovieInfoResponse =
        api().movieOrSeriesInfo("movie", id)

    suspend fun seriesInfo(id: Int): SeriesInfoResponse {
        seriesInfoCache[id]?.let { if (System.currentTimeMillis() - it.ts < DETAIL_TTL) return it.value }
        val r = api().seriesInfo(id)
        seriesInfoCache[id] = CacheEntry(r)
        return r
    }

    suspend fun diskSeriesInfo(id: Long): com.khouch.tv.data.model.DiskSeriesInfo =
        api().diskSeriesInfo(id)

    // Extract the full source-side duration in seconds from a
    // movie's info response. Used by the player to render a
    // progress bar that represents the entire movie, not just the
    // already-transcoded HLS playlist (which grows over time and
    // would otherwise look like "the movie is 14 minutes long").
    // Returns null when the panel didn't provide a duration_secs
    // field (some catalogs omit it; live has no concept).
    suspend fun movieDurationSecs(id: Int): Int? = runCatching {
        val resp = api().movieOrSeriesInfo("movie", id)
        val info = resp.info as? kotlinx.serialization.json.JsonObject ?: return@runCatching null
        info["duration_secs"]?.let {
            (it as? kotlinx.serialization.json.JsonPrimitive)?.content?.toIntOrNull()
        }
    }.getOrNull()

    // Per-device "this device can't decode the panel's native streams"
    // verdict, learned from a decode-driven transcode fallback. The
    // player consults it to skip the direct attempt on movies/series.
    suspend fun shouldTranscodeVod(): Boolean = userPrefs.transcodeVodOnce()
    suspend fun rememberTranscodeVod() = userPrefs.setTranscodeVod(true)

    // Whether the NEXT VOD transcode will request surround (server E-AC3).
    // The player checks this when a transcode fails so it can tell a
    // surround-incompatibility crash apart from an ordinary failure.
    suspend fun usingSurround(mode: String): Boolean =
        mode != "live" && userPrefs.effectiveAudioModeOnce() == "surround"
    // Learn that this device can't play our E-AC3 HLS transcode; subsequent
    // transcodes here fall back to stereo AAC (via effectiveAudioModeOnce).
    suspend fun rememberSurroundBroken() = userPrefs.setSurroundBroken(true)

    // --- Stream URLs ---

    /** The channel's archive from [startSecs]; the URL is made absolute. */
    suspend fun catchup(id: Long, startSecs: Long): com.khouch.tv.data.model.CatchupResponse {
        val raw = api().catchup(id, startSecs)
        val url = raw.url?.takeIf { it.isNotBlank() } ?: return raw
        val base = userPrefs.serverUrlOnce().trimEnd('/')
        return raw.copy(url = if (url.startsWith("/")) "$base$url" else url)
    }

    suspend fun catchupProgrammes(id: Long): List<com.khouch.tv.data.model.CatchupProgramme> =
        api().catchupProgrammes(id).programmes

    suspend fun streamUrls(mode: String, id: Long, ext: String = "m3u8", anchorSecs: Int = 0, seriesId: Int = 0, stereo: Boolean = false): StreamUrls {
        // Per-device audio mode (Settings → Audio; default stereo). Use
        // the *effective* mode: surround is honored only if the device can
        // actually output E-AC3, else it degrades to stereo so a non-AVR
        // device (e.g. a bare Chromecast) never gets silent transcoded
        // audio. Live mode skips this: the live transcoder is only invoked
        // for codec-incompatibility fallback and surround on a live sports
        // feed has no benefit (panel audio is rarely > stereo).
        val audio = if (mode == "live" || stereo) null else userPrefs.effectiveAudioModeOnce().takeIf { it == "surround" }
        val raw = api().streamUrls(mode, id, ext, anchorSecs.takeIf { it > 0 }, audio, seriesId.takeIf { mode == "series" && it > 0 })
        val base = userPrefs.serverUrlOnce().trimEnd('/')
        fun abs(u: String?) = when {
            u.isNullOrBlank() -> null
            u.startsWith("http://") || u.startsWith("https://") -> u
            u.startsWith("/") -> "$base$u"
            else -> "$base/$u"
        }
        return StreamUrls(
            direct = abs(raw.direct),
            proxy = abs(raw.proxy),
            transcode = abs(raw.transcode),
            audioTrack = raw.audioTrack,
        )
    }

    // --- Title variants (language / quality copies) ---

    suspend fun variants(mode: String, id: Long): com.khouch.tv.variants.VariantsResponse =
        api().variants(mode, id)


    // One manifest GET before ExoPlayer sees a direct live HLS URL, to catch an
    // empty playlist (media3 swallows that and spins). Returns true to let
    // ExoPlayer try (playable, or the check itself failed/timed out), false
    // when the channel is unavailable. The response is NOT reused by the
    // player (it re-fetches the manifest), so this costs one extra provider
    // request per live play start.
    suspend fun livePlaylistPlayable(url: String): Boolean =
        kotlinx.coroutines.withContext(Dispatchers.IO) {
            try {
                val client = apiFactory.httpClient.newBuilder()
                    .callTimeout(com.khouch.tv.playback.LiveAvailability.PRECHECK_TIMEOUT_MS, java.util.concurrent.TimeUnit.MILLISECONDS)
                    .build()
                val req = okhttp3.Request.Builder().url(url).build()
                client.newCall(req).execute().use { r ->
                    val body = r.body?.source()?.let { src ->
                        src.request(256L * 1024)
                        src.buffer.snapshot().utf8()
                    }
                    com.khouch.tv.playback.LiveAvailability.precheckAllows(r.code, body)
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                true
            }
        }

    // Audio tracks probed for a movie / series episode. Passthrough;
    // the player calls this fire-and-forget after a VOD title resolves
    // so it can offer an "Audio" picker. Skipped for live.
    suspend fun tracks(mode: String, id: Long, ext: String = "m3u8"): com.khouch.tv.data.model.TracksResponse =
        api().tracks(mode, id, ext)

    // --- TMDB ---

    suspend fun poster(mode: String, id: Int): PosterResponse {
        val key = "$mode:$id"
        posterCache[key]?.let { if (System.currentTimeMillis() - it.ts < DETAIL_TTL) return it.value }
        val r = api().poster(mode, id)
        posterCache[key] = CacheEntry(r)
        return r
    }

    // "More from <actor/director>" — see KhouchApi.personCredits for
    // the wire shape. Surfaces the person's catalog filmography.
    suspend fun personCredits(name: String) = api().personCredits(name)

    suspend fun searchPeople(q: String) = api().searchPeople(q)

    // "Notify me when it lands on Khouch" (iptv-webui lib/notify-me.js): this
    // profile's list of TMDB titles the catalog lacks. Screens call
    // loadNotifyMe() on open (the list is per profile). null = not loaded for
    // this profile yet (cleared on profile switch / sign-out).
    private val _notifyMe = kotlinx.coroutines.flow.MutableStateFlow<List<com.khouch.tv.data.model.NotifyEntry>?>(null)
    val notifyMe: kotlinx.coroutines.flow.StateFlow<List<com.khouch.tv.data.model.NotifyEntry>?> = _notifyMe.asStateFlow()

    // Responses for a previous profile (switched / signed out meanwhile) are dropped.
    private fun setNotifyList(gen: Int, items: List<com.khouch.tv.data.model.NotifyEntry>) {
        if (gen == remindersGen.get()) _notifyMe.value = items
    }

    suspend fun loadNotifyMe() {
        val gen = remindersGen.get()
        setNotifyList(gen, api().notifyMe().items)
    }

    /** On / off for [card]. A title that is in the catalog after all comes back as [CatalogRef] (HTTP 409). */
    suspend fun setNotify(card: com.khouch.tv.data.model.TmdbCard, on: Boolean): com.khouch.tv.data.model.CatalogRef? {
        val gen = remindersGen.get()
        if (!on) {
            setNotifyList(gen, api().removeNotifyMe(card.kind, card.tmdbId).items)
            return null
        }
        return try {
            setNotifyList(gen, api().addNotifyMe(
                com.khouch.tv.data.model.NotifyMeRequest(card.tmdbId, card.kind, card.title, card.year, card.poster),
            ).items)
            null
        } catch (e: retrofit2.HttpException) {
            if (e.code() != 409) throw e
            val body = runCatching { e.response()?.errorBody()?.string() }.getOrNull() ?: throw e
            runCatching { kotlinx.serialization.json.Json { ignoreUnknownKeys = true }.decodeFromString(com.khouch.tv.data.model.CatalogRef.serializer(), body) }.getOrNull() ?: throw e
        }
    }

    suspend fun removeNotify(kind: String, tmdbId: Long) {
        val gen = remindersGen.get()
        setNotifyList(gen, api().removeNotifyMe(kind, tmdbId).items)
    }

    suspend fun tmdbTitle(kind: String, tmdbId: Long) = api().tmdbTitle(kind, tmdbId)

    suspend fun searchElsewhere(q: String) = api().searchElsewhere(q)

    // "More Like This" rails for a detail screen. Server returns the
    // fully-built rail list (ordered, filtered, capped). UI iterates
    // rails[] without any local logic.
    suspend fun similar(mode: String, id: Int): com.khouch.tv.data.model.SimilarResponse {
        val key = "$mode:$id"
        similarCache[key]?.let { if (System.currentTimeMillis() - it.ts < DETAIL_TTL) return it.value }
        val r = api().similar(mode, id)
        similarCache[key] = CacheEntry(r)
        return r
    }

    suspend fun seasonStills(seriesId: Int, seasonNum: Int): StillsResponse =
        api().seasonStills(seriesId, seasonNum)

    suspend fun trickplay(mode: String, id: Long): com.khouch.tv.playback.TrickplayInfo = api().trickplay(mode, id)

    suspend fun markers(mode: String, id: Long): com.khouch.tv.playback.SkipMarkers = api().markers(mode, id)

    suspend fun collectionDetail(id: Long): com.khouch.tv.data.model.CollectionDetail = api().collectionDetail(id)

    suspend fun episodes(mode: String, id: Long): com.khouch.tv.data.model.EpisodesResponse = api().episodes(mode, id)

    // One trickplay JPEG (session-authed, so not through Coil's own client).
    // Null on 404 / any failure: the preview just stays hidden.
    suspend fun trickplayFrame(mode: String, id: Long, t: Double): ByteArray? {
        val base = userPrefs.serverUrlOnce().trim().trimEnd('/')
        if (base.isEmpty()) return null
        val url = base + com.khouch.tv.playback.Trickplay.framePath(mode, id, t)
        val call = apiFactory.httpClient.newCall(okhttp3.Request.Builder().url(url).build())
        // Cancellable: a scrub that moves on cancels the HTTP call too.
        return kotlinx.coroutines.suspendCancellableCoroutine { cont ->
            cont.invokeOnCancellation { call.cancel() }
            call.enqueue(object : okhttp3.Callback {
                override fun onFailure(call: okhttp3.Call, e: java.io.IOException) {
                    if (cont.isActive) cont.resumeWith(Result.success(null))
                }
                override fun onResponse(call: okhttp3.Call, response: okhttp3.Response) {
                    val bytes = response.use { r -> if (r.isSuccessful) runCatching { r.body?.bytes() }.getOrNull() else null }
                    if (cont.isActive) cont.resumeWith(Result.success(bytes))
                }
            })
        }
    }

    // --- EPG ---

    suspend fun epgShort(streamId: Int): EpgResponse = api().epgShort(streamId)

    // --- Live rescue (iptv-webui docs/LIVE_RESCUE.md) ---

    suspend fun liveAlternates(id: Long, reason: String) = api().liveAlternates(id, reason)

    // Leaving a rewound channel: free the provider connection now. Detached.
    fun stopRewindDetached(id: Long) {
        ioScope.launch { runCatching { api().transcodeStop(com.khouch.tv.data.model.TranscodeStopRequest("live", id)) } }
    }

    // Detached: sent as the player closes or switches copies.
    fun postLiveHealthDetached(id: Long, r: com.khouch.tv.playback.LiveHealthReport) {
        ioScope.launch {
            runCatching {
                api().liveHealth(id, com.khouch.tv.data.model.LiveHealthBody(
                    ttffMs = r.ttffMs, stalls = r.stalls, stallMs = r.stallMs, reconnects = r.reconnects,
                    watchedMs = r.watchedMs, failed = r.failed, reason = r.reason,
                ))
            }
        }
    }

    // One pause keep-alive beat (PauseKeepalive). Network errors -> Failed
    // (try again next interval); never throws except on cancellation.
    suspend fun streamHeartbeat(mode: String, id: Long): com.khouch.tv.playback.HeartbeatResult = runCatching {
        val r = api().streamHeartbeat(com.khouch.tv.data.model.HeartbeatRequest(mode, id))
        val b = r.body()
        com.khouch.tv.playback.PauseKeepalive.resultOf(r.code(), b?.kept, b?.reason)
    }.getOrElse { if (it is kotlinx.coroutines.CancellationException) throw it; com.khouch.tv.playback.HeartbeatResult.Failed }

    // --- Programme reminders (iptv-webui docs/REMINDERS.md) ---

    private val _reminders = MutableStateFlow(com.khouch.tv.data.model.RemindersResponse())
    val reminders = _reminders.asStateFlow()

    // Bumped on sign-out / profile switch: a response to a request made for
    // the previous profile is dropped instead of showing its reminders.
    private val remindersGen = java.util.concurrent.atomic.AtomicInteger()

    private fun resetReminders() {
        remindersGen.incrementAndGet()
        _notifyMe.value = null
        _reminders.value = com.khouch.tv.data.model.RemindersResponse()
    }

    private suspend fun remindersCall(
        call: suspend () -> com.khouch.tv.data.model.RemindersResponse,
    ): com.khouch.tv.data.model.RemindersResponse {
        val gen = remindersGen.get()
        val r = call()
        if (gen == remindersGen.get()) _reminders.value = r
        return r
    }

    suspend fun refreshReminders(): com.khouch.tv.data.model.RemindersResponse =
        remindersCall { api().reminders() }

    suspend fun addReminder(streamId: Long, title: String, startTs: Long, stopTs: Long) {
        remindersCall {
            api().createReminder(com.khouch.tv.data.model.CreateReminderRequest(streamId, title, startTs, stopTs))
        }
    }

    suspend fun deleteReminder(id: String) {
        remindersCall { api().deleteReminder(id) }
    }

    fun ackReminderDetached(id: String) {
        _reminders.value = _reminders.value.let { cur -> cur.copy(due = cur.due.filterNot { it.id == id }) }
        ioScope.launch { runCatching { remindersCall { api().ackReminder(id) } } }
    }

    // --- Search ---

    suspend fun search(mode: String, q: String): List<Stream> {
        // Server returns { q, count, results } — pull the `results`
        // array out of the envelope. Declaring JsonArray on the
        // Retrofit interface failed deserialization silently and made
        // every search return zero matches.
        val env = api().search(mode, q)
        val arr: JsonArray = env.jsonObject["results"]?.jsonArray
            ?: return emptyList()
        return arr.mapNotNull { el ->
            runCatching {
                val o = el.jsonObject
                Stream(
                    id = o["id"]?.jsonPrimitive?.longOrNull
                        ?: o["stream_id"]?.jsonPrimitive?.longOrNull
                        ?: o["series_id"]?.jsonPrimitive?.longOrNull
                        ?: return@runCatching null,
                    name = o["name"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    icon = o["icon"]?.jsonPrimitive?.contentOrNull
                        ?: o["stream_icon"]?.jsonPrimitive?.contentOrNull
                        ?: o["cover"]?.jsonPrimitive?.contentOrNull,
                    categoryId = o["category_id"]?.jsonPrimitive?.contentOrNull,
                    year = o["year"]?.jsonPrimitive?.contentOrNull,
                    rating = o["rating"]?.jsonPrimitive?.contentOrNull,
                    dubLang = o["dubLang"]?.jsonPrimitive?.contentOrNull,
                    // Title variants (docs/VARIANTS.md): absent on older servers.
                    lang = o["lang"]?.jsonPrimitive?.contentOrNull,
                    langName = o["langName"]?.jsonPrimitive?.contentOrNull,
                    langGuess = o["langGuess"]?.jsonPrimitive?.contentOrNull,
                    langGuessName = o["langGuessName"]?.jsonPrimitive?.contentOrNull,
                    quality = o["quality"]?.jsonPrimitive?.contentOrNull,
                    variantCount = o["variantCount"]?.jsonPrimitive?.intOrNull ?: 0,
                    variants = com.khouch.tv.variants.parseVariants(o["variants"]),
                )
            }.getOrNull()
        }
    }

    // --- Playback events ---

    suspend fun playEvent(mode: String, id: Long): OkResponse = api().playEvent(mode, id)

    suspend fun postProgress(mode: String, id: Long, position: Double, duration: Double): OkResponse =
        api().progress(mode, id, ProgressUpdate(position, duration))

    // Fire-and-forget variant: launches on the process-lifetime
    // scope so a navigating-away caller doesn't cancel the request.
    // Also writes the entry into the local userState so the Resume
    // button updates immediately without waiting for the round-trip.
    fun postProgressDetached(mode: String, id: Long, position: Double, duration: Double) {
        if (mode == "live" || position < 5) return
        homeCache.remove(mode)
        // Local mirror so the UI sees the new resume timestamp on next
        // composition without waiting for the server round-trip.
        val cur = _userState.value
        val nextProgress = cur.progress.toMutableMap().apply {
            this["$mode:$id"] = kotlinx.serialization.json.JsonObject(
                mapOf(
                    "p" to kotlinx.serialization.json.JsonPrimitive(position),
                    "d" to kotlinx.serialization.json.JsonPrimitive(duration),
                    "t" to kotlinx.serialization.json.JsonPrimitive(System.currentTimeMillis()),
                )
            )
        }
        _userState.value = cur.copy(progress = nextProgress)
        ioScope.launch {
            runCatching { api().progress(mode, id, ProgressUpdate(position, duration)) }
        }
    }

    // Tile preview of the title stream: the absolute HLS url + session id, or the
    // HTTP status when refused (409 busy, 403 kid gate, 503 off / no episode info).
    // Cancellable: cancelling the caller (blur / timeout) cancels the OkHttp call, so the
    // server sees the client is gone before it spawns ffmpeg. A sid that was already on its
    // way when the caller was cancelled is stopped at once. Throws on network errors.
    suspend fun tilePreview(mode: String, id: Long): com.khouch.tv.playback.TilePreviewStart {
        val base = userPrefs.serverUrlOnce().trimEnd('/')
        val call = api().tilePreview(mode, id)
        return kotlinx.coroutines.suspendCancellableCoroutine { cont ->
            cont.invokeOnCancellation { call.cancel() }
            call.enqueue(object : retrofit2.Callback<com.khouch.tv.data.model.TilePreviewResponse> {
                override fun onFailure(call: retrofit2.Call<com.khouch.tv.data.model.TilePreviewResponse>, t: Throwable) {
                    if (cont.isActive) cont.resumeWith(Result.failure(t))
                }
                override fun onResponse(
                    call: retrofit2.Call<com.khouch.tv.data.model.TilePreviewResponse>,
                    r: retrofit2.Response<com.khouch.tv.data.model.TilePreviewResponse>,
                ) {
                    val start = tilePreviewStart(r, base)
                    // The value can't be delivered once the caller is cancelled: stop that sid.
                    cont.resume(start) { _ -> (start as? com.khouch.tv.playback.TilePreviewStart.Ok)?.let { stopTilePreviewDetached(it.sid) } }
                }
            })
        }
    }

    private fun tilePreviewStart(r: retrofit2.Response<com.khouch.tv.data.model.TilePreviewResponse>, base: String): com.khouch.tv.playback.TilePreviewStart {
        val b = r.body()
        if (!r.isSuccessful || b == null || !b.url.startsWith("/api/preview/")) {
            // A 200 with an unusable url still started a preview server-side: stop it.
            if (r.isSuccessful && b != null && b.sid.isNotBlank()) stopTilePreviewDetached(b.sid)
            // {"error":"busy","reason":"viewer"}: the reason decides the client back-off.
            val reason = runCatching {
                val txt = r.errorBody()?.string().orEmpty()
                (kotlinx.serialization.json.Json.parseToJsonElement(txt) as? kotlinx.serialization.json.JsonObject)
                    ?.get("reason")?.let { (it as? kotlinx.serialization.json.JsonPrimitive)?.content }
            }.getOrNull()
            return com.khouch.tv.playback.TilePreviewStart.Refused(r.code(), reason)
        }
        val stream = b.mode?.let { m -> com.khouch.tv.playback.TilePreviewStream(m, b.id, b.seriesId, b.ext, b.start ?: 0) }
        return com.khouch.tv.playback.TilePreviewStart.Ok(b.sid, base + b.url, stream)
    }

    // Fire-and-forget: the preview's focus left. The server also reaps it within ~20 s.
    fun stopTilePreviewDetached(sid: String) {
        ioScope.launch { runCatching { api().stopTilePreview(com.khouch.tv.data.model.TilePreviewStop(sid)) } }
    }

    // --- User-state mutations ---

    suspend fun toggleFavorite(mode: String, id: Long): Boolean {
        val idL = id
        val cur = _userState.value
        val list = cur.favorites[mode].orEmpty()
        val nextList = if (idL in list) list - idL else list + idL
        val nextFavs = cur.favorites.toMutableMap().apply { this[mode] = nextList }
        _userState.value = cur.copy(favorites = nextFavs)
        homeCache.remove(mode)
        api().putUserState(UserStatePatch(favorites = nextFavs))
        return idL in nextList
    }

    suspend fun toggleMyList(mode: String, id: Long): Boolean {
        val idL = id
        val cur = _userState.value
        val list = cur.myList[mode].orEmpty()
        val nextList = if (idL in list) list - idL else list + idL
        val nextMyList = cur.myList.toMutableMap().apply { this[mode] = nextList }
        _userState.value = cur.copy(myList = nextMyList)
        homeCache.remove(mode)
        api().putUserState(UserStatePatch(myList = nextMyList))
        return idL in nextList
    }

    // Taste feedback toggle. up/down are mutually exclusive per id —
    // setting one clears the other; toggling the lit direction again
    // clears it. Mirrors the web client's toggleFeedback(). Invalidates
    // homeCache like toggleFavorite/toggleMyList above — a thumbs-down
    // drops the item from home rails server-side (disliked exclusion),
    // and the client's cached /api/home response predates that.
    suspend fun toggleFeedback(mode: String, id: Long, dir: String): Boolean {
        val idL = id
        val cur = _userState.value
        val curUp = cur.feedback.up[mode].orEmpty()
        val curDown = cur.feedback.down[mode].orEmpty()
        val turningOn: Boolean
        val nextUpList: List<Long>
        val nextDownList: List<Long>
        if (dir == "up") {
            turningOn = idL !in curUp
            nextUpList = if (turningOn) curUp + idL else curUp - idL
            nextDownList = curDown - idL
        } else {
            turningOn = idL !in curDown
            nextDownList = if (turningOn) curDown + idL else curDown - idL
            nextUpList = curUp - idL
        }
        val nextFeedback = Feedback(
            up = cur.feedback.up.toMutableMap().apply { this[mode] = nextUpList },
            down = cur.feedback.down.toMutableMap().apply { this[mode] = nextDownList },
        )
        _userState.value = cur.copy(feedback = nextFeedback)
        homeCache.remove(mode)
        api().putUserState(UserStatePatch(feedback = nextFeedback))
        return turningOn
    }

    suspend fun setTheme(theme: String) {
        _userState.value = _userState.value.copy(theme = theme)
        api().putUserState(UserStatePatch(theme = theme))
    }

    // Push an id onto the front of userState.recents[mode] (capped at
    // 100, deduped). Mirrors what the web client does inside its
    // `pushRecent(mode, id)` helper so playing on the TV surfaces in
    // the "Recently Played" rail on every other device for this
    // profile. Without this, only `lastPlayed` (the timestamp map)
    // moves; the recents list itself stays stale.
    suspend fun pushRecent(mode: String, id: Long) {
        val idL = id
        val cur = _userState.value
        val list = cur.recents[mode].orEmpty()
        val deduped = (listOf(idL) + list.filter { it != idL }).take(100)
        val nextRecents = cur.recents.toMutableMap().apply { this[mode] = deduped }
        _userState.value = cur.copy(recents = nextRecents)
        homeCache.remove(mode)
        api().putUserState(UserStatePatch(recents = nextRecents))
    }

    /**
     * Reset every mode's Continue Watching rail for this profile (#48).
     * Hits the new per-mode DELETE endpoint which wipes BOTH the
     * recents list AND every progress entry in that mode — same
     * thing the per-item ✕ does on the web. Server is the source of
     * truth; we mirror the empty state locally so the next render
     * doesn't briefly show stale tiles.
     */
    suspend fun clearAllRecents() {
        val empty = mapOf("live" to emptyList<Long>(), "movie" to emptyList(), "series" to emptyList())
        _userState.value = _userState.value.copy(
            recents = empty,
            progress = emptyMap(),
        )
        homeCache.clear()
        // Per-mode loop because the server endpoint is scoped to a
        // single mode (lets a future "clear just Movies" UI hit it
        // directly). Three round-trips is fine — same total bytes as
        // the old PUT.
        for (mode in listOf("live", "movie", "series")) {
            runCatching { api().deleteRecentsForMode(mode) }
        }
    }

    /**
     * Remove a single title from the merged Continue Watching rail
     * (#48). Wipes both the recents entry and the saved playback
     * position in one round-trip; the rail re-renders without the
     * deleted item on the next /api/home call.
     */
    suspend fun removeRecent(mode: String, id: Long) {
        val idL = id
        val cur = _userState.value
        val nextRecents = cur.recents.toMutableMap().apply {
            this[mode] = (this[mode].orEmpty()).filter { it != idL }
        }
        val nextProgress = cur.progress.toMutableMap().apply { remove("$mode:$id") }
        _userState.value = cur.copy(recents = nextRecents, progress = nextProgress)
        homeCache.remove(mode)
        runCatching { api().deleteRecentItem(mode, id) }
        // A home fetch in flight during the DELETE may have cached the old payload.
        homeCache.remove(mode)
    }

    suspend fun setLastEpisode(seriesId: Int, episodeId: Long) {
        val cur = _userState.value
        // Match the server's shape: `{ episode_id, season }` per series.
        val entry: kotlinx.serialization.json.JsonElement =
            kotlinx.serialization.json.JsonObject(
                mapOf(
                    "episode_id" to kotlinx.serialization.json.JsonPrimitive(episodeId.toString()),
                )
            )
        val nextLE = cur.lastEpisode.toMutableMap().apply { this[seriesId.toString()] = entry }
        _userState.value = cur.copy(lastEpisode = nextLE)
        api().putUserState(UserStatePatch(lastEpisode = nextLE))
    }

    // Fire-and-forget variant on the process-lifetime ioScope so a quick
    // BACK out of the player doesn't cancel the write. Used by the player
    // VM to record lastEpisode on every series resolve (manual pick AND
    // autoplay), keeping cross-device Resume pointed at the episode the
    // user is actually on after a binge.
    fun setLastEpisodeDetached(seriesId: Int, episodeId: Long) {
        ioScope.launch { runCatching { setLastEpisode(seriesId, episodeId) } }
    }

    fun isFavorite(mode: String, id: Long): Boolean =
        _userState.value.favorites[mode]?.contains(id) == true

    fun isInMyList(mode: String, id: Long): Boolean =
        _userState.value.myList[mode]?.contains(id) == true

    // Returns "up" / "down" / null. Mutually exclusive by construction
    // of toggleFeedback, so at most one of the two checks is ever true.
    fun feedbackFor(mode: String, id: Long): String? {
        val idL = id
        val s = _userState.value.feedback
        return when {
            s.up[mode]?.contains(idL) == true -> "up"
            s.down[mode]?.contains(idL) == true -> "down"
            else -> null
        }
    }

    fun progressFor(mode: String, id: Long): com.khouch.tv.data.model.ProgressEntry? {
        val raw = _userState.value.progress["$mode:$id"] ?: return null
        return runCatching {
            val o = raw.jsonObject
            com.khouch.tv.data.model.ProgressEntry(
                p = o["p"]?.jsonPrimitive?.contentOrNull?.toDoubleOrNull() ?: 0.0,
                d = o["d"]?.jsonPrimitive?.contentOrNull?.toDoubleOrNull() ?: 0.0,
                t = o["t"]?.jsonPrimitive?.contentOrNull?.toLongOrNull() ?: 0L,
            )
        }.getOrNull()
    }

    fun progressTimestamp(mode: String, id: Long): Long =
        progressFor(mode, id)?.t ?: 0L

    // --- Misc ---

    fun hasSession(): Boolean = cookieJar.hasSession()
    fun hasProfile(): Boolean = cookieJar.hasProfile()

    suspend fun currentServerUrl(): String = userPrefs.serverUrlOnce()

    // Native trailers (GET /api/trailer/{key}.mp4). Not IPTV: no
    // /api/stream resolve, no live admission slot — a plain session-authed
    // mp4 the player streams with Range requests.
    suspend fun trailerUrl(key: String): String? =
        com.khouch.tv.playback.Trailers.streamUrl(userPrefs.serverUrlOnce(), key)

    // Absolute URL of a trailer's muted preview clip (null when the key or server URL is unusable).
    suspend fun trailerPreviewUrl(key: String?): String? =
        com.khouch.tv.playback.Trailers.previewUrl(userPrefs.serverUrlOnce(), key)

    // Same cookie jar + 401 re-login authenticator as every API call, but a
    // long read timeout (the first request blocks while the server downloads
    // the trailer) and no disk cache (mp4 bytes would evict the API cache).
    val trailerHttpClient: okhttp3.OkHttpClient by lazy {
        apiFactory.httpClient.newBuilder()
            .readTimeout(com.khouch.tv.playback.Trailers.READ_TIMEOUT_MS, java.util.concurrent.TimeUnit.MILLISECONDS)
            .cache(null)
            .build()
    }

    suspend fun setServerUrl(url: String) = userPrefs.setServerUrl(url)

    // --- Subtitles ---

    suspend fun subtitleOptions(mode: String, id: Long, season: Int?, episode: Int?): List<com.khouch.tv.playback.SubtitleEntry> {
        val base = userPrefs.serverUrlOnce().trimEnd('/')
        return api().subtitles(mode, id, season, episode).map { e ->
            e.copy(url = when {
                e.url.startsWith("http://") || e.url.startsWith("https://") -> e.url
                e.url.startsWith("/") -> "$base${e.url}"
                else -> "$base/${e.url}"
            })
        }
    }

    // The VTT is behind the session cookie, so it is fetched with the app's
    // authenticated client (cookie jar) and parsed into cues.
    suspend fun fetchSubtitleVtt(url: String): com.khouch.tv.playback.SubtitleResult =
        kotlinx.coroutines.withContext(Dispatchers.IO) {
            try {
                val req = okhttp3.Request.Builder().url(url).header("Accept", "text/vtt").build()
                kotlinx.coroutines.suspendCancellableCoroutine<com.khouch.tv.playback.SubtitleResult> { cont ->
                    val call = apiFactory.httpClient.newCall(req)
                    cont.invokeOnCancellation { call.cancel() }
                    call.enqueue(object : okhttp3.Callback {
                        override fun onFailure(call: okhttp3.Call, e: java.io.IOException) {
                            if (cont.isActive) cont.resumeWith(Result.failure(e))
                        }
                        override fun onResponse(call: okhttp3.Call, response: okhttp3.Response) {
                            val res = try {
                                response.use { r ->
                                    if (!r.isSuccessful) {
                                        com.khouch.tv.playback.SubtitleHttp.classify(r.code, r.header("Retry-After"))
                                    } else {
                                        val body = r.body?.string().orEmpty()
                                        com.khouch.tv.playback.SubtitleResult.Ok(com.khouch.tv.playback.WebVtt.parse(body), body.length)
                                    }
                                }
                            } catch (e: Exception) {
                                if (cont.isActive) cont.resumeWith(Result.failure(e))
                                return
                            }
                            if (cont.isActive) cont.resumeWith(Result.success(res))
                        }
                    })
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: java.io.InterruptedIOException) {
                com.khouch.tv.playback.SubtitleResult.Timeout
            } catch (e: java.io.IOException) {
                com.khouch.tv.playback.SubtitleResult.Offline
            } catch (e: Exception) {
                com.khouch.tv.playback.SubtitleResult.Failed(0)
            }
        }

    suspend fun rememberedSubtitleLang(): String? =
        _profile.value?.id?.let { userPrefs.subtitleLang(it) }

    suspend fun rememberSubtitleLang(lang: String) {
        _profile.value?.id?.let { userPrefs.setSubtitleLang(it, lang) }
    }

    // Manual subtitle sync (offset + speed), per profile + title + language
    // (offsetKey). Saves are debounced on the repo's app-lifetime scope, so
    // closing the player right after a nudge doesn't drop it; a read sees the
    // pending value.
    private data class PendingOffset(val profileId: String, val key: String, val ms: Long, val scalePpm: Long)
    private val offsetLock = Any()
    private var pendingOffset: PendingOffset? = null
    private var offsetSaveJob: kotlinx.coroutines.Job? = null
    // One writer, FIFO: an older value can never land after a newer one.
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private val offsetWriter = Dispatchers.IO.limitedParallelism(1)

    /** Saved (offsetMs, speed scale) for [key], or null when none / no profile. */
    suspend fun subtitleSync(key: String): Pair<Long, Double>? {
        val pid = _profile.value?.id ?: return null
        synchronized(offsetLock) { pendingOffset }?.let {
            if (it.profileId == pid && it.key == key) return it.ms to com.khouch.tv.playback.SubtitleSpeed.fromPpm(it.scalePpm)
        }
        val ms = userPrefs.subtitleOffset(pid, key) ?: 0L
        val scale = com.khouch.tv.playback.SubtitleSpeed.fromPpm(userPrefs.subtitleScalePpm(pid, key))
        return ms to scale
    }

    fun saveSubtitleSync(key: String, ms: Long, scale: Double) {
        val pid = _profile.value?.id ?: return
        synchronized(offsetLock) {
            // A different title/language pending: write it now, don't drop it.
            pendingOffset?.takeIf { it.key != key || it.profileId != pid }?.let { writeOffsetNow(it) }
            pendingOffset = PendingOffset(pid, key, ms, com.khouch.tv.playback.SubtitleSpeed.toPpm(scale))
            offsetSaveJob?.cancel()
            offsetSaveJob = ioScope.launch {
                kotlinx.coroutines.delay(600L)
                flushSubtitleOffset()
            }
        }
    }

    /** Writes a pending sync offset now (player closing, sheet closed). */
    fun flushSubtitleOffset() {
        val p = synchronized(offsetLock) { pendingOffset.also { pendingOffset = null } } ?: return
        writeOffsetNow(p)
    }

    private fun writeOffsetNow(p: PendingOffset) {
        ioScope.launch(offsetWriter + kotlinx.coroutines.NonCancellable) {
            runCatching { userPrefs.setSubtitleSync(p.profileId, p.key, p.ms, p.scalePpm) }
        }
    }

    // --- Phone as remote + continue on another device ---
    suspend fun remoteSync(body: kotlinx.serialization.json.JsonObject) = api().remoteSync(body)
    suspend fun remoteBye(deviceId: String) { api().remoteBye(com.khouch.tv.remote.RemoteByeRequest(deviceId)) }
    suspend fun remoteDevices() = api().remoteDevices().devices

    suspend fun remotePlay(request: com.khouch.tv.remote.RemotePlayRequest): com.khouch.tv.remote.RemotePlayResult = try {
        val r = api().remotePlay(request)
        if (r.isSuccessful) com.khouch.tv.remote.RemotePlayResult.Started(request.deviceId)
        else com.khouch.tv.remote.RemotePlayResult.ofError(
            r.code(),
            runCatching {
                kotlinx.serialization.json.Json { ignoreUnknownKeys = true }
                    .decodeFromString(com.khouch.tv.remote.RemoteErrorBody.serializer(), r.errorBody()!!.string())
            }.getOrNull(),
        )
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: Exception) {
        com.khouch.tv.remote.RemotePlayResult.Failed("Couldn't reach the server.")
    }

    suspend fun remoteCommand(deviceId: String, type: String, positionMs: Long? = null, deltaMs: Long? = null): Boolean =
        runCatching { api().remoteCommand(com.khouch.tv.remote.RemoteCommandRequest(deviceId, type, positionMs, deltaMs)).isSuccessful }.getOrDefault(false)

    suspend fun handoff(deviceId: String): com.khouch.tv.remote.Handoff? = runCatching { api().handoff(deviceId).handoff }.getOrNull()

    /** Null = the other device could not be stopped (or is gone). */
    suspend fun handoffTake(deviceId: String, fromDeviceId: String, name: String): com.khouch.tv.remote.HandoffTaken? =
        runCatching { api().handoffTake(com.khouch.tv.remote.HandoffTakeRequest(deviceId, fromDeviceId, name)).body() }.getOrNull()
}
