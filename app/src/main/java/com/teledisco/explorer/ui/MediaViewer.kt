@file:OptIn(ExperimentalFoundationApi::class)

package com.teledisco.explorer.ui

import android.graphics.Bitmap
import android.net.Uri
import android.util.LruCache
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.AspectRatio
import androidx.compose.material.icons.filled.AudioFile
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Slideshow
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.StarOutline
import androidx.compose.material.icons.filled.Subtitles
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.datasource.DataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.teledisco.explorer.App
import com.teledisco.explorer.AppViewModel
import com.teledisco.explorer.DlStatus
import com.teledisco.explorer.ThumbLoader
import com.teledisco.explorer.index.Node
import com.teledisco.explorer.index.isAudio
import com.teledisco.explorer.index.isImage
import com.teledisco.explorer.index.isVideo
import com.teledisco.explorer.index.parentOf
import com.teledisco.explorer.tg.TdClient
import com.teledisco.explorer.tg.TdDataSource
import com.teledisco.explorer.viewer.ConvertDialog
import com.teledisco.explorer.viewer.FormatRegistry
import com.teledisco.explorer.viewer.ViewerCacheManager
import com.teledisco.explorer.viewer.ViewerHistoryStore
import com.teledisco.explorer.viewer.ViewerKind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.abs

private const val FULL_LIMIT = 40L * 1024 * 1024
private val fullCacheMaxKb = ((Runtime.getRuntime().maxMemory() / 1024L) / 8L).toInt().coerceIn(16_384, 65_536)
private val fullCache = object : LruCache<String, Bitmap>(fullCacheMaxKb) {
    override fun sizeOf(key: String, value: Bitmap): Int = (value.allocationByteCount / 1024).coerceAtLeast(1)
}

private suspend fun loadFull(node: Node): Bitmap? {
    fullCache.get(node.path)?.let { return it }

    val localDl = App.instance.downloads.items.value
        .lastOrNull { it.node.path == node.path && it.status == DlStatus.DONE && it.uri != null }
        ?.uri
    if (localDl != null) {
        val fromDl = withContext(Dispatchers.IO) {
            runCatching {
                val tmp = File(App.instance.cacheDir, "view_${node.path.hashCode()}.tmp")
                App.instance.contentResolver.openInputStream(Uri.parse(localDl))?.use { ins ->
                    tmp.outputStream().use { ins.copyTo(it) }
                }
                ThumbLoader.decodeOrientedBitmap(tmp.absolutePath, maxDim = 3000).also { tmp.delete() }
            }.getOrNull()
        }
        if (fromDl != null) {
            fullCache.put(node.path, fromDl)
            return fromDl
        }
    }

    ViewerCacheManager.findCachedFileSync(App.instance, node)?.let { cachedFile ->
        val bmp = withContext(Dispatchers.IO) { ThumbLoader.decodeOrientedBitmap(cachedFile.absolutePath, maxDim = 3000) }
        if (bmp != null) {
            fullCache.put(node.path, bmp)
            return bmp
        }
    }

    val part = node.parts.singleOrNull() ?: return null
    val tg = App.instance.tg
    val chat = part.channelId?.let { TdClient.chatIdOfChannel(it) } ?: tg.mainChatId ?: return null
    val f = tg.partFile(chat, part.msgId)
    val cachedPath = f.local.path?.takeIf { f.local.isDownloadingCompleted && it.isNotEmpty() }
    val path = cachedPath ?: run {
        if (tg.isTdlibOffline()) return null
        val done = tg.download(f.id, priority = 24, timeoutMs = 45_000L)
        if (!done.local.isDownloadingCompleted || done.local.path.isNullOrEmpty()) return null
        done.local.path
    }
    val bmp = withContext(Dispatchers.IO) {
        ThumbLoader.decodeOrientedBitmap(path, maxDim = 3000)
    }
    if (bmp != null) fullCache.put(node.path, bmp)
    return bmp
}

