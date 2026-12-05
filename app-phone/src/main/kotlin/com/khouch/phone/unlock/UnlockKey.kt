package com.khouch.phone.unlock

import android.content.Context
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_STRONG
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.Signature
import java.security.spec.ECGenParameterSpec

/**
 * This device's fingerprint key for approving TV unlocks. The private half stays
 * in the Android Keystore, needs a strong biometric for every signature (no
 * screen-lock fallback) and dies when a fingerprint is added. The server holds
 * the public half under [keyId] until the PIN changes.
 */
object UnlockKey {
    private const val ALIAS = "khouch_unlock_key"
    private const val PREFS = "khouch_unlock_key"
    private const val KEY_ID = "keyId"

    fun supported(context: Context): Boolean =
        BiometricManager.from(context).canAuthenticate(BIOMETRIC_STRONG) == BiometricManager.BIOMETRIC_SUCCESS

    fun keyId(context: Context): String? {
        val id = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_ID, null) ?: return null
        // A restored backup has the id but not the key.
        return id.takeIf { runCatching { keyStore().containsAlias(ALIAS) }.getOrDefault(false) }
    }

    fun saveKeyId(context: Context, id: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_ID, id).apply()
    }

    fun forget(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().clear().apply()
        runCatching { keyStore().deleteEntry(ALIAS) }
    }

    /** A fresh key pair; returns the public key (SPKI, base64). Needs an enrolled fingerprint. */
    fun create(): String = FingerprintKeys.create(ALIAS)

    /** For BiometricPrompt; null when the key is gone or no longer usable. */
    fun signer(): Signature? = FingerprintKeys.signer(ALIAS)

    private fun keyStore(): KeyStore = FingerprintKeys.keyStore()
}

/** Keystore keys that need a strong biometric for every signature and die on a new enrolment. */
internal object FingerprintKeys {
    fun create(alias: String): String {
        val spec = KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_SIGN)
            .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
            .setDigests(KeyProperties.DIGEST_SHA256)
            .setUserAuthenticationRequired(true)
            .setInvalidatedByBiometricEnrollment(true)
        // Before Android 11 "required" with no validity window already means
        // a biometric for every use.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            spec.setUserAuthenticationParameters(0, KeyProperties.AUTH_BIOMETRIC_STRONG)
        }
        val generator = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore")
        generator.initialize(spec.build())
        return Base64.encodeToString(generator.generateKeyPair().public.encoded, Base64.NO_WRAP)
    }

    fun signer(alias: String): Signature? = runCatching {
        val key = keyStore().getKey(alias, null) as PrivateKey
        Signature.getInstance("SHA256withECDSA").apply { initSign(key) }
    }.getOrNull()

    fun exists(alias: String): Boolean = runCatching { keyStore().containsAlias(alias) }.getOrDefault(false)

    fun delete(alias: String) { runCatching { keyStore().deleteEntry(alias) } }

    fun keyStore(): KeyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
}
