package com.khouch.tv.data.auth

import com.khouch.tv.data.auth.SignInRecovery.Outcome
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class SignInRecoveryTest {
    private val saved = Credentials("a", "typed")
    private val baked = Credentials("a", "built-in")
    private val none = Credentials("", "")

    private fun run(list: List<Credentials>, vararg statuses: Int?): Pair<Outcome, List<Credentials>> {
        val answers = statuses.toMutableList()
        val rejected = mutableListOf<Credentials>()
        return SignInRecovery.signIn(list, { answers.removeAt(0) }, { rejected += it }) to rejected
    }

    @Test fun candidatesDropBlanksAndRepeats() {
        assertEquals(listOf(saved, baked), SignInRecovery.candidates(saved, baked))
        assertEquals(listOf(saved), SignInRecovery.candidates(saved, none))
        assertEquals(listOf(baked), SignInRecovery.candidates(baked, baked))
        assertEquals(emptyList<Credentials>(), SignInRecovery.candidates(null, none))
    }

    @Test fun aRejectedSavedPasswordFallsBackToTheBuiltInOne() {
        assertEquals(Outcome.SignedIn to listOf(saved), run(listOf(saved, baked), 401, 200))
    }

    @Test fun nothingLeftMeansSignIn() {
        assertEquals(Outcome.SignInNeeded to emptyList<Credentials>(), run(emptyList()))
        assertEquals(Outcome.SignInNeeded to listOf(saved), run(listOf(saved), 401))
    }

    @Test fun aBusyOrUnreachableServerSignsNobodyOut() {
        for (status in listOf<Int?>(null, 429, 502)) {
            assertEquals(Outcome.TryLater to emptyList<Credentials>(), run(listOf(saved, baked), status))
        }
    }

    @Test fun originSeparatesServers() {
        assertEquals(SignInRecovery.origin("https://tv.example.com"), SignInRecovery.origin("https://tv.example.com:443/x/"))
        assertNotEquals(SignInRecovery.origin("https://tv.example.com"), SignInRecovery.origin("http://tv.example.com"))
        assertNotEquals(SignInRecovery.origin("https://tv.example.com"), SignInRecovery.origin("https://other.example.com"))
    }
}
