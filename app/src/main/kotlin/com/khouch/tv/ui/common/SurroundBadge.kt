package com.khouch.tv.ui.common

/**
 * Surround-sound badge text for a title (iptv-webui docs/SURROUND.md).
 * The server's `audio_badge` wins ("5.1" / "7.1" / "Atmos"); older servers
 * only send `audio_channels`, so derive it from the channel count.
 * Null for stereo / mono / unknown.
 */
object SurroundBadge {
    private val KNOWN = setOf("5.1", "7.1", "Atmos")

    fun of(badge: String?, channels: Int?): String? {
        val b = badge?.trim()
        if (!b.isNullOrEmpty() && b in KNOWN) return b
        val ch = channels ?: return null
        return when {
            ch >= 8 -> "7.1"
            ch >= 6 -> "5.1"
            else -> null
        }
    }

    /** Detail meta text: "5.1 · E-AC3"; the format only when it adds something. */
    fun detail(badge: String?, channels: Int?, format: String?): String? {
        val b = of(badge, channels) ?: return null
        val f = format?.trim()
        return if (f.isNullOrEmpty() || f.equals(b, ignoreCase = true)) b else "$b · $f"
    }
}
