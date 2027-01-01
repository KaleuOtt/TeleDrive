package com.teledisco.explorer.viewer

import android.util.Xml
import android.webkit.WebSettings
import android.webkit.WebView
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.NavigateBefore
import androidx.compose.material.icons.automirrored.filled.NavigateNext
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.teledisco.explorer.AppViewModel
import com.teledisco.explorer.index.Node
import com.teledisco.explorer.ui.TdPalette
import com.teledisco.explorer.ui.TdRadius
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.xmlpull.v1.XmlPullParser
import java.io.BufferedReader
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.io.InputStreamReader
import java.nio.charset.Charset
import java.util.zip.ZipFile

// -------------------- MODELOS --------------------
data class DocBlock(val text: String, val style: BlockStyle = BlockStyle.BODY)
enum class BlockStyle { H1, H2, BULLET, CODE, BODY }

data class SheetData(val name: String, val rows: List<List<String>>)
data class SlideData(val number: Int, val lines: List<String>, val notes: String)
data class EpubChapter(val title: String, val blocks: List<DocBlock>)

// -------------------- DOCUMENTOS (DOCX / ODT / RTF / MD / EPUB / HTML / SVG) --------------------
@Composable
fun DocumentViewerScreen(
    node: Node,
    file: File,
    ext: String,
    vm: AppViewModel,
    modifier: Modifier = Modifier,
) {
    if (ext in setOf("html", "htm", "svg")) {
        var viewSource by remember { mutableStateOf(false) }
        Column(modifier.fillMaxSize()) {
            Surface(color = MaterialTheme.colorScheme.surfaceContainerLow) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        if (viewSource) "Código-fonte (${ext.uppercase()})" else "Visualização estática segura (JS desativado)",
                        style = MaterialTheme.typography.labelMedium,
                        modifier = Modifier.weight(1f),
                    )
                    IconButton({ viewSource = !viewSource }) {
                        Icon(Icons.Filled.Code, "Alternar código-fonte", tint = if (viewSource) TdPalette.AccentBlue else MaterialTheme.colorScheme.onSurface)
                    }
                }
            }
            if (viewSource) {
                CodeTextViewer(node, file, ext, vm, Modifier.weight(1f))
            } else {
                val htmlContent = remember(file.absolutePath) {
                    runCatching { readTextCapped(file, Charsets.UTF_8, 512 * 1024) }.getOrDefault("")
                }
                AndroidView(
                    factory = { ctx ->
                        WebView(ctx).apply {
                            settings.javaScriptEnabled = false
                            settings.allowFileAccess = false
                            settings.allowContentAccess = false
                            settings.cacheMode = WebSettings.LOAD_NO_CACHE
                            settings.builtInZoomControls = true
                            settings.displayZoomControls = false
                            setBackgroundColor(0xFF121D27.toInt())
                            loadDataWithBaseURL(null, htmlContent, if (ext == "svg") "image/svg+xml" else "text/html", "UTF-8", null)
                        }
                    },
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                )
            }
        }
        return
    }

    if (ext == "epub") {
        EpubViewerScreen(node, file, modifier)
        return
    }

    var blocks by remember(file.absolutePath) { mutableStateOf<List<DocBlock>?>(null) }
    var searchQuery by remember { mutableStateOf("") }
    LaunchedEffect(file.absolutePath, ext) {
        blocks = withContext(Dispatchers.IO) { parseDocumentBlocks(file, ext) }
    }

    val list = blocks
    if (list == null) {
        Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text("Lendo documento…", color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        return
    }
    if (list.isEmpty()) {
        Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text("Documento sem texto legível ou protegido por senha.", color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        return
    }

    val filtered = remember(list, searchQuery) {
        val q = searchQuery.trim()
        if (q.length < 2) list else list.filter { it.text.contains(q, ignoreCase = true) }
    }

    Column(modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        Surface(color = MaterialTheme.colorScheme.surfaceContainerLow) {
            OutlinedTextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                placeholder = { Text("Filtrar parágrafos (${list.size})…") },
                leadingIcon = { Icon(Icons.Filled.Search, null) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
            )
        }
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(filtered) { b ->
                when (b.style) {
                    BlockStyle.H1 -> Text(
                        b.text,
                        style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(top = 8.dp),
                    )
                    BlockStyle.H2 -> Text(
                        b.text,
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = MaterialTheme.colorScheme.onBackground,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                    BlockStyle.BULLET -> Text(
                        "• ${b.text}",
                        style = MaterialTheme.typography.bodyLarge,
                        modifier = Modifier.padding(start = 10.dp),
                    )
                    BlockStyle.CODE -> Surface(
                        color = MaterialTheme.colorScheme.surface,
                        shape = RoundedCornerShape(TdRadius.sm),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            b.text,
                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                            modifier = Modifier.padding(10.dp),
                        )
                    }
                    BlockStyle.BODY -> Text(b.text, style = MaterialTheme.typography.bodyLarge)
                }
            }
        }
    }
}

