package com.redmoon.vault.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.redmoon.vault.VaultModel
import org.json.JSONObject

@Composable
internal fun SettingsScreen(
    v: VaultModel,
    enrollBiometrics: () -> Unit,
    deleteWithFingerprint: () -> Unit,
    biometricEnabled: Boolean,
) {
    var deleteKey by remember { mutableStateOf("") }
    var deleting by remember { mutableStateOf(false) }
    val settings = v.snapshot.optJSONObject("settings") ?: JSONObject()
    fun setting(key: String, value: Any) {
        v.run(
            request("settings").put("settings", JSONObject(settings.toString()).put(key, value))
        ) {
            v.load()
        }
    }
    LazyColumn(
        verticalArrangement = Arrangement.spacedBy(12.dp),
        contentPadding = PaddingValues(bottom = 28.dp),
    ) {
        item { Heading("Make it yours.", "Your vault. Your preferences.") }
        item {
            Section("Appearance")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("system", "light", "dark").forEach { theme ->
                    FilterChip(
                        settings.optString("theme", "system") == theme,
                        { setting("theme", theme) },
                        { Text(theme.replaceFirstChar { it.uppercase() }) },
                        enabled = !v.busy,
                    )
                }
            }
        }
        item {
            Section("Auto-lock")
            Text(
                "Locks when the app leaves the foreground, and after inactivity.",
                style = MaterialTheme.typography.bodySmall,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(60, 300, 600).forEach { seconds ->
                    FilterChip(
                        settings.optInt("auto_lock_seconds", 300) == seconds,
                        { setting("auto_lock_seconds", seconds) },
                        { Text("${seconds / 60} min") },
                        enabled = !v.busy,
                    )
                }
            }
        }
        item {
            Section("Fingerprint unlock")
            Text(
                if (biometricEnabled) "On. Red Moon opens with your fingerprint."
                else "Off. Red Moon asks for your recovery key each time.",
                style = MaterialTheme.typography.bodySmall,
            )
            OutlinedButton(onClick = enrollBiometrics, enabled = !v.busy) {
                Text(if (biometricEnabled) "Set up fingerprint again" else "Turn on fingerprint unlock")
            }
        }
        item {
            Section("Encrypted backups")
            Text(
                "Keep a recoverable encrypted copy separate from your phone.",
                style = MaterialTheme.typography.bodySmall,
            )
            OutlinedButton(
                onClick = { v.screen = "BackupRecovery" },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("Backup & Recovery")
            }
        }
        item {
            Section("Recovery key")
            Text(
                "Your recovery key opens the vault and its backups if your fingerprint can't. Lost it? Create a new one while you can still unlock. Backups made earlier keep opening with the key they were made with.",
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(bottom = 8.dp),
            )
            OutlinedButton(
                onClick = { v.startRecoveryKey(migrating = false) },
                enabled = !v.busy,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("Create a new recovery key")
            }
        }
        item {
            Section("About your privacy")
            Text(
                "Red Moon 2.2.0 · Fingerprint + recovery key · Argon2id + XChaCha20-Poly1305",
                style = MaterialTheme.typography.labelMedium,
            )
            Text(
                "Your vault is encrypted on this device. Screenshots and Android app backups are disabled. Malware or a compromised device can still expose secrets. Red Moon has not been independently audited.",
                style = MaterialTheme.typography.bodySmall,
            )
            TextButton(onClick = { deleting = true }, enabled = !v.busy) {
                Text("Delete vault", color = MaterialTheme.colorScheme.error)
            }
        }
    }
    if (deleting)
        AlertDialog(
            onDismissRequest = {
                deleting = false
                deleteKey = ""
            },
            title = { Text("Permanently delete vault?") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(
                        "Deletes the active vault only. Encrypted backups and recovery safety copies are retained and must be removed separately. Export a backup first if you want to keep these records."
                    )
                    if (biometricEnabled)
                        OutlinedButton(
                            onClick = {
                                deleting = false
                                deleteWithFingerprint()
                            },
                            enabled = !v.busy,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("Confirm with fingerprint", color = MaterialTheme.colorScheme.error)
                        }
                    Field(
                        if (biometricEnabled) "Or: recovery key" else "Recovery key",
                        deleteKey,
                        true,
                    ) {
                        deleteKey = it
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        v.run(request("delete_vault").put("recovery_key", deleteKey.trim())) {
                            deleteKey = ""
                            deleting = false
                            v.lock()
                        }
                    },
                    enabled = !v.busy && deleteKey.isNotBlank(),
                ) {
                    Text("Delete vault", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        deleting = false
                        deleteKey = ""
                    }
                ) {
                    Text("Cancel")
                }
            },
        )
}
