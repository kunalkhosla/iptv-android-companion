package com.khouch.core.playback

// Pure decisions for the phone's Chromecast hand-off (no Android types).
//
// What the Default Media Receiver gets: ALWAYS the server's signed HLS
// transcode URL (`/api/transcode/.../index.m3u8?s=<hmac>&t=<anchor>`). It is
// cookie-less (HMAC in the query), CORS-open (ACAO:*), carries no provider
// credentials, and the server picks codecs the receiver can decode (HEVC 10-bit
// / mkv / AC3 sources are the ones a raw mp4 hand-off could not play).
// `/api/proxy?u=<panel url>` is deliberately never used: its `u` parameter is
// the panel stream URL, i.e. the provider username/password in the clear.
object CastPlanner {
    const val HLS_MIME = "application/x-mpegURL"

    data class Source(
        val url: String,
        val contentType: String,
        /** Source-side offset (ms) at which the HLS playlist starts. */
        val anchorMs: Long,
    )

    /** Cast is offered for VOD only, never for kids profiles, and only when the receiver can reach the server. */
    fun castAllowed(mode: String, kidsBirthYear: Int?, serverUrl: String): Boolean =
        mode != "live" && kidsBirthYear == null && receiverCanReach(serverUrl)

    /**
     * False for hosts a Chromecast on the home LAN can never resolve: loopback,
     * the emulator alias, Tailscale (CGNAT 100.64/10, *.ts.net) and bare
     * single-label names (mDNS / local DNS of the phone only). LAN IPs and
     * public hostnames are allowed. A LAN-only URL works when the Chromecast
     * is on the same network as the server; this cannot be verified here.
     */
    fun receiverCanReach(serverUrl: String): Boolean {
        val host = hostOf(serverUrl) ?: return false
        val h = host.lowercase()
        if (h == "localhost" || h == "10.0.2.2" || h.startsWith("127.") || h == "0.0.0.0") return false
        if (h.endsWith(".ts.net") || h.endsWith(".local") || h.endsWith(".localhost")) return false
        if (h.startsWith("[")) {
            // IPv6 literal: loopback / unspecified / link-local never reachable; ULA or global may be.
            val v = h.trim('[', ']')
            return !(v == "::1" || v == "::" || v.startsWith("fe80") || v.startsWith("fe8") || v.startsWith("fe9") ||
                v.startsWith("fea") || v.startsWith("feb"))
        }
        val m = Regex("""^(\d+)\.(\d+)\.\d+\.\d+$""").find(h)
        if (m != null) {
            val a = m.groupValues[1].toInt(); val b = m.groupValues[2].toInt()
            if (a == 100 && b in 64..127) return false
            if (a == 169 && b == 254) return false
            if (a == 0) return false
            return true
        }
        return h.contains('.')
    }

    private fun hostOf(url: String): String? {
        val m = Regex("""^https?://(\[[^\]]+\]|[^/:?#]+)""", RegexOption.IGNORE_CASE).find(url.trim()) ?: return null
        return m.groupValues[1]
    }

    /**
     * The cast payload from the server's `transcode` URL (already absolute).
     * The server's own default audio pick rides on it as `&ap=N` and is kept;
     * an explicit user pick (`explicitAudio`, 0 included) is appended as
     * `&at=N`, which the server honours over `&ap`. Null when the server
     * offered no transcode URL or it is not a plain http(s) URL.
     */
    fun pick(transcodeUrl: String?, explicitAudio: Int?, anchorSecs: Int): Source? {
        val u = transcodeUrl?.trim().orEmpty()
        if (u.isEmpty() || !(u.startsWith("http://") || u.startsWith("https://"))) return null
        // Never a proxy URL (embeds the panel URL) or anything that smells of panel credentials.
        if (u.contains("/api/proxy")) return null
        val withAudio = if (explicitAudio != null) withAudioTrack(u, explicitAudio) else u
        return Source(withAudio, HLS_MIME, anchorSecs.coerceAtLeast(0) * 1000L)
    }

    /**
     * The transcode URL with exactly the given explicit audio track: any
     * `&at=` already there is replaced by `&at=N` (0 included, so it beats the
     * server's `&ap` default). `&ap` itself stays. Outside the HMAC.
     */
    fun withAudioTrack(url: String, audioTrack: Int): String {
        val stripped = url.replace(Regex("""&at=\d*"""), "")
        return if (audioTrack >= 0) "$stripped&at=$audioTrack" else stripped
    }

    /**
     * The user's explicit pick on a cast URL (last `&at=N`), null when the URL
     * only carries the server's `&ap` default. Reloads (re-anchor seek, error
     * retry) pass this, so a server pick stays a server pick (`&ap`, re-chosen
     * by the server) instead of turning into an explicit track.
     */
    fun explicitAudioOf(url: String): Int? =
        Regex("""[?&]at=(\d+)""").findAll(url).lastOrNull()?.groupValues?.get(1)?.toIntOrNull()

    /**
     * The receiver's current track once /api/tracks answered. A URL with
     * neither `&at` nor `&ap` (cold first play) maps whatever the server
     * restarted on, so its `currentTrack` replaces the 0 placeholder; a URL
     * that names the track keeps it.
     */
    fun castTrack(url: String, itemTrack: Int, currentTrack: Int?): Int =
        if (AudioSelection.serverPick(null, url) != null) itemTrack else currentTrack ?: itemTrack

    /** The audio track a transcode URL maps: the explicit `&at=N`, else the server's `&ap=N`, else 0. */
    fun audioTrackOf(url: String): Int = AudioSelection.serverPick(null, url) ?: 0

    /** Absolute (source) movie position from the receiver's playlist-relative position. */
    fun absFromRemote(anchorMs: Long, remotePosMs: Long): Long = PlaybackAnchor.absoluteMs(anchorMs, remotePosMs)

    /** Receiver positions are valid only once it reports PLAYING/PAUSED/BUFFERING with media loaded. */
    fun shouldPostRemoteProgress(hasMedia: Boolean, remotePosMs: Long): Boolean = hasMedia && remotePosMs >= 0L

    /** Where local playback restarts after a Cast session: the remote position, falling back to the pre-cast one. */
    fun resumeAfterCast(remoteAbsMs: Long?, preCastAbsMs: Long): Long =
        (remoteAbsMs?.takeIf { it > 0L } ?: preCastAbsMs).coerceAtLeast(0L)
}
