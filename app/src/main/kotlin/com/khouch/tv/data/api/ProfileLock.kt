package com.khouch.tv.data.api

import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.serialization.Serializable

// Parental PIN (iptv-webui docs/PROFILE_PIN.md).
object ProfileLock {
    /** A request was refused because the profile needs its PIN again. */
    val locked = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    // Players (and cast) that can say whether something is playing right now.
    // Read and written on the main thread only.
    private val players = mutableSetOf<() -> Boolean>()
    fun register(isPlaying: () -> Boolean) { players += isPlaying }
    fun unregister(isPlaying: () -> Boolean) { players -= isPlaying }
    fun somethingPlaying(): Boolean = players.any { it() }

    /** The server's 401 for a locked profile. */
    fun isLockedBody(body: String): Boolean = body.contains("\"locked\":true")

    /** The PIN pad's words for a refused select, or null for any other failure. */
    fun refusal(e: Throwable): String? = (e as? retrofit2.HttpException)
        ?.takeIf { it.code() == 403 || it.code() == 429 }
        ?.response()?.errorBody()?.string()
        ?.let { pinMessage(it) }

    /** What a refused select means, in words for the PIN pad. */
    fun pinMessage(errorBody: String): String? {
        val wait = Regex("\"retryAfter\":(\\d+)").find(errorBody)?.groupValues?.get(1)?.toIntOrNull()
        return when {
            errorBody.contains("pin_wait") -> "Too many tries. Wait " +
                if ((wait ?: 60) >= 120) "${((wait ?: 60) + 59) / 60} minutes." else "${wait ?: 60} seconds."
            errorBody.contains("wrong_pin") -> "Wrong PIN"
            errorBody.contains("pin_required") -> ""
            else -> null
        }
    }
}

@Serializable
data class ProfileStatus(val locked: Boolean = false)

// Unlock from a phone: what this TV asks for. pollSecret never leaves it.
@Serializable
data class UnlockAsk(val profileId: String, val name: String)

@Serializable
data class UnlockTicket(val requestId: String, val pollSecret: String, val code: String, val url: String)

@Serializable
data class UnlockRef(val requestId: String, val pollSecret: String)

@Serializable
data class UnlockPoll(val status: String = "")
