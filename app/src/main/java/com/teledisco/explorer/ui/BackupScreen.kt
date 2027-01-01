@file:OptIn(ExperimentalMaterial3Api::class)

package com.teledisco.explorer.ui

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AdminPanelSettings
import androidx.compose.material.icons.filled.Backup
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.CompareArrows
import androidx.compose.material.icons.filled.CreateNewFolder
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.FilterAlt
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Restore
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.SdStorage
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.teledisco.explorer.AppViewModel
import com.teledisco.explorer.BackupManager
import com.teledisco.explorer.BackupNetMode
import com.teledisco.explorer.BackupStore
import com.teledisco.explorer.LocalStorageConfig
import com.teledisco.explorer.StoragePermissions
import com.teledisco.explorer.backup.BackupExecutionState
import com.teledisco.explorer.backup.BackupRunRecord
import com.teledisco.explorer.backup.FolderAccessState
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

private sealed interface TelegramPickerTarget {
    data object DefaultDest : TelegramPickerTarget
    data class ExistingSource(val uri: String, val initialDest: String) : TelegramPickerTarget
    data class NewSourceFolder(val uri: Uri, val suggestedDest: String) : TelegramPickerTarget
}

@Composable
fun BackupScreen(vm: AppViewModel) {
    val cfg by vm.backupSettings.collectAsStateWithLifecycle()
    val prog by vm.backupProgress.collectAsStateWithLifecycle()
    val runs by vm.backupRuns.collectAsStateWithLifecycle()
    val folderStatuses by vm.backupFolderStatuses.collectAsStateWithLifecycle()
    val confirmedCount by vm.backupCount.collectAsStateWithLifecycle()
    val destCfg by vm.localStorageSettings.collectAsStateWithLifecycle()
    val destStatus by vm.localStorageStatus.collectAsStateWithLifecycle()
    val permState by vm.storagePermissions.collectAsStateWithLifecycle()
    val indexState by vm.indexState.collectAsStateWithLifecycle()
    var showDeleteAfterBackupConfirmForUri by remember { mutableStateOf<String?>(null) }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                vm.refreshBackupAndStorageStatus()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(Unit) { vm.refreshBackupAndStorageStatus() }

    var pickerTarget by remember { mutableStateOf<TelegramPickerTarget?>(null) }
    var expandedRunId by remember { mutableStateOf<String?>(null) }
    var diffReport by remember { mutableStateOf<BackupManager.LocalRemoteDiffReport?>(null) }
    var comparing by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    val mediaPermLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) {
        vm.refreshBackupAndStorageStatus()
    }

    val sourcePicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocumentTree(),
    ) { uri ->
        if (uri != null) {
            val leaf = LocalStorageConfig.friendlyTreeLabel(uri).substringAfterLast('/').ifBlank { "Pasta" }
            val base = BackupStore.normalizeTelegramDir(cfg.defaultTelegramDest)
            val suggested = if (base == "/") "/$leaf" else "$base/$leaf"
            pickerTarget = TelegramPickerTarget.NewSourceFolder(uri, suggested)
        }
    }

    val destPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocumentTree(),
    ) { uri -> if (uri != null) vm.setLocalDestinationFolder(uri) }

    val isBusy = prog.state == BackupExecutionState.RECONCILING ||
        prog.state == BackupExecutionState.SCANNING ||
        prog.state == BackupExecutionState.UPLOADING

    BackHandler { vm.settingsPage.value = null }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Gerenciamento de Backup") },
                colors = tgBarColors(),
                navigationIcon = {
                    IconButton({ vm.settingsPage.value = null }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, "Voltar")
                    }
                },
                actions = {
                    IconButton({ vm.refreshBackupAndStorageStatus() }) {
                        Icon(Icons.Filled.Refresh, "Verificar permissões e espaço")
                    }
                },
            )
        },
    ) { pad ->
        Column(Modifier.padding(pad).fillMaxSize().verticalScroll(rememberScrollState()).padding(TdSpace.lg)) {

            // ---------------- AUTORIZAÇÃO DE TODOS OS ARQUIVOS ----------------
            Card(
                shape = RoundedCornerShape(TdRadius.lg),
                colors = CardDefaults.cardColors(
                    containerColor = if (permState.fullyAuthorized) {
                        MaterialTheme.colorScheme.surface
                    } else {
                        TdPalette.BadgeRed.copy(alpha = 0.14f)
                    },
                ),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(Modifier.padding(14.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            if (permState.fullyAuthorized) Icons.Filled.CheckCircle else Icons.Filled.AdminPanelSettings,
                            null,
                            tint = if (permState.fullyAuthorized) TdPalette.SuccessGreen else TdPalette.BadgeRed,
                        )
                        Spacer(Modifier.width(TdSpace.md))
                        Column(Modifier.weight(1f)) {
                            Text("Acesso a todos os arquivos do celular", style = MaterialTheme.typography.titleSmall)
                            Text(
                                buildString {
                                    append("Todos os arquivos: ")
                                    append(if (permState.allFilesGranted) "Autorizado" else "Pendente")
                                    append(" · Mídias: ")
                                    append(if (permState.mediaGranted) "Autorizado" else "Pendente")
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = if (permState.fullyAuthorized) MaterialTheme.colorScheme.onSurfaceVariant else TdPalette.BadgeRed,
                            )
                        }
                        TdStatusChip(
                            label = if (permState.fullyAuthorized) "OK" else "Pendente",
                            color = if (permState.fullyAuthorized) TdPalette.SuccessGreen else TdPalette.BadgeRed,
                        )
                    }
                    if (!permState.fullyAuthorized) {
                        Spacer(Modifier.height(10.dp))
                        Text(
                            "Autorize o acesso completo aos arquivos para evitar erros ao enviar documentos, vídeos ou arquivos grandes pelo app.",
                            style = MaterialTheme.typography.bodySmall,
                        )
                        Spacer(Modifier.height(8.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (!permState.allFilesGranted) {
                                Button(onClick = { vm.openAllFilesSettings() }, modifier = Modifier.weight(1f)) {
                                    Text("Autorizar todos os arquivos")
                                }
                            }
                            if (!permState.mediaGranted) {
                                OutlinedButton(
                                    onClick = { mediaPermLauncher.launch(StoragePermissions.runtimePermissionsToRequest()) },
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Text("Autorizar mídias")
                                }
                            }
                        }
                    }
                }
            }

            Spacer(Modifier.height(16.dp))

            // ---------------- CONTROLE DE EXECUÇÃO ----------------
            Card(
                shape = RoundedCornerShape(TdRadius.lg),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(Modifier.padding(16.dp)) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Filled.Backup, null, tint = MaterialTheme.colorScheme.primary)
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text("Estado: ${prog.state.label}", style = MaterialTheme.typography.titleMedium)
                            Text(
                                "$confirmedCount arquivo(s) no histórico persistente (SHA-256)",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Switch(
                            checked = cfg.enabled,
                            onCheckedChange = { vm.setBackupEnabled(it) },
                        )
                    }

                    Spacer(Modifier.height(6.dp))
                    Text(
                        if (cfg.enabled) "Backup automático em segundo plano ativado" else "Backup automático em segundo plano desativado",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )

                    if (cfg.lastStatus.isNotBlank()) {
                        Spacer(Modifier.height(8.dp))
                        Text(cfg.lastStatus, style = MaterialTheme.typography.bodySmall)
                    }

                    if (isBusy || prog.found > 0 || prog.totalPending > 0) {
                        Spacer(Modifier.height(12.dp))
                        if (isBusy && prog.totalPending == 0) {
                            LinearProgressIndicator(Modifier.fillMaxWidth().height(5.dp).clip(RoundedCornerShape(3.dp)))
                        } else if (prog.totalPending > 0 || prog.state == BackupExecutionState.COMPLETED || prog.state == BackupExecutionState.COMPLETED_WITH_ERRORS) {
                            LinearProgressIndicator(
                                progress = { prog.fraction },
                                modifier = Modifier.fillMaxWidth().height(5.dp).clip(RoundedCornerShape(3.dp)),
                            )
                        }
                        prog.currentFile?.let { cur ->
                            Spacer(Modifier.height(6.dp))
                            val pct = if (prog.currentBytesTotal > 0) " (${fmtSize(prog.currentBytesDone)} / ${fmtSize(prog.currentBytesTotal)})" else ""
                            Text("Enviando: $cur$pct", maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelSmall)
                        }
                        Spacer(Modifier.height(10.dp))
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            StatPill("Encontrados", prog.found)
                            StatPill("Novos", prog.newFiles)
                            StatPill("Existentes", prog.existing)
                        }
                        Spacer(Modifier.height(6.dp))
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            StatPill("Duplicados", prog.skippedDuplicate)
                            StatPill("Enviados", prog.uploaded)
                            StatPill("Erros", prog.errors)
                        }
                    }

                    Spacer(Modifier.height(14.dp))
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (isBusy) {
                            OutlinedButton(
                                onClick = { vm.pauseBackup() },
                                modifier = Modifier.weight(1f),
                            ) {
                                Icon(Icons.Filled.Pause, null)
                                Spacer(Modifier.width(6.dp))
                                Text("Pausar")
                            }
                        } else if (prog.state == BackupExecutionState.PAUSED) {
                            Button(
                                onClick = { vm.resumeBackup() },
                                modifier = Modifier.weight(1f),
                            ) {
                                Icon(Icons.Filled.PlayArrow, null)
                                Spacer(Modifier.width(6.dp))
                                Text("Retomar backup")
                            }
                        } else {
                            Button(
                                onClick = { vm.runBackupNow() },
                                enabled = cfg.sourceFolders.isNotEmpty(),
                                modifier = Modifier.weight(1f),
                            ) {
                                Icon(Icons.Filled.PlayArrow, null)
                                Spacer(Modifier.width(6.dp))
                                Text("Iniciar backup")
                            }
                        }
                        OutlinedButton(
                            onClick = {
                                if (comparing) return@OutlinedButton
                                comparing = true
                                scope.launch {
                                    diffReport = vm.runLocalRemoteComparison()
                                    comparing = false
                                }
                            },
                            enabled = cfg.sourceFolders.isNotEmpty() && !comparing,
                        ) {
                            Icon(Icons.Filled.CompareArrows, null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(if (comparing) "…" else "Comparar")
                        }
                    }
                }
            }

            // ---------------- DESTINO PADRÃO NO TELEGRAM ----------------
            Spacer(Modifier.height(22.dp))
            Text("Pasta de destino no Telegram", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
            Text(
                "Escolha para qual pasta do TeleDrive (ex.: /, /Fotos, /Documentos) os novos backups vão, sem obrigar tudo em /Backup.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(8.dp))
            Card(
                shape = RoundedCornerShape(TdRadius.lg),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Filled.Cloud, null, tint = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text("Destino padrão no Telegram", style = MaterialTheme.typography.bodyLarge)
                        Text(
                            if (cfg.defaultTelegramDest == "/") "/ (Raiz — cria pasta pelo nome da origem)" else cfg.defaultTelegramDest,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    OutlinedButton(onClick = { pickerTarget = TelegramPickerTarget.DefaultDest }) {
                        Text("Escolher")
                    }
                }
            }

            // ---------------- PASTAS DE ORIGEM ----------------
            Spacer(Modifier.height(22.dp))
            Text("Pastas de origem (Celular → Telegram)", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
            Text(
                "Somente estas pastas autorizadas pelo Android (SAF) são enviadas. Cada origem pode ir para sua própria pasta de destino no Telegram.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(8.dp))

            if (folderStatuses.isEmpty()) {
                Text(
                    "Nenhuma pasta de origem selecionada.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 8.dp),
                )
            } else {
                folderStatuses.forEach { rep ->
                    Card(
                        shape = RoundedCornerShape(TdRadius.lg),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                    ) {
                        Column(Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    when (rep.state) {
                                        FolderAccessState.ACCESSIBLE -> Icons.Filled.Folder
                                        FolderAccessState.PERMISSION_REVOKED -> Icons.Filled.Warning
                                        FolderAccessState.INACCESSIBLE -> Icons.Filled.ErrorOutline
                                    },
                                    contentDescription = null,
                                    tint = when (rep.state) {
                                        FolderAccessState.ACCESSIBLE -> MaterialTheme.colorScheme.primary
                                        FolderAccessState.PERMISSION_REVOKED,
                                        FolderAccessState.INACCESSIBLE -> MaterialTheme.colorScheme.error
                                    },
                                )
                                Spacer(Modifier.width(12.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(rep.label, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyLarge)
                                    Text(
                                        "${rep.state.label} · Telegram: ${rep.telegramDestDir}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = if (rep.state == FolderAccessState.ACCESSIBLE) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error,
                                    )
                                }
                                IconButton({ vm.removeSourceFolder(rep.uri) }) {
                                    Icon(Icons.Filled.Delete, "Remover pasta")
                                }
                            }
                            if (rep.state != FolderAccessState.ACCESSIBLE) {
                                Text(rep.detail, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error)
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                TextButton(onClick = {
                                    pickerTarget = TelegramPickerTarget.ExistingSource(rep.uri, rep.telegramDestDir)
                                }) {
                                    Icon(Icons.Filled.FolderOpen, null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("Destino no Telegram")
                                }
                                if (rep.state != FolderAccessState.ACCESSIBLE) {
                                    TextButton(onClick = { sourcePicker.launch(null) }) {
                                        Text("Reautorizar pasta")
                                    }
                                }
                            }
                            val folderCfg = cfg.sourceFolders.firstOrNull { it.uri == rep.uri }
                            val deleteAfter = folderCfg?.deleteLocalAfterBackup == true
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        if (!deleteAfter) showDeleteAfterBackupConfirmForUri = rep.uri
                                        else vm.setSourceFolderDeleteAfterBackup(rep.uri, false)
                                    }
                                    .padding(top = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text("Apagar arquivos do aparelho após backup", style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Medium)
                                    Text(
                                        if (deleteAfter) "Ativo: remove somente após confirmação no Telegram e SHA-256"
                                        else "Desativado: mantém os arquivos no aparelho",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                Switch(
                                    checked = deleteAfter,
                                    onCheckedChange = { want ->
                                        if (want) showDeleteAfterBackupConfirmForUri = rep.uri
                                        else vm.setSourceFolderDeleteAfterBackup(rep.uri, false)
                                    },
                                )
                            }
                        }
                    }
                }
            }

            Spacer(Modifier.height(6.dp))
            OutlinedButton(
                onClick = { sourcePicker.launch(null) },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(Icons.Filled.Add, null)
                Spacer(Modifier.width(8.dp))
                Text("Adicionar pasta de origem")
            }

            // ---------------- ARMAZENAMENTO LOCAL (DESTINO) ----------------
            Spacer(Modifier.height(22.dp))
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Spacer(Modifier.height(16.dp))

            Text("Armazenamento local (Destino dos downloads)", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
            Text(
                "Independente das pastas de origem e não afeta o histórico do backup nem apaga arquivos ao mudar.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(8.dp))

            Card(
                shape = RoundedCornerShape(TdRadius.lg),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(Modifier.padding(14.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            if (destStatus.accessible) Icons.Filled.SdStorage else Icons.Filled.ErrorOutline,
                            null,
                            tint = if (destStatus.accessible) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                        )
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(destStatus.label, style = MaterialTheme.typography.bodyLarge)
                            val availText = if (destStatus.availableBytes >= 0) " · ${fmtSize(destStatus.availableBytes)} livres" else ""
                            Text(
                                "${destStatus.detail}$availText",
                                style = MaterialTheme.typography.bodySmall,
                                color = if (destStatus.accessible) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error,
                            )
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { destPicker.launch(null) }, modifier = Modifier.weight(1f)) {
                            Icon(Icons.Filled.CreateNewFolder, null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Alterar destino")
                        }
                        if (destCfg.useCustomDir) {
                            TextButton(onClick = { vm.restoreDefaultLocalDestination() }) {
                                Icon(Icons.Filled.Restore, null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Restaurar padrão")
                            }
                        }
                    }
                }
            }

            // ---------------- REDE ----------------
            Spacer(Modifier.height(22.dp))
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Spacer(Modifier.height(16.dp))
            Text("Rede permitida", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.height(8.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                BackupNetMode.entries.forEach { mode ->
                    FilterChip(
                        selected = cfg.netMode == mode,
                        onClick = { vm.setBackupNetMode(mode) },
                        label = { Text(mode.label) },
                    )
                }
            }

            // ---------------- DIAS E HORÁRIOS ----------------
            Spacer(Modifier.height(22.dp))
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Spacer(Modifier.height(16.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.Schedule, null, tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(8.dp))
                Text("Dias e horários permitidos", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
            }
            Spacer(Modifier.height(8.dp))
            @OptIn(ExperimentalLayoutApi::class)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                val dayLabels = listOf(
                    Calendar.SUNDAY to "Dom",
                    Calendar.MONDAY to "Seg",
                    Calendar.TUESDAY to "Ter",
                    Calendar.WEDNESDAY to "Qua",
                    Calendar.THURSDAY to "Qui",
                    Calendar.FRIDAY to "Sex",
                    Calendar.SATURDAY to "Sáb",
                )
                dayLabels.forEach { (dayInt, lbl) ->
                    val active = dayInt in cfg.allowedDays
                    FilterChip(
                        selected = active,
                        onClick = {
                            val next = if (active && cfg.allowedDays.size > 1) cfg.allowedDays - dayInt else cfg.allowedDays + dayInt
                            vm.updateBackupSchedule(next, cfg.useScheduleWindow, cfg.windowStartHour, cfg.windowEndHour)
                        },
                        label = { Text(lbl) },
                    )
                }
            }
            Spacer(Modifier.height(6.dp))
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("Restringir horário (${cfg.windowStartHour}h às ${cfg.windowEndHour}h)", modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                Switch(
                    checked = cfg.useScheduleWindow,
                    onCheckedChange = { vm.updateBackupSchedule(cfg.allowedDays, it, cfg.windowStartHour, cfg.windowEndHour) },
                )
            }
            if (cfg.useScheduleWindow) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(
                        Triple("Madrugada (0h–6h)", 0, 6),
                        Triple("Comercial (8h–18h)", 8, 18),
                        Triple("Noite (19h–23h)", 19, 23),
                    ).forEach { (lbl, s, e) ->
                        FilterChip(
                            selected = cfg.windowStartHour == s && cfg.windowEndHour == e,
                            onClick = { vm.updateBackupSchedule(cfg.allowedDays, true, s, e) },
                            label = { Text(lbl) },
                        )
                    }
                }
            }

            // ---------------- FILTROS E POLÍTICA DE EXCLUSÃO ----------------
            Spacer(Modifier.height(22.dp))
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Spacer(Modifier.height(16.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.FilterAlt, null, tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(8.dp))
                Text("Filtros e proteção remota", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
            }
            Spacer(Modifier.height(8.dp))
            var extsText by remember(cfg.excludedExtensions) { mutableStateOf(cfg.excludedExtensions.sorted().joinToString(", ")) }
            var minKb by remember(cfg.minFileSizeBytes) { mutableIntStateOf((cfg.minFileSizeBytes / 1024L).toInt()) }
            var maxMb by remember(cfg.maxFileSizeBytes) { mutableIntStateOf((cfg.maxFileSizeBytes / (1024L * 1024L)).toInt()) }
            OutlinedTextField(
                value = extsText,
                onValueChange = { extsText = it },
                label = { Text("Excluir extensões (ex.: tmp, log, apk)") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(8.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selected = minKb == 0, onClick = { minKb = 0 }, label = { Text("Sem mín.") })
                FilterChip(selected = minKb == 10, onClick = { minKb = 10 }, label = { Text("Mín 10 KB") })
                FilterChip(selected = minKb == 100, onClick = { minKb = 100 }, label = { Text("Mín 100 KB") })
                FilterChip(selected = maxMb == 0, onClick = { maxMb = 0 }, label = { Text("Sem máx.") })
                FilterChip(selected = maxMb == 500, onClick = { maxMb = 500 }, label = { Text("Máx 500 MB") })
            }
            Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Manter no Telegram se apagar do celular", style = MaterialTheme.typography.bodyMedium)
                    Text(
                        if (cfg.keepRemoteOnLocalDelete) "Recomendado: arquivos removidos do aparelho continuam salvos no Telegram."
                        else "Atenção: arquivos removidos localmente serão movidos para a lixeira do catálogo.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(
                    checked = cfg.keepRemoteOnLocalDelete,
                    onCheckedChange = { vm.updateBackupFilters(extsText, minKb * 1024L, maxMb * 1024L * 1024L, it) },
                )
            }
            OutlinedButton(
                onClick = { vm.updateBackupFilters(extsText, minKb * 1024L, maxMb * 1024L * 1024L, cfg.keepRemoteOnLocalDelete) },
            ) {
                Text("Salvar filtros")
            }

            // ---------------- HISTÓRICO E DIAGNÓSTICO ----------------
            Spacer(Modifier.height(22.dp))
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Spacer(Modifier.height(16.dp))
            Text("Histórico e diagnóstico de execuções", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.height(8.dp))

            if (runs.isEmpty()) {
                Text(
                    "Nenhuma execução registrada ainda.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                runs.take(20).forEach { run ->
                    RunHistoryCard(
                        run = run,
                        expanded = expandedRunId == run.runId,
                        onToggle = { expandedRunId = if (expandedRunId == run.runId) null else run.runId },
                    )
                }
            }
            Spacer(Modifier.height(24.dp))
        }
    }

    pickerTarget?.let { target ->
        val existingFolders = remember(indexState) { vm.telegramFolderPaths() }
        val initial = when (target) {
            TelegramPickerTarget.DefaultDest -> cfg.defaultTelegramDest
            is TelegramPickerTarget.ExistingSource -> target.initialDest
            is TelegramPickerTarget.NewSourceFolder -> target.suggestedDest
        }
        TelegramFolderPickerDialog(
            title = when (target) {
                TelegramPickerTarget.DefaultDest -> "Destino padrão no Telegram"
                is TelegramPickerTarget.ExistingSource -> "Pasta no Telegram para esta origem"
                is TelegramPickerTarget.NewSourceFolder -> "Escolha a pasta de destino no Telegram"
            },
            initialPath = initial,
            existingPaths = existingFolders,
            onConfirm = { chosenPath ->
                when (target) {
                    TelegramPickerTarget.DefaultDest -> vm.setDefaultTelegramDest(chosenPath)
                    is TelegramPickerTarget.ExistingSource -> vm.setSourceFolderTelegramDest(target.uri, chosenPath)
                    is TelegramPickerTarget.NewSourceFolder -> vm.addSourceFolder(target.uri, chosenPath)
                }
                pickerTarget = null
            },
            onDismiss = { pickerTarget = null },
        )
    }

    diffReport?.let { rep ->
        AlertDialog(
            onDismissRequest = { diffReport = null },
            title = { Text("Comparação local × Telegram") },
            text = {
                Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Já sincronizados: ${rep.syncedCount}")
                    Text("Novos só no celular: ${rep.localOnlyCount}")
                    Text("Modificados no celular: ${rep.modifiedCount}")
                    Text("Duplicados ignorados: ${rep.duplicateLocalCount}")
                    Text("Somente na nuvem: ${rep.remoteOnlyCount}")
                    if (rep.sampleLocalOnly.isNotEmpty()) {
                        Spacer(Modifier.height(6.dp))
                        Text("Exemplos novos locais:", fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.labelMedium)
                        rep.sampleLocalOnly.take(10).forEach { Text("• $it", style = MaterialTheme.typography.bodySmall) }
                    }
                    if (rep.sampleModified.isNotEmpty()) {
                        Spacer(Modifier.height(6.dp))
                        Text("Modificados:", fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.labelMedium)
                        rep.sampleModified.take(10).forEach { Text("• $it", style = MaterialTheme.typography.bodySmall) }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { diffReport = null }) { Text("Fechar") }
            },
        )
    }

    showDeleteAfterBackupConfirmForUri?.let { targetUri ->
        AlertDialog(
            onDismissRequest = { showDeleteAfterBackupConfirmForUri = null },
            title = { Text("Apagar arquivos do aparelho após backup?") },
            text = {
                Text(
                    "Quando ativado para esta pasta:\n\n" +
                        "• Cada arquivo só será apagado do celular depois que o envio ao Telegram for confirmado, os metadados forem salvos no catálogo e o SHA-256 local conferir com o enviado.\n" +
                        "• Arquivos com falha, pendentes ou sem confirmação nunca serão apagados.\n" +
                        "• A pasta em si não é apagada, apenas os arquivos concluídos.",
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        vm.setSourceFolderDeleteAfterBackup(targetUri, true)
                        showDeleteAfterBackupConfirmForUri = null
                    },
                ) { Text("Ativar") }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteAfterBackupConfirmForUri = null }) { Text("Cancelar") }
            },
        )
    }
}

