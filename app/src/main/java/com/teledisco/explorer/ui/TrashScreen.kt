@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)

package com.teledisco.explorer.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteForever
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.RestoreFromTrash
import androidx.compose.material.icons.filled.SelectAll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.teledisco.explorer.AppViewModel
import com.teledisco.explorer.TrashEntry

@Composable
fun TrashScreen(vm: AppViewModel) {
    val list by vm.trash.collectAsStateWithLifecycle()
    val prefs by vm.userPrefs.collectAsStateWithLifecycle()
    var selectedIds by remember { mutableStateOf<Set<Long>>(emptySet()) }
    var confirmTargets by remember { mutableStateOf<List<TrashEntry>?>(null) }

    BackHandler {
        if (selectedIds.isNotEmpty()) selectedIds = emptySet() else vm.settingsPage.value = null
    }

    val retentionDays = prefs.trashRetentionDays
    val keepMs = retentionDays.toLong() * 24L * 3600L * 1000L

    Scaffold(
        topBar = {
            if (selectedIds.isNotEmpty()) {
                TopAppBar(
                    title = { Text("${selectedIds.size} selecionado(s)") },
                    colors = tgBarColors(),
                    navigationIcon = {
                        IconButton({ selectedIds = emptySet() }) {
                            Icon(Icons.Filled.Close, "Cancelar seleção")
                        }
                    },
                    actions = {
                        IconButton({ selectedIds = list.map { it.id }.toSet() }) {
                            Icon(Icons.Filled.SelectAll, "Selecionar tudo")
                        }
                        IconButton({
                            confirmTargets = list.filter { it.id in selectedIds }
                        }) {
                            Icon(Icons.Filled.DeleteForever, "Apagar selecionados de vez")
                        }
                    },
                )
            } else {
                TopAppBar(
                    title = { Text("Lixeira") },
                    colors = tgBarColors(),
                    navigationIcon = {
                        IconButton({ vm.settingsPage.value = null }) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, "Voltar")
                        }
                    },
                    actions = {
                        if (list.isNotEmpty()) {
                            IconButton({ confirmTargets = list }) {
                                Icon(Icons.Filled.DeleteSweep, "Esvaziar lixeira")
                            }
                        }
                    },
                )
            }
        },
    ) { pad ->
        if (list.isEmpty()) {
            TdStateView(
                icon = Icons.Filled.DeleteOutline,
                title = "A lixeira está vazia",
                subtitle = "Arquivos e pastas apagados saem apenas do catálogo por $retentionDays dia(s) antes da remoção no Telegram.",
                modifier = Modifier.padding(pad),
            )
        } else {
            LazyColumn(
                modifier = Modifier.padding(pad).fillMaxSize(),
                contentPadding = PaddingValues(TdSpace.lg),
                verticalArrangement = Arrangement.spacedBy(TdSpace.sm),
            ) {
                item {
                    Text(
                        "Os itens permanecem $retentionDays dia(s) no Telegram antes da exclusão automática. Toque e segure para selecionar vários.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(bottom = TdSpace.sm),
                    )
                }
                items(list.sortedByDescending { it.deletedAt }, key = { it.id }) { e ->
                    val days = ((keepMs - (System.currentTimeMillis() - e.deletedAt)) / 86_400_000L).coerceAtLeast(0)
                    val isSelected = e.id in selectedIds
                    Card(
                        shape = RoundedCornerShape(TdRadius.lg),
                        colors = CardDefaults.cardColors(
                            containerColor = if (isSelected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface,
                        ),
                        border = if (isSelected) BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary) else null,
                        modifier = Modifier.fillMaxWidth().combinedClickable(
                            onClick = {
                                if (selectedIds.isNotEmpty()) {
                                    selectedIds = if (isSelected) selectedIds - e.id else selectedIds + e.id
                                }
                            },
                            onLongClick = {
                                selectedIds = if (isSelected) selectedIds - e.id else selectedIds + e.id
                            },
                        ),
                    ) {
                        Column(Modifier.padding(14.dp)) {
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                if (isSelected) {
                                    Icon(Icons.Filled.CheckCircle, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(8.dp))
                                }
                                Text(
                                    e.label,
                                    style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                Spacer(Modifier.width(TdSpace.sm))
                                TdStatusChip(
                                    label = "${days}d restantes",
                                    color = if (days <= 3L) TdPalette.BadgeRed else TdPalette.WarningAmber,
                                )
                            }
                            Spacer(Modifier.height(4.dp))
                            Text(
                                "${e.files.size} arquivo(s) · ${fmtSize(e.files.sumOf { it.size })}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Spacer(Modifier.height(10.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(TdSpace.sm)) {
                                OutlinedButton(onClick = { vm.restoreTrash(e) }) {
                                    Icon(Icons.Filled.RestoreFromTrash, null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text("Restaurar")
                                }
                                TextButton(
                                    onClick = { confirmTargets = listOf(e) },
                                    colors = ButtonDefaults.textButtonColors(contentColor = TdPalette.BadgeRed),
                                ) {
                                    Icon(Icons.Filled.DeleteForever, null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text("Apagar de vez")
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    confirmTargets?.let { targets ->
        val totalFiles = targets.sumOf { it.files.size }
        val totalMsgs = targets.sumOf { e -> e.files.sumOf { it.parts.size } }
        AlertDialog(
            onDismissRequest = { confirmTargets = null },
            title = {
                Text(if (targets.size == 1) "Apagar \"${targets[0].label}\" de vez?" else "Apagar ${targets.size} item(ns) definitivamente?")
            },
            text = {
                Text(
                    "Esta ação excluirá $totalFiles arquivo(s) ($totalMsgs mensagem(ns)) diretamente do Telegram e não poderá ser desfeita.",
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmTargets = null
                        selectedIds = emptySet()
                        vm.purgeTrashMany(targets)
                    },
                    colors = ButtonDefaults.textButtonColors(contentColor = TdPalette.BadgeRed),
                ) {
                    Text("Apagar definitivamente", fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmTargets = null }) { Text("Cancelar") }
            },
        )
    }
}
