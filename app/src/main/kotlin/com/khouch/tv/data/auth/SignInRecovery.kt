package com.khouch.tv.data.auth

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

data class Credentials(val user: String, val pass: String)

/** Which saved sign-in may be sent where, and what a failed one means. */
object SignInRecovery {
    /** A saved password only ever goes back to the server it was typed for. */
    fun origin(url: HttpUrl): String = "${url.scheme}://${url.host}:${url.port}"
    fun origin(url: String): String? = url.trim().toHttpUrlOrNull()?.let { origin(it) }

    /** Saved first, then the build's own; blanks and repeats dropped. */
    fun candidates(saved: Credentials?, baked: Credentials): List<Credentials> =
        listOfNotNull(saved, baked).filter { it.user.isNotBlank() && it.pass.isNotBlank() }.distinct()

    enum class Outcome { SignedIn, SignInNeeded, TryLater }

    /**
     * Try each candidate in turn. [send] returns the HTTP status, or null if the
     * request never got an answer. Only a rejected password counts against a
     * candidate: a busy or restarting server must not sign anyone out.
     */
    fun signIn(candidates: List<Credentials>, send: (Credentials) -> Int?, rejected: (Credentials) -> Unit): Outcome {
        for (c in candidates) {
            val status = send(c)
            if (status != null && status in 200..299) return Outcome.SignedIn
            if (status != 401) return Outcome.TryLater
            rejected(c)
        }
        return Outcome.SignInNeeded
    }
}
