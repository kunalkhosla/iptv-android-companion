package com.khouch.tv.data.api

import android.content.Context
import com.khouch.tv.BuildConfig
import com.khouch.tv.data.auth.CredentialStore
import com.khouch.tv.data.auth.Credentials
import com.khouch.tv.data.auth.PersistentCookieJar
import com.khouch.tv.data.auth.SignInRecovery
import kotlinx.serialization.json.Json
import okhttp3.Authenticator
import okhttp3.Cache
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.logging.HttpLoggingInterceptor
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory
import java.io.File
import java.util.concurrent.TimeUnit

// Builds Retrofit clients against a dynamic base URL. The Android TV
// app can repoint at any Khouch backend, so we don't hard-code the
// base URL — instead, every screen requests an api instance via the
// repository, which builds (or reuses) a Retrofit pointed at the
// currently-stored server URL.
class ApiFactory(
    private val cookieJar: PersistentCookieJar,
    private val context: Context,
    private val credentialStore: CredentialStore,
) {

    private val json: Json = Json {
        ignoreUnknownKeys = true
        coerceInputValues = true
        isLenient = true
    }

    // Separate client used only by the 401 authenticator below. Reusing
    // the main client would risk recursive 401 → authenticate → 401
    // loops if the login itself somehow returned 401. Same cookie jar
    // though, so the Set-Cookie from /api/login lands where the main
    // client will read it on retry.
    private val loginOnlyClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .cookieJar(cookieJar)
            // A redirect must not carry the password to another host.
            .followRedirects(false)
            .followSslRedirects(false)
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .build()
    }

    // Self-heal on 401: sign in again with the saved or build-embedded
    // credentials and retry the original request once. The cookie jar picks
    // up the new khouch_session set-cookie from the login response, so
    // the retry goes out with valid auth. Without this, anything that
    // invalidates a session — server restart, expiry, manual cookie
    // wipe — surfaces a 401 to the user instead of self-recovering.
    // With nothing that works, the UI is sent to Login (AuthEvents).
    private val reLoginAuthenticator = Authenticator { _, response ->
        // Already retried once on this chain — give up to avoid loops.
        if (response.request.header(RETRY_HEADER) != null) return@Authenticator null
        if (response.request.url.encodedPath.endsWith("/api/login")) return@Authenticator null
        // Only the configured server's 401 is about this sign-in.
        val server = cached?.first?.let { SignInRecovery.origin(it) }
        if (server != SignInRecovery.origin(response.request.url)) return@Authenticator null
        // A server without unlock-from-a-phone: don't sign in again over it.
        if (response.request.url.encodedPath.contains("/api/unlock/") &&
            response.peekBody(256).string().contains("profile required")
        ) return@Authenticator null
        // Parental PIN: signing in again would not help (the interceptor reports it).
        if (ProfileLock.isLockedBody(response.peekBody(256).string())) return@Authenticator null

        val loginUrl = response.request.url.newBuilder().encodedPath("/api/login").build()
        val saved = credentialStore.get(SignInRecovery.origin(loginUrl))
        val candidates = SignInRecovery.candidates(
            saved, Credentials(BuildConfig.AUTO_LOGIN_USER, BuildConfig.AUTO_LOGIN_PASS))
        val outcome = SignInRecovery.signIn(
            candidates,
            send = { c ->
                val body = """{"user":${jsonString(c.user)},"pass":${jsonString(c.pass)}}"""
                    .toRequestBody("application/json".toMediaType())
                // Accept JSON so the server returns 200 {ok:true} instead of
                // the browser-style 302 → /. Following that redirect would
                // land on the Basic-Auth-gated home page and come back as 401,
                // masking the actually-successful login.
                val loginReq = Request.Builder()
                    .url(loginUrl)
                    .post(body)
                    .header("Accept", "application/json")
                    .build()
                runCatching { loginOnlyClient.newCall(loginReq).execute() }
                    .getOrNull()
                    ?.use { it.code }
            },
            rejected = { c -> if (c == saved) credentialStore.forget(c) },
        )
        if (outcome != SignInRecovery.Outcome.SignedIn) {
            // Only when the session itself is gone, not just the profile.
            if (outcome == SignInRecovery.Outcome.SignInNeeded &&
                response.peekBody(256).string().contains("auth required")
            ) {
                cookieJar.clear()
                AuthEvents.needsLogin.tryEmit(Unit)
            }
            return@Authenticator null
        }

        // The session cookie is now fresh, but the profile cookie may
        // ALSO have gone stale (same root cause — invalid signature
        // after server-side state change). The token format is
        // `<id>.<hmac>`, so we can recover the previously-selected
        // profile id locally and ask the server to re-issue a fresh
        // cookie for it. That keeps the user on the same profile
        // they had before instead of dumping them to the picker, and
        // turns the otherwise-fatal "profile required" 401 into a
        // silent recovery.
        cookieJar.snapshotByName("khouch_profile")?.let { stale ->
            val profileId = stale.substringBefore('.', "").takeIf { it.isNotBlank() }
            if (profileId != null) {
                val selectUrl = response.request.url.newBuilder().encodedPath("/api/profile/select").build()
                val selBody = """{"id":${jsonString(profileId)}}"""
                    .toRequestBody("application/json".toMediaType())
                val selReq = Request.Builder()
                    .url(selectUrl)
                    .post(selBody)
                    .header("Accept", "application/json")
                    .build()
                runCatching { loginOnlyClient.newCall(selReq).execute() }
                    .getOrNull()
                    ?.close()
            }
        }

        android.util.Log.i("KhouchAuth", "self-healed 401 on ${response.request.url.encodedPath}")
        response.request.newBuilder().header(RETRY_HEADER, "1").build()
    }

    // 50 MB HTTP cache. The server sets Cache-Control: private, max-age=N
    // on the cacheable detail endpoints (poster / similar / series info /
    // category), so OkHttp transparently serves repeats from disk without
    // a network round-trip. Combined with the repository-level TTL caches,
    // this gives us three layers: in-memory (process lifetime, TTL'd),
    // OkHttp disk (across restarts, respects Cache-Control), and Coil
    // disk (image bytes).
    // Public so the Settings screen can display size + evict on demand.
    val httpCache: Cache by lazy {
        Cache(File(context.cacheDir, "okhttp"), 50L * 1024 * 1024)
    }

    private val okhttp: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .cookieJar(cookieJar)
            .cache(httpCache)
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .authenticator(reLoginAuthenticator)
            .addInterceptor { chain ->
                val response = chain.proceed(chain.request())
                if (response.code == 401 && ProfileLock.isLockedBody(response.peekBody(256).string())) {
                    ProfileLock.locked.tryEmit(Unit)
                }
                response
            }
            // Helpful while bringing the app up; flip to NONE for release.
            .addInterceptor(HttpLoggingInterceptor().setLevel(HttpLoggingInterceptor.Level.BASIC))
            .build()
    }

    @Volatile private var cached: Pair<String, KhouchApi>? = null

    fun api(baseUrl: String): KhouchApi {
        val normalized = baseUrl.trim().trimEnd('/') + "/"
        cached?.let { (url, api) -> if (url == normalized) return api }
        val api = Retrofit.Builder()
            .baseUrl(normalized)
            .client(okhttp)
            .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
            .build()
            .create(KhouchApi::class.java)
        cached = normalized to api
        return api
    }

    val httpClient: OkHttpClient get() = okhttp

    private companion object {
        const val RETRY_HEADER = "X-Khouch-Auth-Retry"
        // Minimal JSON-string escape for typed or built-in credentials.
        fun jsonString(s: String): String = buildString {
            append('"')
            for (c in s) when (c) {
                '\\', '"' -> { append('\\'); append(c) }
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> if (c < ' ') append("\\u%04x".format(c.code)) else append(c)
            }
            append('"')
        }
    }
}
