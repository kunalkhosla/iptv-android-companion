package com.khouch.tv.ui.common

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SurroundBadgeTest {
    @Test fun serverBadgeWins() {
        assertEquals("Atmos", SurroundBadge.of("Atmos", 8))
        assertEquals("7.1", SurroundBadge.of("7.1", 6))
        assertEquals("5.1", SurroundBadge.of(" 5.1 ", null))
    }

    @Test fun derivedFromChannelsForOldServers() {
        assertEquals("5.1", SurroundBadge.of(null, 6))
        assertEquals("5.1", SurroundBadge.of(null, 7))
        assertEquals("7.1", SurroundBadge.of(null, 8))
        assertNull(SurroundBadge.of(null, 2))
        assertNull(SurroundBadge.of(null, null))
        assertNull(SurroundBadge.of("", 2))
        assertEquals("5.1", SurroundBadge.of("weird", 6))
    }

    @Test fun detailText() {
        assertEquals("5.1 · E-AC3", SurroundBadge.detail("5.1", 6, "E-AC3"))
        assertEquals("Atmos", SurroundBadge.detail("Atmos", 8, "Atmos"))
        assertEquals("7.1", SurroundBadge.detail(null, 8, null))
        assertNull(SurroundBadge.detail(null, 2, "AAC"))
    }
}
