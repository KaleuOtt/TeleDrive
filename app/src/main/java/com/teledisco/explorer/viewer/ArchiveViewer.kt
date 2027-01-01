package com.teledisco.explorer.viewer

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.FolderZip
import androidx.compose.material.icons.filled.Home
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.github.junrar.Archive
import com.teledisco.explorer.AppViewModel
import com.teledisco.explorer.index.Node
import com.teledisco.explorer.ui.FileIcon
import com.teledisco.explorer.ui.TdRadius
import com.teledisco.explorer.ui.fmtDate
import com.teledisco.explorer.ui.fmtSize
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.apache.commons.compress.archivers.sevenz.SevenZFile
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import org.apache.commons.compress.compressors.gzip.GzipCompressorInputStream
import org.apache.commons.compress.compressors.xz.XZCompressorInputStream
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.util.zip.ZipFile

private const val MAX_ARCHIVE_ENTRIES = 5000
private const val MAX_EXTRACT_BYTES = 50L * 1024L * 1024L // 50 MB anti zip-bomb

data class ArchiveEntryInfo(
    val fullPath: String,
    val name: String,
    val isDir: Boolean,
    val size: Long,
    val compressedSize: Long,
    val mtimeMs: Long,
)

@Composable
fun ArchiveViewerScreen(
    node: Node,
    file: File,
    ext: String,
    vm: AppViewModel,
    onOpenExtractedFile: (name: String, extractedFile: File) -> Unit,
    modifier: Modifier = Modifier,
) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val scope = rememberCoroutineScope()
    var entries by remember(file.absolutePath) { mutableStateOf<List<ArchiveEntryInfo>?>(null) }
    var parseError by remember(file.absolutePath) { mutableStateOf<String?>(null) }
    var currentDir by remember(file.absolutePath) { mutableStateOf("") }
    var extractingName by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(file.absolutePath, ext) {
        val res = withContext(Dispatchers.IO) { runCatching { listArchiveEntries(file, ext) } }
        res.fold(
            onSuccess = { entries = it },
            onFailure = { e -> parseError = e.message ?: "Não foi possível abrir este arquivo compactado." },
        )
    }

    val all = entries
    val visibleEntries = remember(all, currentDir) {
        if (all == null) emptyList()
        else buildDirectoryListing(all, currentDir)
    }

    fun extractEntry(entry: ArchiveEntryInfo, saveToDownloads: Boolean) {
        if (entry.isDir || extractingName != null) return
        if (entry.size > MAX_EXTRACT_BYTES) {
            vm.toast("Item maior que ${fmtSize(MAX_EXTRACT_BYTES)} para extração segura na prévia.")
            return
        }
        extractingName = entry.name
        scope.launch {
            val outRes = withContext(Dispatchers.IO) {
                runCatching { extractArchiveEntrySafely(ctx, file, ext, entry.fullPath) }
            }
            extractingName = null
            outRes.fold(
                onSuccess = { extracted ->
                    if (saveToDownloads) {
                        val saved = saveExtractedToDownloads(ctx, entry.name, extracted)
                        vm.toast(saved?.let { "Salvo em $it" } ?: "Falha ao salvar em Downloads.")
                    } else {
                        onOpenExtractedFile(entry.name, extracted)
                    }
                },
                onFailure = { e -> vm.toast("Falhou ao extrair: ${e.message}") },
            )
        }
    }

    Column(modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        // Resumo do pacote e breadcrumb
        Surface(color = MaterialTheme.colorScheme.surfaceContainerLow) {
            Column(Modifier.fillMaxWidth()) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Filled.FolderZip, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    val summary = all?.let {
                        val filesCount = it.count { e -> !e.isDir }
                        val rawSum = it.filter { e -> !e.isDir }.sumOf { e -> e.size.coerceAtLeast(0L) }
                        "$filesCount arquivo(s) · ${fmtSize(rawSum)} descomprimido(s)"
                    } ?: "Lendo índice do pacote…"
                    Text(summary, style = MaterialTheme.typography.labelMedium, modifier = Modifier.weight(1f))
                }
                if (currentDir.isNotEmpty() || (all != null && all.isNotEmpty())) {
                    val segs = currentDir.split('/').filter { it.isNotEmpty() }
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (currentDir.isNotEmpty()) {
                            item {
                                IconButton({
                                    currentDir = if ('/' in currentDir) currentDir.substringBeforeLast('/') else ""
                                }, modifier = Modifier.size(28.dp)) {
                                    Icon(Icons.AutoMirrored.Filled.ArrowBack, "Voltar pasta", modifier = Modifier.size(16.dp))
                                }
                            }
                        }
                        item {
                            Surface(
                                onClick = { currentDir = "" },
                                shape = RoundedCornerShape(TdRadius.pill),
                                color = if (currentDir.isEmpty()) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface,
                            ) {
                                Row(Modifier.padding(horizontal = 10.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Icon(Icons.Filled.Home, null, modifier = Modifier.size(14.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text(node.name, maxLines = 1, style = MaterialTheme.typography.labelMedium)
                                }
                            }
                        }
                        items(segs.indices.toList()) { i ->
                            val target = segs.take(i + 1).joinToString("/")
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Filled.ChevronRight, null, modifier = Modifier.size(16.dp))
                                Surface(
                                    onClick = { currentDir = target },
                                    shape = RoundedCornerShape(TdRadius.pill),
                                    color = if (i == segs.lastIndex) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface,
                                ) {
                                    Text(segs[i], style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp))
                                }
                            }
                        }
                    }
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            }
        }

        if (extractingName != null) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
        }

        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
            when {
                parseError != null -> Text(
                    parseError!!,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(24.dp),
                )
                all == null -> Text("Analisando arquivo compactado…", color = MaterialTheme.colorScheme.onSurfaceVariant)
                visibleEntries.isEmpty() -> Text("Pasta vazia neste pacote.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                else -> LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(vertical = 4.dp)) {
                    items(visibleEntries, key = { "${it.isDir}:${it.fullPath}" }) { entry ->
                        val pseudoNode = Node("/${entry.name}", entry.isDir, entry.size, entry.mtimeMs, emptyList())
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clickable {
                                    if (entry.isDir) currentDir = entry.fullPath
                                    else extractEntry(entry, saveToDownloads = false)
                                }
                                .padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (entry.isDir) {
                                Icon(Icons.Filled.Folder, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(36.dp))
                            } else {
                                FileIcon(pseudoNode, 36.dp)
                            }
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(
                                    entry.name,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    style = MaterialTheme.typography.bodyLarge.copy(fontWeight = if (entry.isDir) FontWeight.Medium else FontWeight.Normal),
                                )
                                val meta = if (entry.isDir) {
                                    "Pasta"
                                } else {
                                    buildString {
                                        append(fmtSize(entry.size))
                                        if (entry.compressedSize in 1 until entry.size) {
                                            val pct = 100 - ((entry.compressedSize * 100) / entry.size.coerceAtLeast(1L))
                                            append(" (").append(pct).append("% menor)")
                                        }
                                        val dt = fmtDate(entry.mtimeMs)
                                        if (dt.isNotEmpty()) append(" · ").append(dt)
                                    }
                                }
                                Text(meta, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            if (!entry.isDir) {
                                IconButton(onClick = { extractEntry(entry, saveToDownloads = true) }) {
                                    Icon(Icons.Filled.Download, "Extrair para Downloads")
                                }
                            }
                        }
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                    }
                }
            }
        }
    }
}

