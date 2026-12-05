package com.khouch.tv.ui.common

import kotlin.math.pow

/**
 * Netflix-style title logo art (TMDB transparent PNG in the film's own
 * lettering). Pure rules live here so they're unit-testable; the
 * Compose side is [TitleLogo]. Copy of `:core`'s TitleLogoLogic (the TV app
 * does not depend on `:core`); keep the two in sync.
 */
object TitleLogoLogic {

    private val TMDB_IMAGE = Regex("""^https://image\.tmdb\.org/.+""", RegexOption.IGNORE_CASE)

    /**
     * First usable logo URL among [candidates] (in priority order), or null
     * to render the plain text title. Only https TMDB image URLs count; a
     * blank / relative / foreign value falls back to text rather than
     * render an empty box.
     */
    fun pick(vararg candidates: String?): String? =
        candidates.asSequence()
            .mapNotNull { it?.trim() }
            .firstOrNull { TMDB_IMAGE.matches(it) }

    private val YEAR = Regex("""(?<![0-9A-Za-z])(19|20)\d{2}(?![0-9A-Za-z])""")
    private val BRACKETED = Regex("""[(\[]([^)\]]+)[)\]]""")
    // Word-ish boundaries that also work after "+" (HDR10+).
    private val QUALITY = Regex(
        """(?<![0-9A-Za-z])(4K|UHD|HDR10\+|HDR10|HDR|FHD|1080p|720p|HDCAM|CAM)(?![0-9A-Za-z+])""",
        RegexOption.IGNORE_CASE,
    )
    private val CANONICAL = listOf("4K", "UHD", "HDR10+", "HDR10", "HDR", "FHD", "1080p", "720p", "HDCAM", "CAM")
        .associateBy { it.lowercase() }
    private val SEPARATORS = Regex("""[()\[\]|,·/]|\s[-–]\s""")
    private val SPACES = Regex("""\s+""")

    /**
     * The extra tags an IPTV name carries beyond the film's title — what a
     * logo would otherwise hide (language, quality): e.g.
     * "Carry On Jatta 3 (Punjabi) (2023)" → "Punjabi", "Avatar 4k" → "4K".
     * With [tmdbTitle] the name minus that title is used; otherwise (or when
     * the name doesn't start with it) bracketed parts plus quality words.
     * Years are dropped (the meta row already shows the year) and quality
     * words are normalised ("4k" → "4K"). Null when nothing is left.
     */
    fun tagCaption(name: String?, tmdbTitle: String? = null): String? {
        val n = name?.trim().orEmpty()
        if (n.isEmpty()) return null
        val t = tmdbTitle?.trim().orEmpty()
        val titlePrefix = t.isNotEmpty() && n.startsWith(t, ignoreCase = true) &&
            (n.length == t.length || !n[t.length].isLetterOrDigit())
        val rest = if (titlePrefix) {
            n.substring(t.length)
        } else {
            val parts = BRACKETED.findAll(n).map { it.groupValues[1] }.toMutableList()
            val outside = BRACKETED.replace(n, " ")
            QUALITY.findAll(outside).mapTo(parts) { it.value }
            parts.joinToString("|")
        }
        val tokens = rest.split(SEPARATORS)
            .map { tok ->
                val noYear = YEAR.replace(tok, " ")
                val canon = QUALITY.replace(noYear) { CANONICAL[it.value.lowercase()] ?: it.value }
                SPACES.replace(canon, " ").trim().trim('-', '–', ':', '.').trim()
            }
            .filter { it.isNotEmpty() }
            .distinctBy { it.lowercase() }
        return tokens.joinToString(" · ").ifEmpty { null }
    }

    /** Pixels with alpha at or below this are treated as background. */
    private const val ALPHA_FLOOR = 32

    /** The dark scrim logos sit on (KhouchColors.Bg, #171513; the phone copy in :core keeps its #0D1124). */
    const val SCRIM_ARGB = 0xFF171513.toInt()

    /** Minimum contrast ratio (WCAG large-text / graphics) vs the scrim. */
    const val MIN_CONTRAST = 3.0

    /**
     * Whiten when more than this share of visible ink fails [MIN_CONTRAST].
     * Measured on real TMDB logos: truly dark ones (navy Forrest Gump, dark
     * red Pulp Fiction) fail at ~1.0; multi-tone ones that read fine but
     * have dark parts fail at up to ~0.65 (purple Avengers 0.63, The Dark
     * Knight's black bat 0.50) and whitening them turns them into a white
     * blob. 0.8 separates the two groups.
     */
    const val FAIL_SHARE = 0.8

    private fun lin(c: Int): Double {
        val s = c / 255.0
        return if (s <= 0.04045) s / 12.92 else ((s + 0.055) / 1.055).pow(2.4)
    }

    /** WCAG relative luminance of an opaque RGB triple (0..1). */
    fun relativeLuminance(r: Int, g: Int, b: Int): Double =
        0.2126 * lin(r) + 0.7152 * lin(g) + 0.0722 * lin(b)

    private val scrimL = relativeLuminance(
        (SCRIM_ARGB shr 16) and 0xFF, (SCRIM_ARGB shr 8) and 0xFF, SCRIM_ARGB and 0xFF,
    )

    /**
     * True when a logo would be hard to read on the dark scrim: a visible
     * pixel (alpha > floor) fails if its own colour has under [MIN_CONTRAST]
     * contrast against the scrim; whiten when the alpha-weighted failing
     * share exceeds [FAIL_SHARE]. The pixel colour is judged un-composited
     * on purpose: compositing would count the soft semi-transparent glow of
     * a bright logo (Inception's red neon) as dark ink and blow it out,
     * while semi-transparent dark ink still fails on its own colour.
     * [argb] is unpremultiplied ARGB_8888 (what `Bitmap.getPixels`
     * returns). Fully transparent images return false (nothing to recolour).
     */
    fun isTooDark(argb: IntArray): Boolean {
        var total = 0.0
        var failing = 0.0
        for (p in argb) {
            val a = (p ushr 24) and 0xFF
            if (a <= ALPHA_FLOOR) continue
            val w = a / 255.0
            val l = relativeLuminance((p shr 16) and 0xFF, (p shr 8) and 0xFF, p and 0xFF)
            val contrast = (maxOf(l, scrimL) + 0.05) / (minOf(l, scrimL) + 0.05)
            total += w
            if (contrast < MIN_CONTRAST) failing += w
        }
        if (total == 0.0) return false
        return failing / total > FAIL_SHARE
    }

    /** Recolour every pixel to white, keeping its alpha (in place). */
    fun whiten(argb: IntArray) {
        for (i in argb.indices) argb[i] = (argb[i] and 0xFF000000.toInt()) or 0x00FFFFFF
    }
}
