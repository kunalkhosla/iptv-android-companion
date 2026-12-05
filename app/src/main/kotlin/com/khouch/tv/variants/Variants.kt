package com.khouch.tv.variants

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.jsonArray
import java.util.concurrent.ConcurrentHashMap

// Title variants: the panel lists one film/show once per audio language and
// quality ("... (Hindi)", "... (Tamil)", "... (4K)"). The server groups them
// into one title (iptv-webui docs/VARIANTS.md): search returns ONE tile per
// title (its id/name = the primary copy) with `variants`, and
// GET /api/variants/{mode}/{id} lists the copies for a detail page's
// "Watch in" picker. Pure logic only. A copy of :core's
// com.khouch.core.variants (the TV app does not depend on :core): keep both in step.

@Serializable
data class TitleVariant(
    val id: Long = 0,
    val lang: String? = null,
    val langName: String? = null,
    val langGuess: String? = null,
    val langGuessName: String? = null,
    val quality: String? = null,
    val lowQuality: Boolean = false,
    val name: String = "",
    val isPrimary: Boolean = false,
)

@Serializable
data class VariantsResponse(
    val mode: String = "",
    val id: Long = 0,
    @SerialName("tmdb_id") val tmdbId: Long? = null,
    val originalLanguage: String? = null,
    val primaryId: Long? = null,
    val variantCount: Int = 0,
    val variants: List<TitleVariant> = emptyList(),
)

object VariantLabels {
    /** A language label: the full name, or "Likely X" for a guess (shown muted). */
    data class LangLabel(val text: String, val guessed: Boolean)

    fun lang(langName: String?, langGuessName: String?): LangLabel? {
        langName?.trim()?.takeIf { it.isNotEmpty() }?.let { return LangLabel(it, guessed = false) }
        langGuessName?.trim()?.takeIf { it.isNotEmpty() }?.let { return LangLabel("Likely $it", guessed = true) }
        return null
    }

    fun lang(v: TitleVariant): LangLabel? = lang(v.langName, v.langGuessName)

    /**
     * A search tile's language label. Older servers send only `dubLang`
     * ("malayalam"): shown as the full word too, never a two-letter code.
     */
    fun tileLang(langName: String?, langGuessName: String?, dubLang: String?): LangLabel? =
        lang(langName, langGuessName)
            ?: dubLang?.trim()?.takeIf { it.isNotEmpty() }
                ?.let { d -> LangLabel(d.lowercase().replaceFirstChar { it.uppercase() }, guessed = false) }

    /** Tile quality badge: only 4K earns one (FHD/HD are the norm). */
    fun qualityBadge(quality: String?): String? = quality?.takeIf { it.equals("4K", ignoreCase = true) }?.let { "4K" }

    /** "+N versions" under a search tile when the title has other copies. */
    fun moreVersions(variantCount: Int): String? {
        val n = variantCount - 1
        return when {
            n <= 0 -> null
            n == 1 -> "+1 version"
            else -> "+$n versions"
        }
    }

    /** A "Watch in" chip: "Hindi · FHD", "Likely Hindi · 4K", "Tamil · CAM". */
    fun chip(v: TitleVariant): String {
        val parts = mutableListOf<String>()
        parts += lang(v)?.text ?: "Unknown language"
        v.quality?.trim()?.takeIf { it.isNotEmpty() }?.let { parts += it }
        if (v.lowQuality) parts += "CAM"
        return parts.joinToString(" · ")
    }

    /**
     * Picker order: the server's order (primary first, then original language,
     * profile languages, ...), with CAM / pre-retail copies moved to the end.
     * Ids are de-duplicated (first wins).
     */
    fun pickerOrder(variants: List<TitleVariant>): List<TitleVariant> {
        val seen = HashSet<Long>()
        val unique = variants.filter { seen.add(it.id) }
        val (cam, good) = unique.partition { it.lowQuality }
        return good + cam
    }

    /** Show the picker only when there is a real choice (kids get an empty list). */
    fun showPicker(r: VariantsResponse?): Boolean = r != null && r.variants.distinctBy { it.id }.size > 1
}

/**
 * The copy the user picked per title, for this process only ("session").
 * Keyed by every copy id of the title so a later tile tap (primary id) or a
 * detail page of any copy resolves to the same choice.
 */
object VariantChoiceMemory {
    private val chosen = ConcurrentHashMap<String, Long>()

    private fun key(mode: String, id: Long) = "$mode:$id"

    fun remember(mode: String, variants: List<TitleVariant>, chosenId: Long) {
        variants.forEach { chosen[key(mode, it.id)] = chosenId }
        chosen[key(mode, chosenId)] = chosenId
    }

    /**
     * The id a search tile should open: the remembered copy when it is still
     * one of this tile's copies (a profile switch can hide it), else the tile.
     */
    fun resolve(mode: String, tileId: Long, variantIds: List<Long>): Long {
        val c = chosen[key(mode, tileId)] ?: return tileId
        return if (c in variantIds) c else tileId
    }

    @Volatile private var owner: String? = null

    /**
     * Choices belong to one profile (a kid must not inherit an adult's pick):
     * called on profile select (the new id) and sign-out (null); a change of
     * owner forgets everything.
     */
    @Synchronized
    fun onProfile(profileId: String?) {
        if (profileId != owner) {
            chosen.clear()
            owner = profileId
        }
    }

    fun clear() = chosen.clear()
}

// Same leniency as ApiFactory: a null for a non-null field (e.g. "name") takes the default.
private val variantJson = Json { ignoreUnknownKeys = true; coerceInputValues = true }

/** `variants` of a hand-parsed search row; empty when absent or malformed. */
fun parseVariants(el: JsonElement?): List<TitleVariant> = el?.let { e ->
    runCatching { e.jsonArray.mapNotNull { runCatching { variantJson.decodeFromJsonElement(TitleVariant.serializer(), it) }.getOrNull() } }
        .getOrNull()
}.orEmpty()
