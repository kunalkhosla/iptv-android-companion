package com.khouch.phone.unlock

import android.content.Context
import android.util.Base64
import androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_STRONG
import androidx.biometric.BiometricPrompt
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.khouch.core.data.api.ProfileKeyRequest
import com.khouch.core.data.api.profileMessage
import com.khouch.core.data.repo.KhouchRepository
import com.khouch.phone.ui.player.KeepImmersive
import kotlinx.coroutines.delay

/**
 * This phone's fingerprint keys for opening locked profiles, one per profile.
 * Separate from [UnlockKey] (TV approvals) on purpose: turning one on never
 * grants the other.
 */
object ProfileKey {
    private const val PREFS = "khouch_profile_keys"
    private const val ID = "id:"
    private const val NICK = "nick:"
    private const val DECLINED = "declined:"
    private fun alias(profileId: String) = "khouch_profile_key_$profileId"
    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun keyId(context: Context, profileId: String): String? =
        // A restored backup has the id but not the key.
        prefs(context).getString(ID + profileId, null)?.takeIf { FingerprintKeys.exists(alias(profileId)) }

    /** Profile id to nick, for every profile this phone has a key for. */
    fun enabled(context: Context): List<Pair<String, String>> =
        prefs(context).all.keys.filter { it.startsWith(ID) }.map { it.removePrefix(ID) }
            .filter { keyId(context, it) != null }
            .map { it to prefs(context).getString(NICK + it, it).orEmpty() }
            .sortedBy { it.second }

    fun declined(context: Context, profileId: String) = prefs(context).getBoolean(DECLINED + profileId, false)

    fun decline(context: Context, profileId: String) {
        prefs(context).edit().putBoolean(DECLINED + profileId, true).apply()
    }

    fun forget(context: Context, profileId: String) {
        prefs(context).edit().remove(ID + profileId).remove(NICK + profileId).apply()
        FingerprintKeys.delete(alias(profileId))
    }

    /** Sign-out: the keys belong to that sign-in. */
    fun forgetAll(context: Context) {
        prefs(context).all.keys.filter { it.startsWith(ID) }.forEach { FingerprintKeys.delete(alias(it.removePrefix(ID))) }
        prefs(context).edit().clear().apply()
    }

    /** Make a key and register its public half; the server checks [pin]. */
    suspend fun enable(context: Context, repo: KhouchRepository, profileId: String, nick: String, pin: String) {
        forget(context, profileId)
        try {
            val publicKey = FingerprintKeys.create(alias(profileId))
            val id = repo.profileAddKey(ProfileKeyRequest(profileId, pin, publicKey, android.os.Build.MODEL))
            prefs(context).edit().putString(ID + profileId, id).putString(NICK + profileId, nick)
                .remove(DECLINED + profileId).apply()
        } catch (e: Throwable) {
            forget(context, profileId)
            throw e
        }
    }

    /**
     * The system fingerprint sheet for [challenge]. [onSigned] gets the
     * signature; [onPin] runs for anything else ("Use PIN", cancel, lockout).
     * Returns false when the key can no longer sign (fingerprints changed).
     */
    fun prompt(
        context: Context,
        profileId: String,
        nick: String,
        keyId: String,
        challenge: String,
        onSigned: (String) -> Unit,
        onPin: () -> Unit,
    ): Boolean {
        val activity = context.findActivity() ?: run { onPin(); return true }
        val signer = FingerprintKeys.signer(alias(profileId)) ?: return false
        val callback = object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                val signature = runCatching {
                    val s = result.cryptoObject!!.signature!!
                    s.update(profileMessage(challenge, profileId, keyId).toByteArray())
                    Base64.encodeToString(s.sign(), Base64.NO_WRAP)
                }.getOrNull()
                if (signature == null) onPin() else onSigned(signature)
            }

            override fun onAuthenticationError(errorCode: Int, errString: CharSequence) = onPin()
        }
        val info = BiometricPrompt.PromptInfo.Builder()
            .setTitle("Open $nick")
            .setAllowedAuthenticators(BIOMETRIC_STRONG)
            .setNegativeButtonText("Use PIN")
            .build()
        BiometricPrompt(activity, ContextCompat.getMainExecutor(context), callback)
            .authenticate(info, BiometricPrompt.CryptoObject(signer))
        return true
    }
}

/** "Unlock with fingerprint?" with the one warning; the PIN is typed here. */
@Composable
fun ProfileFingerprintDialog(
    nick: String,
    busy: Boolean,
    message: String,
    onAccept: (pin: String) -> Unit,
    onDecline: () -> Unit,
) {
    var pin by remember { mutableStateOf("") }
    // A tap meant for the keypad must not turn it on.
    var armed by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { delay(1_500); armed = true }
    AlertDialog(
        onDismissRequest = {},
        title = { Text("Unlock with fingerprint?") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "Anyone whose fingerprint is saved on this device will be able to open $nick, " +
                        "including a child. Turn this on only if every saved fingerprint belongs to an adult.",
                )
                PinField(pin) { pin = it }
                if (message.isNotEmpty()) Text(message, color = MaterialTheme.colorScheme.error)
            }
        },
        confirmButton = {
            KeepImmersive()
            TextButton(
                enabled = armed && !busy && pin.length == 4,
                onClick = {
                    val entered = pin
                    pin = ""
                    onAccept(entered)
                },
            ) { Text("Use fingerprint") }
        },
        dismissButton = { TextButton(enabled = armed && !busy, onClick = onDecline) { Text("Keep PIN only") } },
    )
}
