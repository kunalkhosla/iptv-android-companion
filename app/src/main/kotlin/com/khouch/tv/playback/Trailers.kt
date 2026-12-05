package com.khouch.tv.playback

/**
 * Pure rules for native trailer playback (GET /api/trailer/{key}.mp4).
 *
 * Trailers are NOT IPTV: they never go through /api/stream or the live
 * admission slot. The server downloads the YouTube trailer on first
 * request (no bytes for ~10-45s) and then serves a plain mp4 with Range support,
 * or 404 {"error":"trailer_unavailable"}. Contract: iptv-webui docs/TRAILERS.md.
 *
 * Copy of :core's com.khouch.core.playback.Trailers (the phone uses that one)
 * because :app does not depend on :core — keep the two in sync.
 */
object Trailers {
    /** category_id the server stamps on the "New trailers" home rail (movie + series payloads). */
    const val RAIL_CATEGORY_ID = "__rail-new-trailers"
    /** Title fallback for a server that sends the rail without a category_id. */
    const val RAIL_TITLE = "New trailers"

    /** Never sit on a spinner longer than this (first-fetch wait or a mid-play stall). */
    const val STALL_TIMEOUT_MS = 60_000L
    /** After this long still loading, explain that the server is fetching the trailer. */
    const val SLOW_HINT_MS = 4_000L
    /** OkHttp read timeout for the trailer request: the server holds the response while it downloads. */
    const val READ_TIMEOUT_MS = 65_000L

    // Same rule as the server (else it answers 400 bad_key); YouTube ids are
    // 11 chars, and nothing here can change the URL path.
    private val KEY_RE = Regex("^[A-Za-z0-9_-]{6,20}$")

    fun isValidKey(key: String?): Boolean = key != null && KEY_RE.matches(key)

    /** Absolute trailer URL on the Khouch server, or null when the server URL or key is unusable. */
    fun streamUrl(serverUrl: String?, key: String?): String? {
        val base = serverUrl?.trim()?.trimEnd('/').orEmpty()
        if (base.isEmpty() || !isValidKey(key)) return null
        return "$base/api/trailer/$key.mp4"
    }

    /** Muted ~30 s preview clip of a cached trailer (404 not_cached until the server has it). */
    fun previewUrl(serverUrl: String?, key: String?): String? =
        streamUrl(serverUrl, key)?.removeSuffix(".mp4")?.plus("/preview.mp4")

    /** The same clip WITH the trailer's audio (stereo AAC): `preview.mp4?audio=1`. */
    fun previewUrl(serverUrl: String?, key: String?, sound: Boolean): String? =
        previewUrl(serverUrl, key)?.let { if (sound) "$it?audio=1" else it }

    /** Failure key per clip variant: a failed `?audio=1` clip doesn't block the muted one (and vice versa). */
    fun previewFailKey(key: String, sound: Boolean): String = if (sound) "$key|a" else key

    /** After a failed preview (not cached yet / unavailable), don't ask again for this long. */
    const val PREVIEW_RETRY_MS = 120_000L
    /** Focus dwell on the hero / detail header before the preview starts. */
    const val PREVIEW_START_DELAY_MS = 1_500L

    /** The old external fallback: YouTube app / browser. */
    fun youtubeUrl(key: String): String = "https://www.youtube.com/watch?v=$key"

    /** True for the server's "New trailers" rail (by category_id; by title only when it sent none). */
    fun isTrailerRail(categoryId: String?, title: String?): Boolean =
        categoryId == RAIL_CATEGORY_ID || (categoryId.isNullOrEmpty() && title.equals(RAIL_TITLE, ignoreCase = true))

    /** Text under the spinner while the trailer is loading / buffering for [elapsedMs]. */
    fun loadingMessage(elapsedMs: Long): String =
        if (elapsedMs < SLOW_HINT_MS) "Loading trailer…"
        else "Getting the trailer ready — the first play can take up to a minute…"

    /**
     * YouTube hand-off on failure is for adult profiles only: never for a kid
     * profile, and never while the active profile is unknown (fail closed).
     */
    fun youtubeFallbackAllowed(kid: Boolean, profileKnown: Boolean, profileIsKid: Boolean): Boolean =
        !kid && profileKnown && !profileIsKid

    /**
     * Whether ExoPlayer should retry a failed trailer request with this HTTP
     * status. 4xx is final (404 trailer_unavailable is remembered server-side
     * for 6h; a retried 401 would churn the re-login) — fail straight to the
     * fallback. Other errors keep ExoPlayer's default retry.
     */
    fun shouldRetryHttp(code: Int): Boolean = code !in 400..499

    /** True once a load/buffer stall has lasted long enough to give up. */
    fun stalledOut(elapsedMs: Long): Boolean = elapsedMs >= STALL_TIMEOUT_MS
}
