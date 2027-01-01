@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)

package com.teledisco.explorer.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.DriveFileMove
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.automirrored.filled.ViewList
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.CreateNewFolder
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.FilterList
import androidx.compose.material.icons.filled.FindInPage
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.Upload
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import com.teledisco.explorer.viewer.ViewerHistoryStore
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.teledisco.explorer.AppViewModel
import com.teledisco.explorer.AppViewModel.IndexState
import com.teledisco.explorer.FileTypeFilter
import com.teledisco.explorer.ListDensity
import com.teledisco.explorer.SortMode
import com.teledisco.explorer.index.Node
import com.teledisco.explorer.index.isPlayableMedia
import com.teledisco.explorer.index.parentOf

@Composable
fun FilesScreen(vm: AppViewModel, onOpenMenu: () -> Unit = {}) {
    val state by vm.indexState.collectAsStateWithLifecycle()
    val path by vm.path.collectAsStateWithLifecycle()
    val recent by vm.recentMode.collectAsStateWithLifecycle()
    val favMode by vm.favoritesMode.collectAsStateWithLifecycle()
    val items by vm.items.collectAsStateWithLifecycle()
    val query by vm.query.collectAsStateWithLifecycle()
    val contentSearch by vm.contentSearch.collectAsStateWithLifecycle()
    val typeFilter by vm.typeFilter.collectAsStateWithLifecycle()
    val extFilter by vm.extFilter.collectAsStateWithLifecycle()
    val availableExts by vm.availableExtensions.collectAsStateWithLifecycle()
    val folderSizes by vm.folderSizes.collectAsStateWithLifecycle()
    val prefs by vm.userPrefs.collectAsStateWithLifecycle()
    val grid by vm.grid.collectAsStateWithLifecycle()
    val sort by vm.sort.collectAsStateWithLifecycle()
    val selection by vm.selection.collectAsStateWithLifecycle()
    val busy by vm.opBusy.collectAsStateWithLifecycle()
    val thumbProg by vm.thumbProgress.collectAsStateWithLifecycle()
    val offline by vm.offlineMode.collectAsStateWithLifecycle()
    val haptics = LocalHapticFeedback.current

    var searching by remember { mutableStateOf(false) }
    var sortMenu by remember { mutableStateOf(false) }
    var moreMenu by remember { mutableStateOf(false) }
    var extMenu by remember { mutableStateOf(false) }
    var selMenu by remember { mutableStateOf(false) }
    val actions = remember { ActionState() }
    val incoming by vm.incoming.collectAsStateWithLifecycle()
    val clipboard by vm.clipboard.collectAsStateWithLifecycle()
    var fabMenu by remember { mutableStateOf(false) }
    val picker = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.OpenMultipleDocuments(),
    ) { uris -> vm.upload(uris) }
    val focus = remember { FocusRequester() }
    val searchMode = query.trim().length >= 2
    val loadedIdx = (state as? IndexState.Loaded)?.index

    BackHandler(enabled = selection.isNotEmpty() || searching || recent || favMode || path != "/") {
        when {
            selection.isNotEmpty() -> vm.clearSelection()
            searching -> { searching = false; vm.query.value = "" }
            favMode -> vm.favoritesMode.value = false
            recent -> vm.recentMode.value = false
            else -> vm.up()
        }
    }

    fun onClick(n: Node) {
        when {
            selection.isNotEmpty() -> vm.toggleSelect(n)
            n.isDir -> { searching = false; vm.openFolder(n) }
            else -> vm.openUniversalFile(n, items)
        }
    }

    fun onLong(n: Node) {
        if (prefs.hapticsEnabled) haptics.performHapticFeedback(HapticFeedbackType.LongPress)
        vm.toggleSelect(n)
    }

    fun isChannelRoot(n: Node): Boolean =
        n.isDir && parentOf(n.path) == "/" && (loadedIdx?.channels?.containsKey(n.path.lowercase()) == true)

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        floatingActionButton = {
            if (selection.isEmpty() && !searching && state is IndexState.Loaded) {
                Box {
                    FloatingActionButton(
                        onClick = { fabMenu = true },
                        containerColor = MaterialTheme.colorScheme.primary,
                        contentColor = MaterialTheme.colorScheme.onPrimary,
                        shape = RoundedCornerShape(TdRadius.lg),
                    ) {
                        Icon(Icons.Filled.Add, "Adicionar")
                    }
                    DropdownMenu(fabMenu, { fabMenu = false }) {
                        DropdownMenuItem(
                            text = { Text("Enviar arquivos para esta pasta") },
                            leadingIcon = { Icon(Icons.Filled.Upload, null) },
                            onClick = { fabMenu = false; picker.launch(arrayOf("*/*")) },
                        )
                        DropdownMenuItem(
                            text = { Text(if (path == "/") "Nova pasta da raiz (cria um canal)" else "Nova pasta virtual") },
                            leadingIcon = { Icon(Icons.Filled.CreateNewFolder, null) },
                            onClick = { fabMenu = false; actions.newFolder = true },
                        )
                    }
                }
            }
        },
        topBar = {
            when {
                selection.isNotEmpty() -> TopAppBar(
                    title = { Text("${selection.size} selecionado(s)") },
                    colors = tgBarColors(),
                    navigationIcon = { IconButton({ vm.clearSelection() }) { Icon(Icons.Filled.Close, "Cancelar seleção") } },
                    actions = {
                        IconButton({ vm.downloadNodes(vm.selectedNodes()); vm.clearSelection() }) { Icon(Icons.Filled.Download, "Baixar") }
                        IconButton({ actions.delete = vm.selectedNodes() }) { Icon(Icons.Filled.Delete, "Apagar") }
                        Box {
                            IconButton({ selMenu = true }) { Icon(Icons.Filled.MoreVert, "Mais") }
                            DropdownMenu(selMenu, { selMenu = false }) {
                                val one = vm.selectedNodes().singleOrNull()
                                DropdownMenuItem(text = { Text("Selecionar tudo") }, onClick = { selMenu = false; vm.selectAll() })
                                DropdownMenuItem(
                                    text = { Text("Copiar") },
                                    leadingIcon = { Icon(Icons.Filled.ContentCopy, null) },
                                    onClick = { selMenu = false; vm.startCopy(vm.selectedNodes()) },
                                )
                                DropdownMenuItem(
                                    text = { Text("Mover") },
                                    leadingIcon = { Icon(Icons.AutoMirrored.Filled.DriveFileMove, null) },
                                    onClick = { selMenu = false; vm.startMove(vm.selectedNodes()) },
                                )
                                if (one != null) {
                                    DropdownMenuItem(
                                        text = { Text(if (one.isDir) "Compartilhar pasta…" else "Compartilhar") },
                                        onClick = {
                                            selMenu = false
                                            if (one.isDir) actions.shareFolder = one else vm.share(one)
                                        },
                                    )
                                    DropdownMenuItem(text = { Text("Renomear") }, onClick = { selMenu = false; actions.rename = one })
                                } else {
                                    DropdownMenuItem(
                                        text = { Text("Compartilhar (${selection.size} selecionados)") },
                                        onClick = {
                                            selMenu = false
                                            val sel = vm.selectedNodes()
                                            vm.clearSelection()
                                            vm.shareMultiple(sel)
                                        },
                                    )
                                }
                            }
                        }
                    },
                )
                searching -> {
                    LaunchedEffect(Unit) { focus.requestFocus() }
                    TopAppBar(
                        colors = tgBarColors(),
                        title = {
                            TextField(
                                value = query,
                                onValueChange = { vm.query.value = it },
                                placeholder = { Text("Buscar em todo o disco") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth().focusRequester(focus),
                                trailingIcon = {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        IconButton({ vm.contentSearch.value = !contentSearch }) {
                                            Icon(
                                                Icons.Filled.FindInPage,
                                                "Buscar em conteúdo em cache",
                                                tint = if (contentSearch) TdPalette.AccentBlue else Color.White.copy(alpha = 0.7f),
                                            )
                                        }
                                        if (query.isNotEmpty()) {
                                            IconButton({ vm.query.value = "" }) {
                                                Icon(Icons.Filled.Close, "Limpar busca", tint = Color.White)
                                            }
                                        }
                                    }
                                },
                                colors = TextFieldDefaults.colors(
                                    focusedContainerColor = Color.Transparent, unfocusedContainerColor = Color.Transparent,
                                    focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent,
                                    focusedTextColor = Color.White, unfocusedTextColor = Color.White, cursorColor = Color.White,
                                    focusedPlaceholderColor = Color.White.copy(alpha = 0.7f),
                                    unfocusedPlaceholderColor = Color.White.copy(alpha = 0.7f),
                                ),
                            )
                        },
                        navigationIcon = {
                            IconButton({ searching = false; vm.query.value = "" }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Fechar busca") }
                        },
                    )
                }
                else -> TopAppBar(
                    colors = tgBarColors(),
                    title = {
                        Text(
                            when {
                                favMode -> "Favoritos"
                                recent -> "Recentes"
                                path == "/" -> "TeleDrive"
                                else -> path.substringAfterLast('/')
                            },
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                    navigationIcon = {
                        if (path != "/" && !recent && !favMode) IconButton({ vm.up() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Voltar") }
                        else IconButton(onOpenMenu) { Icon(Icons.Filled.Menu, "Menu") }
                    },
                    actions = {
                        IconButton({ searching = true }) { Icon(Icons.Filled.Search, "Buscar") }
                        Box {
                            IconButton({ sortMenu = true }) { Icon(Icons.AutoMirrored.Filled.Sort, "Ordenar") }
                            DropdownMenu(sortMenu, { sortMenu = false }) {
                                listOf(
                                    SortMode.NAME to "Nome",
                                    SortMode.SIZE to "Tamanho",
                                    SortMode.DATE to "Data",
                                    SortMode.TYPE to "Tipo",
                                ).forEach { (m, label) ->
                                    DropdownMenuItem(
                                        text = { Text(if (sort == m) "✓ Ordenar por $label" else "Ordenar por $label") },
                                        onClick = { vm.setDefaultSort(m); sortMenu = false },
                                    )
                                }
                            }
                        }
                        IconButton({ vm.setDefaultGrid(!grid) }) {
                            Icon(if (grid) Icons.AutoMirrored.Filled.ViewList else Icons.Filled.GridView, "Alternar lista/grade")
                        }
                        Box {
                            IconButton({ moreMenu = true }) { Icon(Icons.Filled.MoreVert, "Mais") }
                            DropdownMenu(moreMenu, { moreMenu = false }) {
                                DropdownMenuItem(
                                    text = { Text(if (path == "/") "Nova pasta da raiz" else "Nova pasta virtual") },
                                    leadingIcon = { Icon(Icons.Filled.CreateNewFolder, null) },
                                    onClick = { moreMenu = false; actions.newFolder = true },
                                )
                                DropdownMenuItem(
                                    text = { Text(if (favMode) "Sair de Favoritos" else "Ver Favoritos (${prefs.favoritePaths.size})") },
                                    leadingIcon = { Icon(Icons.Filled.Star, null) },
                                    onClick = {
                                        moreMenu = false
                                        if (favMode) vm.favoritesMode.value = false else vm.openFavorites()
                                    },
                                )
                                DropdownMenuItem(
                                    text = { Text("Identificar duplicados") },
                                    leadingIcon = { Icon(Icons.Filled.FilterList, null) },
                                    onClick = { moreMenu = false; actions.showDuplicates = true },
                                )
                                DropdownMenuItem(
                                    text = { Text(if (prefs.showHiddenFiles) "Ocultar itens escondidos" else "Mostrar itens ocultos (${prefs.hiddenPaths.size})") },
                                    leadingIcon = { Icon(if (prefs.showHiddenFiles) Icons.Filled.VisibilityOff else Icons.Filled.Visibility, null) },
                                    onClick = { moreMenu = false; vm.setShowHiddenFiles(!prefs.showHiddenFiles) },
                                )
                                DropdownMenuItem(
                                    text = { Text("Atualizar índice") },
                                    leadingIcon = { Icon(Icons.Filled.Refresh, null) },
                                    onClick = { moreMenu = false; vm.loadIndex() },
                                )
                            }
                        }
                    },
                )
            }
        },
    ) { pad ->
        Column(Modifier.padding(pad).fillMaxSize()) {
            AnimatedVisibility(visible = offline && state is IndexState.Loaded) {
                TdOfflineBanner(onRetry = { vm.loadIndex(silent = true) })
            }
            if (!searchMode && !recent && !favMode && state is IndexState.Loaded) {
                Breadcrumb(
                    path = path,
                    channelId = loadedIdx?.channelFor(path),
                    onGo = { vm.goTo(it) },
                )
            }

            if (state is IndexState.Loaded && !searchMode) {
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainerLow),
                ) {
                    if (prefs.folderShortcuts.isNotEmpty() && path == "/" && !recent && !favMode) {
                        items(prefs.folderShortcuts.sorted()) { sp ->
                            AssistChip(
                                onClick = { vm.goTo(sp) },
                                leadingIcon = { Icon(Icons.Filled.Bookmark, null, modifier = Modifier.size(16.dp), tint = MaterialTheme.colorScheme.primary) },
                                label = { Text(sp.substringAfterLast('/')) },
                            )
                        }
                    }
                    item {
                        FilterChip(
                            selected = favMode,
                            onClick = { vm.favoritesMode.value = !favMode; if (vm.favoritesMode.value) vm.recentMode.value = false },
                            leadingIcon = { Icon(Icons.Filled.Star, null, modifier = Modifier.size(16.dp)) },
                            label = { Text("Favoritos") },
                        )
                    }
                    items(FileTypeFilter.entries) { tf ->
                        FilterChip(
                            selected = typeFilter == tf && extFilter == null,
                            onClick = { vm.extFilter.value = null; vm.typeFilter.value = tf },
                            label = { Text(tf.label) },
                        )
                    }
                    if (availableExts.isNotEmpty()) {
                        item {
                            Box {
                                FilterChip(
                                    selected = extFilter != null,
                                    onClick = { extMenu = true },
                                    leadingIcon = if (extFilter != null) {
                                        { Icon(Icons.Filled.Check, null, modifier = Modifier.size(16.dp)) }
                                    } else null,
                                    label = { Text(extFilter?.uppercase() ?: "Extensão") },
                                )
                                DropdownMenu(extMenu, { extMenu = false }) {
                                    DropdownMenuItem(
                                        text = { Text("Todas as extensões") },
                                        onClick = { vm.extFilter.value = null; extMenu = false },
                                    )
                                    availableExts.forEach { ext ->
                                        DropdownMenuItem(
                                            text = { Text(".${ext.uppercase()}") },
                                            onClick = { vm.extFilter.value = ext; extMenu = false },
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            }

            if (searchMode) {
                Surface(color = MaterialTheme.colorScheme.surfaceContainerLow) {
                    Text(
                        text = "${items.size} resultado(s) para \"${query.trim()}\"",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                    )
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            }

            AnimatedVisibility(visible = incoming.isNotEmpty(), enter = fadeIn() + expandVertically(), exit = fadeOut() + shrinkVertically()) {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
                    shape = RoundedCornerShape(TdRadius.md),
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                ) {
                    Column(Modifier.padding(14.dp)) {
                        Text(
                            "${incoming.size} arquivo(s) para enviar. Abra a pasta desejada e toque em \"Enviar aqui\".",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        Spacer(Modifier.height(8.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button({ vm.upload(incoming) }, shape = RoundedCornerShape(TdRadius.pill)) { Text("Enviar aqui") }
                            OutlinedButton({ vm.incoming.value = emptyList() }, shape = RoundedCornerShape(TdRadius.pill)) { Text("Cancelar") }
                        }
                    }
                }
            }

            AnimatedVisibility(visible = clipboard != null, enter = fadeIn() + expandVertically(), exit = fadeOut() + shrinkVertically()) {
                clipboard?.let { clip ->
                    Card(
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
                        shape = RoundedCornerShape(TdRadius.md),
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                    ) {
                        Column(Modifier.padding(14.dp)) {
                            Text(
                                "${clip.nodes.size} item(ns) pronto(s) para ${if (clip.isMove) "mover" else "copiar"}. Abra a pasta de destino e toque em \"Colar aqui\".",
                                style = MaterialTheme.typography.bodyMedium,
                            )
                            Spacer(Modifier.height(8.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Button({ vm.pasteHere() }, shape = RoundedCornerShape(TdRadius.pill)) { Text("Colar aqui") }
                                OutlinedButton({ vm.clearClipboard() }, shape = RoundedCornerShape(TdRadius.pill)) { Text("Cancelar") }
                            }
                        }
                    }
                }
            }

            AnimatedVisibility(visible = busy != null) {
                busy?.let {
                    Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainerLow)) {
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                        Text(it, Modifier.padding(horizontal = 16.dp, vertical = 6.dp), style = MaterialTheme.typography.bodySmall)
                    }
                }
            }

            AnimatedVisibility(visible = thumbProg.active) {
                val p = if (thumbProg.total > 0) thumbProg.done.toFloat() / thumbProg.total else 0f
                Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainerLow)) {
                    LinearProgressIndicator(progress = { p }, modifier = Modifier.fillMaxWidth())
                    Text(
                        "Baixando miniaturas: ${thumbProg.done}/${thumbProg.total} (${thumbProg.ok} ok)",
                        Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }

            Box(Modifier.fillMaxSize()) {
                when (val st = state) {
                    is IndexState.Idle, is IndexState.Loading -> TdStateView(
                        loading = true,
                        title = "Carregando índice do Telegram…",
                        subtitle = "Sincronizando a estrutura de pastas e canais da sua conta.",
                    )
                    is IndexState.NoChannel -> TdStateView(
                        icon = Icons.Filled.CloudOff,
                        title = "Canal \"TeleDrive\" não encontrado",
                        subtitle = "Se você já possui backups no Telegram, entre com o mesmo número. Se for a primeira vez, crie o canal para guardar o índice dos arquivos.",
                        primaryLabel = "Criar canal e começar",
                        onPrimary = { vm.createMainChannel() },
                        secondaryLabel = "Procurar de novo",
                        onSecondary = { vm.loadIndex() },
                    )
                    is IndexState.Error -> TdStateView(
                        icon = Icons.Filled.ErrorOutline,
                        isError = true,
                        title = "Não foi possível carregar o índice",
                        subtitle = st.message,
                        primaryLabel = "Tentar de novo",
                        onPrimary = { vm.loadIndex() },
                    )
                    is IndexState.Loaded -> when {
                        items.isEmpty() -> TdStateView(
                            icon = if (searchMode) Icons.Filled.Search else Icons.Filled.FolderOpen,
                            title = if (searchMode) "Nenhum resultado encontrado" else "Esta pasta está vazia",
                            subtitle = if (searchMode) "Tente buscar por outro nome ou extensão." else "Toque em + para enviar arquivos ou criar uma pasta.",
                        )
                        grid -> LazyVerticalGrid(
                            GridCells.Adaptive(prefs.thumbSize.gridMinDp.dp),
                            contentPadding = PaddingValues(10.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.fillMaxSize(),
                        ) {
                            items(items, key = { it.path }) { n ->
                                GridCell(
                                    n = n,
                                    selected = n.path in selection,
                                    isFavorite = n.path in prefs.favoritePaths,
                                    isChannelRoot = isChannelRoot(n),
                                    folderSize = if (n.isDir) folderSizes[n.path] ?: 0L else 0L,
                                    thumbSizeDp = (prefs.thumbSize.listDp + 16).dp,
                                    hideSecondary = prefs.hideSecondaryInfo,
                                    selecting = selection.isNotEmpty(),
                                    onClick = { onClick(n) },
                                    onLong = { onLong(n) },
                                    onMore = { actions.sheet = n },
                                )
                            }
                        }
                        else -> LazyColumn(
                            contentPadding = PaddingValues(vertical = 4.dp),
                            modifier = Modifier.fillMaxSize(),
                        ) {
                            items(items, key = { it.path }) { n ->
                                FileRow(
                                    n = n,
                                    selected = n.path in selection,
                                    isFavorite = n.path in prefs.favoritePaths,
                                    searchMode = searchMode || recent || favMode || typeFilter != FileTypeFilter.ALL || extFilter != null,
                                    isChannelRoot = isChannelRoot(n),
                                    folderSize = if (n.isDir) folderSizes[n.path] ?: 0L else 0L,
                                    density = prefs.listDensity,
                                    thumbSizeDp = prefs.thumbSize.listDp.dp,
                                    hideSecondary = prefs.hideSecondaryInfo,
                                    selecting = selection.isNotEmpty(),
                                    onClick = { onClick(n) },
                                    onLong = { onLong(n) },
                                    onMore = { actions.sheet = n },
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    ActionDialogs(actions, vm)
}

@Composable
private fun Breadcrumb(path: String, channelId: Long?, onGo: (String) -> Unit) {
    val segs = path.split('/').filter { it.isNotEmpty() }
    Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainerLow)) {
        LazyRow(
            Modifier.fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            item {
                val atRoot = path == "/"
                Surface(
                    onClick = { onGo("/") },
                    shape = RoundedCornerShape(TdRadius.pill),
                    color = if (atRoot) MaterialTheme.colorScheme.primaryContainer else Color.Transparent,
                ) {
                    Row(
                        Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            Icons.Filled.Home,
                            contentDescription = "Raiz",
                            tint = if (atRoot) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(
                            "TeleDrive",
                            style = MaterialTheme.typography.labelLarge,
                            color = if (atRoot) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            itemsIndexed(segs) { i, s ->
                val segPath = "/" + segs.take(i + 1).joinToString("/")
                val isCurrent = i == segs.lastIndex
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        Icons.Filled.ChevronRight,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp),
                    )
                    Surface(
                        onClick = { onGo(segPath) },
                        shape = RoundedCornerShape(TdRadius.pill),
                        color = if (isCurrent) MaterialTheme.colorScheme.primaryContainer else Color.Transparent,
                    ) {
                        Text(
                            s,
                            maxLines = 1,
                            style = MaterialTheme.typography.labelLarge,
                            color = if (isCurrent) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        )
                    }
                }
            }
            if (path != "/") {
                item {
                    Spacer(Modifier.width(6.dp))
                    TdStatusChip(
                        label = if (channelId != null) "Canal" else "Pasta virtual",
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    }
}

@Composable
private fun FileRow(
    n: Node,
    selected: Boolean,
    isFavorite: Boolean,
    searchMode: Boolean,
    isChannelRoot: Boolean,
    folderSize: Long,
    density: ListDensity,
    thumbSizeDp: Dp,
    hideSecondary: Boolean,
    selecting: Boolean,
    onClick: () -> Unit,
    onLong: () -> Unit,
    onMore: () -> Unit,
) {
    val date = fmtDate(n.mtime).let { if (it.isEmpty()) "" else " · $it" }
    val sizeSuffix = if (n.isDir && folderSize > 0L) " · ${fmtSize(folderSize)}" else ""
    val folderTag = when {
        n.isDir && isChannelRoot -> "Pasta raiz$sizeSuffix"
        n.isDir -> "Pasta$sizeSuffix"
        else -> fmtSize(n.size)
    }
    val snippet = remember(n.path) { if (!n.isDir && !hideSecondary) ViewerHistoryStore.peekSnippet(n.path) else null }
    val resumeLabel = remember(n.path) {
        if (!n.isDir && !hideSecondary) ViewerHistoryStore.getPosition(n.path)?.positionLabel?.takeIf { it.isNotBlank() } else null
    }
    val sub = buildString {
        if (searchMode) append(parentOf(n.path)).append(" · ")
        append(folderTag)
        append(date)
        if (!resumeLabel.isNullOrBlank()) append(" · Retomar: ").append(resumeLabel)
    }
    val minRowHeight = when (density) {
        ListDensity.COMPACT -> 52.dp
        ListDensity.NORMAL -> 64.dp
        ListDensity.COMFORTABLE -> 76.dp
    }
    val vPad = when (density) {
        ListDensity.COMPACT -> 4.dp
        ListDensity.NORMAL -> 8.dp
        ListDensity.COMFORTABLE -> 12.dp
    }

    Row(
        Modifier.fillMaxWidth()
            .heightIn(min = minRowHeight)
            .padding(horizontal = 8.dp, vertical = 2.dp)
            .clip(RoundedCornerShape(TdRadius.md))
            .background(if (selected) MaterialTheme.colorScheme.primaryContainer else Color.Transparent)
            .combinedClickable(onClick = onClick, onLongClick = onLong)
            .padding(start = 10.dp, end = 4.dp, top = vPad, bottom = vPad),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ListThumb(n, thumbSizeDp, isChannelRoot = isChannelRoot)
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    n.name,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodyLarge.copy(fontWeight = if (n.isDir) FontWeight.Medium else FontWeight.Normal),
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (isFavorite) {
                    Icon(Icons.Filled.Star, contentDescription = "Favorito", tint = TdPalette.WarningAmber, modifier = Modifier.size(14.dp))
                }
            }
            if (!hideSecondary) {
                Text(
                    sub,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (!snippet.isNullOrBlank()) {
                    Text(
                        snippet,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary.copy(alpha = 0.85f),
                    )
                }
            }
        }
        if (selected) {
            Icon(
                Icons.Filled.CheckCircle,
                contentDescription = "Selecionado",
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(end = 10.dp),
            )
        } else if (!selecting) {
            IconButton(onClick = onMore) {
                Icon(Icons.Filled.MoreVert, contentDescription = "Ações", tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun GridCell(
    n: Node,
    selected: Boolean,
    isFavorite: Boolean,
    isChannelRoot: Boolean,
    folderSize: Long,
    thumbSizeDp: Dp,
    hideSecondary: Boolean,
    selecting: Boolean,
    onClick: () -> Unit,
    onLong: () -> Unit,
    onMore: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(TdRadius.md),
        color = if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface,
        border = BorderStroke(
            width = if (selected) 1.5.dp else 1.dp,
            color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
        ),
        modifier = Modifier.clip(RoundedCornerShape(TdRadius.md)).combinedClickable(onClick = onClick, onLongClick = onLong),
    ) {
        Box(Modifier.fillMaxWidth()) {
            Column(
                Modifier.padding(start = 10.dp, end = 10.dp, top = 12.dp, bottom = 10.dp).fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                ListThumb(n, thumbSizeDp, isChannelRoot = isChannelRoot)
                Spacer(Modifier.height(8.dp))
                Text(
                    n.name,
                    maxLines = 2,
                    minLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center,
                    style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                )
                if (!hideSecondary) {
                    Spacer(Modifier.height(2.dp))
                    Text(
                        when {
                            n.isDir && folderSize > 0L -> fmtSize(folderSize)
                            n.isDir && isChannelRoot -> "Canal"
                            n.isDir -> "Pasta"
                            else -> fmtSize(n.size)
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            if (isFavorite && !selected) {
                Icon(
                    Icons.Filled.Star,
                    contentDescription = "Favorito",
                    tint = TdPalette.WarningAmber,
                    modifier = Modifier.align(Alignment.TopStart).padding(6.dp).size(16.dp),
                )
            }
            if (selected) {
                Icon(
                    Icons.Filled.CheckCircle,
                    contentDescription = "Selecionado",
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.align(Alignment.TopEnd).padding(6.dp).size(20.dp),
                )
            } else if (!selecting) {
                IconButton(onClick = onMore, modifier = Modifier.align(Alignment.TopEnd).size(32.dp)) {
                    Icon(
                        Icons.Filled.MoreVert,
                        contentDescription = "Ações",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }
    }
}
