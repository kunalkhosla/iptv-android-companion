package com.khouch.core.remote

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RemoteAgentTest {
    private fun playingOf(b: JsonObject): String =
        b["playing"].let { if (it == null || it == JsonNull) "none" else it.jsonObject["paused"]!!.jsonPrimitive.content }

    @Test
    fun stopReportsTheSpotClosesThenReportsNothing() = runBlocking {
        val log = mutableListOf<String>()
        var pending = listOf<RemoteCommand>()
        val agent = RemoteAgent(
            scope = CoroutineScope(coroutineContext), kind = "phone", identity = { "dev-12345678" to "Pixel" },
            sync = { b ->
                val wait = b["wait"]!!.jsonPrimitive.content == "true"
                if (wait) delay(50) else log += "report:${playingOf(b)}"
                RemoteSyncResponse(pending.also { pending = emptyList() })
            },
            bye = {}, receiver = false,
        )
        lateinit var source: RemoteSource
        source = object : RemoteSource {
            override fun snapshot() = RemotePlaying("movie", "5", positionMs = 9_000)
            override fun command(c: RemoteCommand) { log += c.type }
            override fun close() { log += "close"; agent.detach(source) }
        }
        agent.onMessage = { log += it }
        agent.attach(source)
        delay(100)
        pending = listOf(RemoteCommand(seq = 1, type = "pause"), RemoteCommand(seq = 2, type = "stop", message = "Continued on TV"))
        delay(1_200)
        val from = log.indexOf("pause")
        assertEquals(listOf("pause", "report:true", "close", "report:none", "Continued on TV"), log.drop(from))
    }

    @Test
    fun busyMessages() {
        val busy = RemotePlayResult.ofError(409, RemoteErrorBody("busy", "Den TV", "Film", true))
        assertEquals(RemotePlayResult.Busy("Den TV is playing Film."), busy)
        assertTrue(RemotePlayResult.ofError(403, null) is RemotePlayResult.Failed)
    }
}
