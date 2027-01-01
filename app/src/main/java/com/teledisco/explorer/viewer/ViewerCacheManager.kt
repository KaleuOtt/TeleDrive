package com.teledisco.explorer.viewer

import android.content.Context
import android.net.Uri
import com.teledisco.explorer.App
import com.teledisco.explorer.DlStatus
import com.teledisco.explorer.index.Node
import com.teledisco.explorer.tg.TdClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

data class ViewerHistoryEntry(
    val path: String,
    val name: String,
    val kind: ViewerKind,
    val openedAtMs: Long,
    val positionValue: Long = 0L,
    val positionLabel: String = "",
)

/**
 * Persiste histórico de visualização, posição de reprodução/leitura (ms/página/linha/slide)
 * e trechos de pré-visualização rápida para a listagem de arquivos.
 */
object ViewerHistoryStore {
    private val file by lazy {
        File(com.teledisco.explorer.CatalogStorageMigrator.catalogDir(App.instance.filesDir), "viewer_history_v1.json")
    }
    private val lock = Any()
    private val snippets = ConcurrentHashMap<String, String>()
    private val entries = LinkedHashMap<String, ViewerHistoryEntry>()
    private var loaded = false

    private val _recent = MutableStateFlow<List<ViewerHistoryEntry>>(emptyList())
    val recent: StateFlow<List<ViewerHistoryEntry>> = _recent

    private fun ensureLoaded() {
        if (loaded) return
        loaded = true
        if (!file.exists()) return
        runCatching {
            val root = JSONObject(file.readText(Charsets.UTF_8))
            val arr = root.optJSONArray("entries") ?: JSONArray()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val e = ViewerHistoryEntry(
                    path = o.getString("path"),
                    name = o.getString("name"),
                    kind = runCatching { ViewerKind.valueOf(o.optString("kind")) }.getOrDefault(ViewerKind.CODE_TEXT),
                    openedAtMs = o.optLong("openedAtMs"),
                    positionValue = o.optLong("positionValue", 0L),
                    positionLabel = o.optString("positionLabel", ""),
                )
                entries[e.path] = e
            }
            val sn = root.optJSONObject("snippets")
            if (sn != null) {
                for (k in sn.keys()) snippets[k] = sn.optString(k)
            }
            publish()
        }
    }

    private fun publish() {
        _recent.value = entries.values.sortedByDescending { it.openedAtMs }.take(60)
    }

    private fun save() {
        runCatching {
            val arr = JSONArray()
            entries.values.sortedByDescending { it.openedAtMs }.take(120).forEach { e ->
                arr.put(
                    JSONObject()
                        .put("path", e.path)
                        .put("name", e.name)
                        .put("kind", e.kind.name)
                        .put("openedAtMs", e.openedAtMs)
                        .put("positionValue", e.positionValue)
                        .put("positionLabel", e.positionLabel),
                )
            }
            val sn = JSONObject()
            snippets.entries.take(150).forEach { (k, v) -> sn.put(k, v) }
            val root = JSONObject().put("entries", arr).put("snippets", sn)
            val tmp = File(file.parentFile ?: App.instance.filesDir, "${file.name}.tmp")
            tmp.writeText(root.toString(), Charsets.UTF_8)
            if (!tmp.renameTo(file)) {
                file.writeText(root.toString(), Charsets.UTF_8)
                tmp.delete()
            }
        }
    }

    fun getPosition(path: String): ViewerHistoryEntry? = synchronized(lock) {
        ensureLoaded()
        entries[path]
    }

    fun recordOpened(node: Node, kind: ViewerKind) {
        synchronized(lock) {
            ensureLoaded()
            val prev = entries[node.path]
            entries[node.path] = ViewerHistoryEntry(
                path = node.path,
                name = node.name,
                kind = kind,
                openedAtMs = System.currentTimeMillis(),
                positionValue = prev?.positionValue ?: 0L,
                positionLabel = prev?.positionLabel.orEmpty(),
            )
            publish()
            save()
        }
    }

    fun savePosition(node: Node, kind: ViewerKind, positionValue: Long, positionLabel: String) {
        synchronized(lock) {
            ensureLoaded()
            entries[node.path] = ViewerHistoryEntry(
                path = node.path,
                name = node.name,
                kind = kind,
                openedAtMs = System.currentTimeMillis(),
                positionValue = positionValue,
                positionLabel = positionLabel,
            )
            publish()
            save()
        }
    }

    fun peekSnippet(path: String): String? {
        synchronized(lock) { ensureLoaded() }
        return snippets[path]
    }

    fun putSnippet(path: String, snippet: String) {
        val clean = snippet.replace(Regex("\\s+"), " ").trim().take(120)
        if (clean.isEmpty()) return
        synchronized(lock) {
            ensureLoaded()
            if (snippets[path] == clean) return
            snippets[path] = clean
            save()
        }
    }
}

