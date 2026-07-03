package com.khouch.core.data.api

import com.khouch.core.data.auth.PersistentCookieJar
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.logging.HttpLoggingInterceptor
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory
import java.util.concurrent.TimeUnit

class ApiFactory(private val cookieJar: PersistentCookieJar) {

    private val json: Json = Json {
        ignoreUnknownKeys = true
        coerceInputValues = true
        isLenient = true
    }

    // Separate client (same cookie jar, no 401 interceptor) for the
    // profile re-select retry below, so re-selecting can't recurse back
    // into the 401 handler.
    private val reauthClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .cookieJar(cookieJar)
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .build()
    }

    private val okhttp: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .cookieJar(cookieJar)
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .addInterceptor(HttpLoggingInterceptor().setLevel(HttpLoggingInterceptor.Level.BASIC))
            .addInterceptor { chain ->
                val request = chain.request()
                val response = chain.proceed(request)
                if (response.code != 401) return@addInterceptor response

                // The server returns 401 for BOTH "auth required" (the
                // session itself is invalid) and "profile required" (the
                // session is fine, only the profile cookie went stale).
                // Treating them the same wiped a perfectly good session and
                // forced a full re-login on every profile-cookie hiccup. (#13)
                // Pinned to the server contract: iptv-webui server.js emits
                // `{ error: "profile required" }` (vs `{ error: "auth required" }`)
                // for the two 401 cases. Body is ~30 bytes, well within peek.
                // If that string ever changes server-side, update it here too
                // (same cross-repo contract rule as the rest of the API).
                val body = runCatching { response.peekBody(256).string() }.getOrNull().orEmpty()
                val profileRequired = body.contains("profile required")
                val alreadyRetried = request.header(RETRY_HEADER) != null
                val isSelectCall = request.url.encodedPath.endsWith("/api/profile/select")

                if (profileRequired && !alreadyRetried && !isSelectCall) {
                    // Recover the previously-selected profile id from the
                    // stale cookie ("<id>.<hmac>") and re-select it — no
                    // credentials needed, the session is still valid — then
                    // retry the original request once.
                    val profileId = cookieJar.snapshotByName("khouch_profile")
                        ?.substringBefore('.', "")
                        ?.takeIf { it.isNotBlank() }
                    if (profileId != null && reselectProfile(request, profileId)) {
                        response.close()
                        return@addInterceptor chain.proceed(
                            request.newBuilder().header(RETRY_HEADER, "1").build())
                    }
                }

                // Genuine auth failure (or the profile re-select failed):
                // wipe and bounce to login.
                cookieJar.clear()
                AuthEvents.needsLogin.tryEmit(Unit)
                response
            }
            .build()
    }

    // POST /api/profile/select for the stale-profile-cookie recovery path.
    // Returns true if the server accepted it (a fresh khouch_profile
    // cookie lands in the jar for the retry).
    private fun reselectProfile(orig: Request, profileId: String): Boolean {
        // Build the select URL from the SAME base the Retrofit client uses
        // (preserves any base-path prefix on a self-hosted deployment, e.g.
        // https://host/khouch/). Falls back to resolving against the failed
        // request's origin if no base is cached yet.
        val base = cached?.first
        val url = if (base != null) (base + "api/profile/select").toHttpUrl()
                  else orig.url.newBuilder().encodedPath("/api/profile/select").build()
        val payload = """{"id":${jsonString(profileId)}}"""
            .toRequestBody("application/json".toMediaType())
        val req = Request.Builder()
            .url(url)
            .post(payload)
            .header("Accept", "application/json")
            .build()
        return runCatching { reauthClient.newCall(req).execute() }
            .getOrNull()
            ?.use { it.isSuccessful }
            ?: false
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
        // Minimal JSON-string escape for the profile id.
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
