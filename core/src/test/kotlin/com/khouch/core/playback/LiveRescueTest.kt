package com.khouch.core.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveRescueTest {
    private fun playing(start: Long = 0L) = LiveSessionMonitor(start).apply { onFirstFrame(start + 2_000L) }

    @Test fun noFrameAfter15s() {
        val m = LiveSessionMonitor(0L)
        assertNull(m.check(14_999L))
        assertEquals("noframe", m.check(15_000L))
        assertTrue(m.report(15_000L, "noframe").failed)
    }

    @Test fun stallsBeforeFirstFrameDoNotCount() {
        val m = LiveSessionMonitor(0L)
        m.onBufferingStart(1_000L); m.onBufferingEnd(9_000L)
        m.onFirstFrame(10_000L)
        assertNull(m.check(11_000L))
        assertEquals(0, m.report(11_000L, "x").stalls)
    }

    @Test fun twoStallsWithin90s() {
        val m = playing()
        m.onBufferingStart(10_000L); m.onBufferingEnd(12_000L)
        assertNull(m.check(13_000L))
        m.onBufferingStart(99_000L); m.onBufferingEnd(100_000L)
        assertEquals("stalls", m.check(100_000L))
    }

    @Test fun twoStallsFarApartAreFine() {
        val m = playing()
        m.onBufferingStart(10_000L); m.onBufferingEnd(12_000L)
        m.onBufferingStart(110_000L); m.onBufferingEnd(111_000L)
        assertNull(m.check(111_000L))
    }

    @Test fun oneLongStall() {
        val m = playing()
        m.onBufferingStart(10_000L)
        assertNull(m.check(16_999L))
        assertEquals("stall7s", m.check(17_000L))
    }

    @Test fun twoReconnectsWithin180s() {
        val m = playing()
        m.onReconnect(10_000L)
        assertNull(m.check(20_000L))
        m.onReconnect(189_000L)
        assertEquals("reconnects", m.check(189_000L))
        val far = playing()
        far.onReconnect(10_000L); far.onReconnect(200_000L)
        assertNull(far.check(200_000L))
    }

    @Test fun reportTotals() {
        val m = LiveSessionMonitor(0L)
        m.onFirstFrame(2_500L)
        m.setPlaying(true, 2_500L)
        m.onBufferingStart(10_000L); m.setPlaying(false, 10_000L)
        m.onBufferingEnd(13_000L); m.setPlaying(true, 13_000L)
        m.onReconnect(20_000L)
        val r = m.report(30_000L, "end")
        assertEquals(2_500L, r.ttffMs)
        assertEquals(1, r.stalls)
        assertEquals(3_000L, r.stallMs)
        assertEquals(1, r.reconnects)
        assertEquals(7_500L + 17_000L, r.watchedMs)
        assertFalse(r.failed)
        assertTrue(m.isWorthReporting(30_000L))
        assertFalse(LiveSessionMonitor(0L).isWorthReporting(500L))
    }

    @Test fun deferredVerdictStaysQuietForAMinute() {
        val m = LiveSessionMonitor(0L)
        assertEquals("noframe", m.check(15_000L))
        m.deferRescue(15_000L)
        assertNull(m.check(16_000L))
        assertNull(m.check(74_999L))
        assertEquals("noframe", m.check(75_000L))
        val p = playing()
        p.onBufferingStart(10_000L); p.onBufferingEnd(11_000L)
        p.onBufferingStart(20_000L); p.onBufferingEnd(21_000L)
        assertEquals("stalls", p.check(21_000L))
        p.deferRescue(21_000L)
        assertNull("old stalls are forgotten", p.check(90_000L))
    }

    @Test fun governorAllowsTwoSwitchesPer10Min() {
        val g = RescueGovernor()
        assertTrue(g.canAutoSwitch(1L, 0L))
        g.noteSwitch(1L, "A", 2L, "B", 0L)
        assertTrue(g.canAutoSwitch(2L, 1_000L))
        g.noteSwitch(2L, "B", 3L, "C", 1_000L)
        assertFalse(g.canAutoSwitch(3L, 2_000L))
        assertFalse(g.canAutoSwitch(3L, 600_000L))
        assertTrue(g.canAutoSwitch(3L, 600_001L + 1_000L))
    }

    @Test fun undoWithin10sThenCooldown() {
        val g = RescueGovernor()
        g.noteSwitch(1L, "A", 2L, "B", 0L)
        assertNull(g.undoFor(3L, 1_000L))
        assertNotNull(g.undoFor(2L, 9_999L))
        assertNull(g.undoFor(2L, 10_000L))
        val u = g.noteUndo(5_000L)
        assertEquals(1L, u?.originalId)
        assertNull(g.undoFor(2L, 5_001L))
        assertFalse(g.canAutoSwitch(1L, 5_001L + 599_000L))
        assertTrue(g.canAutoSwitch(1L, 5_000L + 600_000L + 1L))
    }

    @Test fun lateUndoIsIgnored() {
        val g = RescueGovernor()
        g.noteSwitch(1L, "A", 2L, "B", 0L)
        assertNull(g.noteUndo(10_000L))
        assertTrue(g.canAutoSwitch(1L, 10_001L))
    }

    @Test fun pickHonoursFloor() {
        assertEquals(5L, RescueGovernor.pick(listOf(5L to 70.0, 6L to 90.0)))
        assertNull(RescueGovernor.pick(listOf(5L to 54.9)))
        assertNull(RescueGovernor.pick(emptyList()))
    }
    @Test fun deferKeepsReportTotals() {
        val m = playing()
        m.onBufferingStart(10_000L); m.onBufferingEnd(11_000L)
        m.onBufferingStart(20_000L); m.onBufferingEnd(22_000L)
        m.onReconnect(23_000L)
        assertEquals("stalls", m.check(23_000L))
        m.deferRescue(23_000L)
        val r = m.report(30_000L, "end")
        assertEquals(2, r.stalls)
        assertEquals(3_000L, r.stallMs)
        assertEquals(1, r.reconnects)
    }

    @Test fun bufferingRightAfterUserActionIsIgnored() {
        val m = playing()
        m.onUserAction(10_000L)
        m.onBufferingStart(10_500L); m.onBufferingEnd(11_900L)
        m.onUserAction(30_000L)
        m.onBufferingStart(30_100L); m.onBufferingEnd(31_000L)
        assertNull(m.check(31_000L))
        assertEquals(0, m.report(31_000L, "end").stalls)
        // A stall that outlasts the grace counts from the grace end.
        m.onUserAction(40_000L)
        m.onBufferingStart(40_100L)
        assertNull(m.check(48_999L))
        assertEquals("stall7s", m.check(49_000L))
        assertEquals(1, m.report(49_000L, "end").stalls)
    }

    @Test fun inactiveClosesStallAndDropsVerdict() {
        val m = playing()
        m.onBufferingStart(10_000L)
        assertEquals("stall7s", m.check(17_000L))
        m.setActive(false, 18_000L)
        assertNull(m.check(19_000L))
        assertEquals(8_000L, m.report(19_000L, "end").stallMs)
        m.onBufferingStart(20_000L) // paused: not a stall
        m.setActive(true, 100_000L)
        assertNull(m.check(100_500L))
        assertNull(m.check(200_000L))
        assertEquals(1, m.report(200_000L, "end").stalls)
    }

    @Test fun noFrameClockRestartsOnResume() {
        val m = LiveSessionMonitor(0L)
        m.setActive(false, 5_000L)
        assertNull(m.check(30_000L))
        m.setActive(true, 60_000L)
        assertNull(m.check(74_999L))
        assertEquals("noframe", m.check(75_000L))
    }

    @Test fun continuedSessionHasNoTtffAndNoNoFrame() {
        val m = LiveSessionMonitor(1_000L, continued = true)
        assertNull(m.check(60_000L))
        val r = m.report(60_000L, "end")
        assertNull(r.ttffMs)
        assertFalse(r.failed)
    }

    @Test fun pickNeverBelowClientFloor() {
        assertNull(RescueGovernor.pick(listOf(5L to 40.0), floor = 30.0))
        assertEquals(6L, RescueGovernor.pick(listOf(5L to 60.0, 6L to 80.0), floor = 70.0))
    }

    @Test fun dismissUndoForOnlyThatCopy() {
        val g = RescueGovernor()
        g.noteSwitch(1L, "A", 2L, "B", 0L)
        g.dismissUndoFor(1L)
        assertNotNull(g.undoFor(2L, 1_000L))
        g.dismissUndoFor(2L)
        assertNull(g.undoFor(2L, 1_000L))
    }

    @Test fun copyJustLeftIsNotPickedAgainFor10Min() {
        val g = RescueGovernor()
        // A (1) -> B (2): A is excluded while B struggles.
        g.noteSwitch(1L, "A", 2L, "B", 0L)
        val offers = listOf(1L to 90.0, 3L to 70.0)
        assertTrue(g.isExcluded(1L, 1_000L))
        assertFalse(g.isExcluded(3L, 1_000L))
        assertEquals(3L, RescueGovernor.pick(offers) { g.isExcluded(it, 60_000L) })
        // Only A offered: nothing to switch to (no A->B->A).
        assertNull(RescueGovernor.pick(listOf(1L to 90.0)) { g.isExcluded(it, 599_999L) })
        // After the window A is fair game again.
        assertEquals(1L, RescueGovernor.pick(listOf(1L to 90.0)) { g.isExcluded(it, 600_000L) })
    }

    @Test fun deferredOpenStallIsCountedOnce() {
        val p = playing()
        p.onBufferingStart(10_000L)
        assertEquals("stall7s", p.check(17_000L))
        p.deferRescue(17_000L)
        // Still the same physical stall after the quiet minute: it may trip
        // detection again, but the report counts it once.
        assertEquals("stall7s", p.check(17_000L + 60_000L + 7_000L))
        p.onBufferingEnd(90_000L)
        assertEquals(1, p.report(90_000L, "end").stalls)
    }

    @Test fun pauseInsideAStallCountsItOnce() {
        val p = playing()
        p.onBufferingStart(10_000L)
        p.setActive(false, 12_000L)
        p.setActive(true, 20_000L)
        p.onBufferingStart(20_000L) // same stall re-announced on resume
        p.onBufferingEnd(30_000L)
        assertEquals(1, p.report(30_000L, "end").stalls)
        // A later, separate stall still counts.
        p.onBufferingStart(40_000L); p.onBufferingEnd(41_000L)
        assertEquals(2, p.report(41_000L, "end").stalls)
    }

    @Test fun pauseInsideAStallIsNotTwoStallsInTheWindow() {
        // Screen order: pause -> gate closes (no explicit buffering end) -> resume -> re-announce.
        val p = playing()
        p.onBufferingStart(10_000L)
        p.setActive(false, 12_000L)
        p.setActive(true, 15_000L)
        p.onBufferingStart(15_000L)
        assertNull(p.check(18_000L))
        assertNull(p.check(23_000L))
        assertEquals("stall7s", p.check(24_000L))
        p.onBufferingEnd(25_000L)
        assertEquals(1, p.report(25_000L, "end").stalls)
    }

    @Test fun resolvedRestartsNoFrameClock() {
        val m = LiveSessionMonitor(0L)
        m.onResolved(50_000L)
        assertNull(m.check(60_000L))
        assertEquals("noframe", m.check(65_000L))
    }
}
