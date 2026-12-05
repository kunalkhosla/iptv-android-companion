package com.khouch.tv.data.auth

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

// The sign-in last typed on this device, so an expired session can be renewed
// without asking again. Encrypted with a key that never leaves the Android
// Keystore, bound to one server, cleared on sign-out. The app disallows backup.
// Every failure reads as "nothing saved".
class CredentialStore(context: Context) {

    private val prefs by lazy {
        context.applicationContext.getSharedPreferences("khouch_sign_in", Context.MODE_PRIVATE)
    }

    @Synchronized
    fun save(origin: String, c: Credentials) {
        runCatching {
            val cipher = Cipher.getInstance(TRANSFORM).apply { init(Cipher.ENCRYPT_MODE, key()) }
            cipher.updateAAD(origin.toByteArray())
            val plain = "${c.user.length}:${c.user}${c.pass}".toByteArray()
            prefs.edit()
                .putString(ORIGIN, origin)
                .putString(IV, encode(cipher.iv))
                .putString(DATA, encode(cipher.doFinal(plain)))
                .apply()
        }.onFailure { clear() }
    }

    /** The saved sign-in for [origin], or null. */
    fun get(origin: String): Credentials? = runCatching {
        if (prefs.getString(ORIGIN, null) != origin) return null
        val iv = decode(prefs.getString(IV, null) ?: return null)
        val data = decode(prefs.getString(DATA, null) ?: return null)
        val cipher = Cipher.getInstance(TRANSFORM)
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, iv))
        cipher.updateAAD(origin.toByteArray())
        val plain = String(cipher.doFinal(data))
        val colon = plain.indexOf(':')
        val end = colon + 1 + plain.substring(0, colon).toInt()
        Credentials(plain.substring(colon + 1, end), plain.substring(end))
    }.getOrNull()

    /** Drop [c] if it is still what is saved (not a newer sign-in). */
    @Synchronized
    fun forget(c: Credentials) {
        val origin = prefs.getString(ORIGIN, null) ?: return
        if (get(origin) == c) clear()
    }

    fun clear() {
        prefs.edit().clear().apply()
    }

    @Synchronized
    private fun key(): SecretKey {
        val store = KeyStore.getInstance(KEYSTORE).apply { load(null) }
        (store.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE).run {
            init(
                KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .build(),
            )
            generateKey()
        }
    }

    private fun encode(b: ByteArray) = Base64.encodeToString(b, Base64.NO_WRAP)
    private fun decode(s: String) = Base64.decode(s, Base64.NO_WRAP)

    private companion object {
        const val KEYSTORE = "AndroidKeyStore"
        const val ALIAS = "khouch_sign_in"
        const val TRANSFORM = "AES/GCM/NoPadding"
        const val ORIGIN = "origin"
        const val IV = "iv"
        const val DATA = "data"
    }
}
