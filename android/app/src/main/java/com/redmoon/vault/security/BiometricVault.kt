package com.redmoon.vault.security

import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import android.system.Os
import android.util.AtomicFile
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import java.io.File
import java.security.KeyStore
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Fingerprint unlock. Red Moon has no master password: an auth-per-use Android Keystore key wraps
 * the 32-byte vault key, and the vault's recovery key is the only other way in. AndroidKeyStore
 * uses secure hardware when the device implementation supports it; this class does not claim a
 * hardware security level or fall back to device credentials.
 *
 * All entry points run on the main thread. The caller MUST cancel on actual background, screen-off,
 * vault lock, recovery-key change and restore, and check its captured session epoch in
 * isSessionCurrent AND inside the native callbacks before dispatch. Do not blindly cancel in
 * onPause: an OEM's biometric prompt can pause its host. onStop must cancel. Export runs only
 * after a successful encryption CryptoObject prompt on an unlocked vault. Unlock must authenticate
 * the current vault in the native core. JNI Base64 Strings cannot be reliably wiped; byte buffers
 * are wiped below.
 */
class BiometricVault(
    private val activity: FragmentActivity,
    private val exportKey: suspend () -> ByteArray,
    private val onSuccess: () -> Unit,
    private val onError: (String) -> Unit,
    private val onDeclined: () -> Unit,
    private val isSessionCurrent: () -> Boolean,
) {
    private val store = AtomicFile(File(activity.noBackupFilesDir, "biometric-key-v1.json"))
    private val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    private var generation = 0L
    private var prompt: BiometricPrompt? = null
    private var job: Job? = null
    private var pendingAlias: String? = null
    var isAuthenticating: Boolean = false
        private set

    fun available(): Boolean =
        BiometricManager.from(activity)
            .canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG) ==
            BiometricManager.BIOMETRIC_SUCCESS

    fun enabled(): Boolean =
        try {
            val envelope = readEnvelope()
            keyStore.containsAlias(envelope.alias)
        } catch (_: Exception) {
            false
        }

    /**
     * True when the stored fingerprint key was enrolled by a Red Moon version that still used a
     * master password. Unlocking with it must be followed by a move to a recovery key.
     */
    fun legacyEnrollment(): Boolean =
        try {
            readEnvelope().version < BiometricEnvelope.VERSION
        } catch (_: Exception) {
            false
        }

    fun enroll() {
        cancel()
        if (!available()) {
            onError(UNAVAILABLE)
            return
        }
        try {
            val alias = BiometricEnvelope.ALIAS_PREFIX + UUID.randomUUID()
            pendingAlias = alias
            val generator =
                KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
            val spec =
                KeyGenParameterSpec.Builder(
                        alias,
                        KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
                    )
                    .setKeySize(256)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setUserAuthenticationRequired(true)
                    // A newly added fingerprint cannot open the vault; the recovery key re-enables.
                    .setInvalidatedByBiometricEnrollment(true)
            if (Build.VERSION.SDK_INT >= 30)
                spec.setUserAuthenticationParameters(0, KeyProperties.AUTH_BIOMETRIC_STRONG)
            else spec.setUserAuthenticationValidityDurationSeconds(-1)
            generator.init(spec.build())
            val key = generator.generateKey()
            val cipher =
                Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key) }
            authenticate(cipher, alias = alias, use = null)
        } catch (_: Exception) {
            cleanupPending()
            fail()
        }
    }

    /** Releases the vault key with a fingerprint and hands it to [use] (unlock or confirmation). */
    fun withKey(title: String, use: suspend (ByteArray) -> Unit) {
        cancel()
        if (!available()) {
            onError(UNAVAILABLE)
            return
        }
        try {
            val envelope = readEnvelope()
            val key = keyStore.getKey(envelope.alias, null) as SecretKey
            val cipher =
                Cipher.getInstance("AES/GCM/NoPadding").apply {
                    init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, envelope.iv))
                }
            authenticate(
                cipher,
                alias = envelope.alias,
                wrapped = envelope.ciphertext,
                title = title,
                use = use,
            )
        } catch (_: KeyPermanentlyInvalidatedException) {
            // Fingerprints on the phone changed. The old key can never be used again.
            forget()
            onError(
                "The fingerprints on this phone changed, so fingerprint unlock was turned off. Unlock with your recovery key to turn it back on."
            )
        } catch (_: Exception) {
            fail()
        }
    }

    /**
     * Removes the stored fingerprint key, for example after the vault key changed. Silent: the
     * caller refreshes its own state.
     */
    fun disable() {
        cancel()
        runCatching { forget() }
    }

    private fun forget() {
        store.delete()
        // Includes orphaned keys left by interrupted enrollment, only in our namespace.
        val aliases =
            keyStore.aliases().toList().filter { it.startsWith(BiometricEnvelope.ALIAS_PREFIX) }
        aliases.forEach { runCatching { keyStore.deleteEntry(it) } }
    }

    fun cancel() {
        generation++
        isAuthenticating = false
        prompt?.cancelAuthentication()
        prompt = null
        job?.cancel()
        job = null
        cleanupPending()
    }

    /** [use] is null while enrolling: the cipher then wraps the exported vault key. */
    private fun authenticate(
        cipher: Cipher,
        alias: String,
        wrapped: ByteArray? = null,
        title: String = "Turn on fingerprint unlock",
        use: (suspend (ByteArray) -> Unit)?,
    ) {
        val enrolling = use == null
        val token = generation
        isAuthenticating = true
        var terminal = false
        val callback =
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    if (token != generation || terminal) return
                    terminal = true
                    isAuthenticating = false
                    cleanupPending()
                    when (errorCode) {
                        // The user chose the recovery key, or dismissed the prompt.
                        BiometricPrompt.ERROR_NEGATIVE_BUTTON,
                        BiometricPrompt.ERROR_USER_CANCELED -> onDeclined()
                        // The system cancelled it (app backgrounded, sensor busy): not a choice.
                        BiometricPrompt.ERROR_CANCELED -> {}
                        else -> fail()
                    }
                }

                override fun onAuthenticationFailed() {
                    // The prompt remains open for another scan. No vault operation has run.
                }

                override fun onAuthenticationSucceeded(
                    result: BiometricPrompt.AuthenticationResult
                ) {
                    if (token != generation || terminal) return
                    terminal = true
                    isAuthenticating = false
                    if (!current(token)) {
                        cleanupPending()
                        return
                    }
                    val authenticated =
                        result.cryptoObject?.cipher
                            ?: run {
                                cleanupPending()
                                fail()
                                return
                            }
                    if (authenticated !== cipher) {
                        cleanupPending()
                        fail()
                        return
                    }
                    job =
                        activity.lifecycleScope.launch {
                            var material: ByteArray? = null
                            try {
                                if (!current(token)) return@launch
                                // An auth-per-use key accepts no operation, associated data
                                // included, until the fingerprint has authenticated the cipher.
                                authenticated.updateAAD(BiometricEnvelope.AAD)
                                material =
                                    if (enrolling) exportKey()
                                    else authenticated.doFinal(requireNotNull(wrapped))
                                require(material.size == 32)
                                if (!current(token)) return@launch
                                if (enrolling) {
                                    val encrypted = authenticated.doFinal(material)
                                    val previous =
                                        try {
                                            readEnvelope().alias
                                        } catch (_: Exception) {
                                            null
                                        }
                                    writeEnvelope(
                                        BiometricEnvelope(alias, authenticated.iv, encrypted)
                                    )
                                    pendingAlias = null
                                    if (previous != null && previous != alias)
                                        runCatching { keyStore.deleteEntry(previous) }
                                } else {
                                    requireNotNull(use)(material)
                                }
                                if (current(token)) onSuccess()
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                if (current(token)) {
                                    if (!enrolling && e.message?.contains(STALE) == true) {
                                        // The vault key changed (new recovery key or restore).
                                        runCatching { forget() }
                                        onError(NO_LONGER_MATCHES)
                                    } else
                                        onError(
                                            if (enrolling) ENROLL_FAILED
                                            else e.message ?: GENERIC
                                        )
                                }
                            } finally {
                                material?.fill(0)
                                if (token == generation) cleanupPending()
                            }
                        }
                }
            }
        prompt = BiometricPrompt(activity, ContextCompat.getMainExecutor(activity), callback)
        val info =
            BiometricPrompt.PromptInfo.Builder()
                .setTitle(title)
                .setSubtitle("Touch the fingerprint sensor")
                .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG)
                .setNegativeButtonText(if (enrolling) "Not now" else "Use recovery key")
                .build()
        prompt!!.authenticate(info, BiometricPrompt.CryptoObject(cipher))
    }

    private fun current(token: Long): Boolean =
        token == generation &&
            isSessionCurrent() &&
            activity.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)

    private fun cleanupPending() {
        pendingAlias?.let { runCatching { keyStore.deleteEntry(it) } }
        pendingAlias = null
    }

    private fun fail() {
        isAuthenticating = false
        onError(GENERIC)
    }

    private fun readEnvelope(): BiometricEnvelope =
        store.openRead().use {
            // Bound reads even if a corrupted file is unexpectedly large.
            val bytes = ByteArray(2049)
            var count = 0
            while (count < bytes.size) {
                val read = it.read(bytes, count, bytes.size - count)
                if (read < 0) break
                count += read
            }
            BiometricEnvelope.decode(bytes.copyOf(count))
        }

    private fun writeEnvelope(value: BiometricEnvelope) {
        val bytes = value.encode()
        val output = store.startWrite()
        try {
            Os.fchmod(output.fd, 0x180) // 0600, including AtomicFile's temporary inode.
            output.write(bytes)
            store.finishWrite(output)
        } catch (e: Exception) {
            store.failWrite(output)
            throw e
        }
    }

    companion object {
        const val GENERIC = "Fingerprint didn't work. Try again, or use your recovery key."
        const val ENROLL_FAILED = "Couldn't turn on fingerprint unlock. Try again."
        const val NO_LONGER_MATCHES =
            "Fingerprint unlock no longer matches this vault and was turned off. Unlock with your recovery key to turn it back on."
        /** Native error marker for a fingerprint key that does not open the current vault. */
        const val STALE = "stale fingerprint key"
        const val UNAVAILABLE =
            "No fingerprint is set up on this phone. Add one in Android Settings › Security, then try again."
    }
}
