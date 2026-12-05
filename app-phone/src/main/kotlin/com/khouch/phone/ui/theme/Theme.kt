package com.khouch.phone.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.material3.Typography
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import com.khouch.fonts.KhouchFonts
import androidx.compose.ui.unit.sp

// Marquee palette — mirrors KhouchColors in the TV app
private val BgInk        = Color(0xFF0D1124)
private val BgCard       = Color(0xFF161B34)
private val AccentOrange = Color(0xFFF08245)
private val AccentBrass  = Color(0xFFD4A544)
private val FgBone       = Color(0xFFEBE7DF)
private val FgDim        = Color(0xFF8A92AC)

private val PhoneColorScheme = darkColorScheme(
    primary        = AccentOrange,
    secondary      = AccentBrass,
    background     = BgInk,
    surface        = BgCard,
    onPrimary      = BgInk,
    onBackground   = FgBone,
    onSurface      = FgBone,
    onSurfaceVariant = FgDim,
)

// Bundled Manrope for every slot (the :fonts module, shared with the TV app). Bebas Neue display
// text is applied per call site with TextStyle.display() (wordmark, rail / section headings,
// screen titles, text hero titles).
private val Base = Typography().let { t ->
    fun TextStyle.body() = copy(fontFamily = KhouchFonts.Body)
    Typography(
        displayLarge = t.displayLarge.body(), displayMedium = t.displayMedium.body(), displaySmall = t.displaySmall.body(),
        headlineLarge = t.headlineLarge.body(), headlineMedium = t.headlineMedium.body(), headlineSmall = t.headlineSmall.body(),
        titleLarge = t.titleLarge.body(), titleMedium = t.titleMedium.body(), titleSmall = t.titleSmall.body(),
        bodyLarge = t.bodyLarge.body(), bodyMedium = t.bodyMedium.body(), bodySmall = t.bodySmall.body(),
        labelLarge = t.labelLarge.body(), labelMedium = t.labelMedium.body(), labelSmall = t.labelSmall.body(),
    )
}

// Bigger-than-M3-default scale: the phone UI was too small to read comfortably.
val KhouchPhoneTypography = Base.copy(
    labelSmall = Base.labelSmall.copy(fontSize = 12.sp, lineHeight = 16.sp),
    labelMedium = Base.labelMedium.copy(fontSize = 13.sp, lineHeight = 18.sp),
    labelLarge = Base.labelLarge.copy(fontSize = 14.sp, lineHeight = 20.sp),
    bodySmall = Base.bodySmall.copy(fontSize = 13.sp, lineHeight = 18.sp),
    bodyMedium = Base.bodyMedium.copy(fontSize = 15.sp, lineHeight = 21.sp),
    bodyLarge = Base.bodyLarge.copy(fontSize = 16.sp, lineHeight = 23.sp),
    titleSmall = Base.titleSmall.copy(fontSize = 15.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold),
    titleMedium = Base.titleMedium.copy(fontSize = 17.sp, lineHeight = 23.sp),
    titleLarge = Base.titleLarge.copy(fontSize = 24.sp, lineHeight = 30.sp, fontWeight = FontWeight.Bold),
    headlineSmall = Base.headlineSmall.copy(fontSize = 26.sp, lineHeight = 32.sp),
)

@Composable
fun KhouchPhoneTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = PhoneColorScheme,
        typography = KhouchPhoneTypography,
        content = content,
    )
}
