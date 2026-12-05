package com.khouch.tv.ui.notify

import com.khouch.tv.data.model.NotifyEntry
import com.khouch.tv.data.model.PersonCreditsResponse
import com.khouch.tv.data.model.TmdbCard

/** Pure rules for "Notify me" and new-episode badges. (Copy of :core's com.khouch.core.notify.NotifyLogic.) */
object NotifyLogic {
    fun isNotifying(list: List<NotifyEntry>, kind: String, tmdbId: Long): Boolean =
        list.any { it.kind == kind && it.tmdbId == tmdbId && it.landed == null }

    fun kindLabel(kind: String): String = if (kind == "tv") "Series" else "Movie"

    /** "Movie · Out 2027-05-01 · Drama, Thriller · ★ 7.7" ([today] = yyyy-MM-dd). */
    fun metaLine(card: TmdbCard, today: String): String = listOfNotNull(
        kindLabel(card.kind),
        card.date?.takeIf { it > today }?.let { "Out $it" },
        card.genres.takeIf { it.isNotEmpty() }?.joinToString(", "),
        card.rating?.let { "★ $it" },
    ).joinToString(" · ")

    fun statusLine(e: NotifyEntry): String = "${kindLabel(e.kind)} · ${if (e.landed != null) "Now on Khouch" else "Waiting"}"

    fun displayTitle(title: String, year: String?): String = if (year.isNullOrBlank()) title else "$title ($year)"

    /** [cards] with this profile's live Notify state; the server's flag until [list] has loaded (null). */
    fun withNotify(cards: List<TmdbCard>, list: List<NotifyEntry>?): List<TmdbCard> =
        if (list == null) cards else cards.map { it.copy(notify = isNotifying(list, it.kind, it.tmdbId)) }

    /** Person credits the catalog lacks, movies then series. */
    fun elsewhere(d: PersonCreditsResponse, list: List<NotifyEntry>?): List<TmdbCard> =
        withNotify(d.elsewhere.movie + d.elsewhere.series, list)

    /** On for [card]: the loaded list, else the server's flag on the card. */
    fun isOn(card: TmdbCard, list: List<NotifyEntry>?): Boolean =
        if (list == null) card.notify else isNotifying(list, card.kind, card.tmdbId)

    /** Toast for a failed Notify me change; [status] = HTTP status when known. */
    fun errorMessage(status: Int?): String =
        if (status == 429) "Your Notify me list is full." else "Couldn't update Notify me."

    /** Tile badge for a followed series with new episodes; null = none. */
    fun newEpisodesBadge(n: Int?): String? = when {
        n == null || n <= 0 -> null
        n == 1 -> "NEW EPISODE"
        else -> "$n NEW EPISODES"
    }
}
