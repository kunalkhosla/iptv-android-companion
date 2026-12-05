package com.khouch.core.data.api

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

// Unlock a TV's PIN screen from this phone (iptv-webui docs/PROFILE_PIN.md).
@Serializable
data class UnlockPending(val pinActive: Boolean = false, val requests: List<UnlockPrompt> = emptyList())

/** A TV asking. [code] is what that TV shows next to its PIN pad. */
@Serializable
data class UnlockPrompt(
    val requestId: String,
    val code: String,
    val name: String,
    val profileId: String,
    val profileNick: String = "",
)

/** Either [pin], or [keyId] + [signature] from the fingerprint key. */
@Serializable
data class UnlockApproval(
    val requestId: String,
    val pin: String? = null,
    val keyId: String? = null,
    val signature: String? = null,
)

@Serializable
data class UnlockKeyRequest(val profileId: String, val pin: String, val publicKey: String, val name: String)

@Serializable
data class UnlockKeyResponse(val keyId: String)

/** What the fingerprint key signs; the server builds the same string. */
fun unlockMessage(requestId: String, profileId: String): String = "khouch-unlock-v1\n$requestId\n$profileId"

// Open a locked profile with this phone's fingerprint (iptv-webui docs/PROFILE_PIN.md).
@Serializable
data class ProfileKeyRequest(val profileId: String, val pin: String, val publicKey: String, val name: String)

@Serializable
data class ProfileChallengeRequest(val profileId: String, val keyId: String)

@Serializable
data class ProfileChallenge(val challenge: String)

@Serializable
data class ProfileFingerprintUnlock(val profileId: String, val keyId: String, val challenge: String, val signature: String)

/** What a profile key signs; the server builds the same string. */
fun profileMessage(challenge: String, profileId: String, keyId: String): String =
    "khouch-profile-v1\n$challenge\n$profileId\n$keyId"

/** The request id of an `/open/unlock/<id>` link (the TV's QR code), else null. */
fun unlockLinkId(path: String?): String? =
    path?.let { Regex("^/open/unlock/([A-Za-z0-9_-]{16,64})/?$").find(it)?.groupValues?.get(1) }

/** The HTTP status and body of a refused call, else null (the apps don't see Retrofit). */
fun httpRefusal(e: Throwable): Pair<Int, String>? =
    (e as? retrofit2.HttpException)?.let { it.code() to it.response()?.errorBody()?.string().orEmpty() }
