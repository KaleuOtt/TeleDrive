package com.teledisco.explorer.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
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
import androidx.compose.material.icons.filled.Analytics
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.CloudQueue
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.NavigationDrawerItem
import androidx.compose.material3.NavigationDrawerItemDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.teledisco.explorer.AppViewModel
import com.teledisco.explorer.BuildConfig
import com.teledisco.explorer.Tab

@Composable
fun DriveDrawerSheet(vm: AppViewModel, onClose: () -> Unit) {
    val tab by vm.tab.collectAsStateWithLifecycle()
    val settingsPage by vm.settingsPage.collectAsStateWithLifecycle()
    val stats by vm.indexStats.collectAsStateWithLifecycle()
    val trash by vm.trash.collectAsStateWithLifecycle()
    val indexState by vm.indexState.collectAsStateWithLifecycle()
    val destStatus by vm.localStorageStatus.collectAsStateWithLifecycle()
    val rev = (indexState as? AppViewModel.IndexState.Loaded)?.index?.rev

    ModalDrawerSheet(
        modifier = Modifier.width(312.dp),
        drawerContainerColor = MaterialTheme.colorScheme.surface,
    ) {
        Column(
            Modifier.verticalScroll(rememberScrollState()).padding(vertical = TdSpace.sm),
        ) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        Icons.Filled.Cloud,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(22.dp),
                    )
                }
                Spacer(Modifier.width(TdSpace.md))
                Column(Modifier.weight(1f)) {
                    Text(
                        "TeleDrive",
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        "Nuvem pessoal no Telegram · v${BuildConfig.VERSION_NAME}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            DrawerGroupLabel("Gerenciar")

            DrawerEntry(
                icon = Icons.Filled.Analytics,
                label = "Dashboard / Resumo",
                selected = tab == Tab.DASHBOARD,
                onClick = { vm.openTab(Tab.DASHBOARD); onClose() },
            )
            DrawerEntry(
                icon = Icons.Filled.Settings,
                label = "Configurações",
                selected = tab == Tab.SETTINGS && settingsPage == null,
                onClick = { vm.openTab(Tab.SETTINGS); vm.settingsPage.value = null; onClose() },
            )
            DrawerEntry(
                icon = Icons.Filled.DeleteOutline,
                label = "Lixeira",
                badge = if (trash.isNotEmpty()) "${trash.size}" else null,
                selected = tab == Tab.SETTINGS && settingsPage == "trash",
                onClick = { vm.openTab(Tab.SETTINGS); vm.settingsPage.value = "trash"; onClose() },
            )
            DrawerEntry(
                icon = Icons.Filled.Refresh,
                label = "Atualizar índice",
                badge = rev?.let { "r$it" },
                selected = false,
                onClick = { vm.loadIndex(); onClose() },
            )

            Spacer(Modifier.height(TdSpace.md))
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Spacer(Modifier.height(TdSpace.md))

            // Painel de armazenamento indexado com barra de progresso em relação a 1 PB
            Card(
                shape = RoundedCornerShape(TdRadius.lg),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 4.dp),
            ) {
                Column(Modifier.fillMaxWidth().padding(14.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            Icons.Filled.CloudQueue,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(20.dp),
                        )
                        Spacer(Modifier.width(TdSpace.sm))
                        Text(
                            "Armazenamento indexado",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                    Spacer(Modifier.height(TdSpace.sm))
                    val fraction = if (stats.usedBytes <= 0L) 0f
                    else (stats.usedBytes.toDouble() / TOTAL_STORAGE_BYTES.toDouble()).toFloat().coerceIn(0.01f, 1f)
                    LinearProgressIndicator(
                        progress = { fraction },
                        modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp)),
                        color = MaterialTheme.colorScheme.primary,
                        trackColor = MaterialTheme.colorScheme.surfaceVariant,
                    )
                    Spacer(Modifier.height(TdSpace.sm))
                    Text(
                        "${fmtSize(stats.usedBytes)} de 1 PB usados (${fmtStoragePercent(stats.usedBytes)})",
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        "${stats.fileCount} arquivo(s) · ${stats.dirCount} pasta(s) · ${stats.channelCount} canal(is)",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (stats.photoCount > 0 || stats.videoCount > 0) {
                        Text(
                            "${stats.photoCount} foto(s) · ${stats.videoCount} vídeo(s)",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (destStatus.availableBytes >= 0) {
                        Spacer(Modifier.height(TdSpace.xs))
                        Text(
                            "Espaço livre local (${destStatus.label}): ${fmtSize(destStatus.availableBytes)}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Spacer(Modifier.height(TdSpace.md))
                    OutlinedButton(
                        onClick = { vm.clearTelegramCache(); onClose() },
                        shape = RoundedCornerShape(TdRadius.pill),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("Limpar cache temporário")
                    }
                }
            }
            Spacer(Modifier.height(TdSpace.md))
        }
    }
}

@Composable
private fun DrawerGroupLabel(title: String) {
    Text(
        title,
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 24.dp, top = TdSpace.md, bottom = TdSpace.xs),
    )
}

@Composable
private fun DrawerEntry(
    icon: ImageVector,
    label: String,
    badge: String? = null,
    urgentBadge: Boolean = false,
    selected: Boolean,
    onClick: () -> Unit,
) {
    NavigationDrawerItem(
        icon = { Icon(icon, contentDescription = null) },
        label = { Text(label, style = MaterialTheme.typography.bodyMedium) },
        badge = badge?.let { text ->
            {
                if (urgentBadge) {
                    Surface(
                        shape = RoundedCornerShape(TdRadius.pill),
                        color = TdPalette.BadgeRed,
                    ) {
                        Text(
                            text,
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = Color.White,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                        )
                    }
                } else {
                    Text(
                        text,
                        style = MaterialTheme.typography.labelMedium,
                        color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        },
        selected = selected,
        onClick = onClick,
        shape = RoundedCornerShape(TdRadius.pill),
        modifier = Modifier.padding(NavigationDrawerItemDefaults.ItemPadding),
        colors = NavigationDrawerItemDefaults.colors(
            selectedContainerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.72f),
            selectedIconColor = MaterialTheme.colorScheme.primary,
            selectedTextColor = MaterialTheme.colorScheme.onPrimaryContainer,
        ),
    )
}