/**
 * Cache inteligente integrado aos downloads e ao TDLib:
 * - Reutiliza downloads já concluídos pelo usuário.
 * - Reutiliza cache local do TDLib quando completo.
 * - Mantém cache dedicado de visualização para evitar downloads repetidos do Telegram.
 */
object ViewerCacheManager {
    private const val MAX_VIEWER_CACHE_BYTES = 512L * 1024L * 1024L
    const val MAX_CACHE_ASSEMBLE_BYTES = 260L * 1024L * 1024L

    private val perPathMutex = ConcurrentHashMap<String, Mutex>()

    private fun mutexFor(key: String): Mutex = perPathMutex.computeIfAbsent(key) { Mutex() }

    private fun cacheDir(ctx: Context): File = File(ctx.cacheDir, "universal_viewer").also { it.mkdirs() }

    private fun cacheFileFor(ctx: Context, node: Node): File {
        val sig = "${node.path}:${node.size}:${node.parts.firstOrNull()?.msgId ?: 0L}"
        val hex = MessageDigest.getInstance("SHA-1").digest(sig.toByteArray()).joinToString("") { "%02x".format(it) }
        val ext = node.name.substringAfterLast('.', "").takeIf { it.length in 1..10 }
        val fileName = if (ext != null) "$hex.$ext" else hex
        return File(cacheDir(ctx), fileName)
    }

    /** Verifica instantaneamente se já existe cópia local pronta (sem rede). */
    fun findCachedFileSync(ctx: Context, node: Node): File? {
        val f = cacheFileFor(ctx, node)
        if (f.exists() && (node.size <= 0L || f.length() == node.size)) return f
        return null
    }

