package com.khouch.phone.unlock

import com.khouch.phone.ui.player.KeepImmersive
import android.content.Context
import android.content.ContextWrapper
import android.util.Base64
import android.widget.Toast
import androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_STRONG
import androidx.biometric.BiometricPrompt
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.khouch.core.data.api.ProfileLock
import com.khouch.core.data.api.UnlockApproval
import com.khouch.core.data.api.UnlockKeyRequest
import com.khouch.core.data.api.UnlockPrompt
import com.khouch.core.data.api.httpRefusal
import com.khouch.core.data.api.unlockMessage
import com.khouch.core.data.repo.KhouchRepository
import com.khouch.fonts.display
import com.khouch.phone.nav.DeepLinks
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private const val GONE = "That unlock code has expired or was already used."
private const val SNOOZE_MS = 5 * 60_000L
// A dialog that just appeared can't be approved by a tap meant for what was there.
private const val ARM_MS = 1_500L

/**
 * "Unlock <TV>?": shown while the app is on screen and a TV of this account sits
 * on its PIN pad, or after its QR code was scanned. A kid profile is only asked
 * for a scanned code. Approving takes the PIN or this device's fingerprint key.
 * A prompt on screen is never replaced by another request on its own.
 */
@Composable
fun UnlockPromptHost(ready: Boolean, repo: KhouchRepository) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val scanned by DeepLinks.unlock.collectAsState()
    // The request on screen. It is never swapped for another under the user's
    // finger: it only goes away.
    var shown by remember { mutableStateOf<UnlockPrompt?>(null) }
    var others by remember { mutableStateOf(false) }
    var expired by remember { mutableStateOf(false) }
    var sending by remember { mutableStateOf(false) }
    val dismissed = remember { mutableSetOf<String>() }
    // "Not now" holds for that TV, not only for that code.
    val snoozed = remember { mutableMapOf<String, Long>() }
    // The profile id to offer fingerprint unlock for, after a PIN approval.
    var offer by remember { mutableStateOf<String?>(null) }
    val profile by repo.profile.collectAsState()
    val kid = profile?.kidsBirthYear != null

    fun show(prompt: UnlockPrompt) { expired = false; sending = false; shown = prompt }
    fun key(p: UnlockPrompt) = "${p.profileId}/${p.name}"

    // Signed out or changing server: nothing from before stays up.
    LaunchedEffect(ready) { if (!ready) { shown = null; offer = null } }

    LaunchedEffect(scanned, ready) {
        val id = scanned ?: return@LaunchedEffect
        if (!ready) return@LaunchedEffect
        try {
            val found = repo.unlockPending(id).requests.firstOrNull { it.requestId == id }
            if (found == null) Toast.makeText(context, GONE, Toast.LENGTH_LONG).show()
            else { dismissed -= id; offer = null; show(found) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Toast.makeText(context, "Couldn't check that code. Scan it again.", Toast.LENGTH_LONG).show()
        }
        DeepLinks.unlockDone(id)
    }

    LaunchedEffect(ready, lifecycle) {
        if (!ready) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            // Leaving the app ends the offer.
            offer = null
            while (true) {
                var wait = 3_000L
                try {
                    val current = shown
                    if (current != null) {
                        val all = repo.unlockPending(current.requestId).requests
                        if (all.isEmpty() && !sending && shown?.requestId == current.requestId) expired = true
                    }
                    if (repo.profile.value?.kidsBirthYear == null) {
                        val r = repo.unlockPending()
                        if (!r.pinActive) wait = 60_000L
                        others = r.requests.size > 1
                        val now = android.os.SystemClock.elapsedRealtime()
                        if (shown == null && offer == null) r.requests.firstOrNull {
                            it.requestId !in dismissed && (snoozed[key(it)] ?: 0L) <= now
                        }?.let { show(it) }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    wait = 15_000L // offline, signed out or an older server
                }
                delay(wait)
            }
        }
    }

    shown?.let { prompt ->
        androidx.compose.runtime.key(prompt.requestId) {
            PromptDialog(
                prompt = prompt,
                others = others,
                expired = expired,
                kid = kid,
                repo = repo,
                scope = scope,
                onSending = { if (shown?.requestId == prompt.requestId) sending = it },
                onApproved = { byPin ->
                    dismissed += prompt.requestId
                    Toast.makeText(context, "Unlocking ${prompt.name}", Toast.LENGTH_SHORT).show()
                    if (shown?.requestId == prompt.requestId) {
                        shown = null
                        if (byPin && repo.profile.value?.kidsBirthYear == null &&
                            UnlockKey.keyId(context) == null && UnlockKey.supported(context)
                        ) offer = prompt.profileId
                    }
                },
                onClose = {
                    dismissed += prompt.requestId
                    if (!expired) snoozed[key(prompt)] = android.os.SystemClock.elapsedRealtime() + SNOOZE_MS
                    if (shown?.requestId == prompt.requestId) shown = null
                },
            )
        }
    }

    offer?.takeIf { !kid }?.let { profileId ->
        OfferDialog(profileId, repo, scope, onDone = { offer = null })
    }
}

