package com.khouch.tv.ui.common

// Copy of :core's com.khouch.core.util.TitleCard (the phone uses that one; :app does not depend
// on :core) -- keep the two in sync.

/**
 * Generated title card for a tile with no poster (never the old 2-letter
 * initials box): the cleaned title on a gradient picked from a fixed palette
 * by a stable hash of the title. Pure; no regex (Android ICU vs JVM).
 */
object TitleCard {
    /** Gradient pairs (top-left, bottom-right) as ARGB. Muted, dark enough for white text. */
    val PALETTE: List<Pair<Long, Long>> = listOf(
        0xFF3A1C71 to 0xFF0D1124,
        0xFF1D4E5F to 0xFF0B1A24,
        0xFF6B2D2D to 0xFF1A0E12,
        0xFF2B4C2F to 0xFF0E1A10,
        0xFF4A3B6B to 0xFF14102A,
        0xFF5C4421 to 0xFF1C140A,
        0xFF22416B to 0xFF0A1428,
        0xFF5A2350 to 0xFF1A0B19,
    )

    fun paletteIndex(title: String): Int {
        val h = displayTitle(title).lowercase().hashCode()
        return ((h % PALETTE.size) + PALETTE.size) % PALETTE.size
    }

    /**
     * The title as a person would write it: trailing "(...)" / "[...]" groups
     * and a trailing year removed, and a leading upper-case tag ("EN: ",
     * "4K - "). Falls back to the raw (trimmed) name when nothing would be left.
     */
    fun displayTitle(raw: String): String {
        var s = raw.trim()
        // Leading panel prefix: up to 4 letters/digits then ':' or ' - ' / ' | '.
        val prefixEnd = prefixEnd(s)
        if (prefixEnd > 0) s = s.substring(prefixEnd).trim()
        var changed = true
        while (changed && s.isNotEmpty()) {
            changed = false
            val last = s.last()
            if (last == ')' || last == ']') {
                val open = s.lastIndexOf(if (last == ')') '(' else '[')
                if (open > 0) { s = s.substring(0, open).trim(); changed = true }
            } else {
                val sp = s.lastIndexOf(' ')
                if (sp > 0 && isYear(s.substring(sp + 1))) { s = s.substring(0, sp).trim(); changed = true }
            }
            while (s.isNotEmpty() && (s.last() == '-' || s.last() == '|' || s.last() == ':')) {
                s = s.dropLast(1).trim(); changed = true
            }
        }
        return s.ifEmpty { raw.trim() }
    }

    private fun prefixEnd(s: String): Int {
        // Upper-case tags only ("EN", "4K", "HIN"): "Up - The Movie" keeps its title.
        var i = 0
        while (i < s.length && i < 5 && (s[i].isDigit() || s[i] in 'A'..'Z')) i++
        if (i < 2 || i > 4 || i >= s.length) return 0
        val rest = s.substring(i)
        return when {
            rest.startsWith(": ") -> i + 2
            rest.startsWith(":") -> i + 1
            rest.startsWith(" - ") || rest.startsWith(" | ") -> i + 3
            else -> 0
        }
    }

    private fun isYear(w: String): Boolean =
        w.length == 4 && w.all { it.isDigit() } && (w.startsWith("19") || w.startsWith("20"))
}
