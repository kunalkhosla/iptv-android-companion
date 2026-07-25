package com.khouch.tv.data.auth

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey

// Caches the username/password the user typed into the Login screen,
// encrypted at rest behind an Android Keystore key. Lets the 401
// self-heal authenticator (ApiFactory.reLoginAuthenticator) silently
// re-run /api/login when the session cookie expires mid-use, without
// requiring credentials to be baked into the build at compile time.
//
// Cleared on explicit sign-out (KhouchRepository.logout) — a stale
// cached credential is nearly always still valid (only the session
// cookie expired, not the account password), so we don't clear it
// just because a re-login attempt failed; that failure instead
// surfaces via AuthEvents.needsLogin so the user can re-enter the
// (possibly-changed) password.
class CredentialStore(context: Context) {

    private val prefs: SharedPreferences by lazy {
        val masterKey = MasterKey.Builder(context.applicationContext)
            .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
            .build()
        EncryptedSharedPreferences.create(
            context.applicationContext,
            "khouch_credentials",
            masterKey,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
        )
    }

    data class Credentials(val user: String, val pass: String)

    fun save(user: String, pass: String) {
        prefs.edit().putString(KEY_USER, user).putString(KEY_PASS, pass).apply()
    }

    fun get(): Credentials? {
        val user = prefs.getString(KEY_USER, null)
        val pass = prefs.getString(KEY_PASS, null)
        if (user.isNullOrBlank() || pass.isNullOrBlank()) return null
        return Credentials(user, pass)
    }

    fun clear() {
        prefs.edit().remove(KEY_USER).remove(KEY_PASS).apply()
    }

    private companion object {
        const val KEY_USER = "user"
        const val KEY_PASS = "pass"
    }
}