/**
 * Turning fingerprint unlock on takes the PIN again: whoever holds the device
 * after an approval must not be able to add their own way in.
 */
@Composable
private fun OfferDialog(profileId: String, repo: KhouchRepository, scope: CoroutineScope, onDone: () -> Unit) {
    val context = LocalContext.current
    var pin by remember { mutableStateOf("") }
    var message by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { delay(60_000); onDone() }
    AlertDialog(
        onDismissRequest = onDone,
        title = { Text("Use fingerprint next time?") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "Anyone whose fingerprint is saved on this device will be able to unlock the TVs, " +
                        "including a child's. Turn this on only if every saved fingerprint belongs to an adult.",
                )
                PinField(pin) { pin = it }
                if (message.isNotEmpty()) Text(message, color = MaterialTheme.colorScheme.error)
            }
        },
        confirmButton = {
            KeepImmersive()
            TextButton(enabled = !busy && pin.length == 4, onClick = {
                busy = true
                val entered = pin
                pin = ""
                scope.launch {
                    try {
                        UnlockKey.forget(context)
                        val publicKey = UnlockKey.create()
                        val id = repo.unlockAddKey(UnlockKeyRequest(profileId, entered, publicKey, android.os.Build.MODEL))
                        UnlockKey.saveKeyId(context, id)
                        Toast.makeText(context, "Fingerprint unlock is on", Toast.LENGTH_SHORT).show()
                        onDone()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        UnlockKey.forget(context)
                        message = httpRefusal(e)?.let { ProfileLock.pinMessage(it.second) }
                            ?: "Couldn't turn on fingerprint unlock"
                        busy = false
                    }
                }
            }) { Text("Use fingerprint") }
        },
        dismissButton = { TextButton(onClick = onDone) { Text("No, keep PIN") } },
    )
}

@Composable
internal fun PinField(pin: String, onChange: (String) -> Unit) {
    OutlinedTextField(
        value = pin,
        onValueChange = { v -> onChange(v.filter { it in '0'..'9' }.take(4)) },
        label = { Text("Adult PIN") },
        singleLine = true,
        visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
    )
}

