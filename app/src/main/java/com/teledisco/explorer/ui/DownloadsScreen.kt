@file:OptIn(ExperimentalMaterial3Api::class)

package com.teledisco.explorer.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Cancel
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.KeyboardDoubleArrowUp
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.SwapVert
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.AlertDialog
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
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.teledisco.explorer.AppViewModel
import com.teledisco.explorer.DlItem
import com.teledisco.explorer.DlStatus
import com.teledisco.explorer.Kind
import com.teledisco.explorer.index.parentOf
import kotlin.math.roundToInt

private data class SpeedSample(
    val lastBytes: Long,
    val lastTimeMs: Long,
    val bytesPerSec: Long,
)

@Composable
fun DownloadsScreen(vm: AppViewModel, onOpenMenu: () -> Unit = {}) {
    val dl by vm.downloads.items.collectAsStateWithLifecycle()
    val prefs by vm.userPrefs.collectAsStateWithLifecycle()
    var filter by remember { mutableIntStateOf(0) }
    var showQueueConfig by remember { mutableStateOf(false) }
    val speedSamples = remember { mutableStateMapOf<Long, SpeedSample>() }
    val speeds = remember { mutableStateMapOf<Long, Long>() }

    LaunchedEffect(dl) {
        val now = System.currentTimeMillis()
        for (item in dl) {
            if (item.status == DlStatus.RUNNING) {
                val prev = speedSamples[item.id]
                if (prev == null) {
                    speedSamples[item.id] = SpeedSample(item.done, now, 0L)
                } else {
                    val dt = now - prev.lastTimeMs
                    val db = item.done - prev.lastBytes
                    if (dt >= 400L && db >= 0L) {
                        val instant = (db * 1000L) / dt
                        val smoothed = if (prev.bytesPerSec > 0L) (prev.bytesPerSec * 2 + instant) / 3 else instant
                        speedSamples[item.id] = SpeedSample(item.done, now, smoothed)
                        if (smoothed > 0L) speeds[item.id] = smoothed
                    }
                }
            } else {
                speedSamples.remove(item.id)
                speeds.remove(item.id)
            }
        }
    }

    val uploads = dl.filter { it.kind == Kind.UP }
    val downloads = dl.filter { it.kind == Kind.DOWN }
    val completed = dl.filter { it.status == DlStatus.DONE }
    val failedOrPaused = dl.filter { it.status == DlStatus.FAILED || it.status == DlStatus.CANCELED || it.status == DlStatus.PAUSED }
    val active = dl.filter { it.status == DlStatus.RUNNING || it.status == DlStatus.QUEUED }

    val hasAny = dl.isNotEmpty()
    val filtered = when (filter) {
        1 -> uploads.reversed()
        2 -> downloads.reversed()
        3 -> completed.reversed()
        4 -> failedOrPaused.reversed()
        else -> dl.reversed()
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                title = { Text("Transferências") },
                colors = tgBarColors(),
                navigationIcon = { IconButton(onOpenMenu) { Icon(Icons.Filled.Menu, "Menu") } },
                actions = {
                    IconButton({ showQueueConfig = true }) {
                        Icon(Icons.Filled.Tune, "Configurar concorrência e velocidade")
                    }
                    if (active.isNotEmpty() || dl.any { it.status == DlStatus.PAUSED }) {
                        IconButton({ vm.cancelAllTransfers() }) {
                            Icon(Icons.Filled.Cancel, "Cancelar todas")
                        }
                    }
                    if (dl.any { it.status == DlStatus.FAILED }) {
                        IconButton({ vm.retryAllFailedTransfers() }) {
                            Icon(Icons.Filled.Refresh, "Repetir todas as falhas")
                        }
                    }
                    if (completed.isNotEmpty() || failedOrPaused.isNotEmpty()) {
                        IconButton({ vm.downloads.clearFinished() }) {
                            Icon(Icons.Filled.DeleteSweep, "Limpar concluídos e cancelados")
                        }
                    }
                },
            )
        },
    ) { pad ->
        Column(Modifier.padding(pad).fillMaxSize()) {
            // Card de progresso geral da fila
            if (active.isNotEmpty()) {
                val totalQueueBytes = active.sumOf { it.total }
                val doneQueueBytes = active.sumOf { it.done }
                val totalSpeed = active.filter { it.status == DlStatus.RUNNING }.sumOf { speeds[it.id] ?: 0L }
                val remainingBytes = (totalQueueBytes - doneQueueBytes).coerceAtLeast(0L)
                val etaSec = if (totalSpeed > 0L && remainingBytes > 0L) remainingBytes / totalSpeed else 0L
                val overallFrac = if (totalQueueBytes > 0L) (doneQueueBytes.toFloat() / totalQueueBytes).coerceIn(0f, 1f) else 0f

                Card(
                    shape = RoundedCornerShape(TdRadius.md),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                ) {
                    Column(Modifier.padding(12.dp)) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                "Progresso geral (${active.size} na fila)",
                                style = MaterialTheme.typography.titleSmall,
                                modifier = Modifier.weight(1f),
                            )
                            Text(
                                "${(overallFrac * 100).roundToInt()}%",
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                        Spacer(Modifier.height(6.dp))
                        LinearProgressIndicator(
                            progress = { overallFrac },
                            modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp)),
                        )
                        Spacer(Modifier.height(6.dp))
                        val spdStr = if (totalSpeed > 0L) " · ${fmtSpeed(totalSpeed)}" else ""
                        val etaStr = if (etaSec > 0L) " · Restante ~${fmtDurationSec(etaSec)}" else ""
                        Text(
                            "${fmtSize(doneQueueBytes)} de ${fmtSize(totalQueueBytes)}$spdStr$etaStr",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            if (hasAny) {
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    val chips = listOf(
                        Triple(0, "Todas", dl.size),
                        Triple(1, "Envios", uploads.size),
                        Triple(2, "Downloads", downloads.size),
                        Triple(3, "Concluídas", completed.size),
                        Triple(4, "Falhas/Pausadas", failedOrPaused.size),
                    )
                    items(chips, key = { it.first }) { (idx, label, count) ->
                        FilterChip(
                            selected = filter == idx,
                            onClick = { filter = idx },
                            label = { Text("$label ($count)") },
                        )
                    }
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            }

            if (!hasAny) {
                TdStateView(
                    icon = Icons.Filled.SwapVert,
                    title = "Nenhuma transferência na fila",
                    subtitle = "Envie arquivos pelo + na aba Arquivos ou baixe qualquer item para acompanhar velocidade, ETA e histórico aqui.",
                )
            } else if (filtered.isEmpty()) {
                TdStateView(
                    icon = Icons.Filled.SwapVert,
                    title = "Nada neste filtro",
                    subtitle = "Toque em \"Todas\" acima para ver as demais transferências.",
                )
            } else if (filter == 0) {
                LazyColumn(
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxSize(),
                ) {
                    if (active.isNotEmpty()) {
                        item { SectionLabel("Em andamento e na fila (${active.size})") }
                        items(
                            active.sortedWith(compareByDescending<DlItem> { it.status == DlStatus.RUNNING }.thenByDescending { it.prioritized }.thenByDescending { it.id }),
                            key = { it.id },
                        ) { d -> DownloadCard(d, speeds[d.id] ?: 0L, vm) }
                    }
                    if (failedOrPaused.isNotEmpty()) {
                        item { SectionLabel("Falhas e pausadas (${failedOrPaused.size})") }
                        items(failedOrPaused.reversed(), key = { it.id }) { d -> DownloadCard(d, 0L, vm) }
                    }
                    if (completed.isNotEmpty()) {
                        item { SectionLabel("Histórico de concluídas (${completed.size})") }
                        items(completed.reversed(), key = { it.id }) { d -> DownloadCard(d, 0L, vm) }
                    }
                }
            } else {
                LazyColumn(
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxSize(),
                ) {
                    items(filtered, key = { it.id }) { d -> DownloadCard(d, speeds[d.id] ?: 0L, vm) }
                }
            }
        }
    }

    if (showQueueConfig) {
        var upLimit by remember { mutableIntStateOf(prefs.maxConcurrentUploads) }
        var downLimit by remember { mutableIntStateOf(prefs.maxConcurrentDownloads) }
        var speedLimit by remember { mutableIntStateOf(prefs.speedLimitKbps) }

        AlertDialog(
            onDismissRequest = { showQueueConfig = false },
            title = { Text("Controle da fila") },
            text = {
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("Uploads simultâneos: $upLimit", style = MaterialTheme.typography.bodyMedium)
                    Slider(
                        value = upLimit.toFloat(),
                        onValueChange = { upLimit = it.roundToInt().coerceIn(1, 7) },
                        valueRange = 1f..7f,
                        steps = 5,
                    )
                    Text("Downloads simultâneos: $downLimit", style = MaterialTheme.typography.bodyMedium)
                    Slider(
                        value = downLimit.toFloat(),
                        onValueChange = { downLimit = it.roundToInt().coerceIn(1, 3) },
                        valueRange = 1f..3f,
                        steps = 1,
                    )
                    Text(
                        if (speedLimit == 0) "Limite de velocidade: Sem limite"
                        else "Limite de velocidade: ${fmtSize(speedLimit.toLong() * 1024L)}/s",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        val presets = listOf(0 to "Sem limite", 512 to "512 KB/s", 2048 to "2 MB/s", 5120 to "5 MB/s", 10240 to "10 MB/s")
                        items(presets) { (kbps, lbl) ->
                            FilterChip(selected = speedLimit == kbps, onClick = { speedLimit = kbps }, label = { Text(lbl) })
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        vm.setMaxConcurrentUploads(upLimit)
                        vm.setMaxConcurrentDownloads(downLimit)
                        vm.setSpeedLimitKbps(speedLimit)
                        showQueueConfig = false
                    },
                ) { Text("Aplicar") }
            },
            dismissButton = {
                TextButton(onClick = { showQueueConfig = false }) { Text("Cancelar") }
            },
        )
    }
}

