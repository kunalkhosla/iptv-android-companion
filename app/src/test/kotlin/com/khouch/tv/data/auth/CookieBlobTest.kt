package com.khouch.tv.data.auth

import okhttp3.Cookie
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CookieBlobTest {
    private val url = "https://khouch.example.com/".toHttpUrl()

    @Test fun hostOnlyCookieSurvivesRoundTripAndStillMatches() {
        val c = Cookie.parse(url, "khouch_session=abc; Path=/; Max-Age=86400; HttpOnly; Secure")!!
        val back = parseCookieBlob(serializeCookies(listOf(c)))["khouch_session"]!!
        assertEquals("abc", back.value)
        assertTrue(back.matches(url))
    }

    @Test fun domainCookieAndOldFormatStillParse() {
        val c = Cookie.parse(url, "khouch_profile=1.x; Domain=example.com; Path=/; Max-Age=86400")!!
        assertTrue(parseCookieBlob(serializeCookies(listOf(c)))["khouch_profile"]!!.matches(url))
        val old = parseCookieBlob(c.toString())["khouch_profile"]!!
        assertEquals("1.x", old.value)
    }
}
