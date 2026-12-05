package com.khouch.core.util

import com.khouch.core.data.model.DiskSeriesInfo
import com.khouch.core.data.model.HeroItem
import com.khouch.core.data.model.PosterResponse
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TitleLogoLogicTest {
    private val url = "https://image.tmdb.org/t/p/w500/abc.png"

    // --- pick ---

    @Test fun pickNullOrBlankFallsBackToText() {
        assertNull(TitleLogoLogic.pick(null))
        assertNull(TitleLogoLogic.pick(""))
        assertNull(TitleLogoLogic.pick("   "))
        assertNull(TitleLogoLogic.pick())
    }

    @Test fun pickOnlyAcceptsHttpsTmdbImages() {
        assertNull(TitleLogoLogic.pick("/t/p/w500/abc.png"))
        assertNull(TitleLogoLogic.pick("null"))
        assertNull(TitleLogoLogic.pick("http://image.tmdb.org/t/p/w500/abc.png"))
        assertNull(TitleLogoLogic.pick("https://evil.example/t/p/w500/abc.png"))
        assertNull(TitleLogoLogic.pick("https://image.tmdb.org.evil.example/x.png"))
    }

    @Test fun pickTakesFirstUsableInPriorityOrder() {
        assertEquals(url, TitleLogoLogic.pick(null, " ", "https://other/x.png", url))
        assertEquals(url, TitleLogoLogic.pick("  $url "))
    }

    // --- tagCaption ---

    @Test fun captionIsNameMinusTmdbTitle() {
        assertEquals("Punjabi", TitleLogoLogic.tagCaption("Carry On Jatta 3 (Punjabi)", "Carry On Jatta 3"))
        assertEquals("4K", TitleLogoLogic.tagCaption("Avatar 4K", "Avatar"))
        assertEquals("Hindi Dubbed", TitleLogoLogic.tagCaption("Dune - Hindi Dubbed", "Dune"))
        assertEquals("Punjabi · 4K", TitleLogoLogic.tagCaption("Mastaney (Punjabi) [4K] (2023)", "Mastaney"))
    }

    @Test fun captionDropsBareYearsAndEmpty() {
        assertNull(TitleLogoLogic.tagCaption("Time to Dance (2021)", "Time to Dance"))
        assertNull(TitleLogoLogic.tagCaption("Inception", "Inception"))
        assertNull(TitleLogoLogic.tagCaption("", "x"))
        assertNull(TitleLogoLogic.tagCaption(null))
    }

    @Test fun captionWithoutTmdbTitleUsesBracketsAndQualityWords() {
        assertEquals("Punjabi", TitleLogoLogic.tagCaption("Jatt and Juliet 3 (Punjabi) (2024)"))
        assertEquals("4K", TitleLogoLogic.tagCaption("Oppenheimer 4K"))
        assertEquals("Hindi · 4K", TitleLogoLogic.tagCaption("Pathaan [Hindi] 4K"))
        assertNull(TitleLogoLogic.tagCaption("The Office"))
    }

    @Test fun captionDropsYearsInsideTokensAndNormalisesQuality() {
        assertEquals("4K", TitleLogoLogic.tagCaption("Dune 2021 4K", "Dune"))
        assertEquals("4K", TitleLogoLogic.tagCaption("Dune 2021 4K"))
        assertEquals("4K", TitleLogoLogic.tagCaption("Avatar 4k", "Avatar"))
        assertEquals("4K", TitleLogoLogic.tagCaption("Avatar 4k"))
        assertEquals("HDR10+", TitleLogoLogic.tagCaption("Dune HDR10+"))
        assertEquals("4K HDR10+", TitleLogoLogic.tagCaption("Dune 4k hdr10+", "Dune"))
        assertEquals("Hindi · 1080p", TitleLogoLogic.tagCaption("Pathaan (Hindi) 1080P"))
    }

    @Test fun captionFallsBackWhenTitleIsOnlyAWordPrefix() {
        // "Up" is not the title of "Upgrade (Hindi)": don't emit "grade".
        assertEquals("Hindi", TitleLogoLogic.tagCaption("Upgrade (Hindi)", "Up"))
        // Different TMDB spelling → bracket fallback.
        assertEquals("Punjabi", TitleLogoLogic.tagCaption("Jatt and Juliet 3 (Punjabi)", "Jatt & Juliet 3"))
    }

    // --- darkness ---

    private fun px(a: Int, r: Int, g: Int, b: Int) = (a shl 24) or (r shl 16) or (g shl 8) or b
    private fun solid(n: Int, r: Int, g: Int, b: Int) = IntArray(n) { px(255, r, g, b) }

    @Test fun blackAndNavyAreTooDark() {
        assertTrue(TitleLogoLogic.isTooDark(IntArray(100) { if (it % 2 == 0) px(255, 0, 0, 0) else 0 }))
        assertTrue(TitleLogoLogic.isTooDark(solid(50, 10, 20, 70)))
    }

    @Test fun darkGreyIsTooDark() {
        assertTrue(TitleLogoLogic.isTooDark(solid(50, 0x40, 0x40, 0x40))) // ~1.8:1
    }

    @Test fun firebrickFailsThreeToOne() {
        // #B22222 is ~2.8:1 against #0D1124, just under the 3:1 target.
        assertTrue(TitleLogoLogic.isTooDark(solid(50, 0xB2, 0x22, 0x22)))
    }

    @Test fun whiteGoldAndBrightRedAreFine() {
        assertFalse(TitleLogoLogic.isTooDark(solid(50, 255, 255, 255)))
        assertFalse(TitleLogoLogic.isTooDark(solid(50, 230, 180, 40)))
        assertFalse(TitleLogoLogic.isTooDark(solid(50, 220, 30, 30))) // ~3.8:1
        assertFalse(TitleLogoLogic.isTooDark(solid(50, 0xE8, 0x17, 0x8A))) // hot pink
    }

    @Test fun mostlyBrightLogoWithDarkTextIsKept() {
        // 70% bright lettering, 30% dark tagline/outline: under the 80% rule.
        val logo = IntArray(100) { if (it < 70) px(255, 250, 250, 250) else px(255, 20, 20, 20) }
        assertFalse(TitleLogoLogic.isTooDark(logo))
    }

    @Test fun mixedToneLogoIsKept() {
        // Like Avengers / The Dark Knight: ~60% dark ink but readable bright
        // parts. Whitening would erase the bright lettering into a blob.
        val logo = IntArray(100) { if (it < 40) px(255, 250, 250, 250) else px(255, 20, 20, 20) }
        assertFalse(TitleLogoLogic.isTooDark(logo))
    }

    @Test fun almostAllDarkLogoWithSmallBrightAccentIsWhitened() {
        val logo = IntArray(100) { if (it < 10) px(255, 250, 250, 250) else px(255, 20, 20, 20) }
        assertTrue(TitleLogoLogic.isTooDark(logo))
    }

    @Test fun semiTransparentPixelsAreJudgedByTheirOwnColour() {
        // Half-transparent black is still dark ink.
        assertTrue(TitleLogoLogic.isTooDark(IntArray(50) { px(128, 0, 0, 0) }))
        // Half-transparent white still reads.
        assertFalse(TitleLogoLogic.isTooDark(IntArray(50) { px(128, 255, 255, 255) }))
        // Faint dark anti-aliasing (alpha 64) around bright lettering
        // weighs less than the opaque ink.
        val aa = IntArray(100) { if (it < 40) px(255, 255, 255, 255) else px(64, 0, 0, 0) }
        assertFalse(TitleLogoLogic.isTooDark(aa))
        // Bright red lettering with a wide semi-transparent red glow (like
        // Inception's neon) stays as-is.
        val neon = IntArray(100) { if (it < 20) px(255, 209, 22, 31) else px(90, 200, 20, 27) }
        assertFalse(TitleLogoLogic.isTooDark(neon))
    }

    @Test fun transparentPixelsAreIgnored() {
        val logo = IntArray(100) { if (it < 10) px(255, 255, 255, 255) else px(0, 0, 0, 0) }
        assertFalse(TitleLogoLogic.isTooDark(logo))
        assertFalse(TitleLogoLogic.isTooDark(IntArray(10) { 0 }))
    }

    @Test fun whitenKeepsAlpha() {
        val p = intArrayOf(px(255, 0, 0, 0), px(128, 10, 20, 30), 0)
        TitleLogoLogic.whiten(p)
        assertEquals(px(255, 255, 255, 255), p[0])
        assertEquals(px(128, 255, 255, 255), p[1])
        assertEquals(px(0, 255, 255, 255), p[2])
    }

    // --- model fields are optional ---

    private val json = Json { ignoreUnknownKeys = true }

    @Test fun posterLogoFieldOptional() {
        assertNull(json.decodeFromString<PosterResponse>("""{"tmdb_id":1}""").logo)
        assertEquals(url, json.decodeFromString<PosterResponse>("""{"logo":"$url"}""").logo)
        assertNull(json.decodeFromString<PosterResponse>("""{"logo":null}""").logo)
    }

    @Test fun heroLogoFieldOptional() {
        assertNull(json.decodeFromString<HeroItem>("""{"id":1,"name":"A"}""").logo)
        assertEquals(url, json.decodeFromString<HeroItem>("""{"id":1,"name":"A","logo":"$url"}""").logo)
    }

    @Test fun diskSeriesLogoFieldOptional() {
        assertNull(json.decodeFromString<DiskSeriesInfo>("""{"id":1,"name":"A"}""").logo)
        assertEquals(url, json.decodeFromString<DiskSeriesInfo>("""{"id":1,"name":"A","logo":"$url"}""").logo)
    }
}