@Composable
private fun SectionLabel(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 4.dp, top = 6.dp, bottom = 2.dp),
    )
}

@Composable
private fun DownloadCard(d: DlItem, bytesPerSec: Long, vm: AppViewModel) {
    val active = d.status == DlStatus.RUNNING || d.status == DlStatus.QUEUED
    val dirLabel = parentOf(d.node.path).let { if (it == "/") "Raiz" else it }
    val kindLabel = when {
        d.backupKey != null -> "Backup"
        d.kind == Kind.UP -> "Envio"
        else -> "Download"
    }
    val kindColor = when (d.kind) {
        Kind.UP -> TdPalette.AccentBlue
        Kind.DOWN -> TdPalette.SuccessGreen
    }
    val statusColor = when (d.status) {
        DlStatus.FAILED -> MaterialTheme.colorScheme.error
        DlStatus.CANCELED, DlStatus.PAUSED -> TdPalette.WarningAmber
        DlStatus.DONE -> TdPalette.SuccessGreen
        DlStatus.RUNNING, DlStatus.QUEUED -> MaterialTheme.colorScheme.primary
    }

    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        shape = RoundedCornerShape(TdRadius.md),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ListThumb(d.node, 48.dp)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Icon(
                        if (d.kind == Kind.UP) Icons.Filled.ArrowUpward else Icons.Filled.ArrowDownward,
                        contentDescription = kindLabel,
                        tint = kindColor,
                        modifier = Modifier.size(14.dp),
                    )
                    TdStatusChip(kindLabel, kindColor)
                    if (d.prioritized && active) TdStatusChip("Prioridade", TdPalette.WarningAmber)
                    Text(
                        dirLabel,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Spacer(Modifier.height(4.dp))
                Text(
                    d.node.name,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium),
                )
                if (active || d.status == DlStatus.PAUSED) {
                    val targetProgress = if (d.total > 0) (d.done.toFloat() / d.total).coerceIn(0f, 1f) else 0f
                    val animatedProgress by animateFloatAsState(targetValue = targetProgress, label = "dl_prog")
                    Spacer(Modifier.height(6.dp))
                    LinearProgressIndicator(
                        progress = { animatedProgress },
                        modifier = Modifier.fillMaxWidth().height(5.dp).clip(RoundedCornerShape(3.dp)),
                    )
                }
                Spacer(Modifier.height(4.dp))
                val partsInfo = if (d.node.parts.size > 1) " · ${d.node.parts.size} partes" else ""
                val speedText = if (d.status == DlStatus.RUNNING && bytesPerSec > 0L) " · ${fmtSpeed(bytesPerSec)}" else ""
                val etaSec = if (d.status == DlStatus.RUNNING && bytesPerSec > 0L && d.total > d.done) {
                    (d.total - d.done) / bytesPerSec
                } else 0L
                val etaText = if (etaSec > 0L) " · ~${fmtDurationSec(etaSec)}" else ""
                val statusText = when (d.status) {
                    DlStatus.QUEUED -> "Na fila · ${fmtSize(d.total)}$partsInfo"
                    DlStatus.RUNNING -> "${fmtSize(d.done)} de ${fmtSize(d.total)}$speedText$etaText$partsInfo"
                    DlStatus.PAUSED -> "Pausado (${fmtSize(d.done)} de ${fmtSize(d.total)})"
                    DlStatus.DONE -> "Concluído · ${fmtSize(d.total)}" + (d.error?.let { " · $it" } ?: "")
                    DlStatus.FAILED -> "Falhou · ${d.error ?: "erro desconhecido"}"
                    DlStatus.CANCELED -> d.error ?: "Cancelado"
                }
                Text(
                    text = statusText,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (d.status == DlStatus.FAILED) statusColor else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.width(4.dp))
            when (d.status) {
                DlStatus.QUEUED -> {
                    if (!d.prioritized && d.backupKey == null) {
                        IconButton({ vm.prioritizeTransfer(d.id) }) {
                            Icon(Icons.Filled.KeyboardDoubleArrowUp, "Priorizar", tint = MaterialTheme.colorScheme.primary)
                        }
                    }
                    IconButton({ vm.downloads.cancel(d.id) }) {
                        Icon(Icons.Filled.Close, "Cancelar")
                    }
                }
                DlStatus.RUNNING -> {
                    IconButton({ vm.pauseTransfer(d.id) }) {
                        Icon(Icons.Filled.Pause, "Pausar")
                    }
                    if (d.backupKey == null) {
                        IconButton({ vm.downloads.cancel(d.id) }) {
                            Icon(Icons.Filled.Close, "Cancelar")
                        }
                    }
                }
                DlStatus.PAUSED -> {
                    IconButton({ vm.retryDownload(d.id) }) {
                        Icon(Icons.Filled.PlayArrow, "Continuar", tint = MaterialTheme.colorScheme.primary)
                    }
                    if (d.backupKey == null) {
                        IconButton({ vm.downloads.cancel(d.id) }) {
                            Icon(Icons.Filled.Close, "Cancelar")
                        }
                    }
                }
                DlStatus.FAILED, DlStatus.CANCELED -> IconButton({ vm.retryDownload(d.id) }) {
                    Icon(Icons.Filled.Refresh, "Tentar de novo", tint = MaterialTheme.colorScheme.primary)
                }
                DlStatus.DONE -> {
                    Icon(Icons.Filled.CheckCircle, contentDescription = "Concluído", tint = TdPalette.SuccessGreen, modifier = Modifier.padding(end = 4.dp))
                    if (d.kind == Kind.DOWN && d.uri != null) {
                        IconButton({ vm.downloads.shareEvents.tryEmit(d) }) {
                            Icon(Icons.Filled.Share, "Compartilhar")
                        }
                    }
                }
            }
        }
    }
}
