@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)

package com.teledisco.explorer.ui

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ExitToApp
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.AdminPanelSettings
import androidx.compose.material.icons.filled.Backup
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CloudQueue
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.FileDownload
import androidx.compose.material.icons.filled.FileUpload
import androidx.compose.material.icons.filled.Fingerprint
import androidx.compose.material.icons.filled.FolderCopy
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.Photo
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.teledisco.explorer.AccentPreset
import com.teledisco.explorer.AppLogger
import com.teledisco.explorer.AppViewModel
import com.teledisco.explorer.AppViewModel.IndexState
import com.teledisco.explorer.BuildConfig
import com.teledisco.explorer.ListDensity
import com.teledisco.explorer.SortMode
import com.teledisco.explorer.StartTabOption
import com.teledisco.explorer.viewer.SupportMatrixDialog
import com.teledisco.explorer.ThumbSizePreset

@Composable
fun SettingsScreen(vm: AppViewModel, onOpenMenu: () -> Unit = {}) {
    val ctx = LocalContext.current
    val theme by vm.themeMode.collectAsStateWithLifecycle()
    val prefs by vm.userPrefs.collectAsStateWithLifecycle()
    val trash by vm.trash.collectAsStateWithLifecycle()
    val state by vm.indexState.collectAsStateWithLifecycle()
    val stats by vm.indexStats.collectAsStateWithLifecycle()
    val cacheBytes by vm.localCacheBytes.collectAsStateWithLifecycle()
    val backupCfg by vm.backupSettings.collectAsStateWithLifecycle()
    val permState by vm.storagePermissions.collectAsStateWithLifecycle()
    val thumbProg by vm.thumbProgress.collectAsStateWithLifecycle()
    val destCfg by vm.localStorageSettings.collectAsStateWithLifecycle()
    val destStatus by vm.localStorageStatus.collectAsStateWithLifecycle()
    var confirmLogout by remember { mutableStateOf(false) }
    var showPinDialog by remember { mutableStateOf(false) }
    var showLogsDialog by remember { mutableStateOf(false) }
    var showSupportMatrix by remember { mutableStateOf(false) }
    val rev = (state as? IndexState.Loaded)?.index?.rev

    val exportCatalogLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json"),
    ) { uri -> if (uri != null) vm.exportIndexToUri(uri) }

    val importCatalogLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri -> if (uri != null) vm.importCatalogOrFoldersFromUri(uri, foldersOnly = false) }

    val exportFoldersLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json"),
    ) { uri -> if (uri != null) vm.exportFoldersToUri(uri) }

    val importFoldersLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri -> if (uri != null) vm.importCatalogOrFoldersFromUri(uri, foldersOnly = true) }

    BackHandler { vm.openTab(com.teledisco.explorer.Tab.FILES) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Configurações") },
                colors = tgBarColors(),
                navigationIcon = { IconButton(onOpenMenu) { Icon(Icons.Filled.Menu, "Menu") } },
            )
        },
    ) { pad ->
        Column(
            Modifier
                .padding(pad)
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(bottom = TdSpace.xl),
        ) {
            // ---------------- BACKUP ----------------
            TdSectionHeader("Backup")
            SettingsCard {
                SettingsRow(
                    icon = Icons.Filled.Backup,
                    title = "Gerenciamento de Backup",
                    subtitle = if (backupCfg.enabled) {
                        "Automático ativo · ${backupCfg.sourceFolders.size} pasta(s) · ${backupCfg.netMode.label}"
                    } else {
                        "Automático desativado · ${backupCfg.sourceFolders.size} pasta(s) selecionada(s)"
                    },
                    badgeText = if (backupCfg.enabled) "Ativo" else "Inativo",
                    badgeColor = if (backupCfg.enabled) TdPalette.SuccessGreen else MaterialTheme.colorScheme.onSurfaceVariant,
                    showChevron = true,
                    onClick = { vm.settingsPage.value = "backup" },
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                SettingsRow(
                    icon = Icons.Filled.AdminPanelSettings,
                    title = "Acesso a todos os arquivos do celular",
                    subtitle = if (permState.allFilesGranted) {
                        "Autorizado para enviar qualquer pasta ou formato sem restrições do Android"
                    } else {
                        "Permissão pendente · toque para abrir os ajustes do Android"
                    },
                    badgeText = if (permState.allFilesGranted) "Autorizado" else "Pendente",
                    badgeColor = if (permState.allFilesGranted) TdPalette.SuccessGreen else TdPalette.WarningAmber,
                    showChevron = !permState.allFilesGranted,
                    onClick = { vm.openAllFilesSettings() },
                )
            }

            // ---------------- ARMAZENAMENTO & LIXEIRA ----------------
            TdSectionHeader("Armazenamento e Lixeira")
            SettingsCard {
                SettingsRow(
                    icon = Icons.Filled.CloudQueue,
                    title = "Uso real indexado no Telegram",
                    subtitle = "${fmtSize(stats.usedBytes)} em ${stats.fileCount} arquivo(s) · ${stats.dirCount} pasta(s) · ${stats.channelCount} canal(is).",
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                SettingsRow(
                    icon = Icons.Filled.Download,
                    title = "Pasta de destino local",
                    subtitle = buildString {
                        append(destCfg.label)
                        if (destStatus.availableBytes >= 0) append(" · ${fmtSize(destStatus.availableBytes)} livres")
                        if (!destStatus.accessible) append(" · sem acesso")
                    },
                    badgeText = if (destStatus.accessible) null else "Atenção",
                    badgeColor = TdPalette.BadgeRed,
                    showChevron = true,
                    onClick = { vm.settingsPage.value = "backup" },
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                SettingsRow(
                    icon = Icons.Filled.Storage,
                    title = "Limpar cache local (${fmtSize(cacheBytes)})",
                    subtitle = "Remove miniaturas em cache e arquivos temporários baixados para visualização",
                    onClick = { vm.clearTelegramCache() },
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                SettingsRow(
                    icon = Icons.Filled.Delete,
                    title = "Lixeira",
                    subtitle = if (trash.isEmpty()) {
                        "Vazia · retenção configurada para ${prefs.trashRetentionDays} dia(s)"
                    } else {
                        "${trash.size} item(ns) · remoção automática após ${prefs.trashRetentionDays} dia(s)"
                    },
                    badgeText = if (trash.isNotEmpty()) "${trash.size}" else null,
                    badgeColor = MaterialTheme.colorScheme.primary,
                    showChevron = true,
                    onClick = { vm.settingsPage.value = "trash" },
                )
                Column(Modifier.padding(horizontal = TdSpace.lg, vertical = TdSpace.sm)) {
                    Text("Prazo da lixeira automática", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.height(6.dp))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(7, 15, 30, 60, 90).forEach { days ->
                            FilterChip(
                                selected = prefs.trashRetentionDays == days,
                                onClick = { vm.setTrashRetentionDays(days) },
                                label = { Text("${days}d") },
                            )
                        }
                    }
                }
            }

            // ---------------- TRANSFERÊNCIAS ----------------
            TdSectionHeader("Transferências")
            SettingsCard {
                Column(Modifier.fillMaxWidth().padding(horizontal = TdSpace.lg, vertical = TdSpace.md), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Filled.Speed, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
                        Spacer(Modifier.width(10.dp))
                        Text("Uploads simultâneos (atual: ${prefs.maxConcurrentUploads})", style = MaterialTheme.typography.bodyMedium)
                    }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(1, 2, 3, 4, 5, 7).forEach { n ->
                            FilterChip(
                                selected = prefs.maxConcurrentUploads == n,
                                onClick = { vm.setMaxConcurrentUploads(n) },
                                label = { Text("$n") },
                            )
                        }
                    }
                    Text("Downloads simultâneos (atual: ${prefs.maxConcurrentDownloads})", style = MaterialTheme.typography.bodyMedium)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(1, 2, 3).forEach { n ->
                            FilterChip(
                                selected = prefs.maxConcurrentDownloads == n,
                                onClick = { vm.setMaxConcurrentDownloads(n) },
                                label = { Text("$n") },
                            )
                        }
                    }
                    Text(
                        if (prefs.speedLimitKbps == 0) "Controle de velocidade: Sem limite"
                        else "Controle de velocidade: ${fmtSize(prefs.speedLimitKbps.toLong() * 1024L)}/s",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(0 to "Sem limite", 512 to "512 KB/s", 2048 to "2 MB/s", 5120 to "5 MB/s").forEach { (kbps, lbl) ->
                            FilterChip(
                                selected = prefs.speedLimitKbps == kbps,
                                onClick = { vm.setSpeedLimitKbps(kbps) },
                                label = { Text(lbl) },
                            )
                        }
                    }
                }
            }

            // ---------------- SINCRONIZAÇÃO E CATÁLOGO ----------------
            TdSectionHeader("Sincronização, Catálogo e Suporte")
            SettingsCard {
                SettingsRow(
                    icon = Icons.Filled.Refresh,
                    title = "Atualizar índice do Telegram",
                    subtitle = rev?.let { "Revisão atual: rev $it · sincroniza mudanças entre dispositivos" } ?: "Índice não carregado",
                    onClick = { vm.loadIndex() },
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                SettingsRow(
                    icon = Icons.Filled.Photo,
                    title = if (thumbProg.active) "Baixando miniaturas… (toque para parar)" else "Forçar baixar miniaturas",
                    subtitle = when {
                        thumbProg.active -> "${thumbProg.done} de ${thumbProg.total} verificadas (${thumbProg.ok} baixada(s))"
                        thumbProg.total > 0 -> "Última execução: ${thumbProg.ok}/${thumbProg.total} baixada(s)"
                        else -> "Pré-carrega miniaturas de fotos e vídeos do índice"
                    },
                    onClick = { vm.forceDownloadThumbs() },
                )
                AnimatedVisibility(visible = thumbProg.active && thumbProg.total > 0) {
                    LinearProgressIndicator(
                        progress = { (thumbProg.done.toFloat() / thumbProg.total.coerceAtLeast(1)).coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth().padding(start = 52.dp, end = TdSpace.lg, bottom = TdSpace.md).height(4.dp).clip(RoundedCornerShape(2.dp)),
                    )
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                SettingsSwitchRow(
                    title = "Indexação e sincronização em segundo plano",
                    subtitle = "Mantém o catálogo sincronizado em execuções periódicas",
                    checked = prefs.backgroundIndexingEnabled,
                    onCheckedChange = { vm.setBackgroundIndexingEnabled(it) },
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                SettingsSwitchRow(
                    title = "Verificação periódica de disponibilidade remota",
                    subtitle = "Habilita auditoria de mensagens no canal",
                    checked = prefs.remoteAvailabilityCheckEnabled,
                    onCheckedChange = { vm.setRemoteAvailabilityCheckEnabled(it) },
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                SettingsRow(
                    icon = Icons.Filled.FileUpload,
                    title = "Exportar catálogo completo (JSON)",
                    subtitle = "Salva uma cópia de segurança do teledrive-indice.json no celular",
                    onClick = { exportCatalogLauncher.launch("teledrive-catalogo.json") },
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                SettingsRow(
                    icon = Icons.Filled.FileDownload,
                    title = "Recuperar / importar catálogo (JSON)",
                    subtitle = "Mescla pastas e arquivos de um catálogo exportado",
                    onClick = { importCatalogLauncher.launch(arrayOf("application/json", "*/*")) },
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                SettingsRow(
                    icon = Icons.Filled.FolderCopy,
                    title = "Exportar / Importar estrutura de pastas",
                    subtitle = "Toque para exportar; toque longo para importar apenas pastas virtuais",
                    onClick = { exportFoldersLauncher.launch("teledrive-pastas.json") },
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                SettingsRow(
                    icon = Icons.Filled.FileDownload,
                    title = "Importar apenas estrutura de pastas",
                    subtitle = "Cria somente a árvore de pastas de um JSON exportado",
                    onClick = { importFoldersLauncher.launch(arrayOf("application/json", "*/*")) },
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                SettingsRow(
                    icon = Icons.Filled.BugReport,
                    title = "Logs e diagnóstico para suporte",
                    subtitle = "Visualizar ou exportar arquivo de log do aplicativo",
                    onClick = { showLogsDialog = true },
                )
            }

            // ---------------- SEGURANÇA E PRIVACIDADE ----------------
            TdSectionHeader("Segurança e Privacidade")
            SettingsCard {
                SettingsRow(
                    icon = Icons.Filled.Lock,
                    title = if (prefs.pinHash != null) "Alterar ou remover PIN do app" else "Configurar bloqueio por PIN",
                    subtitle = if (prefs.pinHash != null) "PIN ativo ao abrir o aplicativo" else "Protege o acesso aos arquivos neste aparelho",
                    badgeText = if (prefs.pinHash != null) "Ativo" else null,
                    badgeColor = TdPalette.SuccessGreen,
                    onClick = { showPinDialog = true },
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                val bioSupported = remember { canUseDeviceBiometric(ctx) }
                SettingsRow(
                    icon = Icons.Filled.Fingerprint,
                    title = "Bloqueio por biometria",
                    subtitle = if (bioSupported) {
                        if (prefs.biometricEnabled) "Biometria habilitada para desbloqueio" else "Ative para desbloquear com impressão digital ou rosto"
                    } else {
                        "Cadastre uma biometria nas configurações do Android para usar"
                    },
                    trailing = {
                        Switch(
                            checked = prefs.biometricEnabled,
                            enabled = bioSupported,
                            onCheckedChange = { vm.setBiometricLock(it) },
                        )
                    },
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                SettingsRow(
                    icon = Icons.Filled.VisibilityOff,
                    title = "Mostrar arquivos ocultos",
                    subtitle = "${prefs.hiddenPaths.size} item(ns) marcado(s) como oculto(s) na visualização principal",
                    trailing = {
                        Switch(
                            checked = prefs.showHiddenFiles,
                            onCheckedChange = { vm.setShowHiddenFiles(it) },
                        )
                    },
                )
            }

            // ---------------- APARÊNCIA E PERSONALIZAÇÃO ----------------
            TdSectionHeader("Aparência e Experiência")
            SettingsCard {
                Column(Modifier.fillMaxWidth().padding(horizontal = TdSpace.lg, vertical = TdSpace.md), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Filled.Palette, null, tint = MaterialTheme.colorScheme.primary)
                        Spacer(Modifier.width(TdSpace.md))
                        Column {
                            Text("Tema do aplicativo", style = MaterialTheme.typography.bodyLarge)
                            Text("Azul-ardósia no modo escuro ou tema claro", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(TdSpace.sm)) {
                        listOf("Automático", "Claro", "Escuro").forEachIndexed { i, label ->
                            FilterChip(
                                selected = theme == i,
                                onClick = { vm.setTheme(i) },
                                leadingIcon = if (theme == i) { { Icon(Icons.Filled.Check, null, modifier = Modifier.size(16.dp)) } } else null,
                                label = { Text(label) },
                            )
                        }
                    }
                    Text("Cor de destaque", style = MaterialTheme.typography.bodyMedium)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        AccentPreset.entries.forEach { preset ->
                            FilterChip(
                                selected = prefs.accentPreset == preset,
                                onClick = { vm.setAccent(preset) },
                                leadingIcon = {
                                    Box(Modifier.size(12.dp).clip(CircleShape).background(Color(preset.darkHex)))
                                },
                                label = { Text(preset.label) },
                            )
                        }
                    }
                    Text("Tamanho das miniaturas e grade", style = MaterialTheme.typography.bodyMedium)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ThumbSizePreset.entries.forEach { sz ->
                            FilterChip(selected = prefs.thumbSize == sz, onClick = { vm.setThumbSize(sz) }, label = { Text(sz.label) })
                        }
                    }
                    Text("Densidade da lista", style = MaterialTheme.typography.bodyMedium)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ListDensity.entries.forEach { d ->
                            FilterChip(selected = prefs.listDensity == d, onClick = { vm.setListDensity(d) }, label = { Text(d.label) })
                        }
                    }
                    Text("Tela inicial ao abrir", style = MaterialTheme.typography.bodyMedium)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        StartTabOption.entries.forEach { st ->
                            FilterChip(selected = prefs.startTab == st, onClick = { vm.setStartTab(st) }, label = { Text(st.label) })
                        }
                    }
                    Text("Ordenação padrão", style = MaterialTheme.typography.bodyMedium)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(SortMode.NAME to "Nome", SortMode.SIZE to "Tamanho", SortMode.DATE to "Data", SortMode.TYPE to "Tipo").forEach { (m, lbl) ->
                            FilterChip(selected = prefs.defaultSort == m, onClick = { vm.setDefaultSort(m) }, label = { Text(lbl) })
                        }
                    }
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                SettingsSwitchRow("Animações de transição", "Transições suaves nas telas e painéis", prefs.animationsEnabled) {
                    vm.setAnimationsEnabled(it)
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                SettingsSwitchRow("Feedback tátil", "Vibração discreta em seleções e ações", prefs.hapticsEnabled) {
                    vm.setHapticsEnabled(it)
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                SettingsSwitchRow("Ocultar informações secundárias", "Mostra apenas o nome dos arquivos na lista/grade", prefs.hideSecondaryInfo) {
                    vm.setHideSecondaryInfo(it)
                }
            }

            // ---------------- CONTA (AÇÃO DESTRUTIVA DESTACADA) ----------------
            TdSectionHeader("Conta")
            Card(
                shape = RoundedCornerShape(TdRadius.lg),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                border = BorderStroke(1.dp, TdPalette.BadgeRed.copy(alpha = 0.35f)),
                modifier = Modifier.fillMaxWidth().padding(horizontal = TdSpace.lg),
            ) {
                SettingsRow(
                    icon = Icons.AutoMirrored.Filled.ExitToApp,
                    iconTint = TdPalette.BadgeRed,
                    title = "Sair da conta do Telegram",
                    titleColor = TdPalette.BadgeRed,
                    subtitle = "Encerra a sessão ativa neste dispositivo. Seus arquivos no Telegram permanecem salvos.",
                    onClick = { confirmLogout = true },
                )
            }

            // ---------------- SOBRE ----------------
            TdSectionHeader("Sobre")
            SettingsCard {
                SettingsRow(
                    icon = Icons.Filled.Description,
                    title = "Matriz de formatos suportados",
                    subtitle = "Veja extensões, visualizadores, conversões e limitações",
                    onClick = { showSupportMatrix = true },
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                SettingsRow(
                    icon = Icons.Filled.Info,
                    title = "TeleDrive",
                    subtitle = "Versão ${BuildConfig.VERSION_NAME} (código ${BuildConfig.VERSION_CODE}) · Criado por KaleuOtt",
                )
            }
        }
    }

    if (confirmLogout) {
        AlertDialog(
            onDismissRequest = { confirmLogout = false },
            title = { Text("Sair da conta?") },
            text = {
                Text("A sessão será encerrada neste aparelho. Para acessar seus arquivos novamente será preciso confirmar o código do Telegram.")
            },
            confirmButton = {
                TextButton(
                    onClick = { confirmLogout = false; vm.logout() },
                    colors = ButtonDefaults.textButtonColors(contentColor = TdPalette.BadgeRed),
                ) {
                    Text("Sair da conta", fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = { TextButton({ confirmLogout = false }) { Text("Cancelar") } },
        )
    }

    if (showPinDialog) {
        var newPin by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showPinDialog = false },
            title = { Text(if (prefs.pinHash != null) "Gerenciar PIN" else "Definir PIN") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Digite um PIN numérico (4 a 12 dígitos) para bloquear a abertura do aplicativo:")
                    OutlinedTextField(
                        value = newPin,
                        onValueChange = { if (it.length <= 12) newPin = it.filter(Char::isDigit) },
                        label = { Text("Novo PIN") },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        vm.setAppPin(newPin)
                        showPinDialog = false
                    },
                    enabled = newPin.length >= 4,
                ) { Text("Salvar PIN") }
            },
            dismissButton = {
                Row {
                    if (prefs.pinHash != null) {
                        TextButton(
                            onClick = { vm.setAppPin(null); showPinDialog = false },
                            colors = ButtonDefaults.textButtonColors(contentColor = TdPalette.BadgeRed),
                        ) { Text("Remover PIN") }
                    }
                    TextButton(onClick = { showPinDialog = false }) { Text("Cancelar") }
                }
            },
        )
    }

    if (showLogsDialog) {
        val logText = remember { AppLogger.readAll() }
        AlertDialog(
            onDismissRequest = { showLogsDialog = false },
            title = { Text("Logs de suporte") },
            text = {
                Column(Modifier.fillMaxWidth().heightIn(max = 340.dp).verticalScroll(rememberScrollState())) {
                    Text(logText, style = MaterialTheme.typography.bodySmall)
                }
            },
            confirmButton = {
                TextButton(onClick = { showLogsDialog = false; vm.shareSupportLogs() }) { Text("Exportar / Abrir") }
            },
            dismissButton = {
                Row {
                    TextButton(onClick = { AppLogger.clear(); showLogsDialog = false }) { Text("Limpar") }
                    TextButton(onClick = { showLogsDialog = false }) { Text("Fechar") }
                }
            },
        )
    }

    if (showSupportMatrix) {
        SupportMatrixDialog(onDismiss = { showSupportMatrix = false })
    }
}

@Composable
private fun SettingsCard(content: @Composable ColumnScope.() -> Unit) {
    Card(
        shape = RoundedCornerShape(TdRadius.lg),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        modifier = Modifier.fillMaxWidth().padding(horizontal = TdSpace.lg),
        content = content,
    )
}

@Composable
private fun SettingsSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().clickable { onCheckedChange(!checked) }.padding(horizontal = TdSpace.lg, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.width(12.dp))
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
private fun SettingsRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    iconTint: Color = MaterialTheme.colorScheme.primary,
    titleColor: Color = MaterialTheme.colorScheme.onSurface,
    badgeText: String? = null,
    badgeColor: Color = MaterialTheme.colorScheme.primary,
    showChevron: Boolean = false,
    trailing: (@Composable () -> Unit)? = null,
    onClick: (() -> Unit)? = null,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .let { if (onClick != null) it.clickable(onClick = onClick) else it }
            .padding(horizontal = TdSpace.lg, vertical = TdSpace.md),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, tint = iconTint, modifier = Modifier.size(22.dp))
        Spacer(Modifier.width(TdSpace.lg))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(TdSpace.sm)) {
                Text(title, style = MaterialTheme.typography.bodyLarge, color = titleColor, modifier = Modifier.weight(1f, fill = false))
                if (badgeText != null) {
                    TdStatusChip(label = badgeText, color = badgeColor)
                }
            }
            Spacer(Modifier.height(2.dp))
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (trailing != null) {
            Spacer(Modifier.width(TdSpace.sm))
            trailing()
        } else if (showChevron) {
            Spacer(Modifier.width(TdSpace.sm))
            Icon(
                Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
