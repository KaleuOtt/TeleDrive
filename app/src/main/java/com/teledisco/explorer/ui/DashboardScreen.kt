@file:OptIn(ExperimentalMaterial3Api::class)

package com.teledisco.explorer.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Backup
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.CloudDone
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.CloudSync
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.SwapVert
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.teledisco.explorer.AppViewModel
import com.teledisco.explorer.DlStatus
import com.teledisco.explorer.Kind
import com.teledisco.explorer.Tab
import com.teledisco.explorer.viewer.ViewerHistoryStore
import kotlinx.coroutines.launch
import org.drinkless.tdlib.TdApi

@Composable
fun DashboardScreen(vm: AppViewModel, onOpenMenu: () -> Unit = {}) {
    val stats by vm.indexStats.collectAsStateWithLifecycle()
    val indexState by vm.indexState.collectAsStateWithLifecycle()
    val offline by vm.offlineMode.collectAsStateWithLifecycle()
    val connState by vm.connectionState.collectAsStateWithLifecycle()
    val cacheBytes by vm.localCacheBytes.collectAsStateWithLifecycle()
    val tStats by vm.transferStats.collectAsStateWithLifecycle()
    val dl by vm.downloads.items.collectAsStateWithLifecycle()
    val backupCfg by vm.backupSettings.collectAsStateWithLifecycle()
    val runs by vm.backupRuns.collectAsStateWithLifecycle()
    val prefs by vm.userPrefs.collectAsStateWithLifecycle()
    val recentViewed by ViewerHistoryStore.recent.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var auditResult by remember { mutableStateOf<String?>(null) }
    var auditing by remember { mutableStateOf(false) }

    val loadedIdx = (indexState as? AppViewModel.IndexState.Loaded)?.index
    val activeTransfers = dl.filter { it.status == DlStatus.QUEUED || it.status == DlStatus.RUNNING }
    val recentDownloads = dl.filter { it.kind == Kind.DOWN && it.status == DlStatus.DONE }.takeLast(4).reversed()
    val recentUploads = dl.filter { it.kind == Kind.UP && it.status == DlStatus.DONE }.takeLast(4).reversed()

    BackHandler { vm.openTab(Tab.FILES) }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                title = { Text("Dashboard") },
                colors = tgBarColors(),
                navigationIcon = { IconButton(onOpenMenu) { Icon(Icons.Filled.Menu, "Menu") } },
                actions = {
                    IconButton({ vm.loadIndex() }) {
                        Icon(Icons.Filled.Refresh, "Sincronizar índice")
                    }
                },
            )
        },
    ) { pad ->
        Column(
            Modifier
                .padding(pad)
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(TdSpace.lg),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            // 1. Indicador de Conexão & Sincronização
            val (connIcon, connColor, connTitle) = when {
                offline -> Triple(Icons.Filled.CloudOff, TdPalette.WarningAmber, "Modo offline")
                connState is TdApi.ConnectionStateConnecting || connState is TdApi.ConnectionStateUpdating ->
                    Triple(Icons.Filled.CloudSync, MaterialTheme.colorScheme.primary, "Sincronizando com Telegram…")
                else -> Triple(Icons.Filled.CloudDone, TdPalette.SuccessGreen, "Conectado ao Telegram")
            }
            Card(
                shape = RoundedCornerShape(TdRadius.lg),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            ) {
                Column(Modifier.padding(14.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(connIcon, null, tint = connColor)
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(connTitle, style = MaterialTheme.typography.titleMedium)
                            val syncText = buildString {
                                loadedIdx?.rev?.let { append("Revisão rev $it") }
                                if (tStats.lastSyncAtMs > 0L) {
                                    if (isNotEmpty()) append(" · ")
                                    append("Última sync: ").append(fmtDate(tStats.lastSyncAtMs))
                                }
                            }.ifBlank { "Aguardando primeira sincronização" }
                            Text(syncText, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        TdStatusChip(if (offline) "Offline" else "Online", connColor)
                    }
                    Spacer(Modifier.height(10.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = {
                                if (auditing) return@OutlinedButton
                                auditing = true
                                scope.launch {
                                    auditResult = vm.runRemoteAvailabilityAudit()
                                    auditing = false
                                }
                            },
                            enabled = !auditing && !offline,
                        ) {
                            Icon(Icons.Filled.VerifiedUser, null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(if (auditing) "Verificando…" else "Verificar arquivos remotos")
                        }
                    }
                    val auditTxt = auditResult ?: if (tStats.lastRemoteCheckAtMs > 0L) {
                        "Última verificação (${fmtDate(tStats.lastRemoteCheckAtMs)}): ${tStats.lastRemoteMissingCount} ausente(s)"
                    } else null
                    if (auditTxt != null) {
                        Spacer(Modifier.height(6.dp))
                        Text(auditTxt, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }

            // 2. Resumo do Armazenamento + Gráfico por Tipo
            Card(
                shape = RoundedCornerShape(TdRadius.lg),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            ) {
                Column(Modifier.padding(14.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Filled.Storage, null, tint = MaterialTheme.colorScheme.primary)
                        Spacer(Modifier.width(10.dp))
                        Text("Resumo do armazenamento", style = MaterialTheme.typography.titleMedium)
                    }
                    Spacer(Modifier.height(10.dp))
                    val frac = if (stats.usedBytes <= 0L) 0f
                    else (stats.usedBytes.toDouble() / TOTAL_STORAGE_BYTES.toDouble()).toFloat().coerceIn(0.01f, 1f)
                    LinearProgressIndicator(
                        progress = { frac },
                        modifier = Modifier.fillMaxWidth().height(7.dp).clip(RoundedCornerShape(4.dp)),
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "${fmtSize(stats.usedBytes)} de 1 PB usados (${fmtStoragePercent(stats.usedBytes)})",
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                    )
                    Spacer(Modifier.height(6.dp))
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        DashMetric("Arquivos", "${stats.fileCount}")
                        DashMetric("Pastas virtuais", "${stats.dirCount}")
                        DashMetric("Canais", "${stats.channelCount}")
                        DashMetric("Cache local", fmtSize(cacheBytes))
                    }
                    Spacer(Modifier.height(14.dp))
                    Text("Utilização por tipo de arquivo", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.height(8.dp))

                    val segments = listOf(
                        TypeSlice("Fotos (${stats.photoCount})", stats.photoBytes, Color(0xFF5CA4E6)),
                        TypeSlice("Vídeos (${stats.videoCount})", stats.videoBytes, Color(0xFF3FD9C4)),
                        TypeSlice("Áudios (${stats.audioCount})", stats.audioBytes, Color(0xFFF2AE49)),
                        TypeSlice("Docs (${stats.docCount})", stats.docBytes, Color(0xFF4CD489)),
                        TypeSlice("Outros (${stats.otherCount})", stats.otherBytes, Color(0xFF8FA1B2)),
                    )
                    StorageTypeChart(segments, stats.usedBytes)
                }
            }

            // 3. Estatísticas de Uploads, Downloads & Desempenho
            Card(
                shape = RoundedCornerShape(TdRadius.lg),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            ) {
                Column(Modifier.padding(14.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Filled.Speed, null, tint = MaterialTheme.colorScheme.primary)
                        Spacer(Modifier.width(10.dp))
                        Text("Estatísticas e desempenho", style = MaterialTheme.typography.titleMedium)
                    }
                    Spacer(Modifier.height(10.dp))
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        DashMetric("Enviados", "${tStats.uploadedFiles} (${fmtSize(tStats.uploadedBytes)})")
                        DashMetric("Baixados", "${tStats.downloadedFiles} (${fmtSize(tStats.downloadedBytes)})")
                    }
                    Spacer(Modifier.height(8.dp))
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        DashMetric("Pico envio", if (tStats.peakUploadBps > 0L) fmtSpeed(tStats.peakUploadBps) else "—")
                        DashMetric("Pico download", if (tStats.peakDownloadBps > 0L) fmtSpeed(tStats.peakDownloadBps) else "—")
                        DashMetric("Falhas", "${tStats.failedTransfers}")
                    }
                    if (activeTransfers.isNotEmpty()) {
                        Spacer(Modifier.height(10.dp))
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        Spacer(Modifier.height(8.dp))
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Filled.SwapVert, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text("${activeTransfers.size} transferência(s) em andamento", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                            TextButton({ vm.openTab(Tab.DOWNLOADS) }) { Text("Ver fila") }
                        }
                    }
                }
            }

            // 4. Último Backup
            Card(
                shape = RoundedCornerShape(TdRadius.lg),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            ) {
                Column(Modifier.padding(14.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Filled.Backup, null, tint = MaterialTheme.colorScheme.primary)
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
                            Text("Último backup", style = MaterialTheme.typography.titleMedium)
                            val lastRun = runs.firstOrNull()
                            val backupInfo = when {
                                lastRun != null -> "${fmtDate(lastRun.finishedAt)} · ${lastRun.summary}"
                                backupCfg.lastRunAt > 0L -> "${fmtDate(backupCfg.lastRunAt)} · ${backupCfg.lastStatus}"
                                else -> backupCfg.lastStatus
                            }
                            Text(backupInfo, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    Button(
                        onClick = { vm.openTab(Tab.SETTINGS); vm.settingsPage.value = "backup" },
                        shape = RoundedCornerShape(TdRadius.pill),
                    ) {
                        Text("Gerenciar backup")
                    }
                }
            }

            // 5. Atalhos e Favoritos
            if (prefs.favoritePaths.isNotEmpty() || prefs.folderShortcuts.isNotEmpty()) {
                Card(
                    shape = RoundedCornerShape(TdRadius.lg),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                ) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("Favoritos e atalhos rápidos", style = MaterialTheme.typography.titleMedium)
                        prefs.folderShortcuts.sorted().take(6).forEach { sp ->
                            Row(
                                Modifier.fillMaxWidth().clickable { vm.openTab(Tab.FILES); vm.goTo(sp) }.padding(vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(Icons.Filled.Bookmark, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(10.dp))
                                Text(sp, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
                            }
                        }
                        prefs.favoritePaths.sorted().take(6).forEach { fp ->
                            Row(
                                Modifier.fillMaxWidth().clickable { vm.openFavorites() }.padding(vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(Icons.Filled.Star, null, tint = TdPalette.WarningAmber, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(10.dp))
                                Text(fp, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
                            }
                        }
                    }
                }
            }

            // 6. Vistos recentemente (histórico de leitura/reprodução)
            if (recentViewed.isNotEmpty() && loadedIdx != null) {
                Card(
                    shape = RoundedCornerShape(TdRadius.lg),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                ) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("Vistos recentemente", style = MaterialTheme.typography.titleMedium)
                        recentViewed.take(5).forEach { entry ->
                            val targetNode = loadedIdx.nodes[entry.path]
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .clickable(enabled = targetNode != null) {
                                        if (targetNode != null) vm.openUniversalFile(targetNode, listOf(targetNode))
                                    }
                                    .padding(vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text(entry.name, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
                                    val subText = buildString {
                                        append(entry.kind.label)
                                        if (entry.positionLabel.isNotBlank()) append(" · ").append(entry.positionLabel)
                                    }
                                    Text(subText, maxLines = 1, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                                }
                            }
                        }
                    }
                }
            }

            // 7. Enviados e Baixados Recentemente
            if (recentUploads.isNotEmpty() || recentDownloads.isNotEmpty()) {
                Card(
                    shape = RoundedCornerShape(TdRadius.lg),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                ) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("Atividade recente", style = MaterialTheme.typography.titleMedium)
                        if (recentUploads.isNotEmpty()) {
                            Text("Enviados recentemente", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                            recentUploads.forEach { d ->
                                Text("• ${d.node.name} (${fmtSize(d.total)})", maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
                            }
                        }
                        if (recentDownloads.isNotEmpty()) {
                            Spacer(Modifier.height(4.dp))
                            Text("Baixados recentemente", style = MaterialTheme.typography.labelMedium, color = TdPalette.SuccessGreen)
                            recentDownloads.forEach { d ->
                                Text("• ${d.node.name} (${fmtSize(d.total)})", maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
            }
        }
    }
}

private data class TypeSlice(val label: String, val bytes: Long, val color: Color)

@Composable
private fun StorageTypeChart(slices: List<TypeSlice>, totalBytes: Long) {
    val safeTotal = totalBytes.coerceAtLeast(1L)
    Canvas(
        modifier = Modifier.fillMaxWidth().height(14.dp).clip(RoundedCornerShape(7.dp)),
    ) {
        if (totalBytes <= 0L) {
            drawRect(color = Color(0xFF2A3E52), size = size)
            return@Canvas
        }
        var x = 0f
        for (s in slices) {
            if (s.bytes <= 0L) continue
            val w = (s.bytes.toFloat() / safeTotal.toFloat()) * size.width
            drawRect(color = s.color, topLeft = Offset(x, 0f), size = Size(w.coerceAtLeast(2f), size.height))
            x += w
        }
    }
    Spacer(Modifier.height(8.dp))
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        slices.forEach { s ->
            val pct = if (totalBytes > 0L) String.format("%.1f%%", (s.bytes * 100.0) / totalBytes) else "0%"
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(10.dp).clip(CircleShape).background(s.color))
                Spacer(Modifier.width(8.dp))
                Text(s.label, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                Text("${fmtSize(s.bytes)} ($pct)", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun DashMetric(label: String, value: String) {
    Column {
        Text(value, style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold))
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
