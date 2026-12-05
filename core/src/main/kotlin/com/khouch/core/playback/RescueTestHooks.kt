package com.khouch.core.playback

import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow

// Debug builds only: fake player events for the live rescue path (adb
// broadcast), so it can be exercised without opening extra streams on a
// one-connection account. Release builds never emit.
object RescueTestHooks {
    private val _events = MutableSharedFlow<String>(extraBufferCapacity = 16)
    val events = _events.asSharedFlow()
    fun emit(event: String) { _events.tryEmit(event) }
}