@Composable
fun MediaViewer(vm: AppViewModel, state: AppViewModel.ViewerState) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val pager = rememberPagerState(initialPage = state.index) { state.items.size }
    var zoomed by remember { mutableStateOf(false) }
    var showChrome by remember { mutableStateOf(true) }
    var showDetails by remember { mutableStateOf(false) }
    var showConvert by remember { mutableStateOf(false) }
    var convertSrcFile by remember { mutableStateOf<File?>(null) }
    var slideshow by remember(state) { mutableStateOf(state.startSlideshow) }
    val offline by vm.offlineMode.collectAsStateWithLifecycle()
    val prefs by vm.userPrefs.collectAsStateWithLifecycle()
    val idxState by vm.indexState.collectAsStateWithLifecycle()
    val loadedIdx = (idxState as? AppViewModel.IndexState.Loaded)?.index

    BackHandler {
        when {
            showConvert -> showConvert = false
            showDetails -> showDetails = false
            slideshow -> slideshow = false
            else -> vm.viewer.value = null
        }
    }
    val node = state.items[pager.currentPage.coerceIn(0, state.items.lastIndex)]
    val spec = remember(node.path) { FormatRegistry.identify(node) }
    val isFav = node.path in prefs.favoritePaths

    LaunchedEffect(node.path) {
        ViewerHistoryStore.recordOpened(node, spec.kind)
    }

    // Pré-carregamento automático das fotos adjacentes para navegação fluida
    LaunchedEffect(pager.currentPage, offline) {
        if (offline) return@LaunchedEffect
        val neighbors = listOf(pager.currentPage + 1, pager.currentPage - 1)
            .filter { it in state.items.indices }
            .map { state.items[it] }
        for (adj in neighbors) {
            if (adj.isImage() && adj.parts.size == 1 && adj.size in 1L..(15L * 1024 * 1024)) {
                runCatching {
                    if (ThumbLoader.peek(adj.path) == null) ThumbLoader.load(adj)
                    if (fullCache.get(adj.path) == null) loadFull(adj)
                }
            }
        }
    }

    // Apresentação de slides automática para imagens
    LaunchedEffect(slideshow, pager.currentPage) {
        if (!slideshow || state.items.size <= 1) return@LaunchedEffect
        if (node.isVideo() || node.isAudio()) return@LaunchedEffect
        delay(3_500L)
        val next = (pager.currentPage + 1) % state.items.size
        pager.animateScrollToPage(next)
    }

    Box(
        Modifier
            .fillMaxSize()
            .background(Color(0xFF0A1118))
            .pointerInput(zoomed, showDetails) {
                if (zoomed || showDetails) return@pointerInput
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    var totalDx = 0f
                    var totalDy = 0f
                    var last = down.position
                    do {
                        val ev = awaitPointerEvent()
                        val p = ev.changes.firstOrNull { it.id == down.id } ?: ev.changes.firstOrNull()
                        if (p != null && ev.changes.size == 1) {
                            totalDx += p.position.x - last.x
                            totalDy += p.position.y - last.y
                            last = p.position
                        }
                    } while (ev.changes.any { it.pressed })
                    if (totalDy < -110f && abs(totalDy) > abs(totalDx) * 1.4f) {
                        slideshow = false
                        showDetails = true
                    }
                }
            },
    ) {
        HorizontalPager(pager, Modifier.fillMaxSize(), userScrollEnabled = !zoomed && !showDetails, key = { state.items[it].path }) { page ->
            val n = state.items[page]
            val active = page == pager.currentPage
            when {
                n.isAudio() -> AudioPage(n, active, offline)
                n.isVideo() -> VideoPage(n, active, offline)
                else -> ImagePage(
                    node = n,
                    active = active,
                    offline = offline,
                    onTapToggleChrome = {
                        if (slideshow) slideshow = false
                        showChrome = !showChrome
                    },
                    onZoom = {
                        if (it) slideshow = false
                        zoomed = it
                    },
                )
            }
        }

        AnimatedVisibility(
            visible = showChrome && !showDetails,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.align(Alignment.TopCenter),
        ) {
            Row(
                Modifier.fillMaxWidth()
                    .background(Color(0xAA121D27))
                    .statusBarsPadding()
                    .padding(horizontal = 4.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton({ vm.viewer.value = null }) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, "Fechar", tint = Color(0xFFEAEFF4))
                }
                Column(Modifier.weight(1f)) {
                    Text(node.name, color = Color(0xFFEAEFF4), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    val dirLabel = parentOf(node.path).let { if (it == "/") "Raiz" else it }
                    Text(
                        "${pager.currentPage + 1}/${state.items.size} · ${fmtSize(node.size)} · $dirLabel",
                        color = Color(0xFF8FA1B2),
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (state.items.count { it.isImage() } > 1 && node.isImage()) {
                    IconButton({ slideshow = !slideshow }) {
                        Icon(
                            if (slideshow) Icons.Filled.Pause else Icons.Filled.Slideshow,
                            if (slideshow) "Pausar slides" else "Apresentação de slides",
                            tint = if (slideshow) TdPalette.AccentBlue else Color(0xFFEAEFF4),
                        )
                    }
                }
                if (spec.convertibleTo.isNotEmpty()) {
                    IconButton({
                        scope.launch {
                            runCatching {
                                ViewerCacheManager.ensureLocalFile(ctx, node) { _, _, _ -> }
                            }.onSuccess { f ->
                                convertSrcFile = f
                                showConvert = true
                            }.onFailure { e ->
                                vm.toast("Baixe ou conecte-se para converter: ${e.message}")
                            }
                        }
                    }) {
                        Icon(Icons.Filled.SwapHoriz, "Converter formato", tint = Color(0xFFEAEFF4))
                    }
                }
                IconButton({ vm.toggleFavorite(node.path) }) {
                    Icon(
                        if (isFav) Icons.Filled.Star else Icons.Filled.StarOutline,
                        "Favorito",
                        tint = if (isFav) TdPalette.WarningAmber else Color(0xFFEAEFF4),
                    )
                }
                IconButton({ showDetails = true }) { Icon(Icons.Outlined.Info, "Informações", tint = Color(0xFFEAEFF4)) }
                IconButton({ vm.openWithExternalApp(node) }) { Icon(Icons.AutoMirrored.Filled.OpenInNew, "Abrir com", tint = Color(0xFFEAEFF4)) }
                IconButton({ vm.share(node) }) { Icon(Icons.Filled.Share, "Compartilhar", tint = Color(0xFFEAEFF4)) }
                IconButton({ vm.downloadNodes(listOf(node)) }) { Icon(Icons.Filled.Download, "Baixar", tint = Color(0xFFEAEFF4)) }
            }
        }

        AnimatedVisibility(
            visible = showChrome && !showDetails && !node.isVideo() && !node.isAudio(),
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 12.dp),
        ) {
            Surface(
                onClick = { showDetails = true },
                shape = RoundedCornerShape(TdRadius.pill),
                color = Color(0x88121D27),
            ) {
                Row(
                    Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Filled.KeyboardArrowUp, null, tint = Color(0xFFEAEFF4), modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Detalhes", color = Color(0xFFEAEFF4), style = MaterialTheme.typography.labelMedium)
                }
            }
        }

        AnimatedVisibility(
            visible = showDetails,
            enter = slideInVertically(initialOffsetY = { it }) + fadeIn(),
            exit = slideOutVertically(targetOffsetY = { it }) + fadeOut(),
        ) {
            FileDetailsOverlay(
                node = node,
                channelId = loadedIdx?.channelFor(node.path),
                onClose = { showDetails = false },
            )
        }
    }

    if (showConvert && convertSrcFile != null) {
        ConvertDialog(
            node = node,
            srcFile = convertSrcFile!!,
            spec = spec,
            vm = vm,
            onDismiss = { showConvert = false },
        )
    }
}

