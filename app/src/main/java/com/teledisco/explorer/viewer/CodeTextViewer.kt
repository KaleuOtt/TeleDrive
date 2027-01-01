package com.teledisco.explorer.viewer

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.FormatSize
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Numbers
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.WrapText
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.teledisco.explorer.AppViewModel
import com.teledisco.explorer.index.Node
import com.teledisco.explorer.ui.TdPalette
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream

private const val MAX_WINDOW_BYTES = 1024 * 1024 // 1 MB por janela

object CodeSyntaxHighlighter {
    private val KEYWORDS = setOf(
        "fun", "val", "var", "class", "object", "interface", "enum", "sealed", "data", "package", "import",
        "return", "if", "else", "when", "for", "while", "try", "catch", "finally", "throw", "true", "false", "null",
        "public", "private", "protected", "internal", "override", "suspend", "async", "await", "def", "lambda",
        "function", "const", "let", "export", "from", "select", "where", "insert", "update", "delete", "join",
        "void", "int", "long", "float", "double", "boolean", "string", "struct", "impl", "fn", "pub", "use",
    )

    private val STRING_RX = Regex("\"(?:\\\\.|[^\"\\\\])*\"|'(?:\\\\.|[^'\\\\])*'")
    private val NUMBER_RX = Regex("\\b\\d+(?:\\.\\d+)?\\b")
    private val COMMENT_RX = Regex("(//.*$|#.*$)")
    private val WORD_RX = Regex("\\b[A-Za-z_][A-Za-z0-9_]*\\b")
    private val XML_TAG_RX = Regex("</?[A-Za-z0-9:_-]+|\\s[A-Za-z0-9:_-]+(?==)|/?>")

    fun highlightLine(line: String, ext: String, dark: Boolean, highlightTerm: String = ""): AnnotatedString {
        if (line.length > 600) return AnnotatedString(line)
        val kwColor = if (dark) Color(0xFF82AAFF) else Color(0xFF1565C0)
        val strColor = if (dark) Color(0xFFC3E88D) else Color(0xFF2E7D32)
        val numColor = if (dark) Color(0xFFF78C6C) else Color(0xFFD84315)
        val cmtColor = if (dark) Color(0xFF697B8C) else Color(0xFF78909C)
        val keyColor = if (dark) Color(0xFF7FDBCA) else Color(0xFF00695C)

        return buildAnnotatedString {
            append(line)
            if (ext in setOf("xml", "html", "htm", "svg")) {
                XML_TAG_RX.findAll(line).forEach { m ->
                    addStyle(SpanStyle(color = kwColor, fontWeight = FontWeight.Medium), m.range.first, m.range.last + 1)
                }
                STRING_RX.findAll(line).forEach { m ->
                    addStyle(SpanStyle(color = strColor), m.range.first, m.range.last + 1)
                }
            } else if (ext == "json") {
                STRING_RX.findAll(line).forEach { m ->
                    val after = line.substring((m.range.last + 1).coerceAtMost(line.length)).trimStart()
                    val color = if (after.startsWith(":")) keyColor else strColor
                    addStyle(SpanStyle(color = color), m.range.first, m.range.last + 1)
                }
                NUMBER_RX.findAll(line).forEach { m ->
                    addStyle(SpanStyle(color = numColor), m.range.first, m.range.last + 1)
                }
                WORD_RX.findAll(line).forEach { m ->
                    if (m.value == "true" || m.value == "false" || m.value == "null") {
                        addStyle(SpanStyle(color = kwColor, fontWeight = FontWeight.SemiBold), m.range.first, m.range.last + 1)
                    }
                }
            } else {
                WORD_RX.findAll(line).forEach { m ->
                    if (m.value in KEYWORDS) {
                        addStyle(SpanStyle(color = kwColor, fontWeight = FontWeight.Medium), m.range.first, m.range.last + 1)
                    }
                }
                NUMBER_RX.findAll(line).forEach { m ->
                    addStyle(SpanStyle(color = numColor), m.range.first, m.range.last + 1)
                }
                STRING_RX.findAll(line).forEach { m ->
                    addStyle(SpanStyle(color = strColor), m.range.first, m.range.last + 1)
                }
                COMMENT_RX.findAll(line).forEach { m ->
                    addStyle(SpanStyle(color = cmtColor), m.range.first, m.range.last + 1)
                }
            }
            if (highlightTerm.length >= 2) {
                var idx = 0
                while (true) {
                    val found = line.indexOf(highlightTerm, idx, ignoreCase = true)
                    if (found < 0) break
                    addStyle(
                        SpanStyle(background = Color(0x99E89B3C), color = Color.Black),
                        found,
                        found + highlightTerm.length,
                    )
                    idx = found + highlightTerm.length
                }
            }
        }
    }
}

