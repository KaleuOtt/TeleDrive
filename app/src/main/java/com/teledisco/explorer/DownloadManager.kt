package com.teledisco.explorer

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.MediaStore
import android.provider.OpenableColumns
import com.teledisco.explorer.backup.HashUtil
import com.teledisco.explorer.backup.BackupEngine
import com.teledisco.explorer.backup.UploadDeduplicator
import com.teledisco.explorer.index.IndexEditor
import com.teledisco.explorer.index.NewFile
import com.teledisco.explorer.index.NewPart
import com.teledisco.explorer.index.Node
import com.teledisco.explorer.index.Part
import com.teledisco.explorer.index.TeleIndex
import com.teledisco.explorer.index.isVideo
import com.teledisco.explorer.index.parentOf
import com.teledisco.explorer.tg.TdClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.update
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
import java.io.InputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

enum class DlStatus { QUEUED, RUNNING, PAUSED, DONE, FAILED, CANCELED }
enum class Kind { DOWN, UP }

data class DlItem(
    val id: Long,
    val node: Node,
    val done: Long,
    val total: Long,
    val status: DlStatus,
    val error: String? = null,
    val uri: String? = null,
    val shareWhenDone: Boolean = false,
    val kind: Kind = Kind.DOWN,
    val srcUri: String? = null,
    val chatId: Long? = null,
    val channelId: Long? = null,
    val backupKey: String? = null,
    val prioritized: Boolean = false,
    val startedAtMs: Long = 0L,
)

/**
 * Gerenciador de transferências:
 * - Downloads simultâneos independentes (1..3 configuráveis).
 * - Uploads manuais com concorrência configurável (1..7) e deduplicação por URI e SHA-256.
 * - Fila com priorização, pausa/retomada, limite opcional de velocidade, histórico persistente e recuperação após reinício.
 */
