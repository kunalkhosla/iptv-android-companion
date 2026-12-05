package com.khouch.tv.nav

/**
 * Pure back-stack policy for non-Player navigation (JVM-testable).
 *
 * The stack is a list of resolved route keys (e.g. "search", "movie/12"),
 * bottom first, top last. Plain NavController.navigate() unconditionally
 * pushes, so a double-fired OK press or a Detail -> Similar -> Detail loop
 * stacked duplicates of Search/Detail and BACK ping-ponged between them
 * instead of reaching Home.
 */
object NavPolicy {
    sealed interface Action {
        /** Drop the request (not resumed, or already on that destination). */
        data object Ignore : Action
        /** Push a new entry. */
        data object Push : Action
        /** Target is already in the stack: pop back to its existing entry. */
        data class PopTo(val key: String, val pops: Int) : Action
    }

    /** Decode so URL-encoded route args ("person/Jos%C3%A9") match decoded entry args. */
    fun normalize(key: String): String =
        try { java.net.URLDecoder.decode(key, "UTF-8") } catch (_: IllegalArgumentException) { key }

    fun plan(stack: List<String>, target: String, currentResumed: Boolean): Action {
        if (!currentResumed) return Action.Ignore
        val st = stack.map(::normalize)
        val t = normalize(target)
        if (st.lastOrNull() == t) return Action.Ignore
        val idx = st.lastIndexOf(t)
        return if (idx >= 0) Action.PopTo(t, st.size - 1 - idx) else Action.Push
    }

    /** Resolve a route template ("movie/{id}") using argument values. */
    fun resolveKey(template: String, args: Map<String, Any?>): String =
        Regex("\\{([^}]+)\\}").replace(template) { m -> args[m.groupValues[1]]?.toString() ?: m.value }
}
