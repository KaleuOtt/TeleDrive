@file:OptIn(ExperimentalMaterial3Api::class)

package com.teledisco.explorer.viewer

import androidx.activity.compose.BackHandler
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.StarOutline
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.teledisco.explorer.AppViewModel
import com.teledisco.explorer.index.Node
import com.teledisco.explorer.index.parentOf
import com.teledisco.explorer.ui.FileDetailsOverlay
import com.teledisco.explorer.ui.FileIcon
import com.teledisco.explorer.ui.TdPalette
import com.teledisco.explorer.ui.TdRadius
import com.teledisco.explorer.ui.TdSpace
import com.teledisco.explorer.ui.TdStatusChip
import com.teledisco.explorer.ui.fmtSize
import com.teledisco.explorer.ui.tgBarColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream

data class UniversalViewerTarget(
    val node: Node,
    val preloadedFile: File? = null,
    val nestedLabel: String? = null,
    val openConvert: Boolean = false,
)

@Composable
fun UniversalViewerOverlay(
    vm: AppViewModel,
    initialTarget: UniversalViewerTarget,
    onClose: () -> Unit,
) {
    val ctx = LocalContext.current
    val stack = remember(initialTarget) { mutableStateOf(listOf(initialTarget)) }
    val currentTarget = stack.value.last()
    val node = currentTarget.node

    val prefs by vm.userPrefs.collectAsStateWithLifecycle()
    val idxState by vm.indexState.collectAsStateWithLifecycle()
    val loadedIdx = (idxState as? AppViewModel.IndexState.Loaded)?.index

    var resolvedFile by remember(currentTarget) { mutableStateOf(currentTarget.preloadedFile) }
    var stageLabel by remember(currentTarget) { mutableStateOf("Preparando arquivo…") }
    var doneBytes by remember(currentTarget) { mutableLongStateOf(0L) }
    var totalBytes by remember(currentTarget) { mutableLongStateOf(node.size) }
    var loadError by remember(currentTarget) { mutableStateOf<String?>(null) }

    var showDetails by remember { mutableStateOf(false) }
    var showConvert by remember(currentTarget) { mutableStateOf(currentTarget.openConvert) }

    fun popOrClose() {
        when {
            showConvert -> showConvert = false
            showDetails -> showDetails = false
            stack.value.size > 1 -> stack.value = stack.value.dropLast(1)
            else -> onClose()
        }
    }

    BackHandler { popOrClose() }

    LaunchedEffect(currentTarget) {
        if (currentTarget.preloadedFile != null) {
            resolvedFile = currentTarget.preloadedFile
            val spec = FormatRegistry.identifyByName(node.name, currentTarget.preloadedFile)
            ViewerHistoryStore.recordOpened(node, spec.kind)
            return@LaunchedEffect
        }
        loadError = null
        val cached = ViewerCacheManager.findCachedFileSync(ctx, node)
        if (cached != null) {
            resolvedFile = cached
            val spec = FormatRegistry.identifyByName(node.name, cached)
            ViewerHistoryStore.recordOpened(node, spec.kind)
            return@LaunchedEffect
        }
        try {
            val f = ViewerCacheManager.ensureLocalFile(ctx, node) { d, t, st ->
                doneBytes = d
                totalBytes = t
                stageLabel = st
            }
            resolvedFile = f
            val spec = FormatRegistry.identifyByName(node.name, f)
            ViewerHistoryStore.recordOpened(node, spec.kind)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            loadError = e.message ?: "Não foi possível carregar o arquivo."
        }
    }

    val spec = remember(node.name, resolvedFile?.absolutePath) {
        FormatRegistry.identifyByName(node.name, resolvedFile)
    }
    val isNested = stack.value.size > 1
    val isFav = !isNested && (node.path in prefs.favoritePaths)

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                colors = tgBarColors(),
                navigationIcon = {
                    IconButton({ popOrClose() }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, "Voltar")
                    }
                },
                title = {
                    Column {
                        Text(node.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(
                            buildString {
                                append(spec.label)
                                if (node.size > 0L) append(" · ").append(fmtSize(node.size))
                                currentTarget.nestedLabel?.let { append(" · ").append(it) }
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = Color.White.copy(alpha = 0.78f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                },
                actions = {
                    if (resolvedFile != null && spec.convertibleTo.isNotEmpty()) {
                        IconButton({ showConvert = true }) {
                            Icon(Icons.Filled.SwapHoriz, "Converter")
                        }
                    }
                    if (!isNested) {
                        IconButton({ vm.toggleFavorite(node.path) }) {
                            Icon(
                                if (isFav) Icons.Filled.Star else Icons.Filled.StarOutline,
                                "Favorito",
                                tint = if (isFav) TdPalette.WarningAmber else Color.White,
                            )
                        }
                        IconButton({ showDetails = true }) {
                            Icon(Icons.Outlined.Info, "Detalhes técnicos")
                        }
                        IconButton({ vm.openWithExternalApp(node) }) {
                            Icon(Icons.AutoMirrored.Filled.OpenInNew, "Abrir com outro app")
                        }
                        IconButton({ vm.share(node) }) {
                            Icon(Icons.Filled.Share, "Compartilhar")
                        }
                        IconButton({ vm.downloadNodes(listOf(node)) }) {
                            Icon(Icons.Filled.Download, "Baixar")
                        }
                    }
                },
            )
        },
    ) { pad ->
        Box(Modifier.padding(pad).fillMaxSize()) {
            val f = resolvedFile
            when {
                loadError != null -> Column(
                    Modifier.fillMaxSize().padding(28.dp),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Icon(Icons.Filled.ErrorOutline, null, tint = TdPalette.BadgeRed, modifier = Modifier.size(48.dp))
                    Spacer(Modifier.height(12.dp))
                    Text("Não foi possível abrir internamente", style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.height(6.dp))
                    Text(loadError!!, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (!isNested) {
                        Spacer(Modifier.height(16.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Button(onClick = { vm.downloadNodes(listOf(node)) }) {
                                Text("Baixar arquivo")
                            }
                            OutlinedButton(onClick = { vm.openWithExternalApp(node) }) {
                                Text("Abrir com app externo")
                            }
                        }
                    }
                }
                f == null -> Column(
                    Modifier.fillMaxSize().padding(32.dp),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    FileIcon(node, 64.dp)
                    Spacer(Modifier.height(18.dp))
                    Text(stageLabel, style = MaterialTheme.typography.titleSmall)
                    Spacer(Modifier.height(10.dp))
                    if (totalBytes > 0L && doneBytes > 0L) {
                        LinearProgressIndicator(
                            progress = { (doneBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f) },
                            modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp)),
                        )
                        Spacer(Modifier.height(6.dp))
                        Text("${fmtSize(doneBytes)} de ${fmtSize(totalBytes)}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    } else {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth().height(5.dp).clip(RoundedCornerShape(3.dp)))
                    }
                }
                else -> when (spec.kind) {
                    ViewerKind.PDF -> PdfViewerScreen(node, f)
                    ViewerKind.DOCUMENT -> DocumentViewerScreen(node, f, spec.ext, vm)
                    ViewerKind.SPREADSHEET -> SpreadsheetViewerScreen(node, f, spec.ext)
                    ViewerKind.PRESENTATION -> PresentationViewerScreen(node, f, spec.ext)
                    ViewerKind.CODE_TEXT -> CodeTextViewer(node, f, spec.ext, vm)
                    ViewerKind.MODEL_3D -> Model3dViewerScreen(f, spec.ext)
                    ViewerKind.ARCHIVE -> ArchiveViewerScreen(
                        node = node,
                        file = f,
                        ext = spec.ext,
                        vm = vm,
                        onOpenExtractedFile = { innerName, extractedFile ->
                            val innerNode = Node(
                                path = "${node.path}/$innerName",
                                isDir = false,
                                size = extractedFile.length(),
                                mtime = extractedFile.lastModified(),
                                parts = emptyList(),
                            )
                            stack.value = stack.value + UniversalViewerTarget(
                                node = innerNode,
                                preloadedFile = extractedFile,
                                nestedLabel = "De ${node.name}",
                            )
                        },
                    )
                    ViewerKind.IMAGE, ViewerKind.VIDEO, ViewerKind.AUDIO -> {
                        if (spec.kind == ViewerKind.IMAGE) {
                            ImageFromLocalFileViewer(f)
                        } else if (!isNested && node.parts.isNotEmpty()) {
                            vm.openViewer(node, listOf(node))
                            onClose()
                        } else {
                            LocalMediaFilePlayer(f)
                        }
                    }
                    ViewerKind.EXTERNAL_ONLY -> BinaryInspectorScreen(
                        node = node,
                        file = f,
                        spec = spec,
                        onOpenExternal = { if (!isNested) vm.openWithExternalApp(node) },
                        onDownload = { if (!isNested) vm.downloadNodes(listOf(node)) },
                        onShare = { if (!isNested) vm.share(node) },
                    )
                }
            }
        }
    }

    if (showDetails) {
        Dialog(
            onDismissRequest = { showDetails = false },
            properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
        ) {
            FileDetailsOverlay(
                node = node,
                channelId = loadedIdx?.channelFor(node.path),
                onClose = { showDetails = false },
            )
        }
    }

    if (showConvert && resolvedFile != null) {
        ConvertDialog(
            node = node,
            srcFile = resolvedFile!!,
            spec = spec,
            vm = vm,
            onDismiss = { showConvert = false },
        )
    }
}

@Composable
private fun ImageFromLocalFileViewer(file: File) {
    var bmp by remember(file.absolutePath) { mutableStateOf<android.graphics.Bitmap?>(null) }
    LaunchedEffect(file.absolutePath) {
        bmp = withContext(Dispatchers.IO) { com.teledisco.explorer.ThumbLoader.decodeOrientedBitmap(file.absolutePath, 2400) }
    }
    Box(Modifier.fillMaxSize().background(Color(0xFF0A1118)), contentAlignment = Alignment.Center) {
        bmp?.let {
            androidx.compose.foundation.Image(
                bitmap = it.asImageBitmap(),
                contentDescription = file.name,
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

@Composable
private fun LocalMediaFilePlayer(file: File) {
    val ctx = LocalContext.current
    val player = remember(file.absolutePath) {
        ExoPlayer.Builder(ctx).build().apply {
            setMediaItem(MediaItem.fromUri(android.net.Uri.fromFile(file)))
            prepare()
            playWhenReady = true
        }
    }
    DisposableEffect(player) {
        onDispose { player.release() }
    }
    Box(Modifier.fillMaxSize().background(Color(0xFF0A1118)), contentAlignment = Alignment.Center) {
        AndroidView(
            factory = { c ->
                PlayerView(c).apply {
                    useController = true
                    this.player = player
                }
            },
            update = { view -> view.player = player },
            modifier = Modifier.fillMaxSize(),
        )
    }
}

@Composable
private fun BinaryInspectorScreen(
    node: Node,
    file: File,
    spec: FormatSpec,
    onOpenExternal: () -> Unit,
    onDownload: () -> Unit,
    onShare: () -> Unit,
) {
    var hexPreview by remember(file.absolutePath) { mutableStateOf("") }
    LaunchedEffect(file.absolutePath) {
        hexPreview = withContext(Dispatchers.IO) { readHexHeader(file, 256) }
    }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(TdSpace.lg),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Card(shape = RoundedCornerShape(TdRadius.lg), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    FileIcon(node, 44.dp)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(node.name, style = MaterialTheme.typography.titleMedium)
                        Text("${spec.label} · ${fmtSize(node.size)}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    TdStatusChip("Seguro", TdPalette.SuccessGreen)
                }
                HorizontalDivider(Modifier.padding(vertical = 8.dp), color = MaterialTheme.colorScheme.outlineVariant)
                Text("MIME: ${spec.mime}", style = MaterialTheme.typography.bodySmall)
                Text("Observação: ${spec.limitations}", style = MaterialTheme.typography.bodySmall, color = TdPalette.WarningAmber)
                Spacer(Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = onOpenExternal, modifier = Modifier.weight(1f)) {
                        Icon(Icons.AutoMirrored.Filled.OpenInNew, null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Abrir com")
                    }
                    OutlinedButton(onClick = onDownload, modifier = Modifier.weight(1f)) {
                        Icon(Icons.Filled.Download, null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Baixar")
                    }
                    OutlinedButton(onClick = onShare) {
                        Icon(Icons.Filled.Share, null, modifier = Modifier.size(16.dp))
                    }
                }
            }
        }

        Card(shape = RoundedCornerShape(TdRadius.lg), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
            Column(Modifier.padding(14.dp)) {
                Text("Cabeçalho hexadecimal (primeiros 256 bytes)", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.height(8.dp))
                Text(
                    hexPreview.ifEmpty { "Lendo…" },
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                )
            }
        }
    }
}

@Composable
fun ConvertDialog(
    node: Node,
    srcFile: File,
    spec: FormatSpec,
    vm: AppViewModel,
    onDismiss: () -> Unit,
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var converting by remember { mutableStateOf(false) }
    var alsoUpload by remember { mutableStateOf(false) }
    var resultMsg by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = { if (!converting) onDismiss() },
        title = { Text("Converter ${node.name}") },
        text = {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    "Gera uma nova cópia em Downloads/TeleDrive/Convertidos sem alterar o arquivo original no Telegram.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(
                    Modifier.fillMaxWidth().clickable { alsoUpload = !alsoUpload },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(checked = alsoUpload, onCheckedChange = { alsoUpload = it })
                    Spacer(Modifier.width(6.dp))
                    Text("Também enviar cópia convertida para o TeleDrive", style = MaterialTheme.typography.bodySmall)
                }
                if (converting) {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                }
                resultMsg?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = TdPalette.AccentBlue)
                }
                if (!converting) {
                    spec.convertibleTo.forEach { targetExt ->
                        Surface(
                            shape = RoundedCornerShape(TdRadius.md),
                            color = MaterialTheme.colorScheme.surfaceContainerLow,
                            modifier = Modifier.fillMaxWidth().clickable {
                                converting = true
                                resultMsg = null
                                scope.launch {
                                    runCatching {
                                        FileConverter.convert(ctx, srcFile, node.name, targetExt)
                                    }.onSuccess { out ->
                                        resultMsg = "Convertido com sucesso: ${out.displayLocation}"
                                        if (alsoUpload && out.createdFiles.isNotEmpty()) {
                                            val targetDir = parentOf(node.path)
                                            val uris = out.createdFiles.map { android.net.Uri.fromFile(it) }
                                            vm.uploadToDir(uris, targetDir)
                                        }
                                    }.onFailure { e ->
                                        resultMsg = "Erro: ${e.message}"
                                    }
                                    converting = false
                                }
                            },
                        ) {
                            Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Filled.SwapHoriz, null, tint = MaterialTheme.colorScheme.primary)
                                Spacer(Modifier.width(10.dp))
                                Text("Converter para .${targetExt.uppercase()}", style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium))
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !converting) { Text("Fechar") }
        },
    )
}

private fun readHexHeader(file: File, limit: Int): String = runCatching {
    val buf = ByteArray(limit)
    val n = FileInputStream(file).use { it.read(buf) }
    if (n <= 0) return@runCatching "(arquivo vazio)"
    val sb = StringBuilder()
    var i = 0
    while (i < n) {
        val end = minOf(i + 8, n)
        sb.append(String.format("%04X: ", i))
        for (j in i until i + 8) {
            if (j < end) sb.append(String.format("%02X ", buf[j])) else sb.append("   ")
        }
        sb.append(" ")
        for (j in i until end) {
            val c = buf[j].toInt() and 0xFF
            sb.append(if (c in 32..126) c.toChar() else '.')
        }
        sb.append('\n')
        i += 8
    }
    sb.toString().trimEnd()
}.getOrDefault("Não foi possível ler o cabeçalho.")