@Composable
private fun TelegramFolderPickerDialog(
    title: String,
    initialPath: String,
    existingPaths: List<String>,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var typed by remember(initialPath) { mutableStateOf(initialPath) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(Modifier.fillMaxWidth()) {
                Text(
                    "Digite o caminho desejado (ex.: /, /Fotos, /Videos/Celular) ou toque em uma pasta já existente:",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = typed,
                    onValueChange = { typed = it },
                    singleLine = true,
                    label = { Text("Pasta no Telegram") },
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(10.dp))
                LazyColumn(Modifier.fillMaxWidth().heightIn(max = 220.dp)) {
                    items(existingPaths) { path ->
                        Row(
                            Modifier.fillMaxWidth()
                                .clickable { typed = path }
                                .padding(horizontal = 6.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(Icons.Filled.Folder, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
                            Spacer(Modifier.width(10.dp))
                            Text(
                                if (path == "/") "/ (Raiz do TeleDrive)" else path,
                                style = MaterialTheme.typography.bodyMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(BackupStore.normalizeTelegramDir(typed)) }) {
                Text("Confirmar")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancelar") }
        },
    )
}

@Composable
private fun StatPill(label: String, value: Int) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text("$value", style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold))
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun RunHistoryCard(run: BackupRunRecord, expanded: Boolean, onToggle: () -> Unit) {
    val dt = SimpleDateFormat("dd/MM/yyyy HH:mm:ss", Locale("pt", "BR")).format(Date(run.startedAt))
    val durSec = (run.durationMs / 1000.0)
    val durLabel = if (durSec < 60) String.format(Locale("pt", "BR"), "%.1fs", durSec)
    else "${(durSec / 60).toInt()}m ${(durSec % 60).toInt()}s"

    Card(
        shape = RoundedCornerShape(TdRadius.lg),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp).clickable(onClick = onToggle),
    ) {
        Column(Modifier.padding(12.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    if (run.errorCount > 0 || run.finalState == BackupExecutionState.ERROR) Icons.Filled.Warning else Icons.Filled.CheckCircle,
                    null,
                    tint = if (run.errorCount > 0 || run.finalState == BackupExecutionState.ERROR) TdPalette.BadgeRed else TdPalette.SuccessGreen,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(8.dp))
                Text("$dt · ${run.finalState.label}", style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium), modifier = Modifier.weight(1f))
                Text(durLabel, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Spacer(Modifier.height(4.dp))
            Text(
                "Encontrados: ${run.foundCount} · Enviados: ${run.uploadedCount} · Ignorados/Exist.: ${run.existingCount + run.skippedDuplicateCount} · Erros: ${run.errorCount}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (expanded) {
                Spacer(Modifier.height(8.dp))
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Spacer(Modifier.height(6.dp))
                Text(run.summary, style = MaterialTheme.typography.bodySmall)
                Spacer(Modifier.height(6.dp))
                if (run.diagnostics.isEmpty()) {
                    Text("Sem eventos de diagnóstico.", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                } else {
                    run.diagnostics.take(80).forEach { d ->
                        val hashPart = d.sha256Short?.let { " [$it]" } ?: ""
                        val detailPart = if (d.detail.isNotBlank()) " — ${d.detail}" else ""
                        Text(
                            "• ${d.outcome.label}: ${d.name}$hashPart$detailPart",
                            style = MaterialTheme.typography.labelSmall,
                            color = if (d.outcome.name.contains("ERROR") || d.outcome.name == "FAILED") MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}
