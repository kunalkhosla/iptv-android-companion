package com.khouch.core.data.repo

import com.khouch.core.data.api.ApiFactory
import com.khouch.core.data.api.KhouchApi
import com.khouch.core.data.auth.PersistentCookieJar
import com.khouch.core.data.model.BootstrapResponse
import com.khouch.core.data.model.Category
import com.khouch.core.data.model.EpgResponse
import com.khouch.core.data.model.Feedback
import com.khouch.core.data.model.IndexResponse
import com.khouch.core.data.model.LoginRequest
import com.khouch.core.data.model.LoginResponse
import com.khouch.core.data.model.MovieInfoResponse
import com.khouch.core.data.model.OkResponse
import com.khouch.core.data.model.PosterResponse
import com.khouch.core.data.model.Profile
import com.khouch.core.data.model.ProfilesResponse
import com.khouch.core.data.model.ProgressUpdate
import com.khouch.core.data.model.SelectProfileRequest
import com.khouch.core.data.model.SeriesInfoResponse
import com.khouch.core.data.model.StillsResponse
import com.khouch.core.data.model.Stream
import com.khouch.core.data.model.StreamUrls
import com.khouch.core.data.model.UserState
import com.khouch.core.data.model.UserStatePatch
import com.khouch.core.data.prefs.UserPrefs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import com.khouch.core.data.outbox.OutboxLogic
import com.khouch.core.data.outbox.OutboxData
import com.khouch.core.data.outbox.PendingEvent
import com.khouch.core.data.outbox.PostDecision
import com.khouch.core.data.outbox.SelfBootstrapGate
import kotlinx.coroutines.CancellationException
import com.khouch.core.data.outbox.PendingProgress
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