@Composable
private fun EpubViewerScreen(node: Node, file: File, modifier: Modifier) {
    var chapters by remember(file.absolutePath) { mutableStateOf<List<EpubChapter>?>(null) }
    val saved = remember(node.path) { ViewerHistoryStore.getPosition(node.path) }
    var chIdx by remember(file.absolutePath) { mutableIntStateOf((saved?.positionValue?.toInt() ?: 0).coerceAtLeast(0)) }

    LaunchedEffect(file.absolutePath) {
        chapters = withContext(Dispatchers.IO) { parseEpubChapters(file) }
    }
    val list = chapters ?: run {
        Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Text("Carregando EPUB…") }
        return
    }
    if (list.isEmpty()) {
        Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Text("EPUB sem capítulos legíveis (pode conter DRM).") }
        return
    }
    val safeIdx = chIdx.coerceIn(0, list.lastIndex)
    LaunchedEffect(safeIdx) {
        ViewerHistoryStore.savePosition(node, ViewerKind.DOCUMENT, safeIdx.toLong(), "Capítulo ${safeIdx + 1}/${list.size}")
    }

    Column(modifier.fillMaxSize()) {
        Surface(color = MaterialTheme.colorScheme.surfaceContainerLow) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton({ if (safeIdx > 0) chIdx-- }, enabled = safeIdx > 0) {
                    Icon(Icons.AutoMirrored.Filled.NavigateBefore, "Capítulo anterior")
                }
                Text(
                    "${safeIdx + 1}/${list.size} · ${list[safeIdx].title}",
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.weight(1f),
                )
                IconButton({ if (safeIdx < list.lastIndex) chIdx++ }, enabled = safeIdx < list.lastIndex) {
                    Icon(Icons.AutoMirrored.Filled.NavigateNext, "Próximo capítulo")
                }
            }
        }
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            items(list[safeIdx].blocks) { b ->
                Text(
                    b.text,
                    style = when (b.style) {
                        BlockStyle.H1 -> MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold)
                        BlockStyle.H2 -> MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold)
                        else -> MaterialTheme.typography.bodyLarge
                    },
                )
            }
        }
    }
}

