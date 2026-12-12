package com.redmoon.vault

import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.os.PersistableBundle
import android.os.SystemClock
import androidx.compose.runtime.*
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import java.io.File
import kotlinx.coroutines.*
import org.json.JSONObject

private const val NO_WRAP = android.util.Base64.NO_WRAP

class VaultModel(application: Application) : AndroidViewModel(application) {
    private val worker = NativeVault.dispatcher
    private var navigationEpoch = 0L
    private var epoch = 0L
    var uiEpoch by mutableLongStateOf(0L)
        private set

    var ready by mutableStateOf(false)
        private set

    var unlocked by mutableStateOf(false)
        private set

    var exists by mutableStateOf(false)
        private set

    var snapshot by mutableStateOf(JSONObject())
        private set

    var error by mutableStateOf("")
        private set

    var busy by mutableStateOf(false)
        private set

    private var screenState by mutableStateOf("Vault")
    var screen: String
        get() = screenState
        set(value) {
            navigationEpoch++
            screenState = value
        }

    private var selectedState by mutableStateOf<JSONObject?>(null)
    var selected: JSONObject?
        get() = selectedState
        set(value) {
            navigationEpoch++
            selectedState = value
        }

    var password by mutableStateOf("")
    var notes by mutableStateOf("")
    var restoreReport by mutableStateOf("")
    /** True when the restored backup used a master password and must move to a recovery key. */
    var restoreLegacy = false
    var pendingBackup: ByteArray? = null
    var pendingRestore: ByteArray? = null
    var onCredentialsChanged: () -> Unit = {}

    /** A recovery key being shown once, before it is committed. Never persisted by the app. */
    var recoveryKey by mutableStateOf("")
        private set

    /** "create", "rotate" or "migrate" (moving a master-password vault to a recovery key). */
    var recoveryMode by mutableStateOf("")
        private set

    /** The user chose to type the recovery key instead of using a fingerprint. */
    var recoveryEntry by mutableStateOf(false)

    fun reportError(message: String) {
        error = message
    }

    /** Shows a new vault's recovery key. Nothing is written until [confirmRecoveryKey]. */
    fun startCreate() =
        run(JSONObject().put("action", "create")) { showRecoveryKey(it, "create") }

    /** Shows a replacement recovery key for the unlocked vault. */
    fun startRecoveryKey(migrating: Boolean) =
        run(JSONObject().put("action", "recovery_key_new")) {
            showRecoveryKey(it, if (migrating) "migrate" else "rotate")
        }

    private fun showRecoveryKey(response: JSONObject, mode: String) {
        recoveryKey = response.getJSONObject("ok").getString("recovery_key")
        recoveryMode = mode
        screen = "RecoveryKey"
    }

    fun confirmRecoveryKey() =
        run(
            JSONObject()
                .put(
                    "action",
                    if (recoveryMode == "create") "create_confirm" else "recovery_key_confirm",
                )
        ) {
            recoveryKey = ""
            recoveryMode = ""
            screen = "SetupFingerprint"
        }

    fun leaveRecoveryKey() {
        val creating = recoveryMode == "create"
        recoveryKey = ""
        recoveryMode = ""
        if (creating) lock() else screen = "Vault"
    }

    /**
     * Opens the vault with a recovery key, or once with an old master password. A master password
     * immediately leads to a new recovery key, which replaces it once the user confirms.
     */
    fun unlockWithRecoveryKey(secret: String, fingerprintEnabled: Boolean, done: () -> Unit) {
        if (busy) return
        val generation = epoch
        busy = true
        error = ""
        viewModelScope.launch {
            try {
                val result =
                    withContext(worker) {
                        native(JSONObject().put("action", "unlock").put("recovery_key", secret))
                    }
                done()
                val legacy = result.getJSONObject("ok").optBoolean("legacy")
                val replacement =
                    if (legacy)
                        withContext(worker) {
                            native(JSONObject().put("action", "recovery_key_new"))
                        }
                    else null
                if (epoch != generation) return@launch
                refresh()
                recoveryEntry = false
                when {
                    replacement != null -> showRecoveryKey(replacement, "migrate")
                    !fingerprintEnabled -> screen = "SetupFingerprint"
                    else -> screen = "Vault"
                }
            } catch (e: Exception) {
                if (epoch == generation) error = e.message ?: "Unlock failed"
            } finally {
                busy = false
            }
        }
    }