private fun sanitizeEntryPath(raw: String): String? {
    val clean = raw.replace('\\', '/').trim('/').trim()
    if (clean.isEmpty()) return null
    val segs = clean.split('/')
    if (segs.any { it == ".." || it == "." || it.contains('\u0000') }) return null
    return segs.joinToString("/")
}

private fun buildDirectoryListing(all: List<ArchiveEntryInfo>, currentDir: String): List<ArchiveEntryInfo> {
    val dirs = LinkedHashMap<String, ArchiveEntryInfo>()
    val files = ArrayList<ArchiveEntryInfo>()
    val prefix = if (currentDir.isEmpty()) "" else "$currentDir/"

    for (e in all) {
        if (!e.fullPath.startsWith(prefix)) continue
        val rel = e.fullPath.removePrefix(prefix)
        if (rel.isEmpty()) continue
        if ('/' in rel) {
            val childDir = rel.substringBefore('/')
            val fullDir = if (prefix.isEmpty()) childDir else "$prefix$childDir"
            dirs.putIfAbsent(fullDir, ArchiveEntryInfo(fullDir, childDir, true, 0L, 0L, e.mtimeMs))
        } else if (e.isDir) {
            dirs.putIfAbsent(e.fullPath, e)
        } else {
            files += e
        }
    }
    return dirs.values.sortedBy { it.name.lowercase() } + files.sortedBy { it.name.lowercase() }
}