@Composable
fun CodeTextViewer(
    node: Node,
    file: File,
    ext: String,
    vm: AppViewModel,
    modifier: Modifier = Modifier,
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val dark = MaterialTheme.colorScheme.background.red < 0.5f
    var windowIndex by remember(file.absolutePath) { mutableIntStateOf(0) }
    var lines by remember(file.absolutePath) { mutableStateOf<List<String>>(emptyList()) }
    var hasMoreBytes by remember(file.absolutePath) { mutableStateOf(false) }
    var showLineNumbers by remember { mutableStateOf(true) }
    var wordWrap by remember { mutableStateOf(true) }
    var fontSizeSp by remember { mutableIntStateOf(13) }
    var editMode by remember { mutableStateOf(false) }
    var editableText by remember(file.absolutePath) { mutableStateOf("") }
    var searchOpen by remember { mutableStateOf(false) }
    var searchQuery by remember { mutableStateOf("") }
    var matchCursor by remember { mutableIntStateOf(0) }

    val saved = remember(node.path) { ViewerHistoryStore.getPosition(node.path) }
    val listState = rememberLazyListState(initialFirstVisibleItemIndex = (saved?.positionValue?.toInt() ?: 0).coerceAtLeast(0))

    LaunchedEffect(file.absolutePath, windowIndex) {
        val (loadedLines, more, fullChunk) = withContext(Dispatchers.IO) {
            readFileWindow(file, windowIndex * MAX_WINDOW_BYTES.toLong(), MAX_WINDOW_BYTES)
        }
        lines = loadedLines
        hasMoreBytes = more
        if (windowIndex == 0) editableText = fullChunk
    }

    LaunchedEffect(listState.firstVisibleItemIndex) {
        delay(600L)
        ViewerHistoryStore.savePosition(
            node = node,
            kind = ViewerKind.CODE_TEXT,
            positionValue = listState.firstVisibleItemIndex.toLong(),
            positionLabel = "Linha ${listState.firstVisibleItemIndex + 1}",
        )
    }

    val matchLineIndices = remember(lines, searchQuery) {
        val q = searchQuery.trim()
        if (q.length < 2) emptyList()
        else lines.indices.filter { lines[it].contains(q, ignoreCase = true) }
    }

    LaunchedEffect(matchCursor, matchLineIndices) {
        if (matchLineIndices.isNotEmpty()) {
            val target = matchLineIndices[matchCursor.coerceIn(0, matchLineIndices.lastIndex)]
            listState.scrollToItem(target)
        }
    }

    Column(modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        Surface(color = MaterialTheme.colorScheme.surfaceContainerLow) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "${ext.uppercase()} · ${lines.size} linhas",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f).padding(start = 6.dp),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                IconButton({ showLineNumbers = !showLineNumbers }) {
                    Icon(Icons.Filled.Numbers, "Números de linha", tint = if (showLineNumbers) TdPalette.AccentBlue else MaterialTheme.colorScheme.onSurfaceVariant)
                }
                IconButton({ wordWrap = !wordWrap }) {
                    Icon(Icons.Filled.WrapText, "Quebra de linha", tint = if (wordWrap) TdPalette.AccentBlue else MaterialTheme.colorScheme.onSurfaceVariant)
                }
                IconButton({ fontSizeSp = if (fontSizeSp >= 17) 11 else fontSizeSp + 2 }) {
                    Icon(Icons.Filled.FormatSize, "Tamanho da fonte")
                }
                IconButton({ searchOpen = !searchOpen }) {
                    Icon(Icons.Filled.Search, "Buscar no texto", tint = if (searchOpen) TdPalette.AccentBlue else MaterialTheme.colorScheme.onSurface)
                }
                if (file.length() <= MAX_WINDOW_BYTES) {
                    IconButton({
                        if (!editMode) {
                            editableText = lines.joinToString("\n")
                            editMode = true
                        } else {
                            scope.launch {
                                val savedPath = saveEditedCopyToDownloads(ctx, node.name, editableText)
                                vm.toast(savedPath?.let { "Cópia editada salva em $it (original no Telegram preservado)." } ?: "Falha ao salvar cópia.")
                            }
                        }
                    }) {
                        Icon(
                            if (editMode) Icons.Filled.Save else Icons.Filled.Edit,
                            if (editMode) "Salvar cópia em Downloads" else "Editar cópia local",
                            tint = if (editMode) TdPalette.SuccessGreen else MaterialTheme.colorScheme.onSurface,
                        )
                    }
                }
            }
        }

        if (searchOpen) {
            Surface(color = MaterialTheme.colorScheme.surface) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    OutlinedTextField(
                        value = searchQuery,
                        onValueChange = { searchQuery = it; matchCursor = 0 },
                        placeholder = { Text("Buscar no arquivo…") },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                    if (matchLineIndices.isNotEmpty()) {
                        Text(
                            "${(matchCursor % matchLineIndices.size) + 1}/${matchLineIndices.size}",
                            style = MaterialTheme.typography.labelSmall,
                            modifier = Modifier.padding(horizontal = 6.dp),
                        )
                        IconButton({ matchCursor = if (matchCursor <= 0) matchLineIndices.lastIndex else matchCursor - 1 }) {
                            Icon(Icons.Filled.KeyboardArrowUp, "Anterior")
                        }
                        IconButton({ matchCursor = (matchCursor + 1) % matchLineIndices.size }) {
                            Icon(Icons.Filled.KeyboardArrowDown, "Próxima")
                        }
                    }
                }
            }
        }

        if (editMode) {
            Surface(color = TdPalette.AccentBlue.copy(alpha = 0.12f)) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "Editando cópia local (não altera o Telegram). Toque no ícone de salvar para gravar em Downloads.",
                        style = MaterialTheme.typography.labelSmall,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton({ editMode = false }) { Text("Sair") }
                }
            }
            BasicTextField(
                value = editableText,
                onValueChange = { editableText = it },
                textStyle = TextStyle(
                    color = MaterialTheme.colorScheme.onSurface,
                    fontFamily = FontFamily.Monospace,
                    fontSize = fontSizeSp.sp,
                ),
                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                modifier = Modifier.weight(1f).fillMaxWidth().padding(12.dp),
            )
        } else {
            val hScroll = rememberScrollState()
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .let { if (!wordWrap) it.horizontalScroll(hScroll) else it }
                    .padding(horizontal = 8.dp, vertical = 6.dp),
            ) {
                itemsIndexed(lines) { idx, line ->
                    val highlighted = remember(line, ext, dark, searchQuery) {
                        CodeSyntaxHighlighter.highlightLine(line, ext, dark, searchQuery.trim())
                    }
                    Row(Modifier.fillMaxWidth().padding(vertical = 1.dp)) {
                        if (showLineNumbers) {
                            Text(
                                text = (idx + 1).toString().padStart(4, ' '),
                                style = TextStyle(
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = (fontSizeSp - 1).sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
                                ),
                                modifier = Modifier.padding(end = 10.dp),
                            )
                        }
                        Text(
                            text = highlighted,
                            style = TextStyle(
                                fontFamily = FontFamily.Monospace,
                                fontSize = fontSizeSp.sp,
                                color = MaterialTheme.colorScheme.onSurface,
                            ),
                            softWrap = wordWrap,
                        )
                    }
                }
            }
        }

        if (windowIndex > 0 || hasMoreBytes) {
            Row(
                Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainerLow).padding(horizontal = 12.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedButton(onClick = { if (windowIndex > 0) windowIndex-- }, enabled = windowIndex > 0) {
                    Text("Bloco anterior")
                }
                Text("Bloco ${windowIndex + 1} (1 MB)", style = MaterialTheme.typography.labelMedium)
                OutlinedButton(onClick = { windowIndex++ }, enabled = hasMoreBytes) {
                    Text("Próximo bloco")
                }
            }
        }
    }
}