    suspend fun exportBiometricKey(expectedEpoch: Long): ByteArray {
        check(uiEpoch == expectedEpoch && unlocked) { "Session changed. Unlock again." }
        val response = withContext(worker) { native(JSONObject().put("action", "biometric_key")) }
        val key = decode(response.getJSONObject("ok").getString("key"))
        if (uiEpoch != expectedEpoch) {
            key.fill(0)
            throw IllegalStateException("Session changed")
        }
        return key
    }

    suspend fun unlockBiometricKey(key: ByteArray, expectedEpoch: Long) {
        check(uiEpoch == expectedEpoch) { "Session changed" }
        try {
            withContext(worker) {
                native(JSONObject().put("action", "biometric_unlock").put("key", encode(key)))
            }
            check(uiEpoch == expectedEpoch) { "Session changed" }
        } finally {
            if (uiEpoch != expectedEpoch) NativeVault.enqueueLock()
        }
    }

    /** Deletes the active vault after a fingerprint released its key. */
    suspend fun deleteVaultWithKey(key: ByteArray, expectedEpoch: Long) {
        check(uiEpoch == expectedEpoch && unlocked) { "Session changed" }
        withContext(worker) {
            native(JSONObject().put("action", "delete_vault").put("key", encode(key)))
        }
        onCredentialsChanged()
        lock()
    }

    /** Restores [pendingRestore], approving replacement of the current vault by fingerprint. */
    suspend fun restoreWithKey(backupSecret: String, key: ByteArray, expectedEpoch: Long) {
        check(uiEpoch == expectedEpoch) { "Session changed" }
        val bytes = pendingRestore ?: throw IllegalStateException("No backup selected")
        val response =
            withContext(worker) {
                native(
                    JSONObject()
                        .put("action", "restore")
                        .put("data", android.util.Base64.encodeToString(bytes, NO_WRAP))
                        .put("recovery_key", backupSecret)
                        .put("current_key", encode(key))
                )
            }
        check(uiEpoch == expectedEpoch) { "Session changed" }
        finishRestore(response)
        refresh()
        onCredentialsChanged()
    }

    fun finishRestore(response: JSONObject) {
        val ok = response.getJSONObject("ok")
        pendingRestore = null
        restoreLegacy = ok.optBoolean("legacy")
        restoreReport =
            "Restore complete. ${ok.optInt("record_count")} items restored."
    }

    private fun encode(key: ByteArray) = android.util.Base64.encodeToString(key, NO_WRAP)

    private fun decode(text: String) = android.util.Base64.decode(text, NO_WRAP)

    private val clipboard = application.getSystemService(ClipboardManager::class.java)
    private var clipboardToken = 0L
    private var copiedPassword: String? = null

    private fun native(r: JSONObject): JSONObject {
        val response =
            JSONObject(NativeVault.request(r.toString(), SystemClock.elapsedRealtime() / 1000))
        if (response.has("error")) throw IllegalStateException(response.getString("error"))
        return response
    }

    init {
        viewModelScope.launch {
            try {
                withContext(worker) {
                    val r =
                        JSONObject(
                            NativeVault.initialize(
                                File(application.filesDir.canonicalPath, "vault.rm").absolutePath
                            )
                        )
                    check(!r.has("error")) { r.optString("error") }
                    native(JSONObject().put("action", "lock"))
                }
                refresh()
                ready = true
            } catch (_: LinkageError) {
                error =
                    "Native vault library unavailable. Build both Rust Android targets before installing."
            } catch (e: Exception) {
                error = e.message ?: "Vault unavailable"
            }
        }
        viewModelScope.launch {
            while (isActive) {
                delay(1000)
                if (ready && !busy)
                    try {
                        refresh()
                    } catch (_: Exception) {}
            }
        }
    }