@Composable
private fun PromptDialog(
    prompt: UnlockPrompt,
    others: Boolean,
    expired: Boolean,
    kid: Boolean,
    repo: KhouchRepository,
    // The host's: an approval in flight outlives this dialog.
    scope: CoroutineScope,
    onSending: (Boolean) -> Unit,
    onApproved: (byPin: Boolean) -> Unit,
    onClose: () -> Unit,
) {
    val context = LocalContext.current
    var armed by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { delay(ARM_MS); armed = true }
    var pin by remember { mutableStateOf("") }
    var message by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var keyId by remember { mutableStateOf(UnlockKey.keyId(context)) }

    fun dropKey(reason: String) {
        val old = keyId
        UnlockKey.forget(context)
        keyId = null
        message = reason
        if (old != null) scope.launch { repo.unlockRemoveKey(old) }
    }

    fun send(approval: UnlockApproval) {
        busy = true
        onSending(true)
        message = ""
        scope.launch {
            try {
                repo.unlockApprove(approval)
                onApproved(approval.pin != null)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val (status, body) = httpRefusal(e) ?: (0 to "")
                when {
                    status == 0 -> message = "Couldn't reach Khouch. Try again."
                    status == 410 -> {
                        Toast.makeText(context, GONE, Toast.LENGTH_LONG).show()
                        onClose()
                    }
                    body.contains("unknown_key") -> dropKey("Fingerprint unlock was turned off. Enter the PIN.")
                    body.contains("key_not_for_profile") -> message = "Enter the PIN for ${prompt.profileNick}."
                    else -> message = ProfileLock.pinMessage(body) ?: "That didn't work. Enter the PIN."
                }
            }
            busy = false
            onSending(false)
        }
    }

    fun fingerprint(id: String) {
        val activity = context.findActivity() ?: return
        val signer = UnlockKey.signer()
        if (signer == null) {
            dropKey("Fingerprints on this device changed. Enter the PIN.")
            return
        }
        val callback = object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                val signature = runCatching {
                    val s = result.cryptoObject!!.signature!!
                    s.update(unlockMessage(prompt.requestId, prompt.profileId).toByteArray())
                    Base64.encodeToString(s.sign(), Base64.NO_WRAP)
                }.getOrNull()
                if (signature == null) message = "Fingerprint didn't work. Enter the PIN."
                else send(UnlockApproval(prompt.requestId, keyId = id, signature = signature))
            }
        }
        val info = BiometricPrompt.PromptInfo.Builder()
            .setTitle("Unlock ${prompt.name}")
            .setSubtitle("Code ${prompt.code}")
            .setAllowedAuthenticators(BIOMETRIC_STRONG)
            .setNegativeButtonText("Use PIN")
            .build()
        BiometricPrompt(activity, ContextCompat.getMainExecutor(context), callback)
            .authenticate(info, BiometricPrompt.CryptoObject(signer))
    }

    AlertDialog(
        onDismissRequest = {},
        title = { Text("Unlock ${prompt.name}?") },
        text = {
            Column(
                Modifier.verticalScroll(rememberScrollState()),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text("Profile: ${prompt.profileNick}")
                Text(
                    prompt.code,
                    style = MaterialTheme.typography.displayMedium.display(),
                    letterSpacing = 8.sp,
                    color = MaterialTheme.colorScheme.primary,
                )
                Text("Approve only if the TV in front of you shows this code.")
                if (others) Text("More than one device is asking.", color = MaterialTheme.colorScheme.error)
                if (expired) {
                    Text(GONE, color = MaterialTheme.colorScheme.error)
                } else {
                    // Not under a kid profile: PIN only there.
                    keyId?.takeIf { !kid }?.let { id ->
                        Button(enabled = armed && !busy, onClick = { fingerprint(id) }, modifier = Modifier.fillMaxWidth()) {
                            Text("Codes match, use fingerprint")
                        }
                    }
                    PinField(pin) { pin = it }
                    if (message.isNotEmpty()) Text(message, color = MaterialTheme.colorScheme.error)
                }
            }
        },
        confirmButton = {
            KeepImmersive()
            if (!expired) TextButton(
                enabled = armed && !busy && pin.length == 4,
                onClick = {
                    val entered = pin
                    pin = ""
                    send(UnlockApproval(prompt.requestId, pin = entered))
                },
            ) { Text("Codes match, unlock") }
        },
        dismissButton = { TextButton(onClick = onClose) { Text(if (expired) "Close" else "Not now") } },
    )
}

internal tailrec fun Context.findActivity(): FragmentActivity? = when (this) {
    is FragmentActivity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
