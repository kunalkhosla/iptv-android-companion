package com.khouch.tv.remote

import android.content.Context
import android.provider.Settings
import com.khouch.tv.data.prefs.UserPrefs
import com.khouch.tv.data.repo.KhouchRepository
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.flow.first

/** This TV in the household's remote registry: it receives while on screen. */
class TvRemote(
    private val repo: KhouchRepository,
    private val prefs: UserPrefs,
    private val context: Context,
) {
    val scope = MainScope()

    val agent = RemoteAgent(
        scope = scope,
        kind = "tv",
        identity = { prefs.deviceId() to name() },
        sync = { body ->
            // Signed out: don't knock (a 401 would bounce the app to Login).
            check(repo.hasSession() && repo.hasProfile()) { "signed out" }
            repo.remoteSync(body)
        },
        bye = { repo.remoteBye(it) },
        receiver = true,
    )

    /** Handoff offers already shown in this app session. */
    val offered = mutableSetOf<String>()

    fun systemName(): String =
        Settings.Global.getString(context.contentResolver, "device_name")?.takeIf { it.isNotBlank() }
            ?: android.os.Build.MODEL

    suspend fun name(): String = prefs.deviceName.first().ifBlank { systemName() }
}