    suspend fun refresh() {
        val generation = epoch
        val s =
            withContext(worker) { native(JSONObject().put("action", "status")).getJSONObject("ok") }
        if (generation != epoch) return
        exists = s.getBoolean("exists")
        if (!s.getBoolean("unlocked")) {
            if (unlocked) clearUi()
            unlocked = false
        } else unlocked = true
    }

    private fun clearUi() {
        epoch++
        uiEpoch++
        snapshot = JSONObject()
        selected = null
        password = ""
        notes = ""
        recoveryKey = ""
        recoveryMode = ""
        recoveryEntry = false
        screen = "Vault"
        try {
            clearOwnedClipboard()
        } catch (_: SecurityException) {
            copiedPassword = null
        }
    }

    fun lock() {
        NativeVault.enqueueLock()
        clearUi()
        unlocked = false
    }

    private var lastActivitySent = 0L

    fun activity() {
        val elapsed = SystemClock.elapsedRealtime()
        if (elapsed - lastActivitySent < 1500) return
        lastActivitySent = elapsed
        if (unlocked)
            viewModelScope.launch {
                try {
                    withContext(worker) { native(JSONObject().put("action", "activity")) }
                } catch (_: Exception) {
                    lock()
                }
            }
    }

    fun run(request: JSONObject, done: (JSONObject) -> Unit = {}) {
        if (busy) return
        val generation = epoch
        val navigation = navigationEpoch
        busy = true
        error = ""
        viewModelScope.launch {
            try {
                val result = withContext(worker) { native(request) }
                if (
                    request.optString("action") in
                        listOf("create_confirm", "recovery_key_confirm", "restore", "delete_vault")
                )
                    onCredentialsChanged()
                if (epoch == generation) {
                    if (navigation == navigationEpoch) done(result)
                    refresh()
                }
            } catch (e: Exception) {
                if (epoch == generation) error = e.message ?: "Operation failed"
            } finally {
                busy = false
            }
        }
    }

    suspend fun searchRecords(query: String): Set<String> {
        val generation = epoch
        val navigation = navigationEpoch
        val result =
            withContext(worker) {
                native(JSONObject().put("action", "search_records").put("query", query))
            }
        check(generation == epoch && navigation == navigationEpoch) { "Session changed" }
        val records = result.getJSONObject("ok").getJSONArray("records")
        return (0 until records.length()).map { records.getJSONObject(it).getString("id") }.toSet()
    }

    fun load() {
        val generation = epoch
        viewModelScope.launch {
            try {
                val result =
                    withContext(worker) { native(JSONObject().put("action", "list_records")) }
                if (epoch == generation) snapshot = result.getJSONObject("ok")
            } catch (e: Exception) {
                if (epoch == generation) error = e.message ?: "Cannot load vault"
            }
        }
    }

    fun select(entry: JSONObject) {
        if (busy) return
        selected = entry
        password = ""
        notes = ""
        run(JSONObject().put("action", "record_detail").put("id", entry.getString("id"))) {
            notes = it.getJSONObject("ok").optJSONObject("record")?.optString("notes") ?: ""
        }
    }

    fun copy(entry: JSONObject, secret: Boolean) =
        run(
            JSONObject()
                .put("action", if (secret) "copy_password" else "copy_username")
                .put("id", entry.getString("id"))
        ) {
            copyText(it.getJSONObject("ok").getString("text"), secret)
        }

    fun copyText(text: String, secret: Boolean) {
        clipboardToken++
        val token = clipboardToken
        val clip = ClipData.newPlainText("Red Moon", text)
        if (secret)
            clip.description.extras =
                PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
        clipboard.setPrimaryClip(clip)
        copiedPassword = if (secret) text else null
        if (secret)
            viewModelScope.launch {
                delay(20_000)
                if (token == clipboardToken) clearOwnedClipboard()
            }
    }

    private fun clearOwnedClipboard() {
        val owned = copiedPassword ?: return
        if (clipboard.primaryClip?.getItemAt(0)?.text?.toString() == owned) {
            if (android.os.Build.VERSION.SDK_INT >= 28) clipboard.clearPrimaryClip()
            else clipboard.setPrimaryClip(ClipData.newPlainText("", ""))
        }
        copiedPassword = null
    }
}