class DownloadManager(
    private val ctx: Context,
    private val tg: TdClient,
    private val scope: CoroutineScope,
) {
    private val catalogDir = CatalogStorageMigrator.catalogDir(ctx.filesDir)
    private val statsStore = TransferStatsStore(File(catalogDir, "transfer_stats_v1.json"))
    private val historyStore = TransferPersistenceStore(File(catalogDir, "transfers_v1.json"))

    val items = MutableStateFlow<List<DlItem>>(emptyList())
    val stats: StateFlow<TransferStats> get() = _stats
    private val _stats = MutableStateFlow(statsStore.get())

    val shareEvents = MutableSharedFlow<DlItem>(extraBufferCapacity = 8)
    val indexChanged = MutableSharedFlow<Unit>(extraBufferCapacity = 4)

    private val downWake = Channel<Unit>(Channel.CONFLATED)
    private val upWake = Channel<Unit>(Channel.CONFLATED)
    private val dispatchMutex = Mutex()
    private val jobs = ConcurrentHashMap<Long, Job>()
    private val pausedIds = ConcurrentHashMap.newKeySet<Long>()
    private val pausedUploadParts = ConcurrentHashMap<Long, Pair<String, List<NewPart>>>()
    private val pendingLock = Any()
    private val pendingFiles = ArrayList<NewFile>()
    private val backupRowIds = ConcurrentHashMap<String, Long>()
    private val uploadDedupe = UploadDeduplicator(File(catalogDir, "manual_uploads_v1.json"))
    private val latestIndexPaths = AtomicReference<Set<String>?>(null)
    private val activeDownWorkers = AtomicInteger(0)
    private val activeUpWorkers = AtomicInteger(0)
    private val nextId = AtomicLong(1L)

    init {
        restoreFromDisk()

        repeat(MAX_PARALLEL_DOWNLOADS) {
            scope.launch {
                for (u in downWake) {
                    while (true) {
                        val nextItem = claimNextQueued(Kind.DOWN) ?: break
                        try {
                            val job = launch { run(nextItem.id) }
                            jobs[nextItem.id] = job
                            job.join()
                        } finally {
                            jobs.remove(nextItem.id)
                            activeDownWorkers.decrementAndGet()
                            downWake.trySend(Unit)
                        }
                    }
                }
            }
        }

        repeat(MAX_PARALLEL_UPLOADS) {
            scope.launch {
                for (u in upWake) {
                    while (true) {
                        val nextItem = claimNextQueued(Kind.UP) ?: break
                        try {
                            val job = launch { run(nextItem.id) }
                            jobs[nextItem.id] = job
                            job.join()
                        } finally {
                            jobs.remove(nextItem.id)
                            activeUpWorkers.decrementAndGet()
                            upWake.trySend(Unit)
                        }
                    }
                }
            }
        }
    }

    private fun restoreFromDisk() {
        val loaded = historyStore.load()
        if (loaded.isEmpty()) return
        val restored = ArrayList<DlItem>(loaded.size)
        var maxId = 0L
        for (r in loaded) {
            if (r.id > maxId) maxId = r.id
            val parts = parsePartsJson(r.partsJson)
            val effectiveStatus = when (r.status) {
                DlStatus.RUNNING, DlStatus.QUEUED -> DlStatus.QUEUED
                else -> r.status
            }
            restored += DlItem(
                id = r.id,
                node = Node(r.path, false, r.total, r.finishedAtMs, parts),
                done = if (effectiveStatus == DlStatus.DONE) r.total else 0L,
                total = r.total,
                status = effectiveStatus,
                error = r.error,
                uri = r.uri,
                kind = r.kind,
                srcUri = r.srcUri,
                chatId = r.chatId,
                channelId = r.channelId,
            )
        }
        nextId.set(maxId + 1L)
        items.value = restored
    }

    fun recoverPendingWhenReady() {
        val hasQueuedDown = items.value.any { it.kind == Kind.DOWN && it.status == DlStatus.QUEUED }
        val hasQueuedUp = items.value.any { it.kind == Kind.UP && it.status == DlStatus.QUEUED && it.backupKey == null }
        if (hasQueuedDown) downWake.trySend(Unit)
        if (hasQueuedUp) upWake.trySend(Unit)
    }

    private fun persistSnapshot() {
        val list = items.value.filter { it.backupKey == null }.takeLast(200)
        val records = list.map { d ->
            val pArr = JSONArray()
            for (p in d.node.parts) {
                val po = JSONObject().put("msgId", p.msgId).put("size", p.size)
                if (p.channelId != null) po.put("channelId", p.channelId)
                pArr.put(po)
            }
            TransferHistoryRecord(
                id = d.id,
                path = d.node.path,
                name = d.node.name,
                kind = d.kind,
                total = d.total,
                done = d.done,
                status = d.status,
                error = d.error,
                uri = d.uri,
                srcUri = d.srcUri,
                chatId = d.chatId,
                channelId = d.channelId,
                partsJson = pArr.toString(),
                finishedAtMs = System.currentTimeMillis(),
            )
        }
        historyStore.save(records)
    }

    private suspend fun claimNextQueued(kind: Kind): DlItem? = dispatchMutex.withLock {
        val prefs = AppPrefsStore.state.value
        val limit = if (kind == Kind.UP) prefs.maxConcurrentUploads.coerceIn(1, MAX_PARALLEL_UPLOADS)
        else prefs.maxConcurrentDownloads.coerceIn(1, MAX_PARALLEL_DOWNLOADS)
        val counter = if (kind == Kind.UP) activeUpWorkers else activeDownWorkers
        if (counter.get() >= limit) return@withLock null

        val cand = items.value
            .filter { it.kind == kind && it.backupKey == null && it.status == DlStatus.QUEUED }
            .sortedWith(compareByDescending<DlItem> { it.prioritized }.thenBy { it.id })
            .firstOrNull() ?: return@withLock null

        counter.incrementAndGet()
        update(cand.id) { it.copy(status = DlStatus.RUNNING, startedAtMs = System.currentTimeMillis(), error = null) }
        cand
    }

    fun wakeQueues() {
        repeat(MAX_PARALLEL_DOWNLOADS) { downWake.trySend(Unit) }
        repeat(MAX_PARALLEL_UPLOADS) { upWake.trySend(Unit) }
    }

    fun syncRecorded() {
        statsStore.recordSync()
        _stats.value = statsStore.get()
    }

    fun remoteAuditRecorded(missingCount: Int) {
        statsStore.recordRemoteAudit(missingCount)
        _stats.value = statsStore.get()
    }

    // ---------- fila ----------
    fun enqueue(nodes: List<Node>, index: TeleIndex, shareWhenDone: Boolean = false): Int {
        val busy = items.value
            .filter { it.kind == Kind.DOWN && (it.status == DlStatus.QUEUED || it.status == DlStatus.RUNNING) }
            .map { it.node.path }.toSet()
        val files = nodes.flatMap { collectFiles(it, index) }
            .distinctBy { it.path }
            .filter { it.path !in busy }
        val added = files.map { DlItem(nextId.getAndIncrement(), it, 0L, it.size, DlStatus.QUEUED, shareWhenDone = shareWhenDone) }
        if (added.isNotEmpty()) {
            items.update { it + added }
            persistSnapshot()
            repeat(MAX_PARALLEL_DOWNLOADS) { downWake.trySend(Unit) }
        }
        return added.size
    }

    /** chatId == null => canal principal. channelId = id do canal registrado nas partes (null no principal). */
    fun enqueueUploads(
        uris: List<Uri>,
        targetDir: String,
        chatId: Long?,
        channelId: Long?,
        existingIndexPaths: Set<String>? = null,
    ): Int {
        if (existingIndexPaths != null) latestIndexPaths.set(existingIndexPaths)
        val res = ctx.contentResolver
        val activeSrcs = items.value
            .filter {
                it.kind == Kind.UP &&
                    it.backupKey == null &&
                    (it.status == DlStatus.QUEUED || it.status == DlStatus.RUNNING || it.status == DlStatus.PAUSED) &&
                    parentOf(it.node.path).equals(targetDir, ignoreCase = true)
            }
            .mapNotNull { it.srcUri }
            .toSet()

        val uniqueUris = uris.distinctBy { it.toString() }.filter { it.toString() !in activeSrcs }
        val added = uniqueUris.map { u ->
            var name = "arquivo"
            var size = 0L
            if (u.scheme == "file") {
                val f = u.path?.let { File(it) }
                if (f != null && f.exists()) {
                    name = f.name
                    size = f.length()
                }
            } else {
                runCatching {
                    res.query(u, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
                        if (c.moveToFirst()) {
                            name = c.getString(0) ?: name
                            if (!c.isNull(1)) size = c.getLong(1)
                        }
                    }
                }
                if (size <= 0L) {
                    runCatching {
                        res.openAssetFileDescriptor(u, "r")?.use { afd ->
                            if (afd.length > 0L) size = afd.length
                        }
                    }
                }
            }
            val safe = name.replace(Regex("[<>:\"|?*\\\\/\\u0000-\\u001f]"), "_").trim().ifEmpty { "arquivo" }
            val path = if (targetDir == "/") "/$safe" else "$targetDir/$safe"
            DlItem(
                nextId.getAndIncrement(), Node(path, false, size, 0, emptyList()), 0L, size, DlStatus.QUEUED,
                kind = Kind.UP, srcUri = u.toString(), chatId = chatId, channelId = channelId,
            )
        }
        if (added.isNotEmpty()) {
            items.update { it + added }
            persistSnapshot()
            repeat(MAX_PARALLEL_UPLOADS) { upWake.trySend(Unit) }
        }
        return added.size
    }

    /** Espelha o progresso do BackupEngine na aba Transferências sem criar fila concorrente. */
    fun mirrorBackupTransfer(
        meta: BackupEngine.QueuedBackupTransfer,
        event: BackupEngine.BackupTransferMirrorEvent,
    ) {
        val rowId = backupRowIds.computeIfAbsent(meta.key) {
            val id = nextId.getAndIncrement()
            val item = DlItem(
                id = id,
                node = Node(meta.targetPath, false, meta.size, meta.mtimeMs, emptyList()),
                done = 0L,
                total = meta.size,
                status = DlStatus.QUEUED,
                kind = Kind.UP,
                chatId = meta.chatId,
                backupKey = meta.key,
            )
            items.update { it + item }
            id
        }
        when (event) {
            BackupEngine.BackupTransferMirrorEvent.Queued -> Unit
            is BackupEngine.BackupTransferMirrorEvent.Running -> update(rowId) {
                it.copy(
                    status = DlStatus.RUNNING,
                    done = event.bytesDone,
                    total = event.total,
                    startedAtMs = if (it.startedAtMs == 0L) System.currentTimeMillis() else it.startedAtMs,
                )
            }
            BackupEngine.BackupTransferMirrorEvent.Done -> {
                val item = items.value.firstOrNull { it.id == rowId }
                val elapsed = ((System.currentTimeMillis() - (item?.startedAtMs ?: System.currentTimeMillis())).coerceAtLeast(1000L))
                val bps = ((item?.total ?: meta.size) * 1000L) / elapsed
                statsStore.recordUploadSuccess(meta.size, bps)
                _stats.value = statsStore.get()
                update(rowId) { it.copy(status = DlStatus.DONE, done = it.total, error = null) }
            }
            is BackupEngine.BackupTransferMirrorEvent.Failed -> {
                statsStore.recordFailure()
                _stats.value = statsStore.get()
                update(rowId) { it.copy(status = DlStatus.FAILED, error = event.error) }
            }
            BackupEngine.BackupTransferMirrorEvent.Paused -> update(rowId) {
                it.copy(status = DlStatus.PAUSED, error = "Pausado pelo usuário")
            }
        }
    }

    fun pause(id: Long) {
        val item = items.value.firstOrNull { it.id == id } ?: return
        if (item.backupKey != null) {
            App.instance.backup.pauseBackup()
            update(id) { it.copy(status = DlStatus.PAUSED, error = "Pausado") }
            return
        }
        when (item.status) {
            DlStatus.QUEUED -> {
                update(id) { it.copy(status = DlStatus.PAUSED, error = "Pausado") }
                persistSnapshot()
            }
            DlStatus.RUNNING -> {
                pausedIds += id
                jobs[id]?.cancel()
            }
            else -> Unit
        }
    }

    fun cancel(id: Long) {
        val item = items.value.firstOrNull { it.id == id } ?: return
        if (item.backupKey != null) {
            App.instance.backup.pauseBackup()
            update(id) { it.copy(status = DlStatus.CANCELED, error = "Pausado") }
            return
        }
        pausedIds.remove(id)
        val pausedState = pausedUploadParts.remove(id)
        if (pausedState != null) {
            uploadDedupe.releaseReservation(pausedState.first, parentOf(item.node.path))
            val orphanMsgIds = pausedState.second.map { it.msgId }
            val chatId = item.chatId ?: tg.mainChatId
            if (chatId != null && orphanMsgIds.isNotEmpty()) {
                scope.launch(NonCancellable) {
                    runCatching { tg.deleteMessages(chatId, orphanMsgIds) }
                }
            }
        }
        when (item.status) {
            DlStatus.QUEUED, DlStatus.PAUSED -> {
                update(id) { it.copy(status = DlStatus.CANCELED, error = "Cancelado pelo usuário") }
                persistSnapshot()
            }
            DlStatus.RUNNING -> jobs[id]?.cancel()
            else -> Unit
        }
    }

    fun cancelAll() {
        val hasBackupActive = items.value.any { it.backupKey != null && (it.status == DlStatus.QUEUED || it.status == DlStatus.RUNNING) }
        if (hasBackupActive) App.instance.backup.pauseBackup()
        val toCancel = items.value.filter { it.status == DlStatus.QUEUED || it.status == DlStatus.RUNNING || it.status == DlStatus.PAUSED }
        for (d in toCancel) cancel(d.id)
        AppLogger.log("Transferências", "Canceladas ${toCancel.size} transferência(s) da fila.")
    }

    fun prioritize(id: Long) {
        update(id) { if (it.status == DlStatus.QUEUED) it.copy(prioritized = true) else it }
    }

    fun retry(id: Long): Boolean {
        val item = items.value.firstOrNull { it.id == id } ?: return false
        if (item.backupKey != null) {
            App.instance.backup.resumeOrStartAsync()
            return false
        }
        if (item.status != DlStatus.FAILED && item.status != DlStatus.CANCELED && item.status != DlStatus.PAUSED) return false
        val keepDone = if (item.status == DlStatus.PAUSED) item.done else 0L
        update(id) { it.copy(status = DlStatus.QUEUED, done = keepDone, error = null) }
        persistSnapshot()
        if (item.kind == Kind.UP) upWake.trySend(Unit) else downWake.trySend(Unit)
        return true
    }

    fun retryAllFailed(): Int {
        val failed = items.value.filter { it.status == DlStatus.FAILED }
        var count = 0
        for (d in failed) {
            if (retry(d.id)) count++
        }
        return count
    }

    fun clearFinished() {
        items.update { l -> l.filter { it.status == DlStatus.QUEUED || it.status == DlStatus.RUNNING || it.status == DlStatus.PAUSED } }
        persistSnapshot()
    }

    private fun collectFiles(n: Node, idx: TeleIndex): List<Node> =
        if (!n.isDir) listOf(n) else idx.children[n.path].orEmpty().flatMap { collectFiles(it, idx) }

    private fun update(id: Long, f: (DlItem) -> DlItem) {
        items.update { l -> l.map { if (it.id == id) f(it) else it } }
    }

    private suspend fun run(id: Long) {
        val item = items.value.firstOrNull { it.id == id } ?: return
        if (item.status != DlStatus.RUNNING) return
        if (item.kind == Kind.UP) runUpload(id, item) else runDownload(id, item)
    }

    private suspend fun throttleBytesIfConfigured(bytesProcessed: Long, startMs: Long) {
        val kbps = AppPrefsStore.state.value.speedLimitKbps
        if (kbps <= 0 || bytesProcessed <= 0L) return
        val expectedMs = (bytesProcessed * 1000L) / (kbps.toLong() * 1024L)
        val elapsedMs = System.currentTimeMillis() - startMs
        val delta = expectedMs - elapsedMs
        if (delta > 15L) delay(delta.coerceAtMost(2_000L))
    }

    // ---------- download ----------
    private suspend fun runDownload(id: Long, item: DlItem) {
        val resolver = ctx.contentResolver
        var uri: Uri? = null
        var isCustomSaf = false
        val startedMs = System.currentTimeMillis()
        try {
            val node = item.node
            require(node.parts.isNotEmpty()) { "O índice não lista partes para este arquivo." }
            val (okSpace, avail) = LocalStorageConfig.checkSpace(ctx, node.size)
            if (!okSpace) {
                val availStr = if (avail >= 0) " (${com.teledisco.explorer.ui.fmtSize(avail)} livres)" else ""
                throw IOException("Espaço insuficiente ou destino inacessível para baixar ${node.name}$availStr.")
            }
            val destCfg = LocalStorageConfig.settings.value
            val created = createEntry(node, destCfg)
            uri = created.first
            isCustomSaf = created.second

            var base = 0L
            val out = resolver.openOutputStream(uri, "w") ?: throw IOException("Não consegui abrir o arquivo de destino.")
            out.buffered(1 shl 20).use { os ->
                for (part in node.parts) {
                    val chatId = part.channelId?.let { TdClient.chatIdOfChannel(it) }
                        ?: tg.mainChatId
                        ?: throw IllegalStateException("Canal principal desconhecido. Atualize o índice.")

                    val file = tg.partFile(chatId, part.msgId)
                    var lastProgressEmitMs = 0L

                    val progress = scope.launch {
                        tg.fileUpdates.filter { it.id == file.id }.collect { f ->
                            val now = System.currentTimeMillis()
                            if (now - lastProgressEmitMs >= 180L || f.local.isDownloadingCompleted) {
                                lastProgressEmitMs = now
                                update(id) { it.copy(done = base + f.local.downloadedSize) }
                            }
                        }
                    }
                    try {
                        val done = try {
                            tg.download(file.id, priority = if (item.prioritized) 28 else 20)
                        } finally {
                            progress.cancel()
                        }

                        val path = done.local.path
                        if (!done.local.isDownloadingCompleted || path.isNullOrEmpty()) {
                            throw IOException("Download da parte incompleto.")
                        }
                        val onDisk = File(path)
                        if (part.size > 0 && onDisk.length() != part.size) {
                            throw IOException("Tamanho da parte não confere (${onDisk.length()} ≠ ${part.size}).")
                        }
                        FileInputStream(onDisk).use { it.copyTo(os, 1 shl 20) }
                    } finally {
                        withContext(NonCancellable) { runCatching { tg.deleteFile(file.id) } }
                    }
                    base += part.size
                    update(id) { it.copy(done = base) }
                    throttleBytesIfConfigured(base, startedMs)
                }
            }

            if (!isCustomSaf) {
                val cv = ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }
                resolver.update(uri, cv, null, null)
            }
            val elapsed = (System.currentTimeMillis() - startedMs).coerceAtLeast(1_000L)
            val bps = (node.size * 1000L) / elapsed
            statsStore.recordDownloadSuccess(node.size, bps)
            _stats.value = statsStore.get()
            AppLogger.log("Download", "Concluído: ${node.name} (${node.size} bytes)")
            update(id) { it.copy(status = DlStatus.DONE, done = it.total, uri = uri.toString()) }
            persistSnapshot()
            if (item.shareWhenDone) items.value.firstOrNull { it.id == id }?.let { shareEvents.tryEmit(it) }
        } catch (e: CancellationException) {
            uri?.let { runCatching { resolver.delete(it, null, null) } }
            val wasPause = pausedIds.remove(id)
            update(id) {
                if (wasPause) it.copy(status = DlStatus.PAUSED, done = 0L, error = "Pausado pelo usuário")
                else it.copy(status = DlStatus.CANCELED)
            }
            persistSnapshot()
            throw e
        } catch (e: Exception) {
            uri?.let { runCatching { resolver.delete(it, null, null) } }
            pausedIds.remove(id)
            statsStore.recordFailure()
            _stats.value = statsStore.get()
            AppLogger.error("Download", "Falha em ${item.node.name}", e)
            update(id) { it.copy(status = DlStatus.FAILED, error = e.message ?: e.javaClass.simpleName) }
            persistSnapshot()
        }
    }

    // ---------- upload ----------
    private suspend fun copyChunkThrottled(ins: InputStream, out: File, limit: Long, startMs: Long, baseCopied: Long): Long {
        var left = limit
        var writtenTotal = 0L
        val buf = ByteArray(256 * 1024)
        FileOutputStream(out).use { os ->
            while (left > 0) {
                val r = withContext(Dispatchers.IO) {
                    ins.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
                }
                if (r < 0) break
                withContext(Dispatchers.IO) { os.write(buf, 0, r) }
                left -= r
                writtenTotal += r
                throttleBytesIfConfigured(baseCopied + writtenTotal, startMs)
            }
        }
        return limit - left
    }

    private fun extractVideoThumb(srcUri: Uri, dst: File, nodePath: String): Pair<Int, Int>? = runCatching {
        val r = MediaMetadataRetriever()
        try {
            r.setDataSource(ctx, srcUri)
            val raw = r.getFrameAtTime(1_000_000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                ?: r.getFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                ?: return@runCatching null
            val ratio = minOf(320f / raw.width, 320f / raw.height, 1f)
            val w = (raw.width * ratio).toInt().coerceAtLeast(1)
            val h = (raw.height * ratio).toInt().coerceAtLeast(1)
            val bmp = if (w == raw.width && h == raw.height) raw else Bitmap.createScaledBitmap(raw, w, h, true).also { raw.recycle() }
            FileOutputStream(dst).use { os -> bmp.compress(Bitmap.CompressFormat.JPEG, 82, os) }
            ThumbLoader.put(nodePath, bmp)
            w to h
        } finally {
            runCatching { r.release() }
        }
    }.getOrNull()

    private suspend fun runUpload(id: Long, item: DlItem) {
        val dir = File(ctx.cacheDir, "up-$id").also { it.mkdirs() }
        val resumedState = pausedUploadParts.remove(id)
        val sent = ArrayList<NewPart>(resumedState?.second.orEmpty())
        val sentMsgs = ArrayList<Long>(sent.map { it.msgId })
        val chatId = item.chatId ?: tg.mainChatId
        val targetDir = parentOf(item.node.path)
        var reservedSha256: String? = resumedState?.first
        val startedMs = System.currentTimeMillis()
        try {
            chatId ?: throw IllegalStateException("Canal principal desconhecido. Atualize o índice.")
            val srcUriStr = item.srcUri ?: throw IOException("Origem do arquivo ausente.")
            val srcUri = Uri.parse(srcUriStr)

            val sha256 = reservedSha256 ?: withContext(Dispatchers.IO) {
                val hashIn = ctx.contentResolver.openInputStream(srcUri)
                    ?: throw IOException("Não consegui abrir o arquivo escolhido.")
                HashUtil.sha256(hashIn)
            }
            if (resumedState == null) {
                val backupMatch = runCatching { App.instance.backup.historyStore.entryForHash(sha256) }.getOrNull()
                when (
                    val res = uploadDedupe.tryReserve(
                        sha256 = sha256,
                        targetDir = targetDir,
                        existingIndexPaths = latestIndexPaths.get(),
                        backupEntryTargetPath = backupMatch?.targetPath,
                    )
                ) {
                    UploadDeduplicator.ReserveResult.DuplicateInFlight -> {
                        update(id) { it.copy(status = DlStatus.DONE, done = it.total, error = "Duplicata ignorada (já em envio)") }
                        persistSnapshot()
                        return
                    }
                    is UploadDeduplicator.ReserveResult.AlreadySent -> {
                        update(id) { it.copy(status = DlStatus.DONE, done = it.total, error = "Duplicata ignorada (conteúdo já na pasta)") }
                        persistSnapshot()
                        return
                    }
                    UploadDeduplicator.ReserveResult.Reserved -> {
                        reservedSha256 = sha256
                    }
                }
            }

            val partSize = 1900L * 1024 * 1024
            val total = item.total
            val n = if (total > 0) ((total + partSize - 1) / partSize).toInt() else 1
            val name = item.node.name

            val thumbFile = File(dir, "thumb.jpg")
            val thumbDim = if (item.node.isVideo()) {
                extractVideoThumb(srcUri, thumbFile, item.node.path)
            } else null

            val ins = ctx.contentResolver.openInputStream(srcUri)
                ?: throw IOException("Não consegui abrir o arquivo escolhido.")
            var sentBytes = sent.sumOf { it.size }
            ins.buffered(1 shl 20).use { input ->
                // Pula bytes de partes já enviadas se retomando após pausa
                if (sentBytes > 0L) {
                    withContext(Dispatchers.IO) {
                        var toSkip = sentBytes
                        val discard = ByteArray(64 * 1024)
                        while (toSkip > 0L) {
                            val s = input.skip(toSkip)
                            if (s > 0L) toSkip -= s
                            else {
                                val r = input.read(discard, 0, minOf(discard.size.toLong(), toSkip).toInt())
                                if (r < 0) break
                                toSkip -= r
                            }
                        }
                    }
                }
                for (idx in (sent.size + 1)..n) {
                    val partName = if (n == 1) name else "$name.parte" + idx.toString().padStart(3, '0')
                    val f = File(dir, partName)
                    val written = copyChunkThrottled(input, f, partSize, startedMs, sentBytes)
                    if (written == 0L) throw IOException("Arquivo vazio ou ilegível.")
                    val caption = buildString {
                        append("📁 ").append(item.node.path)
                        if (n > 1) append(" (parte $idx/$n)")
                        append("\n#td-sha256:").append(sha256)
                    }
                    val base = sentBytes
                    var lastProgressEmitMs = 0L
                    val useThumb = if (idx == 1 && thumbDim != null) thumbFile else null
                    val msgId = tg.sendDocument(
                        chatId, f, caption,
                        thumbFile = useThumb,
                        thumbWidth = thumbDim?.first ?: 0,
                        thumbHeight = thumbDim?.second ?: 0,
                    ) { up ->
                        val now = System.currentTimeMillis()
                        if (now - lastProgressEmitMs >= 180L || up >= written) {
                            lastProgressEmitMs = now
                            update(id) { it.copy(done = base + up) }
                        }
                    }
                    f.delete()
                    sentMsgs += msgId
                    sent += NewPart(msgId, written, item.channelId)
                    sentBytes += written
                    update(id) { it.copy(done = sentBytes) }
                }
            }

            uploadDedupe.markConfirmed(sha256, targetDir, item.node.path)
            reservedSha256 = null
            synchronized(pendingLock) {
                pendingFiles += NewFile(item.node.path, sentBytes, sent.toList())
            }
            val elapsed = (System.currentTimeMillis() - startedMs).coerceAtLeast(1_000L)
            val bps = (sentBytes * 1000L) / elapsed
            statsStore.recordUploadSuccess(sentBytes, bps)
            _stats.value = statsStore.get()
            AppLogger.log("Upload", "Enviado: ${item.node.path} ($sentBytes bytes)")
            update(id) { it.copy(status = DlStatus.DONE, done = sentBytes, total = sentBytes) }
            persistSnapshot()
            try {
                maybePublish()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                update(id) { it.copy(error = "Enviado, mas falhou ao atualizar o índice (${e.message}). Tente enviar outro arquivo para registrar.") }
                persistSnapshot()
            }
        } catch (e: CancellationException) {
            val isPause = pausedIds.remove(id)
            if (isPause && reservedSha256 != null) {
                pausedUploadParts[id] = reservedSha256!! to sent.toList()
                val keptDone = sent.sumOf { it.size }
                update(id) { it.copy(status = DlStatus.PAUSED, done = keptDone, error = "Pausado pelo usuário") }
            } else {
                reservedSha256?.let { uploadDedupe.releaseReservation(it, targetDir) }
                withContext(NonCancellable) {
                    if (chatId != null && sentMsgs.isNotEmpty()) runCatching { tg.deleteMessages(chatId, sentMsgs) }
                }
                update(id) { it.copy(status = DlStatus.CANCELED) }
            }
            persistSnapshot()
            throw e
        } catch (e: Exception) {
            pausedIds.remove(id)
            reservedSha256?.let { uploadDedupe.releaseReservation(it, targetDir) }
            statsStore.recordFailure()
            _stats.value = statsStore.get()
            AppLogger.error("Upload", "Falha em ${item.node.name}", e)
            update(id) { it.copy(status = DlStatus.FAILED, error = e.message ?: e.javaClass.simpleName) }
            persistSnapshot()
        } finally {
            runCatching { dir.deleteRecursively() }
        }
    }

    private suspend fun maybePublish() {
        val pendingCount = synchronized(pendingLock) { pendingFiles.size }
        val moreManualActive = items.value.any {
            it.kind == Kind.UP && it.backupKey == null && (it.status == DlStatus.QUEUED || it.status == DlStatus.RUNNING)
        }
        if (pendingCount >= 20 || !moreManualActive) publishPending()
    }

    private suspend fun publishPending() {
        tg.indexMutex.withLock {
            val batch = synchronized(pendingLock) {
                if (pendingFiles.isEmpty()) emptyList()
                else pendingFiles.toList().also { pendingFiles.clear() }
            }
            if (batch.isEmpty()) return
            try {
                val expectedIds = batch.flatMap { it.parts }.map { it.msgId }.toSet()
                tg.publishMergedBatch(expectedIds) { latest ->
                    IndexEditor.addFiles(latest, batch)
                }
                statsStore.recordSync()
                _stats.value = statsStore.get()
            } catch (e: Exception) {
                synchronized(pendingLock) { pendingFiles.addAll(0, batch) }
                throw e
            }
        }
        indexChanged.tryEmit(Unit)
    }

    private fun parsePartsJson(raw: String): List<Part> = runCatching {
        val arr = JSONArray(raw)
        (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            Part(
                msgId = o.getLong("msgId"),
                size = o.optLong("size"),
                channelId = if (o.isNull("channelId")) null else o.optLong("channelId"),
            )
        }
    }.getOrDefault(emptyList())

    companion object {
        const val MAX_PARALLEL_UPLOADS = 7
        const val MAX_PARALLEL_DOWNLOADS = 3
    }

    private fun createEntry(node: Node, destCfg: LocalStorageSettings): Pair<Uri, Boolean> {
        val dir = parentOf(node.path).trim('/')
        if (destCfg.useCustomDir && !destCfg.treeUri.isNullOrBlank()) {
            val status = LocalStorageConfig.inspectStatus(ctx, destCfg)
            if (!status.accessible) {
                throw IOException("Destino local inacessível: ${status.detail}")
            }
            val outUri = LocalStorageConfig.createOutputInCustomTree(
                ctx = ctx,
                treeUri = Uri.parse(destCfg.treeUri),
                relativeDir = dir,
                displayName = node.name,
                mimeType = mimeOf(node.name),
            )
            return outUri to true
        }
        val rel = if (dir.isEmpty()) "Download/TeleDrive" else "Download/TeleDrive/$dir"
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, node.name)
            put(MediaStore.Downloads.MIME_TYPE, mimeOf(node.name))
            put(MediaStore.Downloads.RELATIVE_PATH, rel)
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val uri = ctx.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: throw IOException("Não foi possível criar o arquivo em Downloads.")
        return uri to false
    }
}
