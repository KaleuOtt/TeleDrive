@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)

package com.teledisco.explorer.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.DriveFileMove
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Photo
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.SelectAll
import androidx.compose.material.icons.filled.Slideshow
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.StarOutline
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.teledisco.explorer.AppViewModel
import com.teledisco.explorer.AppViewModel.IndexState
import com.teledisco.explorer.index.Album
import com.teledisco.explorer.index.Node
import com.teledisco.explorer.index.isAudio
import com.teledisco.explorer.index.isImage
import com.teledisco.explorer.index.isVideo
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun GalleryScreen(vm: AppViewModel, onOpenMenu: () -> Unit = {}) {
    val albums by vm.albums.collectAsStateWithLifecycle()
    val open by vm.galleryOpen.collectAsStateWithLifecycle()
    val state by vm.indexState.collectAsStateWithLifecycle()
    val selection by vm.selection.collectAsStateWithLifecycle()
    val thumbProg by vm.thumbProgress.collectAsStateWithLifecycle()
    val offline by vm.offlineMode.collectAsStateWithLifecycle()
    val prefs by vm.userPrefs.collectAsStateWithLifecycle()
    val actions = remember { ActionState() }
    val album = albums.firstOrNull { it.key == open }
    var filter by remember(album?.key) { mutableIntStateOf(0) }
    var albumGridFilter by remember { mutableIntStateOf(0) }
    var selMenu by remember { mutableStateOf(false) }

    val shown = remember(album, filter) {
        if (album == null) emptyList()
        else when (filter) {
            1 -> album.items.filter { it.isImage() }
            2 -> album.items.filter { it.isVideo() }
            3 -> album.items.filter { it.isAudio() }
            else -> album.items
        }
    }

    val filteredAlbums = remember(albums, albumGridFilter, prefs.favoriteAlbums) {
        when (albumGridFilter) {
            1 -> albums.filter { a -> a.key != "*videos" && a.key != "*audios" && a.items.any { it.isImage() } }
            2 -> albums.filter { a -> a.key != "*photos" && a.key != "*audios" && a.items.any { it.isVideo() } }
            3 -> albums.filter { a -> a.key != "*photos" && a.key != "*videos" && a.items.any { it.isAudio() } }
            4 -> albums.filter { a -> a.key in prefs.favoriteAlbums }
            else -> albums
        }
    }

    BackHandler(enabled = selection.isNotEmpty() || album != null) {
        when {
            selection.isNotEmpty() -> vm.clearSelection()
            else -> {
                vm.clearSelection()
                vm.galleryOpen.value = null
            }
        }
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            if (selection.isNotEmpty() && album != null) {
                TopAppBar(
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
                                DropdownMenuItem(
                                    text = { Text("Selecionar tudo") },
                                    onClick = { selMenu = false; vm.selectPaths(shown.map { it.path }) },
                                )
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
                                    DropdownMenuItem(text = { Text("Compartilhar") }, onClick = { selMenu = false; vm.share(one) })
                                    DropdownMenuItem(text = { Text("Renomear") }, onClick = { selMenu = false; actions.rename = one })
                                }
                            }
                        }
                    },
                )
            } else {
                TopAppBar(
                    title = { Text(album?.title ?: "Galeria", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    colors = tgBarColors(),
                    navigationIcon = {
                        if (album != null) IconButton({ vm.clearSelection(); vm.galleryOpen.value = null }) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, "Voltar")
                        } else {
                            IconButton(onOpenMenu) { Icon(Icons.Filled.Menu, "Menu") }
                        }
                    },
                    actions = {
                        if (album != null) {
                            val favAlbum = album.key in prefs.favoriteAlbums
                            if (shown.any { it.isImage() } && shown.size > 1) {
                                IconButton({ vm.openViewer(shown.first(), shown, startSlideshow = true) }) {
                                    Icon(Icons.Filled.Slideshow, "Apresentação de slides")
                                }
                            }
                            IconButton({ vm.toggleFavoriteAlbum(album.key) }) {
                                Icon(
                                    if (favAlbum) Icons.Filled.Star else Icons.Filled.StarOutline,
                                    "Álbum favorito",
                                    tint = if (favAlbum) TdPalette.WarningAmber else Color.White,
                                )
                            }
                        }
                        if (state is IndexState.Loaded) {
                            IconButton({
                                if (album != null) vm.forceDownloadThumbs(shown, "álbum")
                                else vm.forceDownloadThumbs(null, "galeria")
                            }) {
                                Icon(
                                    if (thumbProg.active) Icons.Filled.Close else Icons.Filled.Photo,
                                    if (thumbProg.active) "Parar download de miniaturas" else "Forçar baixar miniaturas",
                                )
                            }
                        }
                        if (album != null && shown.isNotEmpty()) {
                            IconButton({ vm.selectPaths(shown.map { it.path }) }) {
                                Icon(Icons.Filled.SelectAll, "Selecionar tudo")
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
                when {
                    state is IndexState.Loading || state is IndexState.Idle -> TdStateView(
                        loading = true,
                        title = "Carregando galeria…",
                        subtitle = "Indexando fotos, vídeos e áudios da sua nuvem.",
                    )
                    state !is IndexState.Loaded -> TdStateView(
                        icon = Icons.Filled.PhotoLibrary,
                        title = "Galeria indisponível",
                        subtitle = "Verifique a conexão com o canal principal na aba Arquivos.",
                    )
                    albums.isEmpty() -> TdStateView(
                        icon = Icons.Filled.PhotoLibrary,
                        title = "Nenhuma mídia encontrada",
                        subtitle = "Suas fotos, vídeos e áudios enviados ao TeleDrive aparecem organizados em álbuns aqui.",
                    )
                    album == null -> Column(Modifier.fillMaxSize()) {
                        LazyRow(
                            Modifier.fillMaxWidth(),
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            val chips = listOf("Tudo", "Fotos", "Vídeos", "Áudios", "Favoritos")
                            itemsIndexed(chips) { i, label ->
                                FilterChip(
                                    selected = albumGridFilter == i,
                                    onClick = { albumGridFilter = i },
                                    label = { Text(label) },
                                )
                            }
                        }
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        if (filteredAlbums.isEmpty()) {
                            TdStateView(
                                icon = Icons.Filled.PhotoLibrary,
                                title = "Nenhum álbum neste filtro",
                                subtitle = "Toque na estrela dentro de um álbum para marcá-lo como favorito.",
                            )
                        } else {
                            AlbumGrid(
                                albums = filteredAlbums,
                                favKeys = prefs.favoriteAlbums,
                                onToggleFav = { vm.toggleFavoriteAlbum(it) },
                                onOpen = {
                                    vm.clearSelection()
                                    vm.galleryOpen.value = it.key
                                },
                            )
                        }
                    }
                    else -> AlbumContent(
                        album = album,
                        shown = shown,
                        columns = prefs.thumbSize.galleryCols,
                        filter = filter,
                        onFilter = { filter = it },
                        selection = selection,
                        onTap = { n, list ->
                            if (selection.isNotEmpty()) vm.toggleSelect(n) else vm.openViewer(n, list)
                        },
                        onLongTap = { vm.toggleSelect(it) },
                    )
                }
            }
        }
    }
    ActionDialogs(actions, vm)
}

@Composable
private fun AlbumGrid(
    albums: List<Album>,
    favKeys: Set<String>,
    onToggleFav: (String) -> Unit,
    onOpen: (Album) -> Unit,
) {
    LazyVerticalGrid(
        GridCells.Fixed(2),
        contentPadding = PaddingValues(14.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier.fillMaxSize(),
    ) {
        items(albums, key = { it.key }) { a ->
            val photoCount = a.items.count { it.isImage() }
            val videoCount = a.items.count { it.isVideo() }
            val audioCount = a.items.count { it.isAudio() }
            val isFav = a.key in favKeys
            val sub = buildList {
                if (photoCount > 0) add("$photoCount foto(s)")
                if (videoCount > 0) add("$videoCount vídeo(s)")
                if (audioCount > 0) add("$audioCount áudio(s)")
            }.joinToString(" · ")
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                shape = RoundedCornerShape(TdRadius.md),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                modifier = Modifier.clip(RoundedCornerShape(TdRadius.md)).clickable { onOpen(a) },
            ) {
                Box(Modifier.fillMaxWidth()) {
                    Column(Modifier.fillMaxWidth()) {
                        AlbumCover(a)
                        Column(Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
                            Text(
                                a.title,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                style = MaterialTheme.typography.titleSmall,
                            )
                            Spacer(Modifier.height(2.dp))
                            Text(
                                sub.ifEmpty { "${a.items.size} itens" },
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    Surface(
                        shape = CircleShape,
                        color = Color(0x88121D27),
                        modifier = Modifier.align(Alignment.TopEnd).padding(6.dp).size(30.dp),
                    ) {
                        IconButton(onClick = { onToggleFav(a.key) }, modifier = Modifier.fillMaxSize()) {
                            Icon(
                                if (isFav) Icons.Filled.Star else Icons.Filled.StarOutline,
                                "Favoritar álbum",
                                tint = if (isFav) TdPalette.WarningAmber else Color.White,
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AlbumCover(a: Album) {
    val cells = a.items.take(4)
    if (cells.size == 1) {
        MediaThumb(cells[0], Modifier.fillMaxWidth().aspectRatio(1.25f), 0.dp, showBadge = false)
        return
    }
    Column(
        Modifier.fillMaxWidth().aspectRatio(1.25f),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        for (r in 0..1) {
            Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                for (c in 0..1) {
                    val n = cells.getOrNull(r * 2 + c)
                    if (n != null) MediaThumb(n, Modifier.weight(1f).fillMaxHeight(), 0.dp, showBadge = false)
                    else Box(Modifier.weight(1f).fillMaxHeight().background(MaterialTheme.colorScheme.surfaceVariant)) {}
                }
            }
        }
    }
}

private val MONTH_FMT = SimpleDateFormat("MMMM 'de' yyyy", Locale("pt", "BR"))

@Composable
private fun AlbumContent(
    album: Album,
    shown: List<Node>,
    columns: Int,
    filter: Int,
    onFilter: (Int) -> Unit,
    selection: Set<String>,
    onTap: (Node, List<Node>) -> Unit,
    onLongTap: (Node) -> Unit,
) {
    val showChips = album.key != "*photos" && album.key != "*videos" && album.key != "*audios"
    val photoCount = remember(album) { album.items.count { it.isImage() } }
    val videoCount = remember(album) { album.items.count { it.isVideo() } }
    val audioCount = remember(album) { album.items.count { it.isAudio() } }

    val grouped = remember(shown) {
        shown.groupBy { n ->
            if (n.mtime > 0L) MONTH_FMT.format(Date(n.mtime)).replaceFirstChar { it.uppercase() }
            else "Sem data"
        }
    }

    LazyVerticalGrid(
        GridCells.Fixed(columns.coerceIn(2, 4)),
        horizontalArrangement = Arrangement.spacedBy(3.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp),
        modifier = Modifier.fillMaxSize(),
    ) {
        if (showChips) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    val itemsList = listOf(
                        "Tudo (${album.items.size})",
                        "Fotos ($photoCount)",
                        "Vídeos ($videoCount)",
                        "Áudios ($audioCount)",
                    )
                    itemsIndexed(itemsList) { i, label ->
                        FilterChip(selected = filter == i, onClick = { onFilter(i) }, label = { Text(label) })
                    }
                }
            }
        }
        if (shown.isEmpty()) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                Box(Modifier.fillMaxWidth().padding(32.dp), Alignment.Center) {
                    Text(
                        "Nenhum item neste filtro.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        } else {
            grouped.forEach { (monthLabel, groupNodes) ->
                item(span = { GridItemSpan(maxLineSpan) }, key = "hdr_$monthLabel") {
                    Text(
                        text = "$monthLabel (${groupNodes.size})",
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    )
                }
                items(groupNodes, key = { it.path }) { n ->
                    val selected = n.path in selection
                    Box(
                        Modifier.aspectRatio(1f)
                            .let { if (selected) it.border(3.dp, MaterialTheme.colorScheme.primary) else it }
                            .combinedClickable(onClick = { onTap(n, shown) }, onLongClick = { onLongTap(n) }),
                    ) {
                        MediaThumb(n, Modifier.fillMaxSize(), 0.dp)
                        if (selected) {
                            Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.primary.copy(alpha = 0.25f)))
                            Surface(
                                shape = CircleShape,
                                color = MaterialTheme.colorScheme.surface,
                                modifier = Modifier.align(Alignment.TopEnd).padding(5.dp).size(24.dp),
                            ) {
                                Icon(
                                    Icons.Filled.CheckCircle,
                                    contentDescription = "Selecionado",
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.fillMaxSize().padding(2.dp),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
