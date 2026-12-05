package com.khouch.phone.remote

import android.content.Context
import android.provider.Settings
import android.widget.Toast
import com.khouch.core.data.prefs.UserPrefs
import com.khouch.core.data.repo.KhouchRepository
import com.khouch.core.remote.RemoteAgent
import com.khouch.core.remote.RemoteTitle
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.flow.MutableStateFlow

/** The TV this phone is currently controlling. */
data class ControlledTv(val deviceId: String, val name: String, val wanted: RemoteTitle? = null)

/**
 * This phone's side of the household remote registry: the player reports
 * through [agent] (so another device can continue it), and "Play on TV"
 * requests go through [request].
 */
class PhoneRemote(
    private val repo: KhouchRepository,
    private val prefs: UserPrefs,
    private val context: Context,
) {
    val agent = RemoteAgent(
        scope = MainScope(),
        kind = "phone",
        identity = { prefs.deviceId() to name() },
        sync = { repo.remoteSync(it) },
        bye = { repo.remoteBye(it) },
        receiver = false,
    ).apply { onMessage = { Toast.makeText(context, it, Toast.LENGTH_LONG).show() } }

    /** A title waiting for the user to pick a TV. */
    val request = MutableStateFlow<RemoteTitle?>(null)
    val controlling = MutableStateFlow<ControlledTv?>(null)

    /** Handoff offers already shown in this app session. */
    val offered = mutableSetOf<String>()

    fun playOnTv(title: RemoteTitle) {
        request.value = title
    }

    fun name(): String =
        Settings.Global.getString(context.contentResolver, "device_name")?.takeIf { it.isNotBlank() }
            ?: android.os.Build.MODEL
}
