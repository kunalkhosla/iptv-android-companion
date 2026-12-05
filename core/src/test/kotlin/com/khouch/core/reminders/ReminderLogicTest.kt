package com.khouch.core.reminders

import com.khouch.core.data.model.Reminder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReminderLogicTest {
    private val r = Reminder(id = "a", streamId = "220", channel = "ZEE TV", title = "Kumkum Bhagya", startTs = 10_000L, stopTs = 11_800L)

    @Test fun bannerText() {
        assertEquals("Kumkum Bhagya starts on ZEE TV in 2 min", ReminderLogic.bannerText(r, 10_000L - 120L))
        assertEquals("Kumkum Bhagya starts on ZEE TV in 2 min", ReminderLogic.bannerText(r, 10_000L - 90L))
        assertEquals("Kumkum Bhagya starts on ZEE TV now", ReminderLogic.bannerText(r, 10_030L))
        assertEquals("X starts on TV now", ReminderLogic.bannerText(r.copy(title = "X", channel = ""), 10_000L))
    }

    @Test fun findMatchesStartOrMovedTitle() {
        val list = listOf(r)
        assertNotNull(ReminderLogic.find(list, 220L, 10_000L, null))
        assertNotNull(ReminderLogic.find(list, 220L, 10_000L, "kumkum bhagya"))
        assertNull(ReminderLogic.find(list, 220L, 10_900L, "Kumkum Bhagya"))
        assertNull(ReminderLogic.find(list, 220L, 10_000L, "Other show"))
        assertNull(ReminderLogic.find(list, 221L, 10_000L, "Kumkum Bhagya"))
        assertNull(ReminderLogic.find(list, 220L, 20_000L, "Other"))
        assertNull(ReminderLogic.find(listOf(r.copy(status = "dropped")), 220L, 10_000L, null))
        assertNull(ReminderLogic.find(list, 220L, null, "Kumkum Bhagya"))
    }

    @Test fun futureAndUnseen() {
        assertTrue(ReminderLogic.isFuture(10L, 9L))
        assertFalse(ReminderLogic.isFuture(10L, 10L))
        assertFalse(ReminderLogic.isFuture(null, 0L))
        val b = r.copy(id = "b", startTs = 5L)
        assertEquals(listOf("b"), ReminderLogic.unseenDue(listOf(r, b), setOf("a")).map { it.id })
        assertEquals(listOf("b", "a"), ReminderLogic.unseenDue(listOf(r, b), emptySet()).map { it.id })
    }

    @Test fun blankTitleFallsBackAndMatches() {
        assertEquals("Star Plus", ReminderLogic.titleFor("  ", "Star Plus"))
        assertEquals("Star Plus", ReminderLogic.titleFor(null, "Star Plus"))
        assertEquals("Show", ReminderLogic.titleFor("Show", "Star Plus"))
        assertEquals("a", ReminderLogic.find(listOf(r), r.streamId.toLong(), r.startTs, " ")?.id)
    }

    @Test fun createErrors() {
        assertTrue(ReminderLogic.createErrorMessage(429).startsWith("Too many"))
        assertTrue(ReminderLogic.createErrorMessage(400).contains("started"))
        assertEquals("Couldn't set the reminder.", ReminderLogic.createErrorMessage(500))
    }
}
