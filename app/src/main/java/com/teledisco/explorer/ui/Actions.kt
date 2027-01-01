@file:OptIn(ExperimentalMaterial3Api::class)

package com.teledisco.explorer.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.DriveFileMove
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.BookmarkBorder
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.DriveFileRenameOutline
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.StarOutline
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.outlined.Info
import com.teledisco.explorer.viewer.FormatRegistry
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.teledisco.explorer.AppViewModel
import com.teledisco.explorer.backup.BackupFileVersion
import com.teledisco.explorer.index.Node
import com.teledisco.explorer.index.parentOf
import com.teledisco.explorer.tg.TdClient

class ActionState {
    var sheet by mutableStateOf<Node?>(null)
    var details by mutableStateOf<Node?>(null)
    var rename by mutableStateOf<Node?>(null)
    var delete by mutableStateOf<List<Node>?>(null)
    var newFolder by mutableStateOf(false)
    var forwardNode by mutableStateOf<Node?>(null)
    var versionsNode by mutableStateOf<Node?>(null)
    var showDuplicates by mutableStateOf(false)
    var shareFolder by mutableStateOf<Node?>(null)
}

@Composable
private fun ActionRow(icon: ImageVector, label: String, danger: Boolean = false, onClick: () -> Unit) {
    val c = if (danger) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface
    Row(
        Modifier.fillMaxWidth()
            .heightIn(min = 50.dp)
            .clickable(onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, tint = if (danger) c else MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.width(18.dp))
        Text(label, color = c, style = MaterialTheme.typography.bodyLarge)
    }
}

@Composable
fun NameDialog(title: String, initial: String, confirm: String, onConfirm: (String) -> Unit, onDismiss: () -> Unit) {
    var tf by remember {
        mutableStateOf(TextFieldValue(initial, TextRange(0, initial.substringBeforeLast('.', initial).length)))
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { OutlinedTextField(tf, { tf = it }, singleLine = true, modifier = Modifier.fillMaxWidth()) },
        confirmButton = { TextButton({ onConfirm(tf.text) }) { Text(confirm) } },
        dismissButton = { TextButton(onDismiss) { Text("Cancelar") } },
    )
}