@Composable
private fun ImagePage(
    node: Node,
    active: Boolean,
    offline: Boolean,
    onTapToggleChrome: () -> Unit,
    onZoom: (Boolean) -> Unit,
) {
    val thumb = ThumbLoader.peek(node.path)
    var full by remember(node.path) { mutableStateOf<Bitmap?>(fullCache.get(node.path)) }
    var loading by remember(node.path) { mutableStateOf(false) }
    val tooBig = node.size > FULL_LIMIT || node.parts.size != 1
    var scale by remember(node.path) { mutableFloatStateOf(1f) }
    var offX by remember(node.path) { mutableFloatStateOf(0f) }
    var offY by remember(node.path) { mutableFloatStateOf(0f) }

    LaunchedEffect(node.path, offline) {
        if (thumb == null) ThumbLoader.load(node)
        if (!tooBig && full == null) {
            loading = true
            full = try { loadFull(node) } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) { null }
            loading = false
        }
    }
    LaunchedEffect(active) { if (!active) { scale = 1f; offX = 0f; offY = 0f; onZoom(false) } }

    Box(
        Modifier.fillMaxSize()
            .pointerInput(node.path) {
                detectTapGestures(
                    onTap = { onTapToggleChrome() },
                    onDoubleTap = {
                        if (scale > 1f) { scale = 1f; offX = 0f; offY = 0f } else scale = 2.5f
                        onZoom(scale > 1f)
                    },
                )
            }
            .pointerInput(node.path) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    do {
                        val event = awaitPointerEvent()
                        val multiTouch = event.changes.count { it.pressed } >= 2
                        val zoomChange = event.calculateZoom()
                        val pan = event.calculatePan()
                        if (multiTouch || abs(zoomChange - 1f) > 0.01f) {
                            scale = (scale * zoomChange).coerceIn(1f, 6f)
                            if (scale > 1f) {
                                offX += pan.x
                                offY += pan.y
                            } else {
                                offX = 0f
                                offY = 0f
                            }
                            onZoom(scale > 1f)
                            event.changes.forEach { if (it.positionChanged()) it.consume() }
                        } else if (scale > 1f) {
                            offX += pan.x
                            offY += pan.y
                            event.changes.forEach { if (it.positionChanged()) it.consume() }
                        }
                    } while (event.changes.any { it.pressed })
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        val bmp = full ?: thumb ?: ThumbLoader.peek(node.path)
        if (bmp != null) {
            Image(
                bmp.asImageBitmap(), node.name,
                Modifier.fillMaxSize().graphicsLayer(scaleX = scale, scaleY = scale, translationX = offX, translationY = offY),
                contentScale = ContentScale.Fit,
            )
        }
        if (loading) {
            Surface(
                shape = RoundedCornerShape(TdRadius.pill),
                color = Color(0xB31A2936),
                modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 28.dp),
            ) {
                Row(Modifier.padding(horizontal = 14.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = TdPalette.AccentBlue)
                    Spacer(Modifier.width(8.dp))
                    Text("Carregando imagem original…", color = Color(0xFFEAEFF4), style = MaterialTheme.typography.labelMedium)
                }
            }
        }
        if (tooBig && full == null) {
            Surface(
                shape = RoundedCornerShape(TdRadius.md),
                color = Color(0xB31A2936),
                modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(24.dp),
            ) {
                Text(
                    if (node.parts.size > 1) "Imagem dividida em partes: toque em baixar para abrir em tamanho real."
                    else "Imagem grande: toque em baixar para abrir em tamanho real.",
                    color = Color(0xFFEAEFF4),
                    textAlign = TextAlign.Center,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                )
            }
        }
        if (offline && full == null && !loading && !tooBig) {
            Surface(
                shape = RoundedCornerShape(TdRadius.md),
                color = Color(0xB31A2936),
                modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 56.dp, start = 24.dp, end = 24.dp),
            ) {
                Text(
                    if (bmp != null) "Modo offline · exibindo miniatura em cache"
                    else "Sem internet e sem cache local para esta foto.",
                    color = Color(0xFFEAEFF4),
                    textAlign = TextAlign.Center,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                )
            }
        }
    }
}

