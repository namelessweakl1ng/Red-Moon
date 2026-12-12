package com.redmoon.vault.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.*
import androidx.compose.ui.unit.dp
import com.redmoon.vault.VaultModel

@Composable
internal fun Field(
    label: String,
    value: String,
    secret: Boolean = false,
    multiline: Boolean = false,
    type: String = "text",
    change: (String) -> Unit,
) {
    OutlinedTextField(
        value = value,
        onValueChange = change,
        label = { Text(label) },
        modifier = Modifier.fillMaxWidth(),
        singleLine = !multiline,
        minLines = if (multiline) 3 else 1,
        visualTransformation =
            if (secret) PasswordVisualTransformation() else VisualTransformation.None,
        keyboardOptions =
            KeyboardOptions(
                autoCorrectEnabled = false,
                keyboardType =
                    when {
                        secret || multiline -> KeyboardType.Password
                        type == "number" -> KeyboardType.Number
                        type == "url" -> KeyboardType.Uri
                        else -> KeyboardType.Text
                    },
            ),
        shape = MaterialTheme.shapes.medium,
    )
}

@Composable
internal fun Primary(label: String, enabled: Boolean = true, click: () -> Unit) {
    Button(
        onClick = click,
        enabled = enabled,
        modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
    ) {
        Text(label)
    }
}