fun listArchiveEntries(file: File, ext: String): List<ArchiveEntryInfo> {
    val out = ArrayList<ArchiveEntryInfo>()
    val lower = ext.lowercase()
    when {
        lower in setOf("zip", "apk", "jar") -> {
            ZipFile(file).use { zip ->
                val en = zip.entries()
                while (en.hasMoreElements() && out.size < MAX_ARCHIVE_ENTRIES) {
                    val ze = en.nextElement()
                    val clean = sanitizeEntryPath(ze.name) ?: continue
                    out += ArchiveEntryInfo(
                        fullPath = clean,
                        name = clean.substringAfterLast('/'),
                        isDir = ze.isDirectory,
                        size = ze.size.coerceAtLeast(0L),
                        compressedSize = ze.compressedSize.coerceAtLeast(0L),
                        mtimeMs = ze.time.coerceAtLeast(0L),
                    )
                }
            }
        }
        lower == "7z" -> {
            SevenZFile.builder().setFile(file).get().use { sz ->
                var entry = sz.nextEntry
                while (entry != null && out.size < MAX_ARCHIVE_ENTRIES) {
                    val clean = sanitizeEntryPath(entry.name)
                    if (clean != null) {
                        out += ArchiveEntryInfo(
                            fullPath = clean,
                            name = clean.substringAfterLast('/'),
                            isDir = entry.isDirectory,
                            size = entry.size.coerceAtLeast(0L),
                            compressedSize = entry.size.coerceAtLeast(0L),
                            mtimeMs = runCatching { entry.lastModifiedDate?.time ?: 0L }.getOrDefault(0L),
                        )
                    }
                    entry = sz.nextEntry
                }
            }
        }
        lower == "rar" -> {
            try {
                Archive(file).use { rar ->
                    if (rar.isEncrypted) throw IllegalStateException("Arquivo RAR criptografado.")
                    val headers = rar.fileHeaders
                    if (headers.isEmpty() && file.length() > 64) {
                        throw IllegalStateException("Formato RAR5 ou sem cabeçalhos compatíveis; tente Abrir com app externo.")
                    }
                    for (fh in headers.take(MAX_ARCHIVE_ENTRIES)) {
                        val clean = sanitizeEntryPath(fh.fileName) ?: continue
                        out += ArchiveEntryInfo(
                            fullPath = clean,
                            name = clean.substringAfterLast('/'),
                            isDir = fh.isDirectory,
                            size = fh.fullUnpackSize.coerceAtLeast(0L),
                            compressedSize = fh.fullPackSize.coerceAtLeast(0L),
                            mtimeMs = fh.mTime?.time ?: 0L,
                        )
                    }
                }
            } catch (e: Exception) {
                throw IllegalStateException(
                    "RAR não suportado internamente (${e.message ?: "provável RAR5/criptografado"}). Use Baixar ou Abrir com.",
                )
            }
        }
        lower in setOf("tar", "tgz", "tbz2", "txz") || (lower in setOf("gz", "bz2", "xz") && file.name.contains(".tar.", true)) -> {
            openTarStream(file, lower).use { tar ->
                var entry = tar.nextEntry
                while (entry != null && out.size < MAX_ARCHIVE_ENTRIES) {
                    val clean = sanitizeEntryPath(entry.name)
                    if (clean != null) {
                        out += ArchiveEntryInfo(
                            fullPath = clean,
                            name = clean.substringAfterLast('/'),
                            isDir = entry.isDirectory,
                            size = entry.size.coerceAtLeast(0L),
                            compressedSize = entry.size.coerceAtLeast(0L),
                            mtimeMs = entry.lastModifiedDate?.time ?: 0L,
                        )
                    }
                    entry = tar.nextEntry
                }
            }
        }
        lower in setOf("gz", "bz2", "xz") -> {
            val innerName = file.name.substringBeforeLast('.').ifBlank { "conteudo" }
            out += ArchiveEntryInfo(innerName, innerName, false, file.length(), file.length(), file.lastModified())
        }
        else -> throw IllegalArgumentException("Formato compactado não suportado: .$ext")
    }
    return out
}

private fun openTarStream(file: File, ext: String): TarArchiveInputStream {
    val raw = BufferedInputStream(FileInputStream(file))
    val lowerName = file.name.lowercase()
    val decompressed: InputStream = when {
        ext == "tgz" || lowerName.endsWith(".tar.gz") || ext == "gz" -> GzipCompressorInputStream(raw)
        ext == "tbz2" || lowerName.endsWith(".tar.bz2") || ext == "bz2" -> BZip2CompressorInputStream(raw)
        ext == "txz" || lowerName.endsWith(".tar.xz") || ext == "xz" -> XZCompressorInputStream(raw)
        else -> raw
    }
    return TarArchiveInputStream(decompressed)
}