private fun readFileWindow(file: File, offset: Long, maxBytes: Int): Triple<List<String>, Boolean, String> {
    if (!file.exists()) return Triple(emptyList(), false, "")
    val total = file.length()
    val buf = ByteArray(minOf(maxBytes.toLong(), (total - offset).coerceAtLeast(0L)).toInt())
    FileInputStream(file).use { ins ->
        var toSkip = offset
        while (toSkip > 0L) {
            val s = ins.skip(toSkip)
            if (s <= 0L) break
            toSkip -= s
        }
        var read = 0
        while (read < buf.size) {
            val n = ins.read(buf, read, buf.size - read)
            if (n < 0) break
            read += n
        }
        val text = String(buf, 0, read, Charsets.UTF_8)
        val hasMore = offset + read < total
        return Triple(text.lines(), hasMore, text)
    }
}

private suspend fun saveEditedCopyToDownloads(ctx: Context, originalName: String, content: String): String? =
    withContext(Dispatchers.IO) {
        runCatching {
            val base = originalName.substringBeforeLast('.', originalName)
            val ext = originalName.substringAfterLast('.', "txt")
            val newName = "${base}_editado.$ext"
            if (Build.VERSION.SDK_INT >= 29) {
                val cv = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, newName)
                    put(MediaStore.Downloads.MIME_TYPE, "text/plain")
                    put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/TeleDrive/Editados")
                }
                val uri = ctx.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv)
                    ?: return@runCatching null
                ctx.contentResolver.openOutputStream(uri)?.use { it.write(content.toByteArray(Charsets.UTF_8)) }
                "Downloads/TeleDrive/Editados/$newName"
            } else {
                val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "TeleDrive/Editados").also { it.mkdirs() }
                File(dir, newName).writeText(content, Charsets.UTF_8)
                "${dir.absolutePath}/$newName"
            }
        }.getOrNull()
    }
