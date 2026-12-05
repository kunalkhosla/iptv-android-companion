package com.khouch.core.data.downloads

import com.khouch.core.data.model.PrepareResponse
import org.junit.Assert.assertEquals
import org.junit.Test

class PrepareMappingTest {
    @Test fun statesMapToPhases() {
        assertEquals(PreparePhase.NONE, PrepareResponse(state = "none").phase())
        assertEquals(PreparePhase.QUEUED, PrepareResponse(state = "queued").phase())
        assertEquals(PreparePhase.PREPARING, PrepareResponse(state = "waiting").phase())
        assertEquals(PreparePhase.PREPARING, PrepareResponse(state = "running").phase())
        assertEquals(PreparePhase.READY, PrepareResponse(state = "ready").phase())
        assertEquals(PreparePhase.FAILED, PrepareResponse(state = "failed").phase())
        assertEquals(PreparePhase.NONE, PrepareResponse(state = "weird").phase())
    }

    @Test fun labels() {
        assertEquals("Preparing… 42%", prepareLabel("fetching", 42, null))
        assertEquals("Shrinking… 7%", prepareLabel("encoding", 7, null))
        assertEquals("Downloading from provider… 160 MB", prepareLabel("fetching", 0, null, 160L shl 20))
        assertEquals("Downloading from provider… 1.5 GB", prepareLabel("fetching", 0, null, 3L shl 29))
        assertEquals("Downloading from provider…", prepareLabel("fetching", 0, null, 0))
        assertEquals("Waiting for the TV to finish (one stream at a time)", prepareLabel("waiting-for-viewer", 0, null))
        assertEquals("Queued (#2), starts after the downloads ahead of it", prepareLabel("queued", 0, 2))
        assertEquals("Queued", prepareLabel(null, 0, null))
        assertEquals("Queued", prepareLabel("queued", 0, 0))
    }
}
