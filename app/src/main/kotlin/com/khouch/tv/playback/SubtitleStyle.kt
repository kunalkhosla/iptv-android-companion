package com.khouch.tv.playback

/**
 * Per-device subtitle look (Settings > Subtitles), applied to the custom
 * server-subtitle overlay and to Media3's caption view. Size steps match the
 * phone's (same names and multipliers).
 */
data class SubtitleStyle(
    val sizeIdx: Int = DEFAULT_SIZE,
    val background: String = BG_SEMI,
    val color: String = COLOR_WHITE,
) {
    val sizeMultiplier: Float get() = SIZES[sizeIdx.coerceIn(0, SIZES.size - 1)].second
    val sizeSp: Float get() = BASE_SP * sizeMultiplier
    val lineHeightSp: Float get() = sizeSp * 1.3f
    /** ARGB of the per-line box (0 = no box). */
    val backgroundArgb: Long get() = when (background) {
        BG_NONE -> 0x00000000L
        BG_SOLID -> 0xFF000000L
        else -> 0x80000000L
    }
    val textArgb: Long get() = COLORS.firstOrNull { it.first == color }?.third ?: 0xFFFFFFFFL
    /** Without a box the text keeps a drop shadow for contrast. */
    val shadow: Boolean get() = background == BG_NONE || background == BG_SEMI

    companion object {
        const val BASE_SP = 20f
        val SIZES = listOf("Small" to 0.8f, "Medium" to 1.0f, "Large" to 1.3f, "Huge" to 1.7f)
        const val DEFAULT_SIZE = 1
        const val BG_NONE = "none"
        const val BG_SEMI = "semi"
        const val BG_SOLID = "solid"
        val BACKGROUNDS = listOf(BG_NONE to "None", BG_SEMI to "Semi", BG_SOLID to "Solid")
        const val COLOR_WHITE = "white"
        const val COLOR_YELLOW = "yellow"
        val COLORS = listOf(
            Triple(COLOR_WHITE, "White", 0xFFFFFFFFL),
            Triple(COLOR_YELLOW, "Yellow", 0xFFFFE14DL),
        )

        /** Stored values; unknown keys / out-of-range sizes fall back to the defaults. */
        fun of(sizeIdx: Int?, background: String?, color: String?) = SubtitleStyle(
            sizeIdx = sizeIdx?.takeIf { it in SIZES.indices } ?: DEFAULT_SIZE,
            background = background?.takeIf { b -> BACKGROUNDS.any { it.first == b } } ?: BG_SEMI,
            color = color?.takeIf { c -> COLORS.any { it.first == c } } ?: COLOR_WHITE,
        )
    }
}