@Composable
internal fun AuthScreen(
    v: VaultModel,
    restore: () -> Unit,
    biometricUnlock: () -> Unit,
    biometricEnabled: Boolean,
    biometricAvailable: Boolean,
) {
    var secret by remember { mutableStateOf("") }
    val typing = v.exists && (v.recoveryEntry || !biometricEnabled)
    LaunchedEffect(v.uiEpoch, v.exists) {
        if (v.exists && biometricEnabled && !v.recoveryEntry) biometricUnlock()
    }
    Column(
        Modifier.safeDrawingPadding()
            .imePadding()
            .verticalScroll(rememberScrollState())
            .fillMaxWidth()
            .padding(horizontal = 28.dp, vertical = 24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Brand()
        Spacer(Modifier.height(24.dp))
        when {
            !v.exists -> {
                Heading(
                    "Create your vault",
                    "No master password. Red Moon opens with your fingerprint.",
                )
                if (v.error.isNotBlank()) Text(v.error, color = MaterialTheme.colorScheme.error)
                if (!biometricAvailable)
                    Text(
                        "Add a fingerprint in Android Settings › Security first, then come back.",
                        color = MaterialTheme.colorScheme.error,
                    )
                Text(
                    "You'll get a recovery key to write down. It opens your vault and its backups if your fingerprint stops working or you change phones.",
                    style = MaterialTheme.typography.bodySmall,
                )
                Primary("Create vault", !v.busy && biometricAvailable) { v.startCreate() }
            }
            typing -> {
                Heading(
                    "Unlock your vault",
                    if (biometricEnabled) "Enter your recovery key."
                    else "Fingerprint unlock is off. Enter your recovery key to continue.",
                )
                if (v.error.isNotBlank()) Text(v.error, color = MaterialTheme.colorScheme.error)
                Field("Recovery key", secret, true) { secret = it }
                Text(
                    "Updating from an older Red Moon? Enter your old master password here once; you'll then get a recovery key that replaces it.",
                    style = MaterialTheme.typography.bodySmall,
                )
                Primary("Unlock vault", !v.busy && secret.isNotBlank()) {
                    v.unlockWithRecoveryKey(secret.trim(), biometricEnabled) { secret = "" }
                }
                if (biometricEnabled)
                    OutlinedButton(
                        onClick = {
                            secret = ""
                            v.recoveryEntry = false
                            biometricUnlock()
                        },
                        enabled = !v.busy,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("Use fingerprint")
                    }
            }
            else -> {
                Heading("Unlock your vault", "Touch the fingerprint sensor to continue.")
                if (v.error.isNotBlank()) Text(v.error, color = MaterialTheme.colorScheme.error)
                Primary("Unlock with fingerprint", !v.busy, biometricUnlock)
                TextButton(
                    onClick = { v.recoveryEntry = true },
                    enabled = !v.busy,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("Use recovery key")
                }
            }
        }
        TextButton(onClick = restore, enabled = !v.busy, modifier = Modifier.fillMaxWidth()) {
            Text("Restore encrypted backup")
        }
        Spacer(Modifier.height(8.dp))
        Text(
            "Encrypted on this device. No account required.",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (v.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
    }
}

/** Shows a recovery key once. It is committed only after the user confirms they saved it. */
@Composable
internal fun RecoveryKeyScreen(v: VaultModel) {
    var saved by remember { mutableStateOf(false) }
    val (title, subtitle) =
        when (v.recoveryMode) {
            "migrate" ->
                "Master password retired" to
                    "Red Moon now unlocks with your fingerprint. After you continue, your old master password stops opening this vault and this recovery key replaces it."
            "rotate" ->
                "Your new recovery key" to
                    "After you continue, your old recovery key stops opening this vault. Backups made earlier still open with the key they were made with."
            else ->
                "Save your recovery key" to
                    "If your fingerprint stops working, the phone's fingerprints change, or you move to a new phone, this key is the only way to open your vault and its backups."
        }
    Column(
        Modifier.safeDrawingPadding()
            .verticalScroll(rememberScrollState())
            .fillMaxWidth()
            .padding(horizontal = 28.dp, vertical = 24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Brand()
        Spacer(Modifier.height(12.dp))
        Heading(title, subtitle)
        if (v.error.isNotBlank()) Text(v.error, color = MaterialTheme.colorScheme.error)
        OutlinedCard(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                v.recoveryKey.split('-').chunked(4).forEach { row ->
                    Text(
                        row.joinToString("  "),
                        fontFamily = FontFamily.Monospace,
                        style = MaterialTheme.typography.titleLarge,
                    )
                }
            }
        }
        Text(
            "Write it on paper and keep it somewhere safe. Red Moon never stores it and can't show it again. Anyone with this key and a backup can open your vault.",
            style = MaterialTheme.typography.bodySmall,
        )
        Row {
            Checkbox(saved, { saved = it })
            Text(
                "I've written down my recovery key",
                modifier = Modifier.padding(top = 12.dp),
            )
        }
        Primary("Continue", !v.busy && saved) { v.confirmRecoveryKey() }
        TextButton(
            onClick = { v.leaveRecoveryKey() },
            enabled = !v.busy,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(if (v.recoveryMode == "create") "Cancel" else "Not now")
        }
        if (v.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
    }
}

@Composable
internal fun FingerprintSetupScreen(
    v: VaultModel,
    enroll: () -> Unit,
    biometricAvailable: Boolean,
) {
    LaunchedEffect(Unit) { if (biometricAvailable) enroll() }
    Column(
        Modifier.safeDrawingPadding()
            .verticalScroll(rememberScrollState())
            .fillMaxWidth()
            .padding(horizontal = 28.dp, vertical = 24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Brand()
        Spacer(Modifier.height(12.dp))
        Heading(
            "Turn on fingerprint unlock",
            "Your fingerprint opens Red Moon from now on. Your recovery key stays as the backup way in.",
        )
        if (v.error.isNotBlank()) Text(v.error, color = MaterialTheme.colorScheme.error)
        if (!biometricAvailable)
            Text(
                "No fingerprint is set up on this phone. Add one in Android Settings › Security, then try again.",
                color = MaterialTheme.colorScheme.error,
            )
        Primary("Turn on fingerprint unlock", !v.busy, enroll)
        TextButton(
            onClick = {
                v.screen = "Vault"
                v.load()
            },
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text("Later")
        }
        Text(
            "Until you turn it on, Red Moon asks for your recovery key each time.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
