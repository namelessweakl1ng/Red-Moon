package com.redmoon.vault.ui

import android.util.Base64
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.redmoon.vault.VaultModel
import org.json.JSONObject

@Composable
internal fun BackupControls(
    backup: () -> Unit,
    restore: () -> Unit,
    enabled: Boolean,
    status: String,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            "Backups are encrypted files. Choose Google Drive in the system file picker, or save a local copy. The selected provider controls where the file is stored; this is not automatic sync.",
            style = MaterialTheme.typography.bodySmall,
        )
        Primary("Back up to Google Drive", enabled, backup)
        OutlinedButton(onClick = backup, enabled = enabled, modifier = Modifier.fillMaxWidth()) {
            Text("Save local encrypted backup")
        }
        OutlinedButton(onClick = restore, enabled = enabled, modifier = Modifier.fillMaxWidth()) {
            Text("Restore encrypted backup")
        }
        if (status.isNotBlank()) Text(status, style = MaterialTheme.typography.bodySmall)
        Text(
            "Automatic cloud backup is not implemented in this version.",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
internal fun RestoreScreen(
    v: VaultModel,
    biometricEnabled: Boolean,
    restoreWithFingerprint: (String) -> Unit,
) {
    var current by remember { mutableStateOf("") }
    var secret by remember { mutableStateOf("") }
    var confirmed by remember { mutableStateOf(false) }
    val report = v.restoreReport
    // Replacing a locked existing vault needs its fingerprint or its own recovery key.
    val needsApproval = v.exists && !v.unlocked
    Column(
        Modifier.safeDrawingPadding()
            .imePadding()
            .verticalScroll(rememberScrollState())
            .padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Brand()
        Spacer(Modifier.height(12.dp))
        Heading(
            "Restore your vault.",
            "Validate an encrypted backup before replacing your current vault.",
        )
        if (v.error.isNotBlank()) Text(v.error, color = MaterialTheme.colorScheme.error)
        if (report.isNotBlank()) {
            Text(report)
            Primary("Continue") {
                v.restoreReport = ""
                if (v.restoreLegacy) v.startRecoveryKey(migrating = true)
                else v.screen = "SetupFingerprint"
            }
            return@Column
        }
        Field("Backup's recovery key", secret, true) { secret = it }
        Text(
            "Backups made before this update open with the master password used then.",
            style = MaterialTheme.typography.bodySmall,
        )
        Row {
            Checkbox(confirmed, { confirmed = it })
            Text(
                "Replace the current vault after the backup is validated. An encrypted safety copy is preserved.",
                modifier = Modifier.padding(top = 8.dp),
            )
        }
        val ready = !v.busy && confirmed && secret.isNotBlank() && v.pendingRestore != null
        if (needsApproval && biometricEnabled)
            Primary("Confirm with fingerprint and restore", ready) {
                restoreWithFingerprint(secret.trim())
            }
        if (needsApproval)
            Field("Or: current vault's recovery key", current, true) { current = it }
        val byKey = !needsApproval || current.isNotBlank()
        val restoreButton: @Composable () -> Unit = {
            Text(if (needsApproval) "Restore with recovery key" else "Validate and restore")
        }
        val restoreAction = {
            val bytes = v.pendingRestore
            if (bytes != null)
                v.run(
                    request("restore")
                        .put("data", Base64.encodeToString(bytes, Base64.NO_WRAP))
                        .put("recovery_key", secret.trim())
                        .put("current", if (needsApproval) current.trim() else JSONObject.NULL)
                ) { response ->
                    current = ""
                    secret = ""
                    v.finishRestore(response)
                }
        }
        if (needsApproval && biometricEnabled)
            OutlinedButton(
                onClick = restoreAction,
                enabled = ready && byKey,
                modifier = Modifier.fillMaxWidth(),
                content = { restoreButton() },
            )
        else
            Button(
                onClick = restoreAction,
                enabled = ready && byKey,
                modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
                content = { restoreButton() },
            )
        TextButton(
            onClick = {
                v.pendingRestore = null
                current = ""
                secret = ""
                v.screen = "Vault"
            },
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text("Cancel")
        }
        if (v.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
    }
}

@Composable
internal fun BackupRecoveryScreen(
    backup: () -> Unit,
    restore: () -> Unit,
    enabled: Boolean,
    status: String,
) {
    Column(
        Modifier.verticalScroll(rememberScrollState()).padding(bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Heading(
            "Backup & Recovery",
            "Your phone can be replaced. Your secrets should be recoverable.",
        )
        BackupControls(backup, restore, enabled, status)
        OutlinedCard(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Recover on a new phone", style = MaterialTheme.typography.titleMedium)
                Text(
                    "Install Red Moon, choose Restore encrypted backup, select your .rm backup and enter that backup's recovery key. Your old phone and its fingerprint key are not required. Then turn on fingerprint unlock on the new phone."
                )
                Text(
                    "A backup keeps opening with the recovery key it was made with, even after you create a new one. A lost recovery key cannot be reset. Keep a separately verified copy before replacing or uninstalling the app."
                )
                Text(
                    "Google Drive saves require its document provider and connectivity. Local providers work offline. A provider write or read-back is not proof of cloud synchronization.",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
    }
}
