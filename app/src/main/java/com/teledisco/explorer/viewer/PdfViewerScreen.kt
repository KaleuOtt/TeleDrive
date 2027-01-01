@file:OptIn(ExperimentalFoundationApi::class)

package com.teledisco.explorer.viewer

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.NavigateBefore
import androidx.compose.material.icons.automirrored.filled.NavigateNext
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DarkMode
import androidx.compose.material.icons.filled.LightMode
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.teledisco.explorer.index.Node
import com.teledisco.explorer.ui.TdPalette
import com.teledisco.explorer.ui.TdRadius
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.abs
import kotlin.math.roundToInt

private data class PdfSearchHit(val pageZeroBased: Int, val snippet: String)

@Composable
fun PdfViewerScreen(
    node: Node,
    file: File,
    modifier: Modifier = Modifier,
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val saved = remember(node.path) { ViewerHistoryStore.getPosition(node.path) }
    var pageCount by remember(file.absolutePath) { mutableIntStateOf(0) }
    var currentPage by remember(file.absolutePath) {
        mutableIntStateOf((saved?.positionValue?.toInt() ?: 0).coerceAtLeast(0))
    }
    var pageBitmap by remember(file.absolutePath) { mutableStateOf<Bitmap?>(null) }
    var rendering by remember { mutableStateOf(true) }
    var renderError by remember { mutableStateOf<String?>(null) }
    var invertDark by remember { mutableStateOf(false) }
    var scale by remember(currentPage) { mutableFloatStateOf(1f) }
    var offX by remember(currentPage) { mutableFloatStateOf(0f) }
    var offY by remember(currentPage) { mutableFloatStateOf(0f) }

    var searchOpen by remember { mutableStateOf(false) }
    var searchQuery by remember { mutableStateOf("") }
    var searching by remember { mutableStateOf(false) }
    var searchHits by remember { mutableStateOf<List<PdfSearchHit>>(emptyList()) }

    val renderMutex = remember { Mutex() }
    val pfdHolder = remember(file.absolutePath) {
        runCatching { ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY) }.getOrNull()
    }
    val rendererHolder = remember(pfdHolder) {
        pfdHolder?.let { runCatching { PdfRenderer(it) }.getOrNull() }
    }

    LaunchedEffect(rendererHolder) {
        if (rendererHolder == null) {
            renderError = "Não foi possível abrir o PDF (arquivo corrompido ou protegido por senha)."
            rendering = false
        } else {
            pageCount = rendererHolder.pageCount
            if (currentPage >= pageCount) currentPage = (pageCount - 1).coerceAtLeast(0)
        }
    }

    DisposableEffect(rendererHolder, pfdHolder) {
        onDispose {
            runCatching { rendererHolder?.close() }
            runCatching { pfdHolder?.close() }
        }
    }

    LaunchedEffect(rendererHolder, currentPage, invertDark) {
        val r = rendererHolder ?: return@LaunchedEffect
        if (pageCount <= 0) return@LaunchedEffect
        rendering = true
        val bmp = withContext(Dispatchers.IO) {
            renderMutex.withLock {
                runCatching {
                    r.openPage(currentPage.coerceIn(0, r.pageCount - 1)).use { page ->
                        val maxW = 1600
                        val ratio = (maxW.toFloat() / page.width.coerceAtLeast(1)).coerceIn(1f, 2.5f)
                        val w = (page.width * ratio).toInt().coerceAtLeast(1)
                        val h = (page.height * ratio).toInt().coerceAtLeast(1)
                        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                        val c = Canvas(out)
                        c.drawColor(android.graphics.Color.WHITE)
                        page.render(out, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        if (invertDark) applyInvertNightFilter(out) else out
                    }
                }.getOrNull()
            }
        }
        pageBitmap = bmp
        rendering = false
        ViewerHistoryStore.savePosition(
            node = node,
            kind = ViewerKind.PDF,
            positionValue = currentPage.toLong(),
            positionLabel = "Página ${currentPage + 1} de $pageCount",
        )
    }

    fun runSearch() {
        val q = searchQuery.trim()
        if (q.length < 2) {
            searchHits = emptyList()
            return
        }
        searching = true
        scope.launch {
            val hits = withContext(Dispatchers.IO) {
                runCatching {
                    PDFBoxResourceLoader.init(ctx.applicationContext)
                    PDDocument.load(file, MemoryUsageSetting.setupTempFileOnly()).use { doc ->
                        val stripper = PDFTextStripper()
                        val list = ArrayList<PdfSearchHit>()
                        val total = doc.numberOfPages
                        for (p in 1..total) {
                            stripper.startPage = p
                            stripper.endPage = p
                            val text = stripper.getText(doc)
                            val idx = text.indexOf(q, ignoreCase = true)
                            if (idx >= 0) {
                                val start = (idx - 30).coerceAtLeast(0)
                                val end = (idx + q.length + 50).coerceAtMost(text.length)
                                val snip = text.substring(start, end).replace(Regex("\\s+"), " ").trim()
                                list += PdfSearchHit(p - 1, snip)
                            }
                            if (list.size >= 80) break
                        }
                        list
                    }
                }.getOrDefault(emptyList())
            }
            searchHits = hits
            searching = false
        }
    }

    Column(modifier.fillMaxSize().background(if (invertDark) Color(0xFF0E161E) else Color(0xFF1A2936))) {
        // Barra de ferramentas do PDF
        Surface(color = MaterialTheme.colorScheme.surfaceContainerLow, tonalElevation = 1.dp) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(
                    onClick = { if (currentPage > 0) currentPage-- },
                    enabled = currentPage > 0,
                ) {
                    Icon(Icons.AutoMirrored.Filled.NavigateBefore, "Página anterior")
                }
                Text(
                    if (pageCount > 0) "Pág. ${currentPage + 1} / $pageCount" else "PDF",
                    style = MaterialTheme.typography.labelLarge,
                    modifier = Modifier.padding(horizontal = 4.dp),
                )
                IconButton(
                    onClick = { if (currentPage < pageCount - 1) currentPage++ },
                    enabled = currentPage < pageCount - 1,
                ) {
                    Icon(Icons.AutoMirrored.Filled.NavigateNext, "Próxima página")
                }
                Spacer(Modifier.weight(1f))
                if (scale > 1f) {
                    Text("${String.format("%.1f", scale)}x", style = MaterialTheme.typography.labelSmall, color = TdPalette.AccentBlue)
                    Spacer(Modifier.width(6.dp))
                }
                IconButton({ invertDark = !invertDark }) {
                    Icon(if (invertDark) Icons.Filled.LightMode else Icons.Filled.DarkMode, "Alternar modo noturno do PDF")
                }
                IconButton({ searchOpen = !searchOpen }) {
                    Icon(Icons.Filled.Search, "Pesquisar texto no PDF", tint = if (searchOpen) TdPalette.AccentBlue else MaterialTheme.colorScheme.onSurface)
                }
            }
        }

        if (searchOpen) {
            Surface(color = MaterialTheme.colorScheme.surface) {
                Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(
                            value = searchQuery,
                            onValueChange = { searchQuery = it },
                            placeholder = { Text("Buscar texto no PDF…") },
                            singleLine = true,
                            modifier = Modifier.weight(1f),
                        )
                        Spacer(Modifier.width(6.dp))
                        TextButton(onClick = { runSearch() }, enabled = !searching && searchQuery.trim().length >= 2) {
                            Text(if (searching) "…" else "Buscar")
                        }
                        IconButton({ searchOpen = false; searchHits = emptyList() }) {
                            Icon(Icons.Filled.Close, "Fechar busca")
                        }
                    }
                    if (searching) {
                        Text("Indexando páginas do PDF…", style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(top = 6.dp))
                    } else if (searchHits.isNotEmpty()) {
                        Text("${searchHits.size} página(s) encontrada(s):", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 6.dp))
                        LazyColumn(Modifier.fillMaxWidth().heightIn(max = 150.dp)) {
                            items(searchHits) { hit ->
                                Column(
                                    Modifier.fillMaxWidth()
                                        .clickable {
                                            currentPage = hit.pageZeroBased
                                            searchOpen = false
                                        }
                                        .padding(vertical = 6.dp),
                                ) {
                                    Text("Página ${hit.pageZeroBased + 1}", style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold), color = MaterialTheme.colorScheme.primary)
                                    Text("…${hit.snippet}…", maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
                                }
                                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                            }
                        }
                    }
                }
            }
        }

        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .pointerInput(currentPage) {
                    detectTapGestures(
                        onDoubleTap = {
                            if (scale > 1f) { scale = 1f; offX = 0f; offY = 0f } else scale = 2.2f
                        },
                    )
                }
                .pointerInput(currentPage) {
                    awaitEachGesture {
                        awaitFirstDown(requireUnconsumed = false)
                        do {
                            val event = awaitPointerEvent()
                            val multi = event.changes.count { it.pressed } >= 2
                            val zoomChange = event.calculateZoom()
                            val pan = event.calculatePan()
                            if (multi || abs(zoomChange - 1f) > 0.01f) {
                                scale = (scale * zoomChange).coerceIn(1f, 5f)
                                if (scale > 1f) {
                                    offX += pan.x
                                    offY += pan.y
                                } else {
                                    offX = 0f
                                    offY = 0f
                                }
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
            when {
                renderError != null -> Text(renderError!!, color = Color(0xFFEAEFF4), modifier = Modifier.padding(24.dp))
                pageBitmap != null -> Image(
                    bitmap = pageBitmap!!.asImageBitmap(),
                    contentDescription = "Página ${currentPage + 1}",
                    contentScale = ContentScale.Fit,
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(8.dp)
                        .graphicsLayer(scaleX = scale, scaleY = scale, translationX = offX, translationY = offY),
                )
            }
            if (rendering) {
                Surface(shape = RoundedCornerShape(TdRadius.pill), color = Color(0xAA121D27)) {
                    CircularProgressIndicator(Modifier.padding(12.dp).size(24.dp), strokeWidth = 2.dp, color = TdPalette.AccentBlue)
                }
            }
        }

        if (pageCount > 1) {
            Surface(color = MaterialTheme.colorScheme.surfaceContainerLow) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("1", style = MaterialTheme.typography.labelSmall)
                    Slider(
                        value = currentPage.toFloat(),
                        onValueChange = { currentPage = it.roundToInt().coerceIn(0, pageCount - 1) },
                        valueRange = 0f..(pageCount - 1).toFloat(),
                        modifier = Modifier.weight(1f).padding(horizontal = 8.dp),
                    )
                    Text("$pageCount", style = MaterialTheme.typography.labelSmall)
                }
            }
        }
    }
}

private fun applyInvertNightFilter(src: Bitmap): Bitmap {
    val out = Bitmap.createBitmap(src.width, src.height, Bitmap.Config.ARGB_8888)
    val cm = ColorMatrix(
        floatArrayOf(
            -1f, 0f, 0f, 0f, 255f,
            0f, -1f, 0f, 0f, 255f,
            0f, 0f, -1f, 0f, 255f,
            0f, 0f, 0f, 1f, 0f,
        ),
    )
    val paint = Paint().apply { colorFilter = ColorMatrixColorFilter(cm) }
    Canvas(out).drawBitmap(src, 0f, 0f, paint)
    src.recycle()
    return out
}
