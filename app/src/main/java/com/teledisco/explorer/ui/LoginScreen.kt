package com.teledisco.explorer.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.teledisco.explorer.AppViewModel
import com.teledisco.explorer.BuildConfig
import com.teledisco.explorer.tg.TdClient

@Composable
fun LoginScreen(vm: AppViewModel) {
    val auth by vm.auth.collectAsStateWithLifecycle()
    val busy by vm.authBusy.collectAsStateWithLifecycle()
    val error by vm.authError.collectAsStateWithLifecycle()

    var selectedCountry by remember { mutableStateOf(CountryDialCodes.brazil) }
    var showCountryPicker by remember { mutableStateOf(false) }
    var localPhone by rememberSaveable { mutableStateOf("") }
    var acceptedTerms by rememberSaveable { mutableStateOf(false) }
    var code by remember { mutableStateOf("") }
    var pass by remember { mutableStateOf("") }

    val cleanDigits = remember(localPhone) {
        localPhone.filter { it.isDigit() }.trimStart('0')
    }
    val fullPhone = "+${selectedCountry.dialCode}$cleanDigits"

    val stepLabel = when (auth) {
        is TdClient.Auth.NeedPhone -> "Etapa 1 de 3 · Seu número"
        is TdClient.Auth.NeedCode -> "Etapa 2 de 3 · Código do Telegram"
        is TdClient.Auth.NeedPassword -> "Etapa 3 de 3 · Verificação 2FA"
        else -> "Autenticação"
    }

    Column(
        Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding()
            .imePadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = TdSpace.xl, vertical = TdSpace.lg),
        verticalArrangement = Arrangement.Center,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier
                    .size(56.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Filled.Cloud, null, Modifier.size(30.dp), tint = MaterialTheme.colorScheme.primary)
            }
            Spacer(Modifier.width(TdSpace.md))
            Column {
                Text("TeleDrive", style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.SemiBold))
                TdStatusChip(label = stepLabel, color = MaterialTheme.colorScheme.primary)
            }
        }
        Spacer(Modifier.height(TdSpace.md))
        Text(
            "Use o número da sua conta do Telegram. Se você já usou o aplicativo anteriormente, suas pastas serão carregadas automaticamente.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(TdSpace.lg))

        Card(
            shape = RoundedCornerShape(TdRadius.lg),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(Modifier.padding(TdSpace.lg)) {
                if (BuildConfig.TG_API_ID == 0) {
                    Surface(
                        shape = RoundedCornerShape(TdRadius.md),
                        color = TdPalette.BadgeRed.copy(alpha = 0.16f),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            "Faltam tg.api_id e tg.api_hash no local.properties (veja o LEIAME).",
                            color = TdPalette.BadgeRed,
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.padding(TdSpace.md),
                        )
                    }
                    Spacer(Modifier.height(TdSpace.md))
                }

                when (val a = auth) {
                    is TdClient.Auth.NeedPhone -> {
                        Text(
                            "Informe seu país, DDD e número (como no WhatsApp):",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Spacer(Modifier.height(TdSpace.sm))

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(TdSpace.sm),
                        ) {
                            OutlinedButton(
                                onClick = { showCountryPicker = true },
                                shape = RoundedCornerShape(TdRadius.md),
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                                modifier = Modifier.height(56.dp),
                            ) {
                                Text(selectedCountry.flag, fontSize = 20.sp)
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    "+${selectedCountry.dialCode}",
                                    style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium),
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                                Icon(
                                    Icons.Filled.ArrowDropDown,
                                    contentDescription = "Selecionar país",
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }

                            OutlinedTextField(
                                value = localPhone,
                                onValueChange = { input ->
                                    val digits = input.filter { it.isDigit() }
                                    if (digits.length <= 15) localPhone = digits
                                },
                                label = { Text("DDD e número") },
                                placeholder = { Text("27 99999-9999") },
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
                                singleLine = true,
                                modifier = Modifier.weight(1f),
                            )
                        }

                        if (cleanDigits.isNotEmpty()) {
                            Spacer(Modifier.height(6.dp))
                            Text(
                                "${selectedCountry.flag} ${selectedCountry.name} · Envio para: $fullPhone",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }

                        Spacer(Modifier.height(TdSpace.lg))

                        // Termos claros sobre conta Telegram e privacidade absoluta
                        Surface(
                            shape = RoundedCornerShape(TdRadius.md),
                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(Modifier.padding(TdSpace.md)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(
                                        Icons.Filled.VerifiedUser,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(18.dp),
                                    )
                                    Spacer(Modifier.width(TdSpace.sm))
                                    Text(
                                        "Termos de uso e privacidade",
                                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                        color = MaterialTheme.colorScheme.onSurface,
                                    )
                                }
                                Spacer(Modifier.height(TdSpace.sm))
                                Text(
                                    "• Conta no Telegram obrigatória: você precisa ter uma conta ativa no Telegram para receber o código de confirmação neste aparelho ou no app oficial.\n" +
                                        "• Sua nuvem pessoal: o TeleDrive utiliza exclusivamente a infraestrutura do seu próprio Telegram (canal privado TeleDrive e pastas autorizadas) para guardar e organizar seus arquivos.\n" +
                                        "• Privacidade total: nenhum servidor, serviço ou pessoa externa tem acesso aos seus arquivos, código de login, backups ou mensagens. A conexão ocorre diretamente entre seu celular e o Telegram oficial.\n" +
                                        "• Controle seu: seus arquivos continuam salvos na sua conta mesmo se você trocar de aparelho ou sair do app.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Spacer(Modifier.height(TdSpace.sm))
                                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = 48.dp)
                                        .clickable { acceptedTerms = !acceptedTerms }
                                        .padding(top = TdSpace.xs),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Checkbox(
                                        checked = acceptedTerms,
                                        onCheckedChange = { acceptedTerms = it },
                                    )
                                    Spacer(Modifier.width(4.dp))
                                    Text(
                                        "Li e concordo com os termos acima e confirmo que possuo conta ativa no Telegram.",
                                        style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                                        color = MaterialTheme.colorScheme.onSurface,
                                    )
                                }
                            }
                        }

                        Spacer(Modifier.height(TdSpace.lg))
                        Button(
                            onClick = { vm.submitPhone(fullPhone) },
                            enabled = !busy && acceptedTerms && cleanDigits.length >= 6,
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                        ) {
                            if (busy) {
                                CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                                Spacer(Modifier.width(TdSpace.sm))
                            }
                            Text("Enviar código no Telegram")
                        }
                        if (!acceptedTerms) {
                            Spacer(Modifier.height(6.dp))
                            Text(
                                "Marque a caixinha dos termos para continuar.",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }

                    is TdClient.Auth.NeedCode -> {
                        Text(
                            "Enviamos o código de acesso para $fullPhone dentro do próprio Telegram. Digite abaixo para entrar:",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(TdSpace.md))
                        OutlinedTextField(
                            value = code,
                            onValueChange = { code = it },
                            label = { Text("Código recebido no Telegram") },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Spacer(Modifier.height(TdSpace.md))
                        Button(
                            onClick = { vm.submitCode(code) },
                            enabled = !busy && code.isNotBlank(),
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                        ) {
                            if (busy) {
                                CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                                Spacer(Modifier.width(TdSpace.sm))
                            }
                            Text("Confirmar e entrar")
                        }
                    }

                    is TdClient.Auth.NeedPassword -> {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Filled.Lock, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(TdSpace.sm))
                            Text(
                                "Sua conta possui verificação em duas etapas.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Spacer(Modifier.height(TdSpace.md))
                        OutlinedTextField(
                            value = pass,
                            onValueChange = { pass = it },
                            label = { Text("Senha da verificação em duas etapas") },
                            supportingText = { if (a.hint.isNotBlank()) Text("Dica: ${a.hint}") },
                            visualTransformation = PasswordVisualTransformation(),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Spacer(Modifier.height(TdSpace.md))
                        Button(
                            onClick = { vm.submitPassword(pass) },
                            enabled = !busy && pass.isNotEmpty(),
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                        ) {
                            if (busy) {
                                CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                                Spacer(Modifier.width(TdSpace.sm))
                            }
                            Text("Entrar")
                        }
                    }

                    else -> Unit
                }

                error?.let {
                    Spacer(Modifier.height(TdSpace.md))
                    Surface(
                        shape = RoundedCornerShape(TdRadius.md),
                        color = TdPalette.BadgeRed.copy(alpha = 0.14f),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            it,
                            color = TdPalette.BadgeRed,
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.padding(TdSpace.md),
                        )
                    }
                }
            }
        }
    }

    if (showCountryPicker) {
        CountryPickerDialog(
            selected = selectedCountry,
            onSelect = {
                selectedCountry = it
                showCountryPicker = false
            },
            onDismiss = { showCountryPicker = false },
        )
    }
}

