package com.khouch.tv.nav

import com.khouch.tv.nav.NavPolicy.Action
import org.junit.Assert.assertEquals
import org.junit.Test

class NavPolicyTest {
    @Test fun pushFromHome() =
        assertEquals(Action.Push, NavPolicy.plan(listOf("main"), "search", true))

    @Test fun doubleFireIgnoredWhenNotResumed() =
        assertEquals(Action.Ignore, NavPolicy.plan(listOf("main"), "search", false))

    @Test fun sameDestinationOnTopIgnored() =
        assertEquals(Action.Ignore, NavPolicy.plan(listOf("main", "search"), "search", true))

    @Test fun searchAlreadyInStackPopsToIt() =
        assertEquals(Action.PopTo("search", 1), NavPolicy.plan(listOf("main", "search", "movie/1"), "search", true))

    @Test fun detailLoopPopsInsteadOfPingPong() =
        assertEquals(Action.PopTo("movie/1", 1), NavPolicy.plan(listOf("main", "movie/1", "movie/2"), "movie/1", true))

    @Test fun differentDetailPushes() =
        assertEquals(Action.Push, NavPolicy.plan(listOf("main", "search", "movie/1"), "movie/2", true))

    @Test fun backFromSearchReachesHome() {
        // simulate Home -> Search -> Detail -> Search(again) -> back
        val stack = mutableListOf("main")
        fun go(t: String) = when (val a = NavPolicy.plan(stack, t, true)) {
            Action.Push -> stack.add(t)
            is Action.PopTo -> { repeat(a.pops) { stack.removeAt(stack.size - 1) }; true }
            Action.Ignore -> false
        }
        go("search"); go("search"); go("movie/9"); go("search")
        assertEquals(listOf("main", "search"), stack)
        stack.removeAt(stack.size - 1)
        assertEquals(listOf("main"), stack)
    }

    @Test fun resolveKey() {
        assertEquals("movie/12", NavPolicy.resolveKey("movie/{id}", mapOf("id" to 12)))
        assertEquals("search", NavPolicy.resolveKey("search", emptyMap()))
    }

    @Test fun popCountSkipsMultipleEntries() =
        assertEquals(Action.PopTo("search", 2), NavPolicy.plan(listOf("main", "search", "movie/1", "movie/2"), "search", true))

    @Test fun personKeyEncodedVsDecodedMatches() {
        val stack = listOf("main", "person/José Núñez", "movie/1")
        assertEquals(Action.PopTo("person/José Núñez", 1),
            NavPolicy.plan(stack, "person/" + java.net.URLEncoder.encode("José Núñez", "UTF-8"), true))
        assertEquals(Action.Ignore,
            NavPolicy.plan(listOf("main", "person/José Núñez"), "person/Jos%C3%A9+N%C3%BA%C3%B1ez", true))
    }

    @Test fun keyAbsentFromTemplateStaysPlaceholder() =
        assertEquals("movie/{id}", NavPolicy.resolveKey("movie/{id}", mapOf("other" to 1)))

    @Test fun specialCharPersonKeyResolves() =
        assertEquals("person/A B&C", NavPolicy.resolveKey("person/{name}", mapOf("name" to "A B&C")))
}