// -------------------- PLANILHAS (XLSX / ODS / CSV / TSV) --------------------
@Composable
fun SpreadsheetViewerScreen(
    node: Node,
    file: File,
    ext: String,
    modifier: Modifier = Modifier,
) {
    var sheets by remember(file.absolutePath) { mutableStateOf<List<SheetData>?>(null) }
    val saved = remember(node.path) { ViewerHistoryStore.getPosition(node.path) }
    var activeSheetIdx by remember(file.absolutePath) { mutableIntStateOf((saved?.positionValue?.toInt() ?: 0).coerceAtLeast(0)) }
    var filterQuery by remember { mutableStateOf("") }

    LaunchedEffect(file.absolutePath, ext) {
        sheets = withContext(Dispatchers.IO) {
            when (ext) {
                "xlsx" -> parseXlsxSheets(file)
                "ods" -> parseOdsSheets(file)
                "tsv" -> listOf(parseDelimitedSheet("Tabela TSV", file, '\t'))
                else -> listOf(parseDelimitedSheet("Tabela CSV", file, detectCsvDelimiter(file)))
            }
        }
    }

    val list = sheets
    if (list == null) {
        Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Text("Carregando planilha…") }
        return
    }
    if (list.isEmpty()) {
        Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Text("Planilha vazia ou ilegível.") }
        return
    }

    val safeIdx = activeSheetIdx.coerceIn(0, list.lastIndex)
    val sheet = list[safeIdx]
    LaunchedEffect(safeIdx) {
        ViewerHistoryStore.savePosition(node, ViewerKind.SPREADSHEET, safeIdx.toLong(), "Aba ${sheet.name}")
    }

    val filteredRows = remember(sheet, filterQuery) {
        val q = filterQuery.trim()
        if (q.length < 2) sheet.rows
        else {
            val hdr = sheet.rows.take(1)
            val body = sheet.rows.drop(1).filter { r -> r.any { it.contains(q, ignoreCase = true) } }
            hdr + body
        }
    }

    val hScroll = rememberScrollState()
    val maxCols = remember(filteredRows) { (filteredRows.take(50).maxOfOrNull { it.size } ?: 1).coerceIn(1, 64) }

    Column(modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        if (list.size > 1) {
            LazyRow(
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainerLow),
            ) {
                itemsIndexed(list) { i, s ->
                    FilterChip(
                        selected = i == safeIdx,
                        onClick = { activeSheetIdx = i },
                        label = { Text("${s.name} (${s.rows.size})") },
                    )
                }
            }
        }
        Surface(color = MaterialTheme.colorScheme.surfaceContainerLow) {
            OutlinedTextField(
                value = filterQuery,
                onValueChange = { filterQuery = it },
                placeholder = { Text("Filtrar linhas (${sheet.rows.size} linhas · $maxCols colunas)…") },
                leadingIcon = { Icon(Icons.Filled.Search, null) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
            )
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        LazyColumn(modifier = Modifier.fillMaxSize().horizontalScroll(hScroll)) {
            itemsIndexed(filteredRows) { rIdx, row ->
                val isHeader = rIdx == 0
                Row(
                    Modifier
                        .background(
                            when {
                                isHeader -> MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.65f)
                                rIdx % 2 == 0 -> MaterialTheme.colorScheme.surfaceContainerLow
                                else -> MaterialTheme.colorScheme.background
                            },
                        )
                        .padding(vertical = 8.dp, horizontal = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = (rIdx + 1).toString(),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.width(38.dp),
                    )
                    for (c in 0 until maxCols) {
                        Text(
                            text = row.getOrNull(c).orEmpty(),
                            style = if (isHeader) MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold)
                            else MaterialTheme.typography.bodySmall,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.width(136.dp).padding(horizontal = 6.dp),
                        )
                    }
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
            }
        }
    }
}