    /** Garante arquivo local para o visualizador usando Downloads -> TDLib -> Cache -> Telegram. */
    suspend fun ensureLocalFile(
        ctx: Context,
        node: Node,
        onProgress: (done: Long, total: Long, stage: String) -> Unit,
    ): File = mutexFor(node.path).withLock {
        val targetCache = cacheFileFor(ctx, node)
        if (targetCache.exists() && (node.size <= 0L || targetCache.length() == node.size)) {
            targetCache.setLastModified(System.currentTimeMillis())
            extractSnippetIfLightweight(node, targetCache)
            return@withLock targetCache
        }

        // 1. Verifica se o usuário já baixou o arquivo na fila de Downloads
        val dlUriStr = App.instance.downloads.items.value
            .lastOrNull { it.node.path == node.path && it.status == DlStatus.DONE && it.uri != null }
            ?.uri
        if (dlUriStr != null) {
            onProgress(0L, node.size, "Lendo cópia local em Downloads…")
            val copied = withContext(Dispatchers.IO) {
                runCatching {
                    val tmp = File(cacheDir(ctx), "${targetCache.name}.tmp")
                    ctx.contentResolver.openInputStream(Uri.parse(dlUriStr))?.use { ins ->
                        FileOutputStream(tmp).use { os -> ins.copyTo(os, 256 * 1024) }
                    } ?: return@runCatching false
                    if (!tmp.renameTo(targetCache)) {
                        tmp.copyTo(targetCache, overwrite = true)
                        tmp.delete()
                    }
                    true
                }.getOrDefault(false)
            }
            if (copied && targetCache.exists()) {
                pruneCacheIfNeeded(ctx, targetCache)
                extractSnippetIfLightweight(node, targetCache)
                return@withLock targetCache
            }
        }

        // 2. Verifica ou baixa partes via TDLib
        val tg = App.instance.tg
        if (node.parts.isEmpty()) throw IOException("Arquivo sem partes registradas no índice.")
        if (node.size > MAX_CACHE_ASSEMBLE_BYTES) {
            throw IOException("Arquivo grande (${com.teledisco.explorer.ui.fmtSize(node.size)}) para prévia em cache; toque em Baixar ou Abrir com.")
        }

        val tmpOut = File(cacheDir(ctx), "${targetCache.name}.part")
        var totalSoFar = 0L
        val expectedTotal = node.size.takeIf { it > 0L } ?: node.parts.sumOf { it.size }
        try {
            FileOutputStream(tmpOut).use { os ->
                for ((idx, part) in node.parts.withIndex()) {
                    val chat = part.channelId?.let { TdClient.chatIdOfChannel(it) }
                        ?: tg.mainChatId
                        ?: throw IllegalStateException("Canal principal desconhecido.")
                    val file = tg.partFile(chat, part.msgId)
                    val completedPath = file.local.path?.takeIf { file.local.isDownloadingCompleted && it.isNotEmpty() }

                    val localPartFile = if (completedPath != null && File(completedPath).exists()) {
                        File(completedPath)
                    } else {
                        if (tg.isTdlibOffline()) {
                            throw IOException("Sem internet e arquivo fora do cache local.")
                        }
                        val partLabel = if (node.parts.size > 1) "Baixando parte ${idx + 1}/${node.parts.size}…" else "Baixando do Telegram…"
                        val base = totalSoFar
                        val doneFile = coroutineScope {
                            val job = launch {
                                tg.fileUpdates.collect { f ->
                                    if (f.id == file.id) {
                                        onProgress(base + f.local.downloadedSize, expectedTotal, partLabel)
                                    }
                                }
                            }
                            try {
                                tg.download(file.id, priority = 26, timeoutMs = 180_000L)
                            } finally {
                                job.cancel()
                            }
                        }
                        val p = doneFile.local.path
                        if (!doneFile.local.isDownloadingCompleted || p.isNullOrEmpty()) {
                            throw IOException("Download incompleto no cache.")
                        }
                        File(p)
                    }

                    withContext(Dispatchers.IO) {
                        FileInputStream(localPartFile).use { it.copyTo(os, 256 * 1024) }
                    }
                    totalSoFar += localPartFile.length()
                    onProgress(totalSoFar, expectedTotal, "Preparando visualização…")
                }
            }
            if (!tmpOut.renameTo(targetCache)) {
                tmpOut.copyTo(targetCache, overwrite = true)
                tmpOut.delete()
            }
            pruneCacheIfNeeded(ctx, targetCache)
            extractSnippetIfLightweight(node, targetCache)
            return@withLock targetCache
        } catch (e: CancellationException) {
            runCatching { tmpOut.delete() }
            throw e
        } catch (e: Exception) {
            runCatching { tmpOut.delete() }
            throw e
        }
    }

    private fun extractSnippetIfLightweight(node: Node, file: File) {
        val spec = FormatRegistry.identifyByName(node.name, file)
        if (spec.kind == ViewerKind.CODE_TEXT || spec.ext in setOf("csv", "tsv", "md")) {
            runCatching {
                val buf = ByteArray(512)
                val n = FileInputStream(file).use { it.read(buf) }
                if (n > 0) {
                    val text = String(buf, 0, n, Charsets.UTF_8)
                        .lineSequence()
                        .map { it.trim() }
                        .filter { it.isNotEmpty() }
                        .take(3)
                        .joinToString(" · ")
                    if (text.isNotBlank()) ViewerHistoryStore.putSnippet(node.path, text)
                }
            }
        }
    }

    private fun pruneCacheIfNeeded(ctx: Context, keepFile: File) {
        runCatching {
            val files = cacheDir(ctx).listFiles()?.filter { it.isFile && it != keepFile } ?: return
            var total = (files.sumOf { it.length() } + keepFile.length())
            if (total <= MAX_VIEWER_CACHE_BYTES) return
            for (f in files.sortedBy { it.lastModified() }) {
                val sz = f.length()
                if (f.delete()) total -= sz
                if (total <= (MAX_VIEWER_CACHE_BYTES * 3L) / 4L) break
            }
        }
    }
}
