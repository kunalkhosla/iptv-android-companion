package com.khouch.tv.reminders

import com.khouch.tv.data.model.Reminder

// Programme reminders (server contract: iptv-webui docs/REMINDERS.md).
// Copy of :core com.khouch.core.reminders.ReminderLogic (the TV app does not use :core).
object ReminderLogic {
    const val POLL_MS = 30_000L

    fun isFuture(startTs: Long?, nowSec: Long): Boolean = startTs != null && startTs > nowSec

    fun isActive(r: Reminder): Boolean = r.status == "pending" || r.status == "fired"

    /**
     * The reminder set on this guide programme, if any. Same channel and start
     * (the server moves a reminder to the guide's new time when an airing
     * shifts); the title must match too, so a different show in that slot
     * after a guide change isn't marked.
     */
    fun find(reminders: List<Reminder>, streamId: Long, startTs: Long?, title: String?): Reminder? {
        if (startTs == null) return null
        return reminders.firstOrNull { r ->
            isActive(r) && r.streamId == streamId.toString() && r.startTs == startTs &&
                (title.isNullOrBlank() || r.title.equals(title, ignoreCase = true))
        }
    }

    fun minutesLeft(r: Reminder, nowSec: Long): Long = ((r.startTs - nowSec + 59) / 60).coerceAtLeast(0L)

    fun bannerText(r: Reminder, nowSec: Long): String {
        val mins = minutesLeft(r, nowSec)
        val channel = r.channel.ifBlank { "TV" }
        return if (mins <= 0L) "${r.title} starts on $channel now"
        else "${r.title} starts on $channel in $mins min"
    }

    fun statusLabel(r: Reminder): String = when (r.status) {
        "pending" -> r.note ?: "Reminder set"
        "fired" -> "Reminded"
        "missed" -> r.note ?: "Missed"
        "dropped" -> r.note ?: "Cancelled"
        else -> r.status
    }

    /** Title to save: the programme's, or the channel name when the guide has none. */
    fun titleFor(programmeTitle: String?, channelName: String): String =
        programmeTitle?.takeIf { it.isNotBlank() } ?: channelName

    /** Toast for a failed create (HTTP status, 0 = no response). */
    fun createErrorMessage(code: Int): String = when (code) {
        429 -> "Too many reminders right now. Try again in a minute."
        400 -> "Couldn't set the reminder: the programme has started or is too far ahead."
        0 -> "Couldn't set the reminder: no connection to the server."
        else -> "Couldn't set the reminder."
    }

    /** Due banners not yet shown on this device, oldest first. */
    fun unseenDue(due: List<Reminder>, seen: Set<String>): List<Reminder> =
        due.filter { it.id !in seen }.sortedBy { it.startTs }
}