@Composable
private fun VideoPage(node: Node, active: Boolean, offline: Boolean) {
    var playing by remember(node.path) { mutableStateOf(false) }
    LaunchedEffect(active) { if (!active) playing = false }
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        if (node.parts.size != 1 && !hasLocalMediaCopy(node)) {
            Text(
                "Vídeo dividido em partes: baixe para assistir.",
                color = Color(0xFFEAEFF4),
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(24.dp),
            )
        } else if (!playing) {
            MediaThumb(node, Modifier.fillMaxSize(), 0.dp, showBadge = false)
            Box(
                Modifier.size(74.dp).clip(CircleShape).background(Color(0xBB1A2936)).clickable { playing = true },
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Filled.PlayArrow, "Reproduzir", tint = Color(0xFFEAEFF4), modifier = Modifier.size(44.dp))
            }
        } else {
            StreamPlayer(node, active, offline, isAudioOnly = false)
        }
    }
}

@Composable
private fun AudioPage(node: Node, active: Boolean, offline: Boolean) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        if (node.parts.size != 1 && !hasLocalMediaCopy(node)) {
            Text("Áudio dividido em partes: baixe para ouvir.", color = Color(0xFFEAEFF4))
        } else {
            Column(
                Modifier.fillMaxSize().padding(top = 88.dp, bottom = 24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Box(
                    Modifier.size(120.dp).clip(CircleShape).background(Color(0xFF1A2936)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.Filled.AudioFile, null, tint = TdPalette.AccentBlue, modifier = Modifier.size(64.dp))
                }
                Spacer(Modifier.height(16.dp))
                Text(
                    node.name,
                    color = Color(0xFFEAEFF4),
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(horizontal = 24.dp),
                )
                Spacer(Modifier.height(16.dp))
                Box(Modifier.fillMaxWidth().height(210.dp)) {
                    StreamPlayer(node, active, offline, isAudioOnly = true)
                }
            }
        }
    }
}

