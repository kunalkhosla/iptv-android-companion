package com.khouch.core.playback

// Holds at most one session-like object, shared by successive owners. A new
// owner may attach before the previous one releases (screen swap on auto-next):
// the existing object is reused and re-pointed, and the old owner's late
// release() is then a no-op.
class SingleSlot<S, O : Any> {
    var current: S? = null
        private set
    private var owner: O? = null

    fun attach(newOwner: O, create: () -> S, swap: (S, O) -> Unit): S {
        val existing = current
        val s = if (existing != null) { swap(existing, newOwner); existing } else create()
        current = s
        owner = newOwner
        return s
    }

    /** Disposes only if [o] is still the current owner. Returns true if disposed. */
    fun release(o: O, dispose: (S) -> Unit): Boolean {
        if (owner !== o) return false
        val s = current
        current = null
        owner = null
        if (s != null) dispose(s)
        return s != null
    }
}
