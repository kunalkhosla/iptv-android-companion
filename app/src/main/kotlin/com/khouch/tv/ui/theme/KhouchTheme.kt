package com.khouch.tv.ui.theme

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.darkColorScheme

// Warm charcoal + cream, one ochre accent. Quiet structure: no idle outlines on focusables, a hairline
// ring + faint glow on a focused tile, focus = one solid cream fill on buttons / chips /
// menu rows, selection = ochre text on a slightly stronger glass.
object KhouchColors {
    val Bg = Color(0xFF171513)
    val Bg2 = Color(0xFF1E1B18)
    val Bg3 = Color(0xFF27231F)
    /** Hairlines (dialog edges). */
    val Line = Color(0x14FFF3E0)
    /** Unfilled part of progress bars. */
    val Track = Color(0x33F2EBDF)
    val Fg = Color(0xFFF2EBDF)
    val FgDim = Color(0xFFA69D8F)
    val Accent = Color(0xFFD9A04E)
    val Accent2 = Color(0xFFD9A04E)
    /** The accent as text / icon colour on dark surfaces. */
    val AccentInk = Color(0xFFE6B672)
    val OnAccent = Color(0xFF171513)
    /** Fill of a focused button / chip / menu row, and its text. */
    val Focus = Color(0xFFF2EBDF)
    val OnFocus = Color(0xFF171513)
    /** Fill of a focused chip that is also the selected one (its text is [OnFocus]). */
    val FocusSelected = Color(0xFFE6B672)
    /** Hairline ring and glow of a focused poster / landscape tile. */
    val Ring = Color(0xD9F2EBDF)
    val Glow = Color(0x4DFFE9C7)
    /** Idle fill of controls (and badges on imagery). */
    val Glass = Color(0x12FFF3E0)
    /** Idle fill of a selected chip / tab (its text is [AccentInk]). */
    val Selected = Color(0x24FFF3E0)
    /** Base of the player panels and detail scrims (used with alpha). */
    val Scrim = Color(0xFF12100E)
}

@Composable
fun KhouchTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = KhouchColors.Accent,
            onPrimary = KhouchColors.OnAccent,
            background = KhouchColors.Bg,
            onBackground = KhouchColors.Fg,
            surface = KhouchColors.Bg2,
            onSurface = KhouchColors.Fg,
            surfaceVariant = KhouchColors.Bg3,
            onSurfaceVariant = KhouchColors.FgDim,
            border = KhouchColors.Line,
        ),
        // Bebas Neue (display) + Manrope (body), bundled in :fonts. Same
        // families the web client self-hosts.
        typography = KhouchTypography,
        content = content,
    )
}
