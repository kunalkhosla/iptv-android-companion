package com.khouch.core.variants

import com.khouch.core.data.model.HomeItem
import com.khouch.core.data.model.SearchAllResponse
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VariantsTest {
    private val json = Json { ignoreUnknownKeys = true }

    private fun v(id: Long, lang: String? = null, name: String? = null, guess: String? = null, q: String? = null, cam: Boolean = false, primary: Boolean = false) =
        TitleVariant(id = id, lang = lang, langName = name, langGuessName = guess, quality = q, lowQuality = cam, name = "T $id", isPrimary = primary)

    @After fun reset() = VariantChoiceMemory.clear()

    @Test fun langLabelFullNameOrLikelyGuess() {
        assertEquals(VariantLabels.LangLabel("Hindi", false), VariantLabels.lang("Hindi", null))
        assertEquals(VariantLabels.LangLabel("Likely Hindi", true), VariantLabels.lang(null, "Hindi"))
        assertEquals(VariantLabels.LangLabel("Tamil", false), VariantLabels.lang("Tamil", "Hindi"))
        assertNull(VariantLabels.lang(null, null))
        assertNull(VariantLabels.lang("  ", ""))
    }

    @Test fun tileLangFallsBackToFullDubWord() {
        assertEquals("Malayalam", VariantLabels.tileLang(null, null, "malayalam")!!.text)
        assertEquals("Hindi", VariantLabels.tileLang("Hindi", null, "tamil")!!.text)
        assertNull(VariantLabels.tileLang(null, null, null))
    }

    @Test fun qualityBadgeOnly4K() {
        assertEquals("4K", VariantLabels.qualityBadge("4K"))
        assertEquals("4K", VariantLabels.qualityBadge("4k"))
        assertNull(VariantLabels.qualityBadge("FHD"))
        assertNull(VariantLabels.qualityBadge(null))
    }

    @Test fun moreVersions() {
        assertNull(VariantLabels.moreVersions(0))
        assertNull(VariantLabels.moreVersions(1))
        assertEquals("+1 version", VariantLabels.moreVersions(2))
        assertEquals("+8 versions", VariantLabels.moreVersions(9))
    }

    @Test fun chipLabels() {
        assertEquals("Hindi · FHD", VariantLabels.chip(v(1, "hi", "Hindi", q = "FHD")))
        assertEquals("Likely Hindi · 4K", VariantLabels.chip(v(2, guess = "Hindi", q = "4K")))
        assertEquals("Tamil", VariantLabels.chip(v(3, "ta", "Tamil")))
        assertEquals("Telugu · HD · CAM", VariantLabels.chip(v(4, "te", "Telugu", q = "HD", cam = true)))
        assertEquals("Unknown language · SD", VariantLabels.chip(v(5, q = "SD")))
    }

    @Test fun pickerOrderKeepsServerOrderCamLastDeduped() {
        val list = listOf(v(1, primary = true), v(2, cam = true), v(3), v(1), v(4))
        assertEquals(listOf(1L, 3L, 4L, 2L), VariantLabels.pickerOrder(list).map { it.id })
        // An all-CAM title keeps its order.
        val cams = listOf(v(7, cam = true, primary = true), v(8, cam = true))
        assertEquals(listOf(7L, 8L), VariantLabels.pickerOrder(cams).map { it.id })
    }

    @Test fun pickerHiddenWithoutAChoice() {
        assertFalse(VariantLabels.showPicker(null))
        assertFalse(VariantLabels.showPicker(VariantsResponse(variants = emptyList())))
        assertFalse(VariantLabels.showPicker(VariantsResponse(variants = listOf(v(1)))))
        assertFalse(VariantLabels.showPicker(VariantsResponse(variants = listOf(v(1), v(1)))))
        assertTrue(VariantLabels.showPicker(VariantsResponse(variants = listOf(v(1), v(2)))))
    }

    @Test fun memoryIsPerProfile() {
        VariantChoiceMemory.onProfile("adult")
        VariantChoiceMemory.remember("movie", listOf(v(10), v(11)), 11)
        assertEquals(11L, VariantChoiceMemory.resolve("movie", 10, listOf(10, 11)))
        // Same profile re-selected: kept.
        VariantChoiceMemory.onProfile("adult")
        assertEquals(11L, VariantChoiceMemory.resolve("movie", 10, listOf(10, 11)))
        // Another profile (a kid) or sign-out: forgotten.
        VariantChoiceMemory.onProfile("kid")
        assertEquals(10L, VariantChoiceMemory.resolve("movie", 10, listOf(10, 11)))
        VariantChoiceMemory.remember("movie", listOf(v(10), v(11)), 11)
        VariantChoiceMemory.onProfile(null)
        assertEquals(10L, VariantChoiceMemory.resolve("movie", 10, listOf(10, 11)))
    }

    @Test fun memoryResolvesPickedCopyForTheTitle() {
        val group = listOf(v(10), v(11), v(12))
        assertEquals(10L, VariantChoiceMemory.resolve("movie", 10, listOf(10, 11, 12)))
        VariantChoiceMemory.remember("movie", group, 12)
        assertEquals(12L, VariantChoiceMemory.resolve("movie", 10, listOf(10, 11, 12)))
        // Not one of this tile's copies (profile switch, kids) -> the tile itself.
        assertEquals(10L, VariantChoiceMemory.resolve("movie", 10, listOf(10, 11)))
        // Old server tile (no variants) -> the tile itself.
        assertEquals(10L, VariantChoiceMemory.resolve("movie", 10, emptyList()))
        // Per mode.
        assertEquals(10L, VariantChoiceMemory.resolve("series", 10, listOf(10, 12)))
    }

    @Test fun decodesSearchTileAndVariantsResponse() {
        val tile = """{"id":729968,"name":"Dhurandhar (Hindi)","lang":"hi","langName":"Hindi","langGuess":null,
            "quality":"FHD","variantCount":2,"futureField":1,
            "variants":[{"id":729968,"lang":"hi","langName":"Hindi","quality":"FHD","lowQuality":false,"name":"a","isPrimary":true},
                        {"id":796884,"lang":null,"langName":null,"langGuess":"hi","langGuessName":"Hindi","quality":"4K","lowQuality":false,"name":"b","isPrimary":false}]}"""
        val item = json.decodeFromString(HomeItem.serializer(), tile)
        assertEquals("Hindi", item.langName)
        assertEquals(2, item.variantCount)
        assertEquals("Likely Hindi", VariantLabels.lang(item.variants[1])!!.text)
        // Old server shape: defaults.
        val old = json.decodeFromString(SearchAllResponse.serializer(), """{"q":"x","movie":[{"id":1,"name":"X","dubLang":"tamil"}]}""")
        assertEquals(0, old.movie[0].variantCount)
        assertTrue(old.movie[0].variants.isEmpty())
        val r = json.decodeFromString(VariantsResponse.serializer(),
            """{"mode":"movie","id":729973,"tmdb_id":1582770,"originalLanguage":"hi","primaryId":729968,"variantCount":1,"variants":[{"id":729973}]}""")
        assertEquals(1582770L, r.tmdbId)
        assertEquals(729968L, r.primaryId)
        val kids = json.decodeFromString(VariantsResponse.serializer(),
            """{"mode":"movie","id":5,"tmdb_id":null,"originalLanguage":null,"primaryId":null,"variantCount":0,"variants":[]}""")
        assertFalse(VariantLabels.showPicker(kids))
    }
}
