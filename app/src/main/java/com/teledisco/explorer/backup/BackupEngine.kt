package com.teledisco.explorer.backup

import com.teledisco.explorer.index.IndexEditor
import com.teledisco.explorer.index.IndexParser
import com.teledisco.explorer.index.NewFile
import com.teledisco.explorer.index.NewPart
import com.teledisco.explorer.index.TeleIndex
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.InputStream
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class BackupEngine(
    private val store: BackupHistoryStore,
    private val gateway: BackupGateway,
    private val scanner: suspend () -> SourceScanResult,
    private val indexMutex: Mutex = Mutex(),
    private val maxPartBytes: Long = DEFAULT_MAX_PART_BYTES,
    private val retryDelaysMs: List<Long> = listOf(1_000L, 3_000L, 7_000L),
    private val maxParallelUploads: Int = DEFAULT_PARALLEL_UPLOADS,
    private val maxParallelUploadsProvider: () -> Int = { maxParallelUploads },
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val onMirrorTransfer: (QueuedBackupTransfer, BackupTransferMirrorEvent) -> Unit = { _, _ -> },
    private val onEntriesDeletedLocally: suspend (List<BackupHistoryEntry>) -> Unit = { _ -> },
    private val shouldKeepRemoteOnLocalDelete: () -> Boolean = { true },
) {
    data class QueuedBackupTransfer(
        val key: String,
        val targetPath: String,
        val size: Long,
        val mtimeMs: Long,
        val chatId: Long,
    )

    sealed interface BackupTransferMirrorEvent {
        data object Queued : BackupTransferMirrorEvent
        data class Running(val bytesDone: Long, val total: Long) : BackupTransferMirrorEvent
        data object Done : BackupTransferMirrorEvent
        data class Failed(val error: String) : BackupTransferMirrorEvent
        data object Paused : BackupTransferMirrorEvent
    }

    private val runMutex = Mutex()
    private val pauseRequested = AtomicBoolean(false)

    private val _progress = MutableStateFlow(
        BackupProgress(state = if (store.isPaused()) BackupExecutionState.PAUSED else BackupExecutionState.IDLE),
    )
    val progress: StateFlow<BackupProgress> = _progress

    fun isRunning(): Boolean = runMutex.isLocked

    fun requestPause() {
        pauseRequested.set(true)
    }

    private data class ActiveTransferSnapshot(
        val name: String,
        val done: Long,
        val total: Long,
    )

    private class PendingUploadWork(
        val file: ScannedBackupFile,
        val sha256: String,
        val targetPath: String,
        val chatId: Long,
        val channelId: Long?,
        val existingTx: PendingUploadTx?,
        val isModifiedVersion: Boolean,
    ) {
        fun toTransferMeta() = QueuedBackupTransfer(
            key = "$sha256|$targetPath",
            targetPath = targetPath,
            size = file.size,
            mtimeMs = file.mtimeMs,
            chatId = chatId,
        )
    }

    suspend fun runBackup(allowResumeIfPaused: Boolean = true): BackupRunRecord {
        if (!runMutex.tryLock()) {
            val activeRun = store.listRuns().firstOrNull()
            return activeRun ?: BackupRunRecord(
                runId = UUID.randomUUID().toString(),
                startedAt = clock(),
                finishedAt = clock(),
                foundCount = _progress.value.found,
                newCount = _progress.value.newFiles,
                existingCount = _progress.value.existing,
                skippedDuplicateCount = _progress.value.skippedDuplicate,
                uploadedCount = _progress.value.uploaded,
                reconciledCount = _progress.value.reconciled,
                errorCount = _progress.value.errors,
                finalState = _progress.value.state,
                summary = "Backup já está em execução.",
            )
        }

        val startedAt = clock()
        pauseRequested.set(false)
        val diagnostics = ArrayList<BackupDiagnosticItem>()
        val indexBatch = ArrayList<NewFile>()
        var foundCount = 0
        var newCount = 0
        var existingCount = 0
        var skippedDuplicateCount = 0
        var uploadedCount = 0
        var reconciledCount = 0
        var errorCount = 0
        var finalState = BackupExecutionState.COMPLETED
        var summary = ""

        try {
            if (!gateway.isNetworkAllowed()) {
                val reason = gateway.networkBlockedReason()
                finalState = BackupExecutionState.WAITING_NETWORK
                summary = reason
                _progress.value = BackupProgress(state = BackupExecutionState.WAITING_NETWORK)
                val rec = BackupRunRecord(
                    runId = UUID.randomUUID().toString(),
                    startedAt = startedAt,
                    finishedAt = clock(),
                    foundCount = 0, newCount = 0, existingCount = 0, skippedDuplicateCount = 0,
                    uploadedCount = 0, reconciledCount = 0, errorCount = 0,
                    finalState = finalState, summary = summary, diagnostics = diagnostics,
                )
                store.appendRun(rec)
                return rec
            }

            _progress.value = BackupProgress(state = BackupExecutionState.RECONCILING)
            gateway.ensureMainChannel()

            // Passo 0: Reconciliar transações pendentes pós-queda antes de escanear/enviar
            reconciledCount = reconcilePendingTransactions(indexBatch, diagnostics)

            // Passo 1: Escanear somente as pastas selecionadas
            _progress.value = BackupProgress(
                state = BackupExecutionState.SCANNING,
                reconciled = reconciledCount,
            )
            val scanResult = scanner()
            foundCount = scanResult.files.size + scanResult.skippedOverlaps
            skippedDuplicateCount += scanResult.skippedOverlaps

            for (fe in scanResult.folderErrors) {
                errorCount++
                diagnostics += BackupDiagnosticItem(
                    path = fe.uri,
                    name = fe.label,
                    sha256Short = null,
                    outcome = DiagnosticOutcome.SOURCE_ERROR,
                    detail = fe.detail,
                )
            }

            val currentIndex = IndexParser.parse(gateway.fetchLatestIndexJson())

            // Passo 2: Identificação SHA-256 + deduplicação + detecção de modificação
            val queue = ArrayList<PendingUploadWork>()
            val seenHashesThisRun = HashSet<String>(store.confirmedCount() + scanResult.files.size)
            val usedTargetPaths = HashSet<String>(currentIndex.nodes.keys.map { it.lowercase() })
            var pendingStatWrites = 0

            try {
                for (file in scanResult.files) {
                    if (pauseRequested.get()) {
                        store.setPaused(true)
                        finalState = BackupExecutionState.PAUSED
                        summary = "Backup pausado durante a análise."
                        break
                    }

                    diagnostics += BackupDiagnosticItem(
                        path = file.relativePath,
                        name = file.name,
                        sha256Short = null,
                        outcome = DiagnosticOutcome.FOUND,
                    )

                    val sourceKey = "${file.sourceId}|${file.relativePath.lowercase()}"
                    val now = clock()
                    val sha256 = try {
                        store.lookupSafeHash(sourceKey, file.size, file.mtimeMs, now) ?: run {
                            gateway.hashComputeHook(file)
                            HashUtil.sha256(file.openStream()).also { computed ->
                                store.putStatHash(sourceKey, file.size, file.mtimeMs, computed, now, persistImmediately = false)
                                if (++pendingStatWrites >= 25) {
                                    store.flushStatCacheIfDirty()
                                    pendingStatWrites = 0
                                }
                            }
                        }
                    } catch (e: Exception) {
                        errorCount++
                        diagnostics += BackupDiagnosticItem(
                            path = file.relativePath,
                            name = file.name,
                            sha256Short = null,
                            outcome = DiagnosticOutcome.FAILED,
                            detail = "Falha ao ler/calcular hash: ${e.message ?: e.javaClass.simpleName}",
                        )
                        continue
                    }

                    val shortHash = sha256.take(12)

                    // Deduplicação dentro do próprio lote atual
                    if (sha256 in seenHashesThisRun) {
                        skippedDuplicateCount++
                        diagnostics += BackupDiagnosticItem(
                            path = file.relativePath,
                            name = file.name,
                            sha256Short = shortHash,
                            outcome = DiagnosticOutcome.SKIPPED_DUPLICATE,
                            detail = "Conteúdo duplicado ignorado neste lote.",
                        )
                        continue
                    }

                    val confirmedByHash = store.entryForHash(sha256)
                    if (confirmedByHash != null && confirmedByHash.status == BackupEntryStatus.CONFIRMED) {
                        seenHashesThisRun += sha256
                        val sameLocation = confirmedByHash.sourceId == file.sourceId &&
                            confirmedByHash.sourceRelativePath.equals(file.relativePath, ignoreCase = true)
                        if (sameLocation) {
                            existingCount++
                            diagnostics += BackupDiagnosticItem(
                                path = file.relativePath,
                                name = file.name,
                                sha256Short = shortHash,
                                outcome = DiagnosticOutcome.ALREADY_BACKED_UP,
                            )
                        } else {
                            skippedDuplicateCount++
                            diagnostics += BackupDiagnosticItem(
                                path = file.relativePath,
                                name = file.name,
                                sha256Short = shortHash,
                                outcome = DiagnosticOutcome.SKIPPED_DUPLICATE,
                                detail = "Conteúdo idêntico já armazenado em ${confirmedByHash.targetPath}",
                            )
                        }
                        // Se o arquivo existe no histórico mas por algum motivo ainda faltava no índice JSON, restaura a entrada sem reenviar
                        if (confirmedByHash.partMsgIds.isNotEmpty() && confirmedByHash.targetPath !in currentIndex.nodes) {
                            val (_, resolvedChId) = gateway.ensureTargetChannel(confirmedByHash.targetPath)
                            val parts = if (confirmedByHash.partSizes.size == confirmedByHash.partMsgIds.size && confirmedByHash.partSizes.isNotEmpty()) {
                                confirmedByHash.partMsgIds.mapIndexed { idx, id -> NewPart(id, confirmedByHash.partSizes[idx], resolvedChId) }
                            } else if (confirmedByHash.partMsgIds.size == 1) {
                                listOf(NewPart(confirmedByHash.partMsgIds[0], confirmedByHash.size, resolvedChId))
                            } else emptyList()
                            if (parts.isNotEmpty()) {
                                indexBatch += NewFile(confirmedByHash.targetPath, confirmedByHash.size, parts)
                            }
                        }
                        continue
                    }

                    val prevAtSource = store.entryForSource(file.sourceId, file.relativePath)
                    val isModified = prevAtSource != null && prevAtSource.sha256 != sha256

                    val resolvedTarget = resolveSafeTargetPath(
                        desiredPath = file.targetPath,
                        isModifiedVersion = isModified,
                        prevTargetPath = prevAtSource?.targetPath,
                        currentIndex = currentIndex,
                        usedTargetPaths = usedTargetPaths,
                    )
                    usedTargetPaths += resolvedTarget.lowercase()

                    val (targetChatId, targetChannelId) = gateway.ensureTargetChannel(resolvedTarget)
                    val existingTx = store.loadPendingTxs().firstOrNull { it.sha256 == sha256 }
                    seenHashesThisRun += sha256
                    newCount++
                    diagnostics += BackupDiagnosticItem(
                        path = file.relativePath,
                        name = file.name,
                        sha256Short = shortHash,
                        outcome = DiagnosticOutcome.NEW,
                        detail = if (isModified) "Arquivo modificado; nova versão será enviada." else "Novo arquivo -> $resolvedTarget",
                    )
                    queue += PendingUploadWork(file, sha256, resolvedTarget, targetChatId, targetChannelId, existingTx, isModified)
                }
            } finally {
                withContext(NonCancellable) { store.flushStatCacheIfDirty() }
            }

            if (finalState != BackupExecutionState.PAUSED) {
                if (!shouldKeepRemoteOnLocalDelete() && scanResult.folderErrors.isEmpty()) {
                    val activeSources = scanResult.files.map { "${it.sourceId}|${it.relativePath.lowercase()}" }.toSet()
                    val configuredSourceIds = scanResult.files.map { it.sourceId }.toSet()
                    val deletedEntries = store.allEntries().filter { e ->
                        e.status == BackupEntryStatus.CONFIRMED &&
                            (configuredSourceIds.isEmpty() || e.sourceId in configuredSourceIds) &&
                            "${e.sourceId}|${e.sourceRelativePath.lowercase()}" !in activeSources
                    }
                    if (deletedEntries.isNotEmpty()) {
                        runCatching { onEntriesDeletedLocally(deletedEntries) }
                        for (de in deletedEntries) {
                            diagnostics += BackupDiagnosticItem(
                                path = de.sourceRelativePath,
                                name = de.originalName,
                                sha256Short = de.sha256.take(12),
                                outcome = DiagnosticOutcome.REMOVED_LOCAL,
                                detail = "Removido localmente e movido para a lixeira virtual",
                            )
                        }
                    }
                }
                store.setPaused(false)
                val totalPending = queue.size
                val stateMutex = Mutex()
                val uploadedAtomic = AtomicInteger(0)
                val errorsAtomic = AtomicInteger(errorCount)
                val processedAtomic = AtomicInteger(0)
                val activeTransfers = ConcurrentHashMap<String, ActiveTransferSnapshot>()
                val nextWorkIdx = AtomicInteger(0)
                val stoppedByNetwork = AtomicBoolean(false)

                fun publishActiveProgress(fallbackName: String?) {
                    val entries = activeTransfers.values.toList()
                    val label = when (entries.size) {
                        0 -> fallbackName
                        1 -> entries[0].name
                        else -> "${entries.size} arquivos em paralelo (${fallbackName ?: entries.last().name})"
                    }
                    val doneSum = entries.sumOf { it.done }
                    val totalSum = entries.sumOf { it.total }
                    _progress.value = BackupProgress(
                        state = BackupExecutionState.UPLOADING,
                        found = foundCount,
                        newFiles = newCount,
                        existing = existingCount,
                        skippedDuplicate = skippedDuplicateCount,
                        uploaded = uploadedAtomic.get(),
                        reconciled = reconciledCount,
                        errors = errorsAtomic.get(),
                        currentFile = label,
                        currentBytesDone = doneSum,
                        currentBytesTotal = totalSum,
                        totalPending = totalPending,
                        processedPending = processedAtomic.get(),
                    )
                }

                for (work in queue) {
                    onMirrorTransfer(work.toTransferMeta(), BackupTransferMirrorEvent.Queued)
                }

                if (queue.isNotEmpty()) {
                    val configuredMax = maxParallelUploadsProvider().coerceIn(1, 7)
                    val workerCount = minOf(configuredMax, queue.size)
                    coroutineScope {
                        repeat(workerCount) {
                            launch {
                                while (true) {
                                    if (pauseRequested.get()) break
                                    if (!gateway.isNetworkAllowed()) {
                                        stoppedByNetwork.set(true)
                                        break
                                    }
                                    val workIdx = nextWorkIdx.getAndIncrement()
                                    if (workIdx >= queue.size) break
                                    val work = queue[workIdx]
                                    val transferMeta = work.toTransferMeta()

                                    activeTransfers[work.sha256] = ActiveTransferSnapshot(work.file.name, 0L, work.file.size)
                                    publishActiveProgress(work.file.name)

                                    val result = try {
                                        uploadSingleWork(
                                            work = work,
                                            chatId = work.chatId,
                                            channelId = work.channelId,
                                            transferMeta = transferMeta,
                                            onActiveProgress = { done, total ->
                                                activeTransfers[work.sha256] = ActiveTransferSnapshot(work.file.name, done, total)
                                                publishActiveProgress(work.file.name)
                                            },
                                        )
                                    } finally {
                                        activeTransfers.remove(work.sha256)
                                    }

                                    var snapshotToFlush: List<NewFile>? = null
                                    stateMutex.withLock {
                                        when (result) {
                                            is SingleUploadOutcome.Confirmed -> {
                                                processedAtomic.incrementAndGet()
                                                uploadedAtomic.incrementAndGet()
                                                indexBatch += NewFile(work.targetPath, work.file.size, result.parts)
                                                diagnostics += BackupDiagnosticItem(
                                                    path = work.file.relativePath,
                                                    name = work.file.name,
                                                    sha256Short = work.sha256.take(12),
                                                    outcome = if (result.deletedLocal) DiagnosticOutcome.DELETED_LOCAL_AFTER_BACKUP else DiagnosticOutcome.UPLOADED,
                                                    detail = if (result.deletedLocal) {
                                                        "msgId=${result.parts.first().msgId} · arquivo local apagado após verificação SHA-256"
                                                    } else {
                                                        "msgId=${result.parts.first().msgId}"
                                                    },
                                                )
                                                onMirrorTransfer(transferMeta, BackupTransferMirrorEvent.Done)
                                                if (indexBatch.size >= 25) {
                                                    snapshotToFlush = indexBatch.toList()
                                                    indexBatch.clear()
                                                }
                                            }
                                            is SingleUploadOutcome.Paused -> {
                                                pauseRequested.set(true)
                                                onMirrorTransfer(transferMeta, BackupTransferMirrorEvent.Paused)
                                            }
                                            is SingleUploadOutcome.Failed -> {
                                                processedAtomic.incrementAndGet()
                                                errorsAtomic.incrementAndGet()
                                                diagnostics += BackupDiagnosticItem(
                                                    path = work.file.relativePath,
                                                    name = work.file.name,
                                                    sha256Short = work.sha256.take(12),
                                                    outcome = DiagnosticOutcome.FAILED,
                                                    detail = result.reason,
                                                )
                                                onMirrorTransfer(transferMeta, BackupTransferMirrorEvent.Failed(result.reason))
                                            }
                                        }
                                        publishActiveProgress(null)
                                    }

                                    val toFlush = snapshotToFlush
                                    if (!toFlush.isNullOrEmpty()) {
                                        try {
                                            flushIndexSnapshot(toFlush)
                                        } catch (e: CancellationException) {
                                            stateMutex.withLock { indexBatch.addAll(0, toFlush) }
                                            throw e
                                        } catch (_: Exception) {
                                            // Mantém itens no lote para nova tentativa no flush final sem abortar workers irmãos.
                                            stateMutex.withLock { indexBatch.addAll(0, toFlush) }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                uploadedCount = uploadedAtomic.get()
                errorCount = errorsAtomic.get()

                val leftoverIdx = nextWorkIdx.get().coerceAtMost(queue.size)
                if (pauseRequested.get()) {
                    for (i in leftoverIdx until queue.size) {
                        onMirrorTransfer(queue[i].toTransferMeta(), BackupTransferMirrorEvent.Paused)
                    }
                    store.setPaused(true)
                    finalState = BackupExecutionState.PAUSED
                    summary = "Backup pausado ($uploadedCount de $totalPending enviados)."
                } else if (stoppedByNetwork.get()) {
                    for (i in leftoverIdx until queue.size) {
                        onMirrorTransfer(queue[i].toTransferMeta(), BackupTransferMirrorEvent.Paused)
                    }
                    store.setPaused(true)
                    finalState = BackupExecutionState.WAITING_NETWORK
                    summary = gateway.networkBlockedReason()
                } else {
                    finalState = if (errorCount > 0) BackupExecutionState.COMPLETED_WITH_ERRORS else BackupExecutionState.COMPLETED
                    summary = buildSummary(foundCount, newCount, existingCount, skippedDuplicateCount, uploadedCount, reconciledCount, errorCount)
                }
            }

            flushIndexSnapshot(indexBatch.toList().also { indexBatch.clear() })
        } catch (e: CancellationException) {
            withContext(NonCancellable) {
                runCatching { flushIndexSnapshot(indexBatch.toList().also { indexBatch.clear() }) }
                store.setPaused(true)
            }
            finalState = BackupExecutionState.PAUSED
            summary = "Backup interrompido; progresso salvo para retomada."
            val rec = BackupRunRecord(
                runId = UUID.randomUUID().toString(),
                startedAt = startedAt,
                finishedAt = clock(),
                foundCount = foundCount, newCount = newCount, existingCount = existingCount,
                skippedDuplicateCount = skippedDuplicateCount, uploadedCount = uploadedCount,
                reconciledCount = reconciledCount, errorCount = errorCount,
                finalState = finalState, summary = summary, diagnostics = diagnostics,
            )
            withContext(NonCancellable) { store.appendRun(rec) }
            _progress.value = BackupProgress(
                state = finalState, found = foundCount, newFiles = newCount,
                existing = existingCount, skippedDuplicate = skippedDuplicateCount,
                uploaded = uploadedCount, reconciled = reconciledCount, errors = errorCount,
            )
            throw e
        } catch (e: Exception) {
            runCatching { flushIndexSnapshot(indexBatch.toList().also { indexBatch.clear() }) }
            finalState = BackupExecutionState.ERROR
            errorCount++
            summary = "Erro no backup: ${e.message ?: e.javaClass.simpleName}"
            diagnostics += BackupDiagnosticItem(
                path = "/",
                name = "Execução do backup",
                sha256Short = null,
                outcome = DiagnosticOutcome.FAILED,
                detail = e.message ?: e.javaClass.simpleName,
            )
        } finally {
            _progress.value = BackupProgress(
                state = finalState,
                found = foundCount,
                newFiles = newCount,
                existing = existingCount,
                skippedDuplicate = skippedDuplicateCount,
                uploaded = uploadedCount,
                reconciled = reconciledCount,
                errors = errorCount,
            )
            runMutex.unlock()
        }

        val runRecord = BackupRunRecord(
            runId = UUID.randomUUID().toString(),
            startedAt = startedAt,
            finishedAt = clock(),
            foundCount = foundCount,
            newCount = newCount,
            existingCount = existingCount,
            skippedDuplicateCount = skippedDuplicateCount,
            uploadedCount = uploadedCount,
            reconciledCount = reconciledCount,
            errorCount = errorCount,
            finalState = finalState,
            summary = summary,
            diagnostics = diagnostics,
        )
        store.appendRun(runRecord)
        return runRecord
    }

    private suspend fun reconcilePendingTransactions(
        indexBatch: MutableList<NewFile>,
        diagnostics: MutableList<BackupDiagnosticItem>,
    ): Int {
        val pending = store.loadPendingTxs()
        if (pending.isEmpty()) return 0
        val recentByChat = HashMap<Long, List<ChannelMessageRecord>>()
        var reconciled = 0
        for (tx in pending) {
            val recent = recentByChat.getOrPut(tx.chatId) {
                runCatching { gateway.fetchRecentChannelMessages(tx.chatId, 200) }.getOrDefault(emptyList())
            }
            val matchingMsgs = recent.filter { m ->
                m.extractedSha256() == tx.sha256 &&
                    (m.extractedTargetPath()?.equals(tx.targetPath, ignoreCase = true) == true || tx.size == m.size)
            }
            val expectedParts = if (tx.size > 0) ((tx.size + maxPartBytes - 1) / maxPartBytes).toInt() else 1
            if (expectedParts == 1 && matchingMsgs.isNotEmpty()) {
                val m = matchingMsgs.first()
                if (m.size == tx.size || tx.size == 0L) {
                    val part = NewPart(m.serverMsgId, m.size.takeIf { it > 0 } ?: tx.size, tx.channelId)
                    store.recordConfirmed(
                        BackupHistoryEntry(
                            sha256 = tx.sha256,
                            originalName = tx.originalName,
                            sourceId = tx.sourceId,
                            sourceRelativePath = tx.sourceRelativePath,
                            targetPath = tx.targetPath,
                            size = tx.size,
                            mtimeMs = tx.mtimeMs,
                            processedAt = clock(),
                            telegramMsgId = m.serverMsgId,
                            telegramFileId = m.remoteFileId,
                            chatId = tx.chatId,
                            partMsgIds = listOf(m.serverMsgId),
                            partSizes = listOf(part.size),
                            status = BackupEntryStatus.CONFIRMED,
                        ),
                    )
                    store.clearPendingTx(tx.txId)
                    indexBatch += NewFile(tx.targetPath, tx.size, listOf(part))
                    reconciled++
                    diagnostics += BackupDiagnosticItem(
                        path = tx.sourceRelativePath,
                        name = tx.originalName,
                        sha256Short = tx.sha256.take(12),
                        outcome = DiagnosticOutcome.RECONCILED,
                        detail = "Confirmado no histórico do canal Telegram (msgId=${m.serverMsgId}) sem reenvio.",
                    )
                }
            } else if (expectedParts > 1 && matchingMsgs.isNotEmpty()) {
                val ordered = matchingMsgs.sortedWith(compareBy({ it.extractedPartIndex() ?: Int.MAX_VALUE }, { it.serverMsgId }))
                if (ordered.size >= expectedParts && ordered.take(expectedParts).sumOf { it.size } == tx.size) {
                    val complete = ordered.take(expectedParts)
                    val parts = complete.map { NewPart(it.serverMsgId, it.size, tx.channelId) }
                    store.recordConfirmed(
                        BackupHistoryEntry(
                            sha256 = tx.sha256,
                            originalName = tx.originalName,
                            sourceId = tx.sourceId,
                            sourceRelativePath = tx.sourceRelativePath,
                            targetPath = tx.targetPath,
                            size = tx.size,
                            mtimeMs = tx.mtimeMs,
                            processedAt = clock(),
                            telegramMsgId = complete.first().serverMsgId,
                            telegramFileId = complete.first().remoteFileId,
                            chatId = tx.chatId,
                            partMsgIds = complete.map { it.serverMsgId },
                            partSizes = complete.map { it.size },
                            status = BackupEntryStatus.CONFIRMED,
                        ),
                    )
                    store.clearPendingTx(tx.txId)
                    indexBatch += NewFile(tx.targetPath, tx.size, parts)
                    reconciled++
                    diagnostics += BackupDiagnosticItem(
                        path = tx.sourceRelativePath,
                        name = tx.originalName,
                        sha256Short = tx.sha256.take(12),
                        outcome = DiagnosticOutcome.RECONCILED,
                        detail = "Arquivo dividido reconciliado no canal (${complete.size} partes).",
                    )
                } else {
                    val existingIds = tx.confirmedParts.map { it.msgId }.toSet()
                    val recoveredParts = ordered.mapNotNull { m ->
                        val pIdx = m.extractedPartIndex() ?: return@mapNotNull null
                        if (m.serverMsgId !in existingIds && pIdx in 1..expectedParts) {
                            pIdx to NewPart(m.serverMsgId, m.size, tx.channelId)
                        } else null
                    }
                    if (recoveredParts.isNotEmpty() && tx.confirmedParts.size < ordered.size) {
                        val merged = (tx.confirmedParts + recoveredParts.sortedBy { it.first }.map { it.second })
                            .distinctBy { it.msgId }
                        store.savePendingTx(tx.copy(confirmedParts = merged))
                    }
                }
            }
        }
        return reconciled
    }

    private sealed interface SingleUploadOutcome {
        class Confirmed(val parts: List<NewPart>, val deletedLocal: Boolean = false) : SingleUploadOutcome
        data object Paused : SingleUploadOutcome
        class Failed(val reason: String) : SingleUploadOutcome
    }

    private suspend fun uploadSingleWork(
        work: PendingUploadWork,
        chatId: Long,
        channelId: Long?,
        transferMeta: QueuedBackupTransfer,
        onActiveProgress: (Long, Long) -> Unit,
    ): SingleUploadOutcome {
        val total = work.file.size
        val numParts = if (total > 0) ((total + maxPartBytes - 1) / maxPartBytes).toInt() else 1
        var tx = work.existingTx ?: PendingUploadTx(
            txId = UUID.randomUUID().toString(),
            sha256 = work.sha256,
            originalName = work.file.name,
            sourceId = work.file.sourceId,
            sourceRelativePath = work.file.relativePath,
            targetPath = work.targetPath,
            size = total,
            mtimeMs = work.file.mtimeMs,
            chatId = chatId,
            channelId = channelId,
            startedAt = clock(),
            confirmedParts = emptyList(),
        )
        store.savePendingTx(tx)

        val partsDone = tx.confirmedParts.toMutableList()
        var firstRemoteFileId: String? = null
        var sentBytesSoFar = partsDone.sumOf { it.size }

        for (partIdx in (partsDone.size + 1)..numParts) {
            if (pauseRequested.get()) return SingleUploadOutcome.Paused

            val offset = (partIdx - 1).toLong() * maxPartBytes
            val partLen = minOf(maxPartBytes, (total - offset).coerceAtLeast(0L))
            val partFileName = if (numParts == 1) work.file.name else "${work.file.name}.parte" + partIdx.toString().padStart(3, '0')

            var uploadedPart: UploadedPartInfo? = null
            var lastError: Exception? = null

            for (attempt in 0..retryDelaysMs.size) {
                if (pauseRequested.get()) return SingleUploadOutcome.Paused
                try {
                    val base = sentBytesSoFar
                    var lastProgressEmitMs = 0L
                    uploadedPart = gateway.sendPart(
                        chatId = chatId,
                        targetPath = work.targetPath,
                        partIndex = partIdx,
                        totalParts = numParts,
                        partFileName = partFileName,
                        sha256 = work.sha256,
                        openPartStream = { SlicedInputStream(work.file.openStream(), offset, partLen) },
                        partSize = partLen,
                        sourceFile = if (partIdx == 1) work.file else null,
                        onProgress = { up ->
                            val nowMs = System.currentTimeMillis()
                            if (lastProgressEmitMs == 0L || nowMs - lastProgressEmitMs >= 180L || up >= partLen) {
                                lastProgressEmitMs = nowMs
                                val curDone = (base + up).coerceAtMost(total)
                                onActiveProgress(curDone, total)
                                onMirrorTransfer(transferMeta, BackupTransferMirrorEvent.Running(curDone, total))
                            }
                        },
                    )
                    lastError = null
                    break
                } catch (e: CancellationException) {
                    throw e
                } catch (e: SecurityException) {
                    return SingleUploadOutcome.Failed("Permissão negada ao ler ${work.file.name}: ${e.message}")
                } catch (e: Exception) {
                    lastError = e
                    // Antes de reenviar em caso de queda, verifica se o Telegram confirmou no canal
                    val recovered = tryFindConfirmedPartInChannel(chatId, work.sha256, work.targetPath, partIdx, numParts, partLen)
                    if (recovered != null) {
                        uploadedPart = recovered
                        lastError = null
                        break
                    }
                    if (attempt < retryDelaysMs.size && gateway.isNetworkAllowed() && !pauseRequested.get()) {
                        val floodSec = Regex("(?:(?:retry\\s+)?after\\s+|FLOOD_WAIT[_\\s]+)(\\d+)", RegexOption.IGNORE_CASE)
                            .find(e.message.orEmpty())?.groupValues?.get(1)?.toLongOrNull()
                        val waitMs = if (floodSec != null) (floodSec + 1L).coerceIn(1L, 300L) * 1000L else retryDelaysMs[attempt]
                        delay(waitMs)
                    } else if (!gateway.isNetworkAllowed()) {
                        break
                    }
                }
            }

            if (uploadedPart == null) {
                return SingleUploadOutcome.Failed(lastError?.message ?: "Falha de conexão ao enviar parte $partIdx/$numParts")
            }

            if (firstRemoteFileId == null) firstRemoteFileId = uploadedPart.remoteFileId
            partsDone += NewPart(uploadedPart.serverMsgId, partLen, channelId)
            sentBytesSoFar += partLen
            tx = tx.copy(confirmedParts = partsDone.toList())
            store.savePendingTx(tx)
        }

        // Só registra como CONFIRMED após todas as partes serem confirmadas pelo Telegram!
        store.recordConfirmed(
            BackupHistoryEntry(
                sha256 = work.sha256,
                originalName = work.file.name,
                sourceId = work.file.sourceId,
                sourceRelativePath = work.file.relativePath,
                targetPath = work.targetPath,
                size = work.file.size,
                mtimeMs = work.file.mtimeMs,
                processedAt = clock(),
                telegramMsgId = partsDone.first().msgId,
                telegramFileId = firstRemoteFileId,
                chatId = chatId,
                partMsgIds = partsDone.map { it.msgId },
                partSizes = partsDone.map { it.size },
                status = BackupEntryStatus.CONFIRMED,
            ),
        )
        store.clearPendingTx(tx.txId)

        // Exclusão automática pós-backup: somente se ativada para a pasta, sem pendências,
        // upload confirmado e SHA-256 local idêntico ao conteúdo enviado.
        var deletedLocal = false
        if (work.file.deleteLocalAfterBackup && work.file.deleteLocalFile != null && partsDone.isNotEmpty()) {
            val localMatches = runCatching {
                HashUtil.sha256(work.file.openStream()) == work.sha256
            }.getOrDefault(false)
            if (localMatches) {
                deletedLocal = runCatching { work.file.deleteLocalFile.invoke() }.getOrDefault(false)
            }
        }
        return SingleUploadOutcome.Confirmed(partsDone, deletedLocal = deletedLocal)
    }

    private suspend fun tryFindConfirmedPartInChannel(
        chatId: Long,
        sha256: String,
        targetPath: String,
        partIndex: Int,
        totalParts: Int,
        partSize: Long,
    ): UploadedPartInfo? {
        val recent = runCatching { gateway.fetchRecentChannelMessages(chatId, 40) }.getOrNull() ?: return null
        val match = recent.firstOrNull { m ->
            m.extractedSha256() == sha256 &&
                (m.size == partSize || partSize == 0L) &&
                (totalParts == 1 || m.caption.contains("(parte $partIndex/$totalParts)")) &&
                (m.extractedTargetPath()?.equals(targetPath, ignoreCase = true) ?: true)
        } ?: return null
        return UploadedPartInfo(match.serverMsgId, match.size, match.remoteFileId)
    }

    private fun resolveSafeTargetPath(
        desiredPath: String,
        isModifiedVersion: Boolean,
        prevTargetPath: String?,
        currentIndex: TeleIndex,
        usedTargetPaths: Set<String>,
    ): String {
        if (isModifiedVersion && !prevTargetPath.isNullOrBlank()) return prevTargetPath
        if (desiredPath.lowercase() !in usedTargetPaths && desiredPath !in currentIndex.nodes) {
            return desiredPath
        }
        val dir = desiredPath.substringBeforeLast('/', "")
        val name = desiredPath.substringAfterLast('/')
        val base = name.substringBeforeLast('.', name)
        val ext = if ('.' in name) "." + name.substringAfterLast('.') else ""
        var i = 2
        while (true) {
            val cand = if (dir.isEmpty()) "/$base ($i)$ext" else "$dir/$base ($i)$ext"
            if (cand.lowercase() !in usedTargetPaths && cand !in currentIndex.nodes) return cand
            i++
        }
    }

    private suspend fun flushIndexSnapshot(snapshot: List<NewFile>) {
        if (snapshot.isEmpty()) return
        indexMutex.lock()
        try {
            gateway.publishUpsertedFiles(snapshot)
        } finally {
            indexMutex.unlock()
        }
    }

    private fun buildSummary(
        found: Int,
        newFiles: Int,
        existing: Int,
        skippedDup: Int,
        uploaded: Int,
        reconciled: Int,
        errors: Int,
    ): String {
        if (errors == 0 && uploaded == 0 && reconciled == 0 && found == existing + skippedDup) {
            return "Tudo atualizado ($found arquivo(s) verificados, 0 novos)."
        }
        return "Concluído: $uploaded enviado(s), $reconciled reconciliado(s), $existing já existente(s), $skippedDup duplicado(s) ignorado(s)" +
            if (errors > 0) ", $errors erro(s)." else "."
    }

    private class SlicedInputStream(
        private val inner: InputStream,
        offset: Long,
        private var remaining: Long,
    ) : InputStream() {
        init {
            var toSkip = offset
            val discard = ByteArray(64 * 1024)
            while (toSkip > 0) {
                val skipped = inner.skip(toSkip)
                if (skipped > 0) {
                    toSkip -= skipped
                } else {
                    val r = inner.read(discard, 0, minOf(discard.size.toLong(), toSkip).toInt())
                    if (r < 0) break
                    toSkip -= r
                }
            }
        }

        override fun read(): Int {
            if (remaining <= 0L) return -1
            val b = inner.read()
            if (b >= 0) remaining--
            return b
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (remaining <= 0L) return -1
            val maxRead = minOf(len.toLong(), remaining).toInt()
            val n = inner.read(b, off, maxRead)
            if (n > 0) remaining -= n
            return n
        }

        override fun close() {
            inner.close()
        }
    }

    companion object {
        const val DEFAULT_MAX_PART_BYTES = 1900L * 1024 * 1024
        const val DEFAULT_PARALLEL_UPLOADS = 7
    }
}
