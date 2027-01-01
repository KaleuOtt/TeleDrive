@file:OptIn(ExperimentalMaterial3Api::class)

package com.teledisco.explorer.viewer

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.teledisco.explorer.ui.TdPalette
import com.teledisco.explorer.ui.TdRadius
import com.teledisco.explorer.ui.TdStatusChip
import com.teledisco.explorer.ui.tgBarColors

@Composable
fun SupportMatrixDialog(onDismiss: () -> Unit) {
    var selectedKind by remember { mutableStateOf<ViewerKind?>(null) }
    val specs = remember(selectedKind) {
        if (selectedKind == null) FormatRegistry.allSpecs
        else FormatRegistry.allSpecs.filter { it.kind == selectedKind }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        Scaffold(
            topBar = {
                TopAppBar(
                    title = { Text("Matriz de Formatos Suportados") },
                    colors = tgBarColors(),
                    navigationIcon = {
                        IconButton(onDismiss) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, "Fechar")
                        }
                    },
                )
            },
        ) { pad ->
            Column(Modifier.padding(pad).fillMaxSize()) {
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    item {
                        FilterChip(selected = selectedKind == null, onClick = { selectedKind = null }, label = { Text("Todos (${FormatRegistry.allSpecs.size})") })
                    }
                    items(ViewerKind.entries) { kind ->
                        val count = FormatRegistry.allSpecs.count { it.kind == kind }
                        if (count > 0) {
                            FilterChip(
                                selected = selectedKind == kind,
                                onClick = { selectedKind = kind },
                                label = { Text("${kind.label} ($count)") },
                            )
                        }
                    }
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                LazyColumn(
                    contentPadding = PaddingValues(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxSize(),
                ) {
                    items(specs, key = { it.ext }) { s ->
                        Card(
                            shape = RoundedCornerShape(TdRadius.md),
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                        ) {
                            Column(Modifier.fillMaxWidth().padding(12.dp)) {
                                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        ".${s.ext.uppercase()} · ${s.label}",
                                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                        modifier = Modifier.weight(1f),
                                    )
                                    TdStatusChip(s.kind.label, TdPalette.AccentBlue)
                                }
                                Spacer(Modifier.height(4.dp))
                                Text("Visualizador: ${s.viewerName}", style = MaterialTheme.typography.bodySmall)
                                Text("Abertura: ${s.openMethod}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                if (s.convertibleTo.isNotEmpty()) {
                                    Text(
                                        "Conversões: ${s.convertibleTo.joinToString(", ") { it.uppercase() }}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = TdPalette.SuccessGreen,
                                    )
                                }
                                Text(
                                    "Limitações: ${s.limitations}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = TdPalette.WarningAmber,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