private fun hasLocalMediaCopy(node: Node): Boolean =
    App.instance.downloads.items.value.any { it.node.path == node.path && it.status == DlStatus.DONE && it.uri != null } ||
        ViewerCacheManager.findCachedFileSync(App.instance, node) != null

private data class TrackOption(
    val group: Tracks.Group,
    val trackIndex: Int,
    val label: String,
    val selected: Boolean,
)

@Composable
private fun StreamPlayer(node: Node, active: Boolean, offline: Boolean, isAudioOnly: Boolean) {
    val ctx = LocalContext.current
    val trackSelector = remember { DefaultTrackSelector(ctx) }
    val player = remember {
        ExoPlayer.Builder(ctx)
            .setTrackSelector(trackSelector)
            .build()
    }
    var error by remember { mutableStateOf<String?>(null) }
    var tracks by remember { mutableStateOf(Tracks.EMPTY) }
    var speed by remember { mutableFloatStateOf(1.0f) }
    var fillScreen by remember { mutableStateOf(false) }
    var trackDialogType by remember { mutableStateOf<Int?>(null) } // C.TRACK_TYPE_AUDIO or C.TRACK_TYPE_TEXT
    var codecInfo by remember { mutableStateOf<String?>(null) }

    val savedPosMs = remember(node.path) { ViewerHistoryStore.getPosition(node.path)?.positionValue ?: 0L }
    val mediaKind = if (isAudioOnly) ViewerKind.AUDIO else ViewerKind.VIDEO

    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onTracksChanged(t: Tracks) {
                tracks = t
                val vFmt = t.groups.firstOrNull { it.type == C.TRACK_TYPE_VIDEO && it.isSelected }?.getTrackFormat(0)
                val aFmt = t.groups.firstOrNull { it.type == C.TRACK_TYPE_AUDIO && it.isSelected }?.getTrackFormat(0)
                codecInfo = buildList {
                    vFmt?.let {
                        if (it.width > 0 && it.height > 0) add("${it.width}×${it.height}")
                        it.sampleMimeType?.substringAfter('/')?.uppercase()?.let { c -> add(c) }
                    }
                    aFmt?.sampleMimeType?.substringAfter('/')?.uppercase()?.let { add("Áudio $it") }
                }.joinToString(" · ").ifBlank { null }
            }
        }
        player.addListener(listener)
        onDispose {
            val pos = player.currentPosition.coerceAtLeast(0L)
            if (pos > 0L) {
                ViewerHistoryStore.savePosition(node, mediaKind, pos, fmtDurationSec(pos / 1000L))
            }
            player.removeListener(listener)
            player.release()
        }
    }

    LaunchedEffect(active) {
        if (!active) {
            val pos = player.currentPosition.coerceAtLeast(0L)
            if (pos > 0L) ViewerHistoryStore.savePosition(node, mediaKind, pos, fmtDurationSec(pos / 1000L))
            player.pause()
        }
    }

    LaunchedEffect(player, active) {
        while (active) {
            delay(3_000L)
            val pos = player.currentPosition.coerceAtLeast(0L)
            if (pos > 1_000L && player.isPlaying) {
                ViewerHistoryStore.savePosition(node, mediaKind, pos, fmtDurationSec(pos / 1000L))
            }
        }
    }

    LaunchedEffect(node.path) {
        try {
            val localDl = App.instance.downloads.items.value
                .lastOrNull { it.node.path == node.path && it.status == DlStatus.DONE && it.uri != null }
                ?.uri
            if (localDl != null) {
                player.setMediaItem(MediaItem.fromUri(Uri.parse(localDl)))
            } else {
                val cachedViewer = ViewerCacheManager.findCachedFileSync(ctx, node)
                if (cachedViewer != null) {
                    player.setMediaItem(MediaItem.fromUri(Uri.fromFile(cachedViewer)))
                } else {
                    val part = node.parts.single()
                    val tg = App.instance.tg
                    val chat = part.channelId?.let { TdClient.chatIdOfChannel(it) } ?: tg.mainChatId
                        ?: throw IllegalStateException("Canal desconhecido.")
                    val file = tg.partFile(chat, part.msgId)
                    val cachedPath = file.local.path?.takeIf { file.local.isDownloadingCompleted && it.isNotEmpty() }
                    if (cachedPath != null) {
                        player.setMediaItem(MediaItem.fromUri(Uri.fromFile(File(cachedPath))))
                    } else {
                        if (offline || tg.isTdlibOffline()) {
                            error = "Sem internet · este arquivo ainda não está no cache local."
                            return@LaunchedEffect
                        }
                        val src = ProgressiveMediaSource.Factory(DataSource.Factory { TdDataSource() })
                            .createMediaSource(MediaItem.fromUri("tdfile://${file.id}"))
                        player.setMediaSource(src)
                    }
                }
            }
            if (savedPosMs > 2_000L) player.seekTo(savedPosMs)
            player.prepare()
            player.playWhenReady = true
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            error = e.message ?: "Não consegui abrir a mídia."
        }
    }

    val audioTracksCount = remember(tracks) {
        tracks.groups.filter { it.type == C.TRACK_TYPE_AUDIO }.sumOf { it.length }
    }
    val subtitleTracksCount = remember(tracks) {
        tracks.groups.filter { it.type == C.TRACK_TYPE_TEXT }.sumOf { it.length }
    }

    Column(Modifier.fillMaxSize().navigationBarsPadding()) {
        Box(Modifier.weight(1f).fillMaxWidth()) {
            AndroidView(
                factory = { c ->
                    PlayerView(c).apply {
                        this.player = player
                        useController = true
                    }
                },
                update = { pv ->
                    pv.resizeMode = if (fillScreen) AspectRatioFrameLayout.RESIZE_MODE_ZOOM else AspectRatioFrameLayout.RESIZE_MODE_FIT
                },
                modifier = Modifier.fillMaxSize(),
            )
            error?.let {
                Text(
                    it,
                    color = Color(0xFFEAEFF4),
                    textAlign = TextAlign.Center,
                    modifier = Modifier.align(Alignment.Center).padding(24.dp),
                )
            }
        }

        // Controles avançados: velocidade, faixas de áudio, legendas, proporção e codecs
        Surface(color = Color(0xCC121D27)) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                codecInfo?.let {
                    Text(
                        it,
                        color = Color(0xFF8FA1B2),
                        style = MaterialTheme.typography.labelSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                } ?: Spacer(Modifier.weight(1f))

                TextButton(
                    onClick = {
                        speed = when (speed) {
                            1.0f -> 1.25f
                            1.25f -> 1.5f
                            1.5f -> 2.0f
                            2.0f -> 0.5f
                            else -> 1.0f
                        }
                        player.setPlaybackSpeed(speed)
                    },
                ) {
                    Icon(Icons.Filled.Speed, null, modifier = Modifier.size(16.dp), tint = TdPalette.AccentBlue)
                    Spacer(Modifier.width(4.dp))
                    Text("${speed}x", color = Color(0xFFEAEFF4), style = MaterialTheme.typography.labelMedium)
                }

                if (audioTracksCount > 1) {
                    IconButton({ trackDialogType = C.TRACK_TYPE_AUDIO }) {
                        Icon(Icons.Filled.AudioFile, "Faixa de áudio", tint = Color(0xFFEAEFF4))
                    }
                }
                if (!isAudioOnly && subtitleTracksCount > 0) {
                    IconButton({ trackDialogType = C.TRACK_TYPE_TEXT }) {
                        Icon(Icons.Filled.Subtitles, "Legendas", tint = TdPalette.AccentBlue)
                    }
                }
                if (!isAudioOnly) {
                    IconButton({ fillScreen = !fillScreen }) {
                        Icon(Icons.Filled.AspectRatio, "Ajustar tela", tint = if (fillScreen) TdPalette.AccentBlue else Color(0xFFEAEFF4))
                    }
                }
            }
        }
    }

    trackDialogType?.let { tType ->
        val options = remember(tracks, tType) {
            val list = ArrayList<TrackOption>()
            tracks.groups.filter { it.type == tType }.forEach { grp ->
                for (i in 0 until grp.length) {
                    val fmt = grp.getTrackFormat(i)
                    val label = listOfNotNull(
                        fmt.label,
                        fmt.language?.uppercase(),
                        fmt.sampleMimeType?.substringAfter('/'),
                    ).distinct().joinToString(" · ").ifBlank { "Faixa ${list.size + 1}" }
                    list += TrackOption(grp, i, label, grp.isTrackSelected(i))
                }
            }
            list
        }
        AlertDialog(
            onDismissRequest = { trackDialogType = null },
            title = { Text(if (tType == C.TRACK_TYPE_TEXT) "Selecionar legenda" else "Selecionar faixa de áudio") },
            text = {
                LazyColumn(Modifier.fillMaxWidth().heightIn(max = 260.dp)) {
                    if (tType == C.TRACK_TYPE_TEXT) {
                        item {
                            Row(
                                Modifier.fillMaxWidth().clickable {
                                    player.trackSelectionParameters = player.trackSelectionParameters
                                        .buildUpon()
                                        .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                                        .build()
                                    trackDialogType = null
                                }.padding(vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text("Desativar legendas", modifier = Modifier.weight(1f))
                            }
                        }
                    }
                    items(options) { opt ->
                        Row(
                            Modifier.fillMaxWidth().clickable {
                                player.trackSelectionParameters = player.trackSelectionParameters
                                    .buildUpon()
                                    .setTrackTypeDisabled(tType, false)
                                    .setOverrideForType(TrackSelectionOverride(opt.group.mediaTrackGroup, opt.trackIndex))
                                    .build()
                                trackDialogType = null
                            }.padding(vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(opt.label, modifier = Modifier.weight(1f))
                            if (opt.selected) Icon(Icons.Filled.Check, null, tint = MaterialTheme.colorScheme.primary)
                        }
                    }
                }
            },
            confirmButton = {},
            dismissButton = { TextButton({ trackDialogType = null }) { Text("Fechar") } },
        )
    }
}
