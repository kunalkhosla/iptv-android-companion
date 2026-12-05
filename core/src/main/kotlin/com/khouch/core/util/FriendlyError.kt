package com.khouch.core.util

import retrofit2.HttpException
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

// Plain-language user-facing error text. Never put raw exception messages or
// status codes on screen; log them instead.
object FriendlyError {
    const val OFFLINE = "No connection. Check Wi-Fi or mobile data and try again."
    const val TIMEOUT = "That took too long. Try again."
    const val SIGN_IN = "Please sign in again."
    const val SERVER = "The server is having trouble. Try again in a minute."
    const val GENERIC = "Something went wrong. Try again."

    fun forCode(code: Int): String = when {
        code == 401 || code == 403 -> SIGN_IN
        code == 408 || code == 504 -> TIMEOUT
        code in 500..599 -> SERVER
        else -> GENERIC
    }

    fun of(t: Throwable?): String = when (t) {
        null -> GENERIC
        is HttpException -> forCode(t.code())
        is SocketTimeoutException -> TIMEOUT
        is UnknownHostException -> OFFLINE
        is IOException -> OFFLINE
        else -> GENERIC
    }
}

fun friendlyError(t: Throwable?): String = FriendlyError.of(t)
fun friendlyError(code: Int): String = FriendlyError.forCode(code)
