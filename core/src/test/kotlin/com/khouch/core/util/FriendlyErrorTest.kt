package com.khouch.core.util

import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Test
import retrofit2.HttpException
import retrofit2.Response
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

class FriendlyErrorTest {
    private fun http(c: Int) = HttpException(Response.error<Any>(c, "".toResponseBody()))

    @Test fun network() {
        assertEquals(FriendlyError.OFFLINE, friendlyError(UnknownHostException("x")))
        assertEquals(FriendlyError.OFFLINE, friendlyError(IOException("boom")))
        assertEquals(FriendlyError.TIMEOUT, friendlyError(SocketTimeoutException()))
    }

    @Test fun http() {
        assertEquals(FriendlyError.SIGN_IN, friendlyError(http(401)))
        assertEquals(FriendlyError.SERVER, friendlyError(http(500)))
        assertEquals(FriendlyError.SERVER, friendlyError(503))
        assertEquals(FriendlyError.GENERIC, friendlyError(404))
    }

    @Test fun other() {
        assertEquals(FriendlyError.GENERIC, friendlyError(IllegalStateException("secret detail")))
        assertEquals(FriendlyError.GENERIC, friendlyError(null as Throwable?))
    }
}
