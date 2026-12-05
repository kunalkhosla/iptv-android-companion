package com.khouch.core.util

// Same patterns as the TV app's ui/live/LiveLogic.kt normalizeChannelName
// (already exercised on Android ICU there). No literal braces: ICU rejects them.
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
