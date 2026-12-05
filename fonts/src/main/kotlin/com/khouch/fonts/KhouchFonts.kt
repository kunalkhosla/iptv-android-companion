package com.khouch.fonts

import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontSynthesis
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp

/**
 * The Khouch typefaces, bundled (res/font, SIL OFL; license texts in assets/licenses) and
 * shared by the TV and phone apps:
 *  - [Display] Bebas Neue: condensed all-caps, for the wordmark, rail / section headings,
 *    screen titles and hero titles shown as text. One weight only.
 *  - [Body] Manrope 400/500/600/700: everything else.
 */
object KhouchFonts {
    val Display = FontFamily(Font(R.font.bebas_neue, FontWeight.Normal))

    val Body = FontFamily(
        Font(R.font.manrope_regular, FontWeight.Normal),
        Font(R.font.manrope_medium, FontWeight.Medium),
        Font(R.font.manrope_semibold, FontWeight.SemiBold),
        Font(R.font.manrope_bold, FontWeight.Bold),
    )

    /** Letter-spacing for Bebas Neue display text. */
    val DisplayTracking = 0.8.sp

    /**
     * Manrope's own line box (ascent + descent) is ~1.37em, much taller than the previous body
     * fonts; text without an explicit line height uses this so rows keep their height.
     */
    val BodyLineHeight = 1.2.em

    /** Tabular figures, for times and counters that tick or sit in columns. */
    const val Tabular = "tnum"
}

/**
 * This style set in Bebas Neue: one weight (bold is never synthesized), display tracking.
 * Size and line height are kept.
 */
fun TextStyle.display(tracking: TextUnit = KhouchFonts.DisplayTracking): TextStyle = copy(
    fontFamily = KhouchFonts.Display,
    fontWeight = FontWeight.Normal,
    fontSynthesis = FontSynthesis.None,
    letterSpacing = tracking,
)

/** This style with tabular figures. */
fun TextStyle.tabular(): TextStyle = copy(fontFeatureSettings = KhouchFonts.Tabular)