@Composable
private fun CountryPickerDialog(
    selected: CountryDialCode,
    onSelect: (CountryDialCode) -> Unit,
    onDismiss: () -> Unit,
) {
    var query by remember { mutableStateOf("") }
    val filtered = remember(query) {
        val q = query.trim().lowercase().removePrefix("+")
        if (q.isEmpty()) CountryDialCodes.all
        else CountryDialCodes.all.filter {
            it.name.lowercase().contains(q) ||
                it.dialCode.contains(q) ||
                it.iso.lowercase().contains(q)
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Selecionar país / DDI") },
        text = {
            Column(Modifier.fillMaxWidth()) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = { Text("Buscar país ou código (+55)") },
                    leadingIcon = { Icon(Icons.Filled.Search, null) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(TdSpace.sm))
                LazyColumn(Modifier.fillMaxWidth().heightIn(max = 360.dp)) {
                    items(filtered, key = { "${it.iso}_${it.dialCode}" }) { country ->
                        val isSelected = country.iso == selected.iso && country.dialCode == selected.dialCode
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .clip(RoundedCornerShape(TdRadius.sm))
                                .background(
                                    if (isSelected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.6f)
                                    else androidx.compose.ui.graphics.Color.Transparent,
                                )
                                .clickable { onSelect(country) }
                                .padding(horizontal = TdSpace.sm, vertical = TdSpace.sm),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(country.flag, fontSize = 20.sp)
                            Spacer(Modifier.width(TdSpace.md))
                            Text(
                                country.name,
                                style = MaterialTheme.typography.bodyMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            Spacer(Modifier.width(TdSpace.sm))
                            Text(
                                "+${country.dialCode}",
                                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Fechar") }
        },
    )
}
