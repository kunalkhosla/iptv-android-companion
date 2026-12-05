package com.khouch.core.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class SingleSlotTest {
    @Test fun attachTwiceReusesAndOldReleaseIsNoop() {
        val slot = SingleSlot<StringBuilder, Any>()
        var created = 0
        var disposed = 0
        val a = Any(); val b = Any()
        val s1 = slot.attach(a, { created++; StringBuilder("s") }) { _, _ -> }
        val s2 = slot.attach(b, { created++; StringBuilder("s") }) { s, o -> s.append("swap") }
        assertSame(s1, s2)
        assertEquals(1, created)
        assertEquals("sswap", s2.toString())
        assertFalse(slot.release(a) { disposed++ })
        assertSame(s2, slot.current)
        assertTrue(slot.release(b) { disposed++ })
        assertNull(slot.current)
        assertEquals(1, disposed)
    }

    @Test fun reattachAfterReleaseCreatesNew() {
        val slot = SingleSlot<Int, Any>()
        var n = 0
        val a = Any()
        slot.attach(a, { ++n }) { _, _ -> }
        slot.release(a) {}
        slot.attach(Any(), { ++n }) { _, _ -> }
        assertEquals(2, n)
    }
}