@Composable
fun ActionDialogs(st: ActionState, vm: AppViewModel) {
    val idxState by vm.indexState.collectAsStateWithLifecycle()
    val prefs by vm.userPrefs.collectAsStateWithLifecycle()
    val folderSizes by vm.folderSizes.collectAsStateWithLifecycle()
    val idx = (idxState as? AppViewModel.IndexState.Loaded)?.index

    st.sheet?.let { n ->
        val isChannelRoot = n.isDir && parentOf(n.path) == "/" && (idx?.channels?.containsKey(n.path.lowercase()) == true)
        val isFav = n.path in prefs.favoritePaths
        val isShortcut = n.path in prefs.folderShortcuts
        val isHidden = n.path in prefs.hiddenPaths
        val versions = remember(n.path) { if (n.isDir) emptyList() else vm.versionsFor(n) }

        ModalBottomSheet(
            onDismissRequest = { st.sheet = null },
            containerColor = MaterialTheme.colorScheme.surface,
        ) {
            Row(
                Modifier.padding(horizontal = 20.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ListThumb(n, 48.dp, isChannelRoot = isChannelRoot)
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text(n.name, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium)
                    val metaText = when {
                        n.isDir && isChannelRoot -> {
                            val sz = folderSizes[n.path]?.takeIf { it > 0L }?.let { " · ${fmtSize(it)}" }.orEmpty()
                            "Pasta raiz · canal dedicado$sz"
                        }
                        n.isDir -> {
                            val sz = folderSizes[n.path]?.takeIf { it > 0L }?.let { " · ${fmtSize(it)}" }.orEmpty()
                            "Pasta virtual$sz"
                        }
                        else -> fmtSize(n.size) + (if (n.parts.size > 1) " · ${n.parts.size} partes" else "")
                    }
                    Text(
                        metaText,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        parentOf(n.path).let { if (it == "/") "Raiz" else it },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }
            HorizontalDivider(Modifier.padding(vertical = 6.dp), color = MaterialTheme.colorScheme.outlineVariant)
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 420.dp)) {
                item {
                    ActionRow(Icons.Outlined.Info, "Detalhes / Informações") { st.sheet = null; st.details = n }
                    if (!n.isDir) {
                        val fmtSpec = remember(n.path) { FormatRegistry.identify(n) }
                        ActionRow(Icons.Filled.Visibility, "Abrir no visualizador interno") {
                            st.sheet = null
                            vm.openUniversalFile(n, emptyList())
                        }
                        if (fmtSpec.convertibleTo.isNotEmpty()) {
                            val targetsLabel = fmtSpec.convertibleTo.joinToString(", ") { it.uppercase() }
                            ActionRow(Icons.Filled.SwapHoriz, "Converter para $targetsLabel") {
                                st.sheet = null
                                vm.openUniversalFile(n, emptyList(), openConvert = true)
                            }
                        }
                        ActionRow(Icons.AutoMirrored.Filled.OpenInNew, "Abrir com aplicativo…") {
                            st.sheet = null
                            vm.openWithExternalApp(n)
                        }
                    }
                    ActionRow(Icons.Filled.Download, "Baixar") { st.sheet = null; vm.downloadNodes(listOf(n)) }
                    if (!n.isDir) {
                        ActionRow(Icons.Filled.Share, "Compartilhar arquivo") { st.sheet = null; vm.share(n) }
                        ActionRow(Icons.Filled.Link, "Copiar link privado (Telegram)") {
                            st.sheet = null
                            vm.copyTelegramReference(n)
                        }
                        ActionRow(Icons.AutoMirrored.Filled.Send, "Enviar para usuário/chat no Telegram") {
                            st.sheet = null
                            st.forwardNode = n
                        }
                    } else {
                        ActionRow(Icons.Filled.Share, "Compartilhar pasta…") {
                            st.sheet = null
                            st.shareFolder = n
                        }
                    }
                    ActionRow(
                        if (isFav) Icons.Filled.Star else Icons.Filled.StarOutline,
                        if (isFav) "Remover dos favoritos" else "Adicionar aos favoritos",
                    ) {
                        st.sheet = null
                        vm.toggleFavorite(n.path)
                    }
                    if (n.isDir) {
                        ActionRow(
                            if (isShortcut) Icons.Filled.Bookmark else Icons.Filled.BookmarkBorder,
                            if (isShortcut) "Remover atalho da pasta" else "Criar atalho para esta pasta",
                        ) {
                            st.sheet = null
                            vm.toggleFolderShortcut(n.path)
                        }
                    }
                    if (versions.isNotEmpty()) {
                        ActionRow(Icons.Filled.History, "Histórico de versões (${versions.size})") {
                            st.sheet = null
                            st.versionsNode = n
                        }
                    }
                    ActionRow(
                        if (isHidden) Icons.Filled.Visibility else Icons.Filled.VisibilityOff,
                        if (isHidden) "Exibir na lista principal" else "Ocultar da lista principal",
                    ) {
                        st.sheet = null
                        vm.toggleHidden(n.path)
                    }
                    ActionRow(Icons.Filled.ContentCopy, "Copiar para…") { st.sheet = null; vm.startCopy(listOf(n)) }
                    ActionRow(Icons.AutoMirrored.Filled.DriveFileMove, "Mover para…") { st.sheet = null; vm.startMove(listOf(n)) }
                    ActionRow(Icons.Filled.DriveFileRenameOutline, "Renomear") { st.sheet = null; st.rename = n }
                    ActionRow(Icons.Filled.Delete, if (isChannelRoot) "Apagar pasta e canal" else "Apagar", danger = true) {
                        st.sheet = null
                        st.delete = listOf(n)
                    }
                    Spacer(Modifier.height(20.dp))
                }
            }
        }
    }

    st.details?.let { n ->
        Dialog(
            onDismissRequest = { st.details = null },
            properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
        ) {
            FileDetailsOverlay(
                node = n,
                channelId = idx?.channelFor(n.path),
                onClose = { st.details = null },
            )
        }
    }

    st.forwardNode?.let { n ->
        ForwardTelegramDialog(
            node = n,
            vm = vm,
            onDismiss = { st.forwardNode = null },
        )
    }

    st.versionsNode?.let { n ->
        VersionHistoryDialog(
            node = n,
            versions = vm.versionsFor(n),
            onDownload = { v -> st.versionsNode = null; vm.downloadVersion(n, v) },
            onDismiss = { st.versionsNode = null },
        )
    }

    if (st.showDuplicates) {
        DuplicatesDialog(
            vm = vm,
            onDelete = { node -> st.showDuplicates = false; st.delete = listOf(node) },
            onDismiss = { st.showDuplicates = false },
        )
    }

    st.rename?.let { n ->
        NameDialog("Renomear", n.name, "Renomear", { st.rename = null; vm.rename(n, it) }, { st.rename = null })
    }

    st.shareFolder?.let { folder ->
        AlertDialog(
            onDismissRequest = { st.shareFolder = null },
            title = { Text("Compartilhar \"${folder.name}\"") },
            text = {
                Text(
                    "Escolha como deseja compartilhar os arquivos desta pasta e suas subpastas:",
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        st.shareFolder = null
                        vm.shareFolderAsZip(folder)
                    },
                ) { Text("Compartilhar como ZIP") }
            },
            dismissButton = {
                Row {
                    TextButton(
                        onClick = {
                            st.shareFolder = null
                            vm.shareFolderCollection(folder)
                        },
                    ) { Text("Como coleção") }
                    TextButton(onClick = { st.shareFolder = null }) { Text("Cancelar") }
                }
            },
        )
    }

    if (st.newFolder) {
        NameDialog("Nova pasta", "", "Criar", { st.newFolder = false; vm.createFolder(it) }, { st.newFolder = false })
    }

    st.delete?.let { nodes ->
        val rootDir = nodes.singleOrNull()?.takeIf {
            it.isDir && parentOf(it.path) == "/" && (idx?.channels?.containsKey(it.path.lowercase()) == true)
        }
        if (rootDir != null) {
            RootDeleteDialog(rootDir.name, vm.deleteInfo(nodes).first, { st.delete = null; vm.deleteNodes(nodes) }, { st.delete = null })
            return@let
        }
        val (files, msgs) = vm.deleteInfo(nodes)
        val what = if (nodes.size == 1) "\"${nodes[0].name}\"" else "${nodes.size} itens"
        AlertDialog(
            onDismissRequest = { st.delete = null },
            title = { Text("Apagar $what?") },
            text = {
                Text(
                    "$files arquivo(s) ($msgs mensagem(ns) no Telegram) vão para a lixeira do app e ficam lá por ${prefs.trashRetentionDays} dia(s). " +
                        "As mensagens no Telegram só são removidas se você esvaziar da lixeira.",
                )
            },
            confirmButton = {
                TextButton({ st.delete = null; vm.deleteNodes(nodes) }) {
                    Text("Mover para a lixeira", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton({ st.delete = null }) { Text("Cancelar") } },
        )
    }
}

@Composable
private fun ForwardTelegramDialog(node: Node, vm: AppViewModel, onDismiss: () -> Unit) {
    var chats by remember { mutableStateOf<List<TdClient.TelegramChatTarget>?>(null) }
    LaunchedEffect(node.path) {
        chats = vm.listShareableTelegramChats()
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Enviar no Telegram") },
        text = {
            val list = chats
            when {
                list == null -> Box(Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(Modifier.size(28.dp))
                }
                list.isEmpty() -> Text("Nenhuma conversa disponível no momento (verifique a conexão).")
                else -> LazyColumn(Modifier.fillMaxWidth().heightIn(max = 300.dp)) {
                    items(list, key = { it.chatId }) { c ->
                        Column(
                            Modifier
                                .fillMaxWidth()
                                .clickable {
                                    onDismiss()
                                    vm.forwardToTelegramChat(node, c.chatId, c.title)
                                }
                                .padding(vertical = 8.dp, horizontal = 4.dp),
                        ) {
                            Text(c.title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyLarge)
                            Text(c.kindLabel, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text("Fechar") } },
    )
}

@Composable
private fun VersionHistoryDialog(
    node: Node,
    versions: List<BackupFileVersion>,
    onDownload: (BackupFileVersion) -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Versões de ${node.name}") },
        text = {
            if (versions.isEmpty()) {
                Text("Nenhuma versão anterior arquivada.")
            } else {
                LazyColumn(Modifier.fillMaxWidth().heightIn(max = 280.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(versions.reversed(), key = { it.sha256 }) { v ->
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text("Modificado em ${fmtDate(v.mtimeMs).ifEmpty { "data desconhecida" }}", style = MaterialTheme.typography.bodyMedium)
                                Text(
                                    "${fmtSize(v.size)} · SHA ${v.sha256.take(10)}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            TextButton(onClick = { onDownload(v) }) { Text("Baixar") }
                        }
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text("Fechar") } },
    )
}

@Composable
private fun DuplicatesDialog(
    vm: AppViewModel,
    onDelete: (Node) -> Unit,
    onDismiss: () -> Unit,
) {
    val groups = remember { vm.findDuplicatesInIndex() }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Arquivos duplicados no índice") },
        text = {
            if (groups.isEmpty()) {
                Text("Nenhuma duplicata encontrada no catálogo atual.")
            } else {
                LazyColumn(Modifier.fillMaxWidth().heightIn(max = 340.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    items(groups.take(50)) { g ->
                        Column(Modifier.fillMaxWidth()) {
                            Text(
                                "${g.reason} · ${fmtSize(g.size)}",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary,
                            )
                            g.nodes.forEach { n ->
                                Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        n.path,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        style = MaterialTheme.typography.bodySmall,
                                        modifier = Modifier.weight(1f),
                                    )
                                    TextButton(onClick = { onDelete(n) }) {
                                        Text("Apagar", color = MaterialTheme.colorScheme.error)
                                    }
                                }
                            }
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        }
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text("Fechar") } },
    )
}

@Composable
private fun RootDeleteDialog(name: String, files: Int, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    var typed by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Apagar a pasta \"$name\"?") },
        text = {
            Column {
                Text(
                    "Isso apaga o canal do Telegram e TODOS os $files arquivo(s) dentro dele. " +
                        "Não passa pela lixeira e não dá para desfazer.",
                )
                Spacer(Modifier.height(12.dp))
                OutlinedTextField(typed, { typed = it }, singleLine = true, label = { Text("Digite o nome da pasta para confirmar") }, modifier = Modifier.fillMaxWidth())
            }
        },
        confirmButton = {
            TextButton(onConfirm, enabled = typed == name) { Text("Apagar de vez", color = MaterialTheme.colorScheme.error) }
        },
        dismissButton = { TextButton(onDismiss) { Text("Cancelar") } },
    )
}