fun extractArchiveEntrySafely(ctx: Context, archiveFile: File, ext: String, targetPath: String): File {
    val cleanTarget = sanitizeEntryPath(targetPath) ?: throw SecurityException("Caminho inválido no arquivo compactado.")
    val outDir = File(ctx.cacheDir, "archive_preview").also { it.mkdirs() }
    val leafName = cleanTarget.substringAfterLast('/').replace(Regex("[<>:\"|?*\\\\/\\u0000-\\u001f]"), "_")
    val outFile = File(outDir, "${System.nanoTime()}_$leafName")
    if (!outFile.canonicalPath.startsWith(outDir.canonicalPath + File.separator)) {
        throw SecurityException("Tentativa de path traversal bloqueada.")
    }

    class BoundedFileOutputStream(dst: File) : java.io.OutputStream() {
        private val inner = FileOutputStream(dst)
        private var written = 0L
        override fun write(b: Int) {
            if (++written > MAX_EXTRACT_BYTES) throw IllegalStateException("Entrada excede o limite de segurança de 50 MB.")
            inner.write(b)
        }
        override fun write(b: ByteArray, off: Int, len: Int) {
            written += len
            if (written > MAX_EXTRACT_BYTES) throw IllegalStateException("Entrada excede o limite de segurança de 50 MB.")
            inner.write(b, off, len)
        }
        override fun flush() = inner.flush()
        override fun close() = inner.close()
    }

    fun copyBounded(ins: InputStream, dst: File) {
        val buf = ByteArray(64 * 1024)
        var total = 0L
        FileOutputStream(dst).use { os ->
            while (true) {
                val n = ins.read(buf)
                if (n < 0) break
                total += n
                if (total > MAX_EXTRACT_BYTES) throw IllegalStateException("Entrada excede o limite de segurança de 50 MB.")
                os.write(buf, 0, n)
            }
        }
    }

    val lower = ext.lowercase()
    when {
        lower in setOf("zip", "apk", "jar") -> ZipFile(archiveFile).use { zip ->
            val en = zip.entries()
            while (en.hasMoreElements()) {
                val ze = en.nextElement()
                if (!ze.isDirectory && sanitizeEntryPath(ze.name) == cleanTarget) {
                    zip.getInputStream(ze).use { copyBounded(it, outFile) }
                    return outFile
                }
            }
            throw IllegalStateException("Entrada não encontrada no ZIP.")
        }
        lower == "7z" -> SevenZFile.builder().setFile(archiveFile).get().use { sz ->
            var entry = sz.nextEntry
            while (entry != null) {
                if (!entry.isDirectory && sanitizeEntryPath(entry.name) == cleanTarget) {
                    val buf = ByteArray(64 * 1024)
                    var total = 0L
                    FileOutputStream(outFile).use { os ->
                        while (true) {
                            val n = sz.read(buf)
                            if (n <= 0) break
                            total += n
                            if (total > MAX_EXTRACT_BYTES) throw IllegalStateException("Entrada excede 50 MB.")
                            os.write(buf, 0, n)
                        }
                    }
                    return outFile
                }
                entry = sz.nextEntry
            }
            throw IllegalStateException("Entrada não encontrada no 7Z.")
        }
        lower == "rar" -> Archive(archiveFile).use { rar ->
            val fh = rar.fileHeaders.firstOrNull { !it.isDirectory && sanitizeEntryPath(it.fileName) == cleanTarget }
                ?: throw IllegalStateException("Entrada não encontrada no RAR.")
            if (fh.fullUnpackSize > MAX_EXTRACT_BYTES) {
                throw IllegalStateException("Entrada excede o limite de segurança de 50 MB.")
            }
            BoundedFileOutputStream(outFile).use { os -> rar.extractFile(fh, os) }
            return outFile
        }
        lower in setOf("tar", "tgz", "tbz2", "txz") || archiveFile.name.contains(".tar.", true) -> {
            openTarStream(archiveFile, lower).use { tar ->
                var entry = tar.nextEntry
                while (entry != null) {
                    if (!entry.isDirectory && sanitizeEntryPath(entry.name) == cleanTarget) {
                        copyBounded(tar, outFile)
                        return outFile
                    }
                    entry = tar.nextEntry
                }
                throw IllegalStateException("Entrada não encontrada no TAR.")
            }
        }
        lower in setOf("gz", "bz2", "xz") -> {
            val raw = BufferedInputStream(FileInputStream(archiveFile))
            val ins: InputStream = when (lower) {
                "gz" -> GzipCompressorInputStream(raw)
                "bz2" -> BZip2CompressorInputStream(raw)
                else -> XZCompressorInputStream(raw)
            }
            ins.use { copyBounded(it, outFile) }
            return outFile
        }
        else -> throw IllegalStateException("Extração não suportada para .$ext")
    }
}

private fun saveExtractedToDownloads(ctx: Context, name: String, src: File): String? = runCatching {
    if (Build.VERSION.SDK_INT >= 29) {
        val cv = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, name)
            put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/TeleDrive/Extraidos")
        }
        val uri = ctx.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv) ?: return@runCatching null
        ctx.contentResolver.openOutputStream(uri)?.use { os ->
            FileInputStream(src).use { it.copyTo(os, 64 * 1024) }
        }
        "Downloads/TeleDrive/Extraidos/$name"
    } else {
        val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "TeleDrive/Extraidos").also { it.mkdirs() }
        val dst = File(dir, name)
        src.copyTo(dst, overwrite = true)
        dst.absolutePath
    }
}.getOrNull()