class KhouchRepository(
    private val apiFactory: ApiFactory,
    private val cookieJar: PersistentCookieJar,
    private val userPrefs: UserPrefs,
    // Durable queue for progress / recents / play events that couldn't be
    // posted (offline). Null = no queueing (previous behaviour).
    private val outbox: com.khouch.core.data.outbox.OutboxStore? = null,
) {

    private suspend fun api(): KhouchApi = apiFactory.api(userPrefs.serverUrlOnce())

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

    /** The active profile's autoplay setting (the server resolves kid defaults). */
    fun autoplay(): com.khouch.core.data.model.AutoplaySetting =
        _profile.value?.autoplay ?: com.khouch.core.data.model.AutoplaySetting()

    /** Saves the active profile's autoplay setting and mirrors the server's answer. */
    suspend fun setAutoplay(next: Boolean, stopAfter: Int) {
        val p = _profile.value ?: return
        val r = api().updateProfile(
            p.id,
            com.khouch.core.data.model.ProfilePatch(com.khouch.core.data.model.AutoplayPatch(next, stopAfter)),
        )
        val a = r.autoplay ?: com.khouch.core.data.model.AutoplaySetting(next, stopAfter, custom = true)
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
    private val _filterConfig = MutableStateFlow<com.khouch.core.data.model.FilterConfig?>(null)
    val filterConfig: StateFlow<com.khouch.core.data.model.FilterConfig?> = _filterConfig.asStateFlow()

    // Disk tab visibility — enabled + present only for the owner's own
    // session (server-enforced; this just drives whether the tab shows).
    private val _diskEnabled = MutableStateFlow(false)
    val diskEnabled: StateFlow<Boolean> = _diskEnabled.asStateFlow()
    // Save to Disk button: owner account, adult profile, server has a Disk folder.
    private val _canSaveToDisk = MutableStateFlow(false)
    val canSaveToDisk: StateFlow<Boolean> = _canSaveToDisk.asStateFlow()

    // --- Auth ---

    suspend fun probeHealth() = api().health()

    suspend fun login(user: String, pass: String): LoginResponse =
        api().login(LoginRequest(user, pass))

    // Runs before an explicit sign-out reaches the server, while the session
    // cookie is still valid (the phone's Cast hub stops its receiver stream
    // here). Bounded; a failure never blocks the logout. A null `profile`
    // alone is NOT a sign-out: selectProfile clears it before bootstrap.
    @Volatile var beforeSignOut: (suspend () -> Unit)? = null

    suspend fun logout(): OkResponse {
        com.khouch.core.variants.VariantChoiceMemory.onProfile(null)
        try {
            kotlinx.coroutines.withTimeoutOrNull(5_000L) { beforeSignOut?.invoke() }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
        }
        return logoutRemote()
    }

    private suspend fun logoutRemote(): OkResponse = api().logout().also {
        cookieJar.clear()
        // Queued writes belong to the account that just signed out.
        generation++
        resetOutboxSession(clear = true)
        _categories.value = emptyMap()
        _streams.value = emptyMap()
        _byId.value = emptyMap()
        _profile.value = null
        _userState.value = UserState()
        _filterConfig.value = null
        _diskEnabled.value = false
        _canSaveToDisk.value = false
        resetReminders()
    }

    suspend fun listProfiles(): ProfilesResponse = api().profiles()

    /** Re-lock this device ("switch profile"). An older server has no such call. */
    suspend fun lockProfile() { runCatching { api().lockProfile() } }

    /** True when the current profile needs its PIN again; false if unknown. */
    suspend fun profileLocked(): Boolean = runCatching { api().profileStatus().locked }.getOrDefault(false)

    suspend fun profileKeepalive() { runCatching { api().profileKeepalive() } }

    suspend fun unlockPending(id: String? = null) = api().unlockPending(id)
    suspend fun unlockApprove(body: com.khouch.core.data.api.UnlockApproval) = api().unlockApprove(body)
    suspend fun unlockAddKey(body: com.khouch.core.data.api.UnlockKeyRequest) = api().unlockAddKey(body).keyId
    suspend fun unlockRemoveKey(keyId: String) { runCatching { api().unlockRemoveKey(keyId) } }

    suspend fun profileAddKey(body: com.khouch.core.data.api.ProfileKeyRequest) = api().profileAddKey(body).keyId
    suspend fun profileChallenge(profileId: String, keyId: String) =
        api().profileChallenge(com.khouch.core.data.api.ProfileChallengeRequest(profileId, keyId)).challenge

    suspend fun selectProfile(id: String, pin: String? = null): OkResponse =
        switchProfile(id) { api().selectProfile(SelectProfileRequest(id, pin)) }

    /** selectProfile, proven by this phone's fingerprint key instead of the PIN. */
    suspend fun selectProfileByFingerprint(body: com.khouch.core.data.api.ProfileFingerprintUnlock): OkResponse =
        switchProfile(body.profileId) { api().profileFingerprintUnlock(body) }

    private suspend fun switchProfile(id: String, select: suspend () -> OkResponse): OkResponse {
        // "Watch in" picks are per profile.
        com.khouch.core.variants.VariantChoiceMemory.onProfile(id)
        // No queueing / flushing while the cookie's profile is in flux, and
        // nothing may be tagged with the outgoing profile afterwards.
        profileSwitching = true
        generation++
        outbox?.update { it.copy(lastProfileId = "") }
        resetOutboxSession(clear = false)
        val r = try {
            select()
        } catch (e: Throwable) {
            profileSwitching = false
            throw e
        }
        // The cookie now names the new profile: invalidate anything a bootstrap
        // started mid-switch may have stored, before queueing re-opens.
        generation++
        outbox?.update { it.copy(lastProfileId = "") }
        resetOutboxSession(clear = false)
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
        _canSaveToDisk.value = false
        resetReminders()
        profileSwitching = false
        runCatching { bootstrap() }
        return r
    }

    // --- Catalog hydration ---

    suspend fun bootstrap(): BootstrapResponse {
        val gen = generation
        val b = api().bootstrap()
        // A selectProfile / logout began while this was in flight: its result
        // belongs to the previous profile; discard it (no state, no lastProfileId).
        if (gen != generation) return b
        _categories.value = b.categories
        _profile.value = b.profile
        b.profile?.id?.let { pid -> outbox?.update { it.copy(lastProfileId = pid) } }
        b.userState?.let { us ->
            // Snapshot of what the server really has: gates every flush and
            // seeds the replay of recents / lastEpisode writes.
            serverProgress = us.progress
            serverRecents = us.recents
            serverLastEpisode = us.lastEpisode
            serverLastPlayed = b.lastPlayed
            serverWatched = us.watched
            snapshotAt = System.currentTimeMillis()
            _userState.value = mergeOutbox(us)
            bootstrapped = b.profile != null
        }
        // This flush must not bootstrap again (that is the loop).
        ioScope.launch {
            try { flushOutbox(allowSelfBootstrap = false) }
            catch (e: CancellationException) { throw e } catch (e: Exception) { }
        }
        _filterConfig.value = b.filterConfig
        _diskEnabled.value = b.disk?.enabled == true && b.disk.isOwner
        _canSaveToDisk.value = com.khouch.core.disk.SaveToDisk.canSave(
            isOwner = b.disk?.isOwner == true,
            diskPath = b.disk?.path,
            kidsBirthYear = b.profile?.kidsBirthYear,
        )
        return b
    }

    // Fetch the server-prebuilt home payload (rails + hero, with
    // pre-sized TMDB poster URLs inline). Cheap — ~180 KB vs 19.7 MB
    // for the equivalent client-side rail computation.
    // Match alerts + movie night: never cached (they depend on the guide and the clock).
    suspend fun matchAlerts(): com.khouch.core.data.model.MatchAlertsResponse = api().matchAlerts()
    suspend fun followMatch(label: String) = api().followMatch(com.khouch.core.data.model.FollowRequest(label))
    suspend fun unfollowMatch(id: String) = api().unfollowMatch(id)
    suspend fun movieNightOptions() = api().movieNightOptions()
    suspend fun movieNight(request: com.khouch.core.data.model.MovieNightRequest) = api().movieNight(request)

    suspend fun home(mode: String): com.khouch.core.data.model.HomeResponse =
        api().home(mode)

    suspend fun homeRail(mode: String, categoryId: String): com.khouch.core.data.model.HomeRail? =
        api().homeRail(mode, categoryId).rails.firstOrNull { it.categoryId == categoryId }

    // Server-prebuilt per-language collection rails (e.g. Hindi),
    // scoped to a Movies/Series sub-mode. Cheap like home().
    suspend fun collection(lang: String, mode: String): com.khouch.core.data.model.CollectionResponse =
        api().collection(lang, mode)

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

    fun categoriesForMode(mode: String): List<Category> = _categories.value[mode].orEmpty()

    // --- Detail ---

    /** Null = unknown, or not allowed for this profile. Other failures throw. */
    suspend fun openTitle(link: com.khouch.core.data.model.TitleLink): com.khouch.core.data.model.OpenTitle? = try {
        api().openTitle(link.type, link.id)
    } catch (e: retrofit2.HttpException) {
        if (e.code() == 404) null else throw e
    }

    suspend fun movieInfo(id: Int): MovieInfoResponse =
        api().movieOrSeriesInfo("movie", id)

    suspend fun streamsByCategory(mode: String, categoryId: String): List<Stream> =
        api().streamsByCategory(mode, categoryId)

    suspend fun seriesInfo(id: Int): SeriesInfoResponse = api().seriesInfo(id)

    suspend fun diskSeriesInfo(id: Long): com.khouch.core.data.model.DiskSeriesInfo =
        api().diskSeriesInfo(id)

    // "More from <actor/director>" — resolves a name to TMDB
    // person, returns their filmography intersected with our local
    // catalog. Powers the cast-card click and director-link flows
    // on detail screens.
    suspend fun personCredits(name: String) =
        api().personCredits(name)

    /** Remove one title from Continue Watching (server: recents + position, series up-next flag). */
    suspend fun removeRecent(mode: String, id: Long) {
        val cur = _userState.value
        _userState.value = cur.copy(
            recents = cur.recents.toMutableMap().apply { this[mode] = this[mode].orEmpty().filter { it != id } },
            progress = cur.progress - "$mode:$id",
        )
        api().deleteRecentItem(mode, id)
    }

    // "Notify me when it lands on Khouch" (iptv-webui lib/notify-me.js): this
    // profile's list of TMDB titles the catalog lacks. Screens call
    // loadNotifyMe() on open (the list is per profile). null = not loaded for
    // this profile yet (cleared on profile switch / sign-out).
    private val _notifyMe = kotlinx.coroutines.flow.MutableStateFlow<List<com.khouch.core.data.model.NotifyEntry>?>(null)
    val notifyMe: kotlinx.coroutines.flow.StateFlow<List<com.khouch.core.data.model.NotifyEntry>?> = _notifyMe.asStateFlow()

    // Responses for a previous profile (switched / signed out meanwhile) are dropped.
    private fun setNotifyList(gen: Int, items: List<com.khouch.core.data.model.NotifyEntry>) {
        if (gen == remindersGen.get()) _notifyMe.value = items
    }

    suspend fun loadNotifyMe() {
        val gen = remindersGen.get()
        setNotifyList(gen, api().notifyMe().items)
    }

    /** On / off for [card]. A title that is in the catalog after all comes back as [CatalogRef] (HTTP 409). */
    suspend fun setNotify(card: com.khouch.core.data.model.TmdbCard, on: Boolean): com.khouch.core.data.model.CatalogRef? {
        val gen = remindersGen.get()
        if (!on) {
            setNotifyList(gen, api().removeNotifyMe(card.kind, card.tmdbId).items)
            return null
        }
        return try {
            setNotifyList(gen, api().addNotifyMe(
                com.khouch.core.data.model.NotifyMeRequest(card.tmdbId, card.kind, card.title, card.year, card.poster),
            ).items)
            null
        } catch (e: retrofit2.HttpException) {
            if (e.code() != 409) throw e
            val body = runCatching { e.response()?.errorBody()?.string() }.getOrNull() ?: throw e
            runCatching { kotlinx.serialization.json.Json { ignoreUnknownKeys = true }.decodeFromString(com.khouch.core.data.model.CatalogRef.serializer(), body) }.getOrNull() ?: throw e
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
    suspend fun similar(mode: String, id: Int) =
        api().similar(mode, id)

    // Source-side full duration in seconds. Used by the player to
    // render a scrubber spanning the entire movie even when the
    // server is still transcoding (HLS playlist would otherwise
    // report a much shorter duration). Returns null when the panel
    // didn't supply duration_secs.
    suspend fun movieDurationSecs(id: Int): Int? = runCatching {
        val resp = api().movieOrSeriesInfo("movie", id)
        val info = resp.info as? kotlinx.serialization.json.JsonObject ?: return@runCatching null
        info["duration_secs"]?.let {
            (it as? kotlinx.serialization.json.JsonPrimitive)?.content?.toIntOrNull()
        }
    }.getOrNull()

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
                    .callTimeout(com.khouch.core.playback.LiveAvailability.PRECHECK_TIMEOUT_MS, java.util.concurrent.TimeUnit.MILLISECONDS)
                    .build()
                val req = okhttp3.Request.Builder().url(url).build()
                client.newCall(req).execute().use { r ->
                    val body = r.body?.source()?.let { src ->
                        src.request(256L * 1024)
                        src.buffer.snapshot().utf8()
                    }
                    com.khouch.core.playback.LiveAvailability.precheckAllows(r.code, body)
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                true
            }
        }


    // --- Stream URLs ---

    /** The channel's archive from [startSecs]; the URL is made absolute. */
    suspend fun catchup(id: Long, startSecs: Long): com.khouch.core.data.model.CatchupResponse {
        val raw = api().catchup(id, startSecs)
        val url = raw.url?.takeIf { it.isNotBlank() } ?: return raw
        val base = userPrefs.serverUrlOnce().trimEnd('/')
        return raw.copy(url = if (url.startsWith("/")) "$base$url" else url)
    }

    suspend fun catchupProgrammes(id: Long): List<com.khouch.core.data.model.CatchupProgramme> =
        api().catchupProgrammes(id).programmes

    suspend fun streamUrls(mode: String, id: Long, ext: String = "m3u8", anchorSecs: Int = 0, seriesId: Int = 0): StreamUrls {
        val raw = api().streamUrls(mode, id, ext, anchorSecs.takeIf { it > 0 }, seriesId.takeIf { mode == "series" && it > 0 })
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
            download = abs(raw.download),
            audioTrack = raw.audioTrack,
        )
    }

    // --- Title variants (language / quality copies) ---

    suspend fun variants(mode: String, id: Long): com.khouch.core.variants.VariantsResponse =
        api().variants(mode, id)

    // --- Subtitles ---
    // Only called after the user opens the subtitle picker (OpenSubtitles has a
    // small daily download quota; the server lists nothing it knows is missing).

    suspend fun subtitleOptions(mode: String, id: Long, season: Int?, episode: Int?): List<com.khouch.core.playback.SubtitleEntry> {
        val base = userPrefs.serverUrlOnce().trimEnd('/')
        return api().subtitles(mode, id, season, episode).map { e ->
            e.copy(url = when {
                e.url.startsWith("http://") || e.url.startsWith("https://") -> e.url
                e.url.startsWith("/") -> "$base${e.url}"
                else -> "$base/${e.url}"
            })
        }
    }

    // The VTT is behind the session cookie, which ExoPlayer can't send, so it is
    // fetched with the app's authenticated client and parsed into cues.
    suspend fun fetchSubtitleVtt(url: String): com.khouch.core.playback.SubtitleResult =
        kotlinx.coroutines.withContext(Dispatchers.IO) {
            try {
                val req = okhttp3.Request.Builder().url(url).header("Accept", "text/vtt").build()
                // enqueue + cancel-on-cancellation so switching language aborts the request.
                kotlinx.coroutines.suspendCancellableCoroutine<com.khouch.core.playback.SubtitleResult> { cont ->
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
                                        com.khouch.core.playback.SubtitleHttp.classify(r.code, r.header("Retry-After"))
                                    } else {
                                        val body = r.body?.string().orEmpty()
                                        com.khouch.core.playback.SubtitleResult.Ok(com.khouch.core.playback.WebVtt.parse(body))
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
            } catch (e: CancellationException) {
                throw e
            } catch (e: java.io.InterruptedIOException) {
                // SocketTimeoutException is one of these (30 s read timeout).
                com.khouch.core.playback.SubtitleResult.Timeout
            } catch (e: java.io.IOException) {
                com.khouch.core.playback.SubtitleResult.Offline
            } catch (e: Exception) {
                com.khouch.core.playback.SubtitleResult.Failed(0)
            }
        }

    suspend fun rememberedSubtitleLang(): String? =
        _profile.value?.id?.let { userPrefs.subtitleLang(it) }

    suspend fun rememberSubtitleLang(lang: String) {
        _profile.value?.id?.let { userPrefs.setSubtitleLang(it, lang) }
    }

    // Manual subtitle sync, per profile + title + language (offsetKey).
    // Saves are debounced on the repo's app-lifetime scope, so closing the
    // player right after a nudge doesn't drop it; a read sees the pending value.
    private data class PendingOffset(val profileId: String, val key: String, val ms: Long)
    private val offsetLock = Any()
    private var pendingOffset: PendingOffset? = null
    private var offsetSaveJob: kotlinx.coroutines.Job? = null
    // One writer, FIFO: an older value can never land after a newer one.
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private val offsetWriter = Dispatchers.IO.limitedParallelism(1)

    suspend fun subtitleOffset(key: String): Long? {
        val pid = _profile.value?.id ?: return null
        synchronized(offsetLock) { pendingOffset }?.let { if (it.profileId == pid && it.key == key) return it.ms }
        return userPrefs.subtitleOffset(pid, key)
    }

    fun saveSubtitleOffset(key: String, ms: Long) {
        val pid = _profile.value?.id ?: return
        synchronized(offsetLock) {
            // A different title/language pending: write it now, don't drop it.
            pendingOffset?.takeIf { it.key != key || it.profileId != pid }?.let { writeOffsetNow(it) }
            pendingOffset = PendingOffset(pid, key, ms)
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
            runCatching { userPrefs.setSubtitleOffset(p.profileId, p.key, p.ms) }
        }
    }

    suspend fun subtitleSizeIdx(): Int = userPrefs.subtitleSizeIdx()
    suspend fun setSubtitleSizeIdx(idx: Int) = userPrefs.setSubtitleSizeIdx(idx)

    // --- Downloads v2 ---

    private suspend fun absUrl(u: String?): String? {
        if (u.isNullOrBlank()) return null
        if (u.startsWith("http://") || u.startsWith("https://")) return u
        val base = userPrefs.serverUrlOnce().trimEnd('/')
        return if (u.startsWith("/")) "$base$u" else "$base/$u"
    }

    // --- Save to Disk (owner only; see core/disk/SaveToDisk.kt) ---

    /** Never throws (except cancellation): every failure comes back as an Error with text. */
    suspend fun saveToDisk(req: com.khouch.core.disk.DiskQueueRequest): com.khouch.core.disk.DiskQueueResult =
        try {
            val r = api().diskDownload(req)
            val text = (if (r.isSuccessful) r.body() else r.errorBody())?.use { it.string() }
            com.khouch.core.disk.SaveToDisk.parseQueueResponse(r.code(), text)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.w("KhouchDisk", "disk-download POST failed", e)
            com.khouch.core.disk.DiskQueueResult.Error("Couldn't save to Disk: ${com.khouch.core.util.friendlyError(e)}")
        }

    // Ids go in chunks so a very long show never overflows the request line
    // (a failed GET would show every episode as unsaved); results are merged.
    suspend fun diskJobs(mode: String, ids: Collection<Long>): com.khouch.core.disk.DiskJobsResponse {
        if (ids.isEmpty()) return api().diskDownloadJobs()
        val api = api()
        val chunks = ids.distinct().chunked(com.khouch.core.disk.SaveToDisk.IDS_PER_REQUEST)
        val parts = chunks.map { api.diskDownloadJobs(mode, it.joinToString(",")) }
        if (parts.size == 1) return parts[0]
        return com.khouch.core.disk.DiskJobsResponse(
            jobs = parts.flatMap { it.jobs }.distinctBy { it.id },
            window = parts.firstNotNullOfOrNull { it.window },
        )
    }

    suspend fun downloadPrepare(mode: String, id: Long): com.khouch.core.data.model.PrepareResponse =
        api().downloadPrepare(mode, id).let { it.copy(url = absUrl(it.url)) }

    suspend fun downloadStatus(mode: String, id: Long): com.khouch.core.data.model.PrepareResponse =
        api().downloadStatus(mode, id).let { it.copy(url = absUrl(it.url)) }

    suspend fun downloadDeleteCache(mode: String, id: Long) {
        api().downloadDeleteCache(mode, id).close()
    }

    // Audio tracks for a movie/series episode. The player surfaces these
    // in its audio-track picker; selecting one re-resolves with &at=<index>
    // appended to the signed transcode URL.
    suspend fun tracks(mode: String, id: Long, ext: String = "m3u8"): com.khouch.core.data.model.TracksResponse =
        api().tracks(mode, id, ext)

    // Best effort: frees the provider slot held by this title's server
    // transcoder (e.g. the Chromecast's) right away instead of waiting for
    // the idle reaper.
    suspend fun stopTranscode(mode: String, id: Long): Boolean = runCatching {
        api().transcodeStop(com.khouch.core.data.model.TranscodeStopRequest(mode, id)).ok
    }.getOrElse { if (it is CancellationException) throw it; false }

    // One pause keep-alive beat (PauseKeepalive). Network errors -> Failed
    // (try again next interval); never throws except on cancellation.
    suspend fun streamHeartbeat(mode: String, id: Long): com.khouch.core.playback.HeartbeatResult = runCatching {
        val r = api().streamHeartbeat(com.khouch.core.data.model.HeartbeatRequest(mode, id))
        val b = r.body()
        com.khouch.core.playback.PauseKeepalive.resultOf(r.code(), b?.kept, b?.reason)
    }.getOrElse { if (it is CancellationException) throw it; com.khouch.core.playback.HeartbeatResult.Failed }

    // --- TMDB ---

    suspend fun poster(mode: String, id: Int): PosterResponse = api().poster(mode, id)

    suspend fun trickplay(mode: String, id: Long): com.khouch.core.playback.TrickplayInfo = api().trickplay(mode, id)

    suspend fun markers(mode: String, id: Long): com.khouch.core.playback.SkipMarkers = api().markers(mode, id)

    suspend fun collectionDetail(id: Long): com.khouch.core.data.model.CollectionDetail = api().collectionDetail(id)

    suspend fun episodes(mode: String, id: Long): com.khouch.core.data.model.EpisodesResponse = api().episodes(mode, id)

    // One trickplay JPEG (session-authed, so not through Coil's own client).
    // Null on 404 / any failure: the preview just stays hidden.
    suspend fun trickplayFrame(mode: String, id: Long, t: Double): ByteArray? {
        val url = absUrl(com.khouch.core.playback.Trickplay.framePath(mode, id, t)) ?: return null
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

    // Absolute URL of a trailer's muted preview clip (null when the key or server URL is unusable).
    suspend fun trailerPreviewUrl(key: String?): String? =
        com.khouch.core.playback.Trailers.previewUrl(userPrefs.serverUrlOnce(), key)

    suspend fun seasonStills(seriesId: Int, seasonNum: Int): StillsResponse =
        api().seasonStills(seriesId, seasonNum)

    // --- EPG ---

    suspend fun epgShort(streamId: Int): EpgResponse = api().epgShort(streamId)

    // --- Live rescue (iptv-webui docs/LIVE_RESCUE.md) ---

    suspend fun liveAlternates(id: Long, reason: String) = api().liveAlternates(id, reason)

    // Leaving a rewound channel: free the provider connection now. Detached.
    fun stopRewindDetached(id: Long) {
        ioScope.launch { runCatching { api().transcodeStop(com.khouch.core.data.model.TranscodeStopRequest("live", id)) } }
    }

    // Detached: sent as the player closes or switches copies.
    fun postLiveHealthDetached(id: Long, r: com.khouch.core.playback.LiveHealthReport) {
        ioScope.launch {
            runCatching {
                api().liveHealth(id, com.khouch.core.data.model.LiveHealthBody(
                    ttffMs = r.ttffMs, stalls = r.stalls, stallMs = r.stallMs, reconnects = r.reconnects,
                    watchedMs = r.watchedMs, failed = r.failed, reason = r.reason,
                ))
            }
        }
    }

    // --- Programme reminders (iptv-webui docs/REMINDERS.md) ---

    private val _reminders = MutableStateFlow(com.khouch.core.data.model.RemindersResponse())
    val reminders = _reminders.asStateFlow()

    // Bumped on sign-out / profile switch: a response to a request made for
    // the previous profile is dropped instead of showing its reminders.
    private val remindersGen = java.util.concurrent.atomic.AtomicInteger()

    private fun resetReminders() {
        remindersGen.incrementAndGet()
        _notifyMe.value = null
        _reminders.value = com.khouch.core.data.model.RemindersResponse()
    }

    private suspend fun remindersCall(
        call: suspend () -> com.khouch.core.data.model.RemindersResponse,
    ): com.khouch.core.data.model.RemindersResponse {
        val gen = remindersGen.get()
        val r = call()
        if (gen == remindersGen.get()) _reminders.value = r
        return r
    }

    suspend fun refreshReminders(): com.khouch.core.data.model.RemindersResponse =
        remindersCall { api().reminders() }

    suspend fun addReminder(streamId: Long, title: String, startTs: Long, stopTs: Long) {
        remindersCall {
            api().createReminder(com.khouch.core.data.model.CreateReminderRequest(streamId, title, startTs, stopTs))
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

    suspend fun searchAll(q: String, limit: Int = 30): com.khouch.core.data.model.SearchAllResponse =
        api().searchAll(q, limit)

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
                )
            }.getOrNull()
        }
    }

    // --- Playback events ---

    suspend fun playEvent(mode: String, id: Long): OkResponse = try {
        api().playEvent(mode, id).also {
            _profile.value?.id?.let { pid -> ownPlayPostedAt[postedKey(pid, "$mode:$id")] = System.currentTimeMillis() }
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        queueEvent(OutboxLogic.KIND_PLAY, mode, id)
        throw e
    }

    suspend fun postProgress(mode: String, id: Long, position: Double, duration: Double): OkResponse =
        api().progress(mode, id, ProgressUpdate(position, duration))

    // Fire-and-forget variant: launches on the process-lifetime
    // scope so a navigating-away caller doesn't cancel the request.
    // Also writes the entry into the local userState so the Resume
    // button updates immediately without waiting for the round-trip.
    fun postProgressDetached(mode: String, id: Long, position: Double, duration: Double) {
        if (mode == "live" || position < 5) return
        // Local mirror so the UI sees the new resume timestamp on next
        // composition without waiting for the server round-trip.
        val t = System.currentTimeMillis()
        val cur = _userState.value
        val nextProgress = cur.progress.toMutableMap().apply {
            this["$mode:$id"] = kotlinx.serialization.json.JsonObject(
                mapOf(
                    "p" to kotlinx.serialization.json.JsonPrimitive(position),
                    "d" to kotlinx.serialization.json.JsonPrimitive(duration),
                    "t" to kotlinx.serialization.json.JsonPrimitive(t),
                )
            )
        }
        _userState.value = cur.copy(progress = nextProgress)
        ioScope.launch {
            val pid = queueProfileId() // outbox read: off the caller's thread
            // Serialized with flushes (and each other) so an older in-flight
            // post can't land after a newer one.
            flushMutex.withLock {
                val key = "$mode:$id"
                val pk = postedKey(pid, key)
                if ((postedT[pk] ?: 0L) >= t) return@withLock // a newer post already landed
                // The profile may have changed while waiting for the lock: don't
                // post under another profile's cookie; leave it queued under pid.
                val live = !profileSwitching && _profile.value?.id == pid
                val ok = if (!live) false else try {
                    api().progress(mode, id, ProgressUpdate(position, duration)); true
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    false
                }
                if (ok) {
                    postedT[pk] = maxOf(postedT[pk] ?: 0L, t)
                    if (pid != null) outbox?.update { OutboxLogic.clearProgressUpTo(it, pid, mode, id, t) }
                    // Connectivity evidently works: drain anything older.
                    if (outbox?.load()?.isEmpty == false) flushLocked()
                } else if (pid != null) {
                    // Offline / server down / profile changed: keep the newest position durably.
                    queuedThisSession += key
                    outbox?.update {
                        OutboxLogic.addProgress(it, PendingProgress(pid, mode, id, position, duration, t))
                    }
                }
            }
        }
    }

    // --- Outbox ---

    // True once a bootstrap succeeded THIS process session for the current
    // profile: until then the server snapshots below are not real, so
    // nothing is flushed.
    @Volatile private var bootstrapped = false
    // Bumped when a profile switch / logout begins (and again when the
    // switch lands); a bootstrap that started under an older value is discarded.
    @Volatile private var generation = 0
    @Volatile private var snapshotAt = 0L
    @Volatile private var serverLastPlayed: JsonElement? = null
    @Volatile private var serverWatched: List<String> = emptyList()
    private val selfBootstrapGate = SelfBootstrapGate()
    // Local time of this device's own successful play-event posts ("pid|mode:id").
    // The server's lastPlayed then reflects OUR play, not another device's.
    private val ownPlayPostedAt = java.util.concurrent.ConcurrentHashMap<String, Long>()

    private fun ownPlayFor(pid: String): Map<String, Long> =
        ownPlayPostedAt.filterKeys { it.startsWith("$pid|") }.mapKeys { it.key.substringAfter('|') }

    // The network (re)appeared: let the next flush bootstrap without waiting
    // out a backoff earned while offline.
    fun onNetworkAvailable() { selfBootstrapGate.reset() }
    @Volatile private var profileSwitching = false
    @Volatile private var serverProgress: Map<String, JsonElement> = emptyMap()
    @Volatile private var serverRecents: Map<String, List<Long>> = emptyMap()
    @Volatile private var serverLastEpisode: Map<String, JsonElement> = emptyMap()
    // `t` of posts that landed this session (guards against re-posting).
    private val postedT = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private val queuedThisSession: MutableSet<String> =
        java.util.concurrent.ConcurrentHashMap.newKeySet()
    private val flushMutex = kotlinx.coroutines.sync.Mutex()

    private companion object { const val SNAPSHOT_MAX_AGE_MS = 60_000L }

    private fun postedKey(pid: String?, key: String) = "${pid.orEmpty()}|$key"

    private fun resetOutboxSession(clear: Boolean) {
        bootstrapped = false
        serverProgress = emptyMap()
        serverRecents = emptyMap()
        serverLastEpisode = emptyMap()
        serverLastPlayed = null
        serverWatched = emptyList()
        snapshotAt = 0L
        postedT.clear()
        ownPlayPostedAt.clear()
        queuedThisSession.clear()
        selfBootstrapGate.reset()
        if (clear) outbox?.update { OutboxData() }
    }

    // Profile to tag a new entry with: the live profile, or (cold offline
    // start, before any bootstrap) the persisted one, which is cleared the
    // moment a profile switch / logout begins. null = don't queue.
    private fun queueProfileId(): String? {
        if (profileSwitching) return null
        return _profile.value?.id
            ?: outbox?.load()?.lastProfileId?.takeIf { it.isNotBlank() }
    }

    private fun mergeOutbox(us: UserState): UserState {
        val box = outbox?.load() ?: return us
        if (box.isEmpty) return us
        val pid = _profile.value?.id ?: return us
        return us.copy(
            progress = OutboxLogic.mergeProgress(us.progress, box, pid, queuedThisSession, serverLastPlayed, us.watched, ownPlayFor(pid)),
            recents = OutboxLogic.mergeRecents(us.recents, box, pid),
            lastEpisode = OutboxLogic.mergeLastEpisode(us.lastEpisode, box, pid),
        )
    }

    private suspend fun queueEvent(kind: String, mode: String, id: Long, season: Int = 0) {
        // Disk write: never on the (main-thread) caller.
        kotlinx.coroutines.withContext(Dispatchers.IO) {
            val pid = queueProfileId() ?: return@withContext
            outbox?.update {
                OutboxLogic.addEvent(it, PendingEvent(pid, kind, mode, id, System.currentTimeMillis(), season = season))
            }
        }
    }

    // Post everything queued for the current profile. Does nothing until a
    // bootstrap has succeeded this session (it tries one itself if a session
    // exists). Safe to call from anywhere, any number of times.
    suspend fun flushOutbox(allowSelfBootstrap: Boolean = true) {
        val store = outbox ?: return
        if (store.load().isEmpty) return
        if (!bootstrapped && allowSelfBootstrap && cookieJar.hasSession() && cookieJar.hasProfile()) {
            // Throttled (30 s, doubling on failure) so a stale cookie or a
            // profile-less bootstrap can't loop.
            if (selfBootstrapGate.tryAcquire(System.currentTimeMillis())) {
                val ok = try { bootstrap(); true } catch (e: CancellationException) { throw e } catch (e: Exception) { false }
                selfBootstrapGate.report(ok && bootstrapped)
            }
        }
        flushMutex.withLock { flushLocked() }
    }

    private suspend fun flushLocked() {
        val store = outbox ?: return
        if (!bootstrapped || profileSwitching) return
        val pid = _profile.value?.id ?: return
        fun stillCurrent() = !profileSwitching && _profile.value?.id == pid
        val now = System.currentTimeMillis()
        store.update { OutboxLogic.prune(it, now) }

        // 1) Recents / lastEpisode PUT full maps: rebuild from the freshly
        // re-read server snapshot + the pending entries, never from stale
        // local state.
        var box0 = OutboxLogic.forProfile(store.load(), pid)
        val needsMapPut = box0.events.any {
            it.kind == OutboxLogic.KIND_RECENT || it.kind == OutboxLogic.KIND_LAST_EPISODE
        }
        // These PUTs rebuild whole maps (the server drops shows a client
        // omits), so the snapshot must be fresh: refresh it (throttled) or skip.
        var mapsOk = true
        if (needsMapPut && now - snapshotAt > SNAPSHOT_MAX_AGE_MS) {
            if (selfBootstrapGate.tryAcquire(now)) {
                val ok = try { bootstrap(); true } catch (e: CancellationException) { throw e } catch (e: Exception) { false }
                selfBootstrapGate.report(ok && bootstrapped)
                if (!stillCurrent()) return
                box0 = OutboxLogic.forProfile(store.load(), pid)
            }
            mapsOk = bootstrapped && System.currentTimeMillis() - snapshotAt <= SNAPSHOT_MAX_AGE_MS
        }
        val recents = box0.events.filter { it.kind == OutboxLogic.KIND_RECENT }
        if (mapsOk && recents.isNotEmpty() && stillCurrent()) {
            val merged = OutboxLogic.mergeRecents(serverRecents, box0, pid)
            // Server replaces recents per mode: send only the modes we touch.
            val modes = OutboxLogic.pendingRecentModes(box0, pid)
            val patch = merged.filterKeys { it in modes }
            when (val r = attempt { api().putUserState(UserStatePatch(recents = patch)) }) {
                is Attempt.Ok -> {
                    serverRecents = merged
                    recents.forEach { e -> store.update { OutboxLogic.clearEvent(it, e) } }
                }
                is Attempt.Network -> return
                is Attempt.Http -> recents.forEach { e ->
                    store.update { if (OutboxLogic.isPermanentFailure(r.status)) OutboxLogic.clearEvent(it, e) else OutboxLogic.bumpEvent(it, e) }
                }
            }
        }
        val lastEps = box0.events.filter { it.kind == OutboxLogic.KIND_LAST_EPISODE }
        if (mapsOk && lastEps.isNotEmpty() && stillCurrent()) {
            val merged = OutboxLogic.mergeLastEpisode(serverLastEpisode, box0, pid)
            when (val r = attempt { api().putUserState(UserStatePatch(lastEpisode = merged)) }) {
                is Attempt.Ok -> {
                    serverLastEpisode = merged
                    lastEps.forEach { e -> store.update { OutboxLogic.clearEvent(it, e) } }
                }
                is Attempt.Network -> return
                is Attempt.Http -> lastEps.forEach { e ->
                    store.update { if (OutboxLogic.isPermanentFailure(r.status)) OutboxLogic.clearEvent(it, e) else OutboxLogic.bumpEvent(it, e) }
                }
            }
        }

        // 2) Progress first: the resume point matters more than the last-played stamp,
        // and is judged before our own play post changes the server lastPlayed.
        for (e in OutboxLogic.forProfile(store.load(), pid).progress) {
            if (!stillCurrent()) return
            when (OutboxLogic.decide(e, serverProgress, postedT[postedKey(pid, e.key)] ?: 0L, serverLastPlayed, serverWatched, ownPlayFor(pid))) {
                PostDecision.DROP -> store.update { OutboxLogic.clearProgressUpTo(it, pid, e.mode, e.id, e.t) }
                PostDecision.POST -> when (val r = attempt { api().progress(e.mode, e.id, ProgressUpdate(e.p, e.d)) }) {
                    is Attempt.Ok -> {
                        val pk = postedKey(pid, e.key)
                        postedT[pk] = maxOf(postedT[pk] ?: 0L, e.t)
                        store.update { OutboxLogic.clearProgressUpTo(it, pid, e.mode, e.id, e.t) }
                    }
                    is Attempt.Network -> return
                    // A transient HTTP error on one entry must not block the rest.
                    is Attempt.Http -> store.update {
                        if (OutboxLogic.isPermanentFailure(r.status)) OutboxLogic.clearProgressUpTo(it, pid, e.mode, e.id, e.t)
                        else OutboxLogic.bumpProgress(it, e)
                    }
                }
            }
        }

        // 3) Play events (last-played), oldest first; stale ones are dropped.
        for (e in OutboxLogic.forProfile(store.load(), pid).events
            .filter { it.kind == OutboxLogic.KIND_PLAY }.sortedBy { it.t }) {
            if (!stillCurrent()) return
            if (OutboxLogic.isStalePlay(e, now)) { store.update { OutboxLogic.clearEvent(it, e) }; continue }
            when (val r = attempt { api().playEvent(e.mode, e.id) }) {
                is Attempt.Ok -> {
                    ownPlayPostedAt[postedKey(pid, "${e.mode}:${e.id}")] = System.currentTimeMillis()
                    store.update { OutboxLogic.clearEvent(it, e) }
                }
                is Attempt.Network -> return
                is Attempt.Http -> store.update {
                    if (OutboxLogic.isPermanentFailure(r.status)) OutboxLogic.clearEvent(it, e) else OutboxLogic.bumpEvent(it, e)
                }
            }
        }
    }

    private sealed class Attempt {
        object Ok : Attempt()
        object Network : Attempt() // stop-and-keep: offline or session not accepted
        data class Http(val status: Int) : Attempt()
    }

    private suspend fun attempt(block: suspend () -> Unit): Attempt = try {
        block(); Attempt.Ok
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        val st = com.khouch.core.playback.PlaybackErrorPolicy.apiErrorStatus(e)
        // No response, or the session isn't accepted (401/403): stop and keep
        // everything without counting an attempt.
        if (st == 0 || st == 401 || st == 403) Attempt.Network else Attempt.Http(st)
    }

    // --- User-state mutations ---

    suspend fun toggleFavorite(mode: String, id: Long): Boolean {
        val idL = id
        val cur = _userState.value
        val list = cur.favorites[mode].orEmpty()
        val nextList = if (idL in list) list - idL else list + idL
        val nextFavs = cur.favorites.toMutableMap().apply { this[mode] = nextList }
        _userState.value = cur.copy(favorites = nextFavs)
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
        api().putUserState(UserStatePatch(myList = nextMyList))
        return idL in nextList
    }

    // Taste feedback toggle. up/down are mutually exclusive per id —
    // setting one clears the other; toggling the lit direction again
    // clears it. Mirrors the web client's toggleFeedback(). VOD only
    // (mode is never "live" — callers gate that).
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
        try {
            pushRecentRemote(mode, id)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            queueEvent(OutboxLogic.KIND_RECENT, mode, id)
            throw e
        }
    }

    private suspend fun pushRecentRemote(mode: String, id: Long) {
        val idL = id
        val cur = _userState.value
        val list = cur.recents[mode].orEmpty()
        val deduped = (listOf(idL) + list.filter { it != idL }).take(100)
        val nextRecents = cur.recents.toMutableMap().apply { this[mode] = deduped }
        _userState.value = cur.copy(recents = nextRecents)
        api().putUserState(UserStatePatch(recents = nextRecents))
    }

    suspend fun setLastEpisode(seriesId: Int, episodeId: Long, season: Int = 0) {
        try {
            setLastEpisodeRemote(seriesId, episodeId, season, System.currentTimeMillis())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            queueEvent(OutboxLogic.KIND_LAST_EPISODE, seriesId.toString(), episodeId, season)
            throw e
        }
    }

    private suspend fun setLastEpisodeRemote(seriesId: Int, episodeId: Long, season: Int, whenMs: Long) {
        val cur = _userState.value
        // Server shape: `{ episode_id, season, when }` per series; it keeps
        // the entry with the newest `when`.
        val entry: kotlinx.serialization.json.JsonElement =
            OutboxLogic.lastEpisodeEntry(episodeId, season, whenMs)
        val nextLE = cur.lastEpisode.toMutableMap().apply { this[seriesId.toString()] = entry }
        _userState.value = cur.copy(lastEpisode = nextLE)
        api().putUserState(UserStatePatch(lastEpisode = nextLE))
    }

    // Fire-and-forget variant on the process-lifetime ioScope so a quick
    // BACK out of the player doesn't cancel the write. Used by the player
    // VM to record lastEpisode on every series resolve (manual pick AND
    // autoplay), keeping cross-device Resume pointed at the episode the
    // user is actually on after a binge.
    fun setLastEpisodeDetached(seriesId: Int, episodeId: Long, season: Int = 0) {
        ioScope.launch { runCatching { setLastEpisode(seriesId, episodeId, season) } }
    }

    fun isFavorite(mode: String, id: Long): Boolean =
        _userState.value.favorites[mode]?.contains(id) == true

    fun isInMyList(mode: String, id: Long): Boolean =
        _userState.value.myList[mode]?.contains(id) == true

    // Returns "up" / "down" / null. Mutually exclusive by construction
    // of toggleFeedback, so at most one of the two checks is ever true.
    fun feedbackFor(mode: String, id: Long): String? {
        val s = _userState.value.feedback
        return when {
            s.up[mode]?.contains(id) == true -> "up"
            s.down[mode]?.contains(id) == true -> "down"
            else -> null
        }
    }

    fun progressFor(mode: String, id: Long): com.khouch.core.data.model.ProgressEntry? {
        val raw = _userState.value.progress["$mode:$id"] ?: return null
        return runCatching {
            val o = raw.jsonObject
            com.khouch.core.data.model.ProgressEntry(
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
        com.khouch.core.playback.Trailers.streamUrl(userPrefs.serverUrlOnce(), key)

    // Same cookie jar + 401 re-login authenticator as every API call, but a
    // long read timeout (the first request blocks while the server downloads
    // the trailer) and no disk cache (mp4 bytes would evict the API cache).
    val trailerHttpClient: okhttp3.OkHttpClient by lazy {
        apiFactory.httpClient.newBuilder()
            .readTimeout(com.khouch.core.playback.Trailers.READ_TIMEOUT_MS, java.util.concurrent.TimeUnit.MILLISECONDS)
            .cache(null)
            .build()
    }

    suspend fun setServerUrl(url: String) = userPrefs.setServerUrl(url)

    // --- Phone as remote + continue on another device ---
    suspend fun remoteSync(body: kotlinx.serialization.json.JsonObject) = api().remoteSync(body)
    suspend fun remoteBye(deviceId: String) { api().remoteBye(com.khouch.core.remote.RemoteByeRequest(deviceId)) }
    suspend fun remoteDevices() = api().remoteDevices().devices

    suspend fun remotePlay(request: com.khouch.core.remote.RemotePlayRequest): com.khouch.core.remote.RemotePlayResult = try {
        val r = api().remotePlay(request)
        if (r.isSuccessful) com.khouch.core.remote.RemotePlayResult.Started(request.deviceId)
        else com.khouch.core.remote.RemotePlayResult.ofError(
            r.code(),
            runCatching {
                kotlinx.serialization.json.Json { ignoreUnknownKeys = true }
                    .decodeFromString(com.khouch.core.remote.RemoteErrorBody.serializer(), r.errorBody()!!.string())
            }.getOrNull(),
        )
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: Exception) {
        com.khouch.core.remote.RemotePlayResult.Failed("Couldn't reach the server.")
    }

    suspend fun remoteCommand(deviceId: String, type: String, positionMs: Long? = null, deltaMs: Long? = null): Boolean =
        runCatching { api().remoteCommand(com.khouch.core.remote.RemoteCommandRequest(deviceId, type, positionMs, deltaMs)).isSuccessful }.getOrDefault(false)

    suspend fun handoff(deviceId: String): com.khouch.core.remote.Handoff? = runCatching { api().handoff(deviceId).handoff }.getOrNull()

    /** Null = the other device could not be stopped (or is gone). */
    suspend fun handoffTake(deviceId: String, fromDeviceId: String, name: String): com.khouch.core.remote.HandoffTaken? =
        runCatching { api().handoffTake(com.khouch.core.remote.HandoffTakeRequest(deviceId, fromDeviceId, name)).body() }.getOrNull()
}
