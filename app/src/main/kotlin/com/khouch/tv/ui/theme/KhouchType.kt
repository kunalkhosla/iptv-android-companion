package com.khouch.tv.ui.theme

import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontSynthesis
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Typography
import com.khouch.fonts.KhouchFonts

// Bundled typefaces (the :fonts module, shared with the phone app):
//   Bebas Neue (display): wordmark, rail / section headings, screen titles, text hero titles.
//   Manrope (body): everything else.
val BebasNeue = KhouchFonts.Display
val Manrope = KhouchFonts.Body

val DisplayTracking = KhouchFonts.DisplayTracking

/**
 * Bebas Neue display text: rail and section headings, screen titles, text hero titles. Call
 * sites keep their own size; a fontWeight has no effect (Bebas has one weight, never synthesized).
 */
val KhouchDisplay = TextStyle(
    fontFamily = BebasNeue,
    fontWeight = FontWeight.Normal,
    fontSynthesis = FontSynthesis.None,
    letterSpacing = DisplayTracking,
    lineHeight = KhouchFonts.BodyLineHeight,
)

// 10-foot scale (viewed ~3 m away): body 15-16sp, titles 20-24sp, nothing
// above 36sp but the hero title. Overscan-safe insets live in TvDimens below.
// Most call sites use the default style (bodyLarge) with their own fontSize, so bodyLarge
// carries Manrope plus an em line height (Manrope's natural line box is ~1.37em).
// The named slots mirror Material 3's typography scale.
private fun body(size: Int, weight: FontWeight = FontWeight.Normal) =
    TextStyle(fontFamily = Manrope, fontWeight = weight, fontSize = size.sp, lineHeight = KhouchFonts.BodyLineHeight)

private fun display(size: Int) =
    TextStyle(fontFamily = BebasNeue, fontWeight = FontWeight.Normal, fontSynthesis = FontSynthesis.None, fontSize = size.sp, letterSpacing = DisplayTracking)

val KhouchTypography = Typography(
    displayLarge  = display(36),
    displayMedium = display(32),
    displaySmall  = display(28),
    headlineLarge  = display(32),
    headlineMedium = display(26),
    headlineSmall  = display(22),
    titleLarge  = body(24, FontWeight.SemiBold),
    titleMedium = body(20, FontWeight.SemiBold),
    titleSmall  = body(16, FontWeight.SemiBold),
    bodyLarge  = body(16),
    bodyMedium = body(15),
    bodySmall  = body(14),
    labelLarge  = body(15, FontWeight.Medium),
    labelMedium = body(14, FontWeight.Medium),
    labelSmall  = body(12, FontWeight.Medium),
)

// Named style for the channel-name strip on the TV Guide. Pulled out
// so the TvGuideScreen doesn't have to know which Material slot maps
// to it (and so future tweaks land in one place).
val KhouchChannelNameStyle: TextStyle = TextStyle(
    fontFamily = Manrope,
    fontWeight = FontWeight.SemiBold,
    fontSize = 14.sp,
    lineHeight = KhouchFonts.BodyLineHeight,
    letterSpacing = 0.sp,
)

// Overscan-safe insets (TV panels may crop the outer ~5%) and shared
// 10-foot layout sizes.
object TvDimens {
    val SafeH = 52.dp
    val SafeV = 27.dp
    val PosterTileWidth = 136.dp
    val LandscapeTileWidth = 288.dp
    val RailGap = 8.dp
    val SectionGap = 32.dp
}
