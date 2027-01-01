package com.teledisco.explorer.ui

import android.content.Context
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.CancellationSignal
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Fingerprint
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.teledisco.explorer.AppViewModel

fun canUseDeviceBiometric(ctx: Context): Boolean = runCatching {
    val bm = ctx.getSystemService(BiometricManager::class.java) ?: return@runCatching false
    @Suppress("DEPRECATION")
    bm.canAuthenticate() == BiometricManager.BIOMETRIC_SUCCESS
}.getOrDefault(false)

fun launchBiometricPrompt(
    ctx: Context,
    title: String = "Desbloquear TeleDrive",
    subtitle: String = "Use sua biometria para acessar seus arquivos",
    onSuccess: () -> Unit,
    onError: (String) -> Unit = {},
) {
    runCatching {
        val cancel = CancellationSignal()
        val prompt = BiometricPrompt.Builder(ctx)
            .setTitle(title)
            .setSubtitle(subtitle)
            .setNegativeButton("Usar PIN", ctx.mainExecutor) { _, _ -> }
            .build()
        prompt.authenticate(
            cancel,
            ctx.mainExecutor,
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult?) {
                    onSuccess()
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence?) {
                    if (errorCode != BiometricPrompt.BIOMETRIC_ERROR_CANCELED &&
                        errorCode != BiometricPrompt.BIOMETRIC_ERROR_USER_CANCELED
                    ) {
                        onError(errString?.toString().orEmpty())
                    }
                }
            },
        )
    }.onFailure {
        onError(it.message ?: "Biometria indisponível")
    }
}

@Composable
fun AppLockScreen(vm: AppViewModel) {
    val ctx = LocalContext.current
    val prefs by vm.userPrefs.collectAsStateWithLifecycle()
    var pin by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    val bioReady = remember { prefs.biometricEnabled && canUseDeviceBiometric(ctx) }

    LaunchedEffect(bioReady) {
        if (bioReady) {
            launchBiometricPrompt(
                ctx = ctx,
                onSuccess = { vm.unlockByBiometric() },
            )
        }
    }

    Surface(
        modifier = Modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background,
    ) {
        Column(
            modifier = Modifier.fillMaxSize().padding(28.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Icon(
                Icons.Filled.Lock,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(56.dp),
            )
            Spacer(Modifier.height(16.dp))
            Text(
                "TeleDrive protegido",
                style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.SemiBold),
            )
            Spacer(Modifier.height(6.dp))
            Text(
                if (prefs.pinHash != null) "Digite seu PIN para continuar" else "Confirme sua identidade para continuar",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (prefs.pinHash != null) {
                Spacer(Modifier.height(20.dp))
                OutlinedTextField(
                    value = pin,
                    onValueChange = { if (it.length <= 12) { pin = it.filter(Char::isDigit); error = null } },
                    label = { Text("PIN") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                    modifier = Modifier.fillMaxWidth(),
                )
                error?.let {
                    Spacer(Modifier.height(8.dp))
                    Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }
                Spacer(Modifier.height(16.dp))
                Button(
                    onClick = {
                        if (!vm.unlockWithPin(pin)) {
                            error = "PIN incorreto."
                            pin = ""
                        }
                    },
                    enabled = pin.isNotEmpty(),
                    shape = RoundedCornerShape(TdRadius.pill),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("Desbloquear")
                }
            }
            if (bioReady) {
                Spacer(Modifier.height(12.dp))
                OutlinedButton(
                    onClick = {
                        launchBiometricPrompt(
                            ctx = ctx,
                            onSuccess = { vm.unlockByBiometric() },
                            onError = { if (it.isNotBlank()) error = it },
                        )
                    },
                    shape = RoundedCornerShape(TdRadius.pill),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Filled.Fingerprint, null, modifier = Modifier.size(20.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Usar biometria")
                    }
                }
            }
        }
    }
}
