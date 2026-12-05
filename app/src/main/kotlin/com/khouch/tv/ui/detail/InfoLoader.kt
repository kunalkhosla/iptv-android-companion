package com.khouch.tv.ui.detail

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Load state of a detail screen's panel info (`/api/series/info`). */
enum class InfoLoad { LOADING, LOADED, FAILED }

/**
 * Load/retry state machine for detail info, kept out of the ViewModel so
 * it is unit-testable without Android or a Main dispatcher.
 *
 * Once a value has loaded it stays shown: a refetch (e.g. load() running
 * again when the user returns from the player) neither flips the state
 * back to LOADING nor to FAILED — only a first load does.
 */
class InfoLoader<T : Any>(private val fetch: suspend () -> T) {
    private val _state = MutableStateFlow(InfoLoad.LOADING)
    val state: StateFlow<InfoLoad> = _state.asStateFlow()
    private val _value = MutableStateFlow<T?>(null)
    val value: StateFlow<T?> = _value.asStateFlow()

    // Count, not a flag: load() from the screen and a Retry can overlap,
    // and the first to finish must not mark the other as done.
    private val active = java.util.concurrent.atomic.AtomicInteger(0)
    val inFlight: Boolean get() = active.get() > 0

    /** Fetches; returns the new value, or null when the fetch failed. */
    suspend fun load(): T? {
        active.incrementAndGet()
        if (_value.value == null) _state.value = InfoLoad.LOADING
        try {
            val v = fetch()
            _value.value = v
            _state.value = InfoLoad.LOADED
            return v
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            // Server 5xx (panel down, no cached copy), timeout or offline.
            if (_value.value == null) _state.value = InfoLoad.FAILED
            return null
        } finally {
            // Cancelled mid first-load: never leave a dead LOADING behind —
            // but only when no other load is still running.
            if (active.decrementAndGet() == 0 && _value.value == null && _state.value == InfoLoad.LOADING) {
                _state.value = InfoLoad.FAILED
            }
        }
    }

    /**
     * True when a Retry should start a new fetch: whenever none is running.
     * Covers FAILED and a LOADED answer with nothing playable (the screen
     * shows Retry for both); a refetch only replaces data on success.
     */
    fun canRetry(): Boolean = !inFlight
}

/**
 * Runs [bootstrap] unless userState is already loaded, retrying once on
 * failure. Returns true when userState is confirmed (already loaded or a
 * bootstrap succeeded), false after both attempts failed.
 */
suspend fun ensureUserState(
    alreadyLoaded: () -> Boolean,
    bootstrap: suspend () -> Unit,
    attempts: Int = 2,
): Boolean {
    if (alreadyLoaded()) return true
    repeat(attempts) {
        try {
            bootstrap()
            return true
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
        }
    }
    return false
}