// -------------------- APRESENTAÇÕES (PPTX / ODP) --------------------
@Composable
fun PresentationViewerScreen(
    node: Node,
    file: File,
    ext: String,
    modifier: Modifier = Modifier,
) {
    var slides by remember(file.absolutePath) { mutableStateOf<List<SlideData>?>(null) }
    val saved = remember(node.path) { ViewerHistoryStore.getPosition(node.path) }
    var slideIdx by remember(file.absolutePath) { mutableIntStateOf((saved?.positionValue?.toInt() ?: 0).coerceAtLeast(0)) }

    LaunchedEffect(file.absolutePath, ext) {
        slides = withContext(Dispatchers.IO) {
            if (ext == "odp") parseOdpSlides(file) else parsePptxSlides(file)
        }
    }

    val list = slides ?: run {
        Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Text("Carregando apresentação…") }
        return
    }
    if (list.isEmpty()) {
        Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Text("Apresentação sem slides legíveis.") }
        return
    }
    val safeIdx = slideIdx.coerceIn(0, list.lastIndex)
    val slide = list[safeIdx]
    LaunchedEffect(safeIdx) {
        ViewerHistoryStore.savePosition(node, ViewerKind.PRESENTATION, safeIdx.toLong(), "Slide ${safeIdx + 1}/${list.size}")
    }

    Column(modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        Surface(color = MaterialTheme.colorScheme.surfaceContainerLow) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton({ if (safeIdx > 0) slideIdx-- }, enabled = safeIdx > 0) {
                    Icon(Icons.AutoMirrored.Filled.NavigateBefore, "Slide anterior")
                }
                Text("Slide ${safeIdx + 1} de ${list.size}", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                IconButton({ if (safeIdx < list.lastIndex) slideIdx++ }, enabled = safeIdx < list.lastIndex) {
                    Icon(Icons.AutoMirrored.Filled.NavigateNext, "Próximo slide")
                }
            }
        }

        LazyColumn(
            Modifier.weight(1f).fillMaxWidth().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                Card(
                    shape = RoundedCornerShape(TdRadius.lg),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text("Slide ${slide.number}", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                        if (slide.lines.isEmpty()) {
                            Text("(Slide gráfico ou sem texto)", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        } else {
                            slide.lines.forEachIndexed { idx, ln ->
                                Text(
                                    text = if (idx == 0) ln else "• $ln",
                                    style = if (idx == 0) MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold)
                                    else MaterialTheme.typography.bodyLarge,
                                )
                            }
                        }
                    }
                }
            }
            if (slide.notes.isNotBlank()) {
                item {
                    Card(
                        shape = RoundedCornerShape(TdRadius.md),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(Modifier.padding(14.dp)) {
                            Text("Notas do apresentador", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                            Spacer(Modifier.height(4.dp))
                            Text(slide.notes, style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
            }
        }

        LazyRow(
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainerLow),
        ) {
            itemsIndexed(list) { i, s ->
                Surface(
                    shape = RoundedCornerShape(TdRadius.sm),
                    color = if (i == safeIdx) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface,
                    border = BorderStroke(1.dp, if (i == safeIdx) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant),
                    modifier = Modifier.clickable { slideIdx = i },
                ) {
                    Text(
                        "${s.number}",
                        style = MaterialTheme.typography.labelLarge,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                    )
                }
            }
        }
    }
}

// -------------------- PARSERS INTERNOS --------------------
fun readTextCapped(file: File, charset: Charset = Charsets.UTF_8, maxChars: Int = 1_500_000): String {
    if (maxChars <= 0) return ""
    val sb = StringBuilder(minOf(maxChars, 16_384))
    val buf = CharArray(8192)
    BufferedReader(InputStreamReader(FileInputStream(file), charset)).use { reader ->
        var remaining = maxChars
        while (remaining > 0) {
            val n = reader.read(buf, 0, minOf(buf.size, remaining))
            if (n < 0) break
            sb.append(buf, 0, n)
            remaining -= n
        }
    }
    return sb.toString()
}

private fun readLinesCapped(file: File, maxLines: Int = 4000): List<DocBlock> {
    val out = ArrayList<DocBlock>(minOf(maxLines, 256))
    BufferedReader(InputStreamReader(FileInputStream(file), Charsets.UTF_8)).use { reader ->
        var line = reader.readLine()
        while (line != null && out.size < maxLines) {
            out += DocBlock(line)
            line = reader.readLine()
        }
    }
    return out
}

fun parseDocumentBlocks(file: File, ext: String): List<DocBlock> = runCatching {
    when (ext) {
        "docx" -> ZipFile(file).use { zip ->
            val entry = zip.getEntry("word/document.xml") ?: return@use emptyList()
            zip.getInputStream(entry).use { parseDocxXml(it) }
        }
        "odt" -> ZipFile(file).use { zip ->
            val entry = zip.getEntry("content.xml") ?: return@use emptyList()
            zip.getInputStream(entry).use { parseOdtXml(it) }
        }
        "rtf" -> parseRtfBlocks(readTextCapped(file, Charsets.ISO_8859_1, 1_500_000))
        "md", "markdown" -> parseMarkdownBlocks(readTextCapped(file, Charsets.UTF_8, 1_500_000))
        else -> readLinesCapped(file, 4000)
    }
}.getOrDefault(emptyList())

private fun parseDocxXml(ins: InputStream): List<DocBlock> {
    val out = ArrayList<DocBlock>()
    val parser = Xml.newPullParser()
    parser.setInput(ins, "UTF-8")
    var curPara = StringBuilder()
    var inPara = false
    var pStyle = ""
    var event = parser.eventType
    while (event != XmlPullParser.END_DOCUMENT && out.size < 5000) {
        when (event) {
            XmlPullParser.START_TAG -> when (parser.name) {
                "p", "w:p" -> {
                    inPara = true
                    curPara = StringBuilder()
                    pStyle = ""
                }
                "pStyle", "w:pStyle" -> {
                    pStyle = parser.getAttributeValue(null, "w:val") ?: parser.getAttributeValue(null, "val") ?: ""
                }
                "t", "w:t" -> if (inPara) curPara.append(parser.nextText())
                "tab", "w:tab" -> if (inPara) curPara.append("  ")
                "br", "w:br" -> if (inPara) curPara.append('\n')
            }
            XmlPullParser.END_TAG -> if (parser.name == "p" || parser.name == "w:p") {
                val txt = curPara.toString().trim()
                if (txt.isNotEmpty()) {
                    val st = when {
                        pStyle.contains("Heading1", true) || pStyle == "1" || pStyle.contains("Title", true) -> BlockStyle.H1
                        pStyle.contains("Heading", true) -> BlockStyle.H2
                        pStyle.contains("List", true) -> BlockStyle.BULLET
                        else -> BlockStyle.BODY
                    }
                    out += DocBlock(txt, st)
                }
                inPara = false
            }
        }
        event = parser.next()
    }
    return out
}

private fun parseOdtXml(ins: InputStream): List<DocBlock> {
    val out = ArrayList<DocBlock>()
    val parser = Xml.newPullParser()
    parser.setInput(ins, "UTF-8")
    var cur = StringBuilder()
    var activeTag: String? = null
    var event = parser.eventType
    while (event != XmlPullParser.END_DOCUMENT && out.size < 5000) {
        when (event) {
            XmlPullParser.START_TAG -> {
                if (parser.name == "text:p" || parser.name == "text:h" || parser.name == "p" || parser.name == "h") {
                    activeTag = parser.name
                    cur = StringBuilder()
                }
            }
            XmlPullParser.TEXT -> if (activeTag != null) cur.append(parser.text)
            XmlPullParser.END_TAG -> if (parser.name == activeTag) {
                val txt = cur.toString().trim()
                if (txt.isNotEmpty()) {
                    val st = if (activeTag?.endsWith("h") == true) BlockStyle.H1 else BlockStyle.BODY
                    out += DocBlock(txt, st)
                }
                activeTag = null
            }
        }
        event = parser.next()
    }
    return out
}

private fun parseRtfBlocks(raw: String): List<DocBlock> {
    val clean = raw
        .replace(Regex("\\\\par[d]?\\b"), "\n")
        .replace(Regex("\\\\line\\b"), "\n")
        .replace(Regex("\\{\\\\\\*[^}]*\\}"), "")
        .replace(Regex("\\\\'[0-9a-fA-F]{2}")) { m ->
            val code = m.value.drop(2).toIntOrNull(16) ?: 32
            code.toChar().toString()
        }
        .replace(Regex("\\\\[a-zA-Z]+-?\\d* ?"), "")
        .replace("{", "")
        .replace("}", "")
    return clean.lines().map { it.trim() }.filter { it.isNotEmpty() }.take(4000).map { DocBlock(it) }
}

private fun parseMarkdownBlocks(raw: String): List<DocBlock> {
    val out = ArrayList<DocBlock>()
    var inCode = false
    val codeBuf = StringBuilder()
    for (ln in raw.lineSequence().take(5000)) {
        val trim = ln.trim()
        if (trim.startsWith("```")) {
            if (inCode) {
                out += DocBlock(codeBuf.toString().trimEnd(), BlockStyle.CODE)
                codeBuf.clear()
                inCode = false
            } else {
                inCode = true
            }
            continue
        }
        if (inCode) {
            codeBuf.appendLine(ln)
            continue
        }
        when {
            trim.isEmpty() -> Unit
            trim.startsWith("# ") -> out += DocBlock(trim.drop(2), BlockStyle.H1)
            trim.startsWith("## ") || trim.startsWith("### ") -> out += DocBlock(trim.dropWhile { it == '#' }.trim(), BlockStyle.H2)
            trim.startsWith("- ") || trim.startsWith("* ") -> out += DocBlock(trim.drop(2), BlockStyle.BULLET)
            else -> out += DocBlock(trim.replace(Regex("[*_`]"), ""), BlockStyle.BODY)
        }
    }
    return out
}

private fun parseEpubChapters(file: File): List<EpubChapter> = runCatching {
    ZipFile(file).use { zip ->
        val htmlEntries = zip.entries().asSequence()
            .filter { !it.isDirectory && (it.name.endsWith(".xhtml", true) || it.name.endsWith(".html", true) || it.name.endsWith(".htm", true)) }
            .sortedBy { it.name }
            .take(80)
            .toList()
        htmlEntries.mapIndexedNotNull { idx, entry ->
            val raw = zip.getInputStream(entry).bufferedReader(Charsets.UTF_8).readText().take(400_000)
            val title = Regex("<title[^>]*>(.*?)</title>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
                .find(raw)?.groupValues?.get(1)?.replace(Regex("<[^>]+>"), "")?.trim()?.takeIf { it.isNotBlank() }
                ?: "Capítulo ${idx + 1}"
            val textOnly = raw
                .replace(Regex("<script[^>]*>.*?</script>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)), "")
                .replace(Regex("<style[^>]*>.*?</style>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)), "")
                .replace(Regex("</(p|div|h1|h2|h3|li|br)[^>]*>", RegexOption.IGNORE_CASE), "\n")
                .replace(Regex("<[^>]+>"), " ")
                .replace("&nbsp;", " ")
                .replace("&amp;", "&")
                .replace("&lt;", "<")
                .replace("&gt;", ">")
            val blocks = textOnly.lines().map { it.trim() }.filter { it.isNotEmpty() }.map { DocBlock(it) }
            if (blocks.isEmpty()) null else EpubChapter(title, blocks)
        }
    }
}.getOrDefault(emptyList())

fun parseXlsxSheets(file: File): List<SheetData> = runCatching {
    ZipFile(file).use { zip ->
        val sharedStrings = zip.getEntry("xl/sharedStrings.xml")?.let { e ->
            zip.getInputStream(e).use { parseSharedStrings(it) }
        }.orEmpty()
        val sheetNames = zip.getEntry("xl/workbook.xml")?.let { e ->
            zip.getInputStream(e).use { parseWorkbookNames(it) }
        }.orEmpty()

        val wsEntries = zip.entries().asSequence()
            .filter { !it.isDirectory && it.name.startsWith("xl/worksheets/sheet") && it.name.endsWith(".xml") }
            .sortedBy { it.name.filter(Char::isDigit).toIntOrNull() ?: 999 }
            .take(20)
            .toList()

        wsEntries.mapIndexed { idx, entry ->
            val rows = zip.getInputStream(entry).use { parseWorksheetXml(it, sharedStrings) }
            SheetData(sheetNames.getOrElse(idx) { "Aba ${idx + 1}" }, rows)
        }
    }
}.getOrDefault(emptyList())

private fun parseSharedStrings(ins: InputStream): List<String> {
    val list = ArrayList<String>()
    val p = Xml.newPullParser()
    p.setInput(ins, "UTF-8")
    var inSi = false
    val sb = StringBuilder()
    var ev = p.eventType
    while (ev != XmlPullParser.END_DOCUMENT) {
        when (ev) {
            XmlPullParser.START_TAG -> when (p.name) {
                "si" -> { inSi = true; sb.clear() }
                "t" -> if (inSi) sb.append(p.nextText())
            }
            XmlPullParser.END_TAG -> if (p.name == "si") {
                list += sb.toString()
                inSi = false
            }
        }
        ev = p.next()
    }
    return list
}

private fun parseWorkbookNames(ins: InputStream): List<String> {
    val names = ArrayList<String>()
    val p = Xml.newPullParser()
    p.setInput(ins, "UTF-8")
    var ev = p.eventType
    while (ev != XmlPullParser.END_DOCUMENT) {
        if (ev == XmlPullParser.START_TAG && p.name == "sheet") {
            p.getAttributeValue(null, "name")?.let { names += it }
        }
        ev = p.next()
    }
    return names
}

private fun parseWorksheetXml(ins: InputStream, shared: List<String>): List<List<String>> {
    val rows = ArrayList<List<String>>()
    val p = Xml.newPullParser()
    p.setInput(ins, "UTF-8")
    var curRow = ArrayList<String>()
    var cellType = ""
    var cellColIdx = -1
    var cellVal = ""
    var ev = p.eventType
    while (ev != XmlPullParser.END_DOCUMENT && rows.size < 5000) {
        when (ev) {
            XmlPullParser.START_TAG -> when (p.name) {
                "row" -> curRow = ArrayList()
                "c" -> {
                    cellType = p.getAttributeValue(null, "t") ?: ""
                    val ref = p.getAttributeValue(null, "r") ?: ""
                    cellColIdx = colIndexFromRef(ref)
                    cellVal = ""
                }
                "v", "t" -> cellVal = p.nextText()
            }
            XmlPullParser.END_TAG -> when (p.name) {
                "c" -> {
                    val resolved = when (cellType) {
                        "s" -> cellVal.toIntOrNull()?.let { shared.getOrNull(it) } ?: cellVal
                        "b" -> if (cellVal == "1") "TRUE" else "FALSE"
                        else -> cellVal
                    }
                    if (cellColIdx in 0..63) {
                        while (curRow.size <= cellColIdx) curRow += ""
                        curRow[cellColIdx] = resolved
                    } else if (curRow.size < 64) {
                        curRow += resolved
                    }
                }
                "row" -> if (curRow.any { it.isNotEmpty() }) rows += curRow
            }
        }
        ev = p.next()
    }
    return rows
}

private fun colIndexFromRef(ref: String): Int {
    var col = 0
    for (ch in ref) {
        if (ch in 'A'..'Z') col = col * 26 + (ch - 'A' + 1)
        else if (ch in 'a'..'z') col = col * 26 + (ch - 'a' + 1)
        else break
    }
    return col - 1
}

private fun parseOdsSheets(file: File): List<SheetData> = runCatching {
    ZipFile(file).use { zip ->
        val entry = zip.getEntry("content.xml") ?: return@use emptyList()
        zip.getInputStream(entry).use { ins ->
            val sheets = ArrayList<SheetData>()
            val p = Xml.newPullParser()
            p.setInput(ins, "UTF-8")
            var sheetName = "Planilha"
            var curRows = ArrayList<List<String>>()
            var curRow = ArrayList<String>()
            var repeatCols = 1
            var inCell = false
            val cellBuf = StringBuilder()
            var ev = p.eventType
            while (ev != XmlPullParser.END_DOCUMENT) {
                when (ev) {
                    XmlPullParser.START_TAG -> when (p.name) {
                        "table:table" -> {
                            sheetName = p.getAttributeValue(null, "table:name") ?: "Aba ${sheets.size + 1}"
                            curRows = ArrayList()
                        }
                        "table:table-row" -> curRow = ArrayList()
                        "table:table-cell" -> {
                            inCell = true
                            cellBuf.clear()
                            repeatCols = (p.getAttributeValue(null, "table:number-columns-repeated")?.toIntOrNull() ?: 1).coerceIn(1, 32)
                        }
                    }
                    XmlPullParser.TEXT -> if (inCell) cellBuf.append(p.text)
                    XmlPullParser.END_TAG -> when (p.name) {
                        "table:table-cell" -> {
                            val v = cellBuf.toString().trim()
                            repeat(repeatCols) {
                                if (curRow.size < 64) curRow += v
                            }
                            inCell = false
                        }
                        "table:table-row" -> if (curRow.any { it.isNotEmpty() } && curRows.size < 5000) curRows += curRow
                        "table:table" -> if (curRows.isNotEmpty()) sheets += SheetData(sheetName, curRows)
                    }
                }
                ev = p.next()
            }
            sheets
        }
    }
}.getOrDefault(emptyList())

private fun detectCsvDelimiter(file: File): Char {
    val firstLine = runCatching {
        BufferedReader(InputStreamReader(file.inputStream(), Charsets.UTF_8)).use { it.readLine() }
    }.getOrNull().orEmpty()
    val semi = firstLine.count { it == ';' }
    val comma = firstLine.count { it == ',' }
    val tab = firstLine.count { it == '\t' }
    return when {
        tab > comma && tab > semi -> '\t'
        semi > comma -> ';'
        else -> ','
    }
}

fun parseDelimitedSheet(name: String, file: File, delim: Char): SheetData {
    val rows = ArrayList<List<String>>()
    file.bufferedReader(Charsets.UTF_8).use { reader ->
        var line = reader.readLine()
        while (line != null && rows.size < 10_000) {
            rows += parseCsvLine(line, delim)
            line = reader.readLine()
        }
    }
    return SheetData(name, rows)
}

fun parseCsvLine(line: String, delim: Char): List<String> {
    val out = ArrayList<String>()
    val cur = StringBuilder()
    var inQuotes = false
    var i = 0
    while (i < line.length) {
        val ch = line[i]
        if (ch == '"') {
            if (inQuotes && i + 1 < line.length && line[i + 1] == '"') {
                cur.append('"')
                i++
            } else {
                inQuotes = !inQuotes
            }
        } else if (ch == delim && !inQuotes) {
            out += cur.toString().trim()
            cur.clear()
        } else {
            cur.append(ch)
        }
        i++
    }
    out += cur.toString().trim()
    return out
}

private fun parsePptxSlides(file: File): List<SlideData> = runCatching {
    ZipFile(file).use { zip ->
        val slideEntries = zip.entries().asSequence()
            .filter { !it.isDirectory && it.name.startsWith("ppt/slides/slide") && it.name.endsWith(".xml") }
            .sortedBy { it.name.filter(Char::isDigit).toIntOrNull() ?: 999 }
            .take(200)
            .toList()
        slideEntries.mapIndexed { idx, entry ->
            val lines = zip.getInputStream(entry).use { parseTextRunsXml(it) }
            val noteNum = entry.name.filter(Char::isDigit)
            val noteEntry = zip.getEntry("ppt/notesSlides/notesSlide$noteNum.xml")
            val notes = noteEntry?.let { ne -> zip.getInputStream(ne).use { parseTextRunsXml(it).joinToString("\n") } }.orEmpty()
            SlideData(idx + 1, lines, notes)
        }
    }
}.getOrDefault(emptyList())

private fun parseOdpSlides(file: File): List<SlideData> = runCatching {
    ZipFile(file).use { zip ->
        val entry = zip.getEntry("content.xml") ?: return@use emptyList()
        zip.getInputStream(entry).use { ins ->
            val slides = ArrayList<SlideData>()
            val p = Xml.newPullParser()
            p.setInput(ins, "UTF-8")
            var curLines = ArrayList<String>()
            var inPara = false
            val buf = StringBuilder()
            var ev = p.eventType
            while (ev != XmlPullParser.END_DOCUMENT) {
                when (ev) {
                    XmlPullParser.START_TAG -> when (p.name) {
                        "draw:page" -> curLines = ArrayList()
                        "text:p", "text:h" -> { inPara = true; buf.clear() }
                    }
                    XmlPullParser.TEXT -> if (inPara) buf.append(p.text)
                    XmlPullParser.END_TAG -> when (p.name) {
                        "text:p", "text:h" -> {
                            val t = buf.toString().trim()
                            if (t.isNotEmpty()) curLines += t
                            inPara = false
                        }
                        "draw:page" -> slides += SlideData(slides.size + 1, curLines, "")
                    }
                }
                ev = p.next()
            }
            slides
        }
    }
}.getOrDefault(emptyList())

private fun parseTextRunsXml(ins: InputStream): List<String> {
    val lines = ArrayList<String>()
    val p = Xml.newPullParser()
    p.setInput(ins, "UTF-8")
    var inPara = false
    val sb = StringBuilder()
    var ev = p.eventType
    while (ev != XmlPullParser.END_DOCUMENT) {
        when (ev) {
            XmlPullParser.START_TAG -> when (p.name) {
                "a:p", "p" -> { inPara = true; sb.clear() }
                "a:t", "t" -> if (inPara) sb.append(p.nextText())
            }
            XmlPullParser.END_TAG -> if (p.name == "a:p" || p.name == "p") {
                val txt = sb.toString().trim()
                if (txt.isNotEmpty()) lines += txt
                inPara = false
            }
        }
        ev = p.next()
    }
    return lines
}
