package com.khouch.tv.ui.live

import com.khouch.tv.data.model.EpgEntry
import com.khouch.tv.data.model.Stream

// Pure helpers behind the Live landing screen (unit-tested).

private val QUALITY_SUFFIX = Regex(
    """[\s\-_]+(?:f?hd|uhd|sd|hevc|h\.?265|raw|\d{3,4}p|\d{2}fps|4k)\s*$""",
    RegexOption.IGNORE_CASE,
)
private val SUPERSCRIPT = Regex("[\\u1D2C-\\u1DBF\\u2070-\\u209F\\u00B2\\u00B3\\u00B9\\u02B0-\\u02FF]")
private val COUNTRY_PREFIX = Regex("""^[A-Za-z]{2,5}\s*:\s+""")

/**
 * Display-only channel name: drops "CRIC ||" / "US|" / "UK: " style prefixes and
 * trailing HD / fHD / 1080p / HEVC tags. Never used for matching or API calls.
 */
fun normalizeChannelName(raw: String): String {
    // Panels append superscript tags (ᶠᴴᴰ, ᵁᴴᴰ, ᴿᴬᵂ): drop all superscript/modifier letters.
    var s = SUPERSCRIPT.replace(raw, "").trim()
    if ('|' in s) {
        s = s.substringAfterLast('|').trim().ifBlank { s.replace("|", " ").trim() }
    }
    s = COUNTRY_PREFIX.replace(s, "")
    var prev: String
    do {
        prev = s
        s = QUALITY_SUFFIX.replace(s, "").trim()
    } while (s != prev)
    return s.ifBlank { raw.trim() }
}

data class NowNext(val now: EpgEntry?, val next: EpgEntry?, val progress: Float?)

/** Current + upcoming programme from a (possibly unsorted) list at [nowMs]. */
fun nowNext(programs: List<EpgEntry>, nowMs: Long): NowNext {
    val timed = programs.filter { it.startTs != null && it.stopTs != null }.sortedBy { it.startTs }
    val cur = timed.firstOrNull { it.startTs!! * 1000L <= nowMs && it.stopTs!! * 1000L > nowMs }
    val nxt = timed.firstOrNull { it.startTs!! * 1000L > nowMs }
    val prog = cur?.let {
        val s = it.startTs!! * 1000L
        val e = it.stopTs!! * 1000L
        if (e <= s) null else ((nowMs - s).toFloat() / (e - s)).coerceIn(0f, 1f)
    }
    return NowNext(cur, nxt, prog)
}

/** Friendly message for a failed network call; never leaks exception text. */
fun friendlyError(t: Throwable?, what: String = "load this"): String = when (t) {
    is java.net.UnknownHostException, is java.net.ConnectException,
    is java.net.SocketTimeoutException, is javax.net.ssl.SSLException, is java.io.IOException ->
        "Can't reach the server. Check Wi-Fi and try again."
    else -> "Couldn't $what. Please try again."
}

/** Home "Live now" row: favourites first, then channels with guide data; [max] tiles. */
fun liveNowPicks(pool: List<Stream>, favs: Set<Long>, max: Int = 6): List<Stream> {
    val withEpg = pool.filter { !it.epgChannelId.isNullOrBlank() }
    val fav = withEpg.filter { it.id in favs }
    val rest = withEpg.filter { it.id !in favs }
    return (fav + rest).take(max)
}
