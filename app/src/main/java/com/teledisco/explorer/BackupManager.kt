package com.teledisco.explorer

import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.core.content.ContextCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.teledisco.explorer.backup.BackupEngine
import com.teledisco.explorer.backup.BackupExecutionState
import com.teledisco.explorer.backup.BackupGateway
import com.teledisco.explorer.backup.BackupHistoryEntry
import com.teledisco.explorer.backup.BackupHistoryStore
import com.teledisco.explorer.backup.BackupRunRecord
import com.teledisco.explorer.backup.ChannelMessageRecord
import com.teledisco.explorer.backup.ScannedBackupFile
import com.teledisco.explorer.backup.UploadedPartInfo
import com.teledisco.explorer.index.IndexEditor
import com.teledisco.explorer.index.IndexParser
import com.teledisco.explorer.index.isVideo
import com.teledisco.explorer.tg.TdClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.util.concurrent.TimeUnit

class BackupManager(
    private val ctx: Context,
    private val tg: TdClient,
    private val downloads: DownloadManager,
) {
    val settings = BackupStore.settings
    val folderStatuses = BackupStore.folderStatuses
    val historyStore = BackupHistoryStore(File(CatalogStorageMigrator.catalogDir(ctx.filesDir), "backup_v2"))

    private val _runs = MutableStateFlow(historyStore.listRuns())
    val runs: StateFlow<List<BackupRunRecord>> = _runs

    private val _confirmedCount = MutableStateFlow(historyStore.confirmedCount())
    val confirmedCount: StateFlow<Int> = _confirmedCount

    @Volatile
    private var lastForegroundNotifyMs = 0L

    val engine: BackupEngine

    private val gateway = object : BackupGateway {
        override suspend fun ensureMainChannel(): Long {
            tg.fetchLatestIndexJson()
            return tg.mainChatId ?: throw IllegalStateException("Canal principal \"TeleDrive\" indisponível.")
        }

        override suspend fun ensureTargetChannel(targetPath: String): Pair<Long, Long?> {
            return tg.indexMutex.withLock {
                val latest = tg.fetchLatestIndexJson()
                val parsed = IndexParser.parse(latest)
                val mainId = tg.mainChatId ?: throw IllegalStateException("Canal principal desconhecido.")
                if (com.teledisco.explorer.index.parentOf(targetPath) == "/") {
                    return@withLock mainId to null
                }
                val rootPath = com.teledisco.explorer.index.rootOf(targetPath)
                val chId = parsed.channels[rootPath.lowercase()]
                if (chId != null) {
                    return@withLock TdClient.chatIdOfChannel(chId) to chId
                }
                // Pasta raiz já existente no índice dentro do canal principal (sem canal dedicado)
                if (rootPath in parsed.nodes) {
                    return@withLock mainId to null
                }
                // Cria canal para a pasta raiz no Telegram igual ao botão "Nova pasta da raiz"
                val rootTitle = rootPath.removePrefix("/")
                val newChat = tg.createChannel(rootTitle)
                val newChId = TdClient.channelIdOfChat(newChat)
                val res = IndexEditor.addRootFolder(latest, rootTitle, newChId)
                tg.publishIndex(res.json, res.newRev)
                downloads.indexChanged.tryEmit(Unit)
                newChat to newChId
            }
        }

        override suspend fun fetchLatestIndexJson(): String = tg.fetchLatestIndexJson()

        override suspend fun publishIndex(json: String, rev: Long) {
            tg.publishIndex(json, rev)
            downloads.indexChanged.tryEmit(Unit)
        }

        override suspend fun publishUpsertedFiles(files: List<com.teledisco.explorer.index.NewFile>) {
            if (files.isEmpty()) return
            val expectedIds = files.flatMap { it.parts }.map { it.msgId }.toSet()
            tg.publishMergedBatch(expectedIds) { latest ->
                IndexEditor.upsertFiles(latest, files)
            }
            downloads.indexChanged.tryEmit(Unit)
        }

        override suspend fun fetchRecentChannelMessages(chatId: Long, limit: Int): List<ChannelMessageRecord> =
            tg.fetchRecentChannelMessages(chatId, limit)

        override suspend fun sendPart(
            chatId: Long,
            targetPath: String,
            partIndex: Int,
            totalParts: Int,
            partFileName: String,
            sha256: String,
            openPartStream: () -> InputStream,
            partSize: Long,
            sourceFile: ScannedBackupFile?,
            onProgress: (Long) -> Unit,
        ): UploadedPartInfo {
            val tmpDir = File(ctx.cacheDir, "bk-${System.nanoTime()}").also { it.mkdirs() }
            try {
                val outFile = File(tmpDir, partFileName)
                FileOutputStream(outFile).use { os ->
                    openPartStream().use { ins -> ins.copyTo(os, 1 shl 20) }
                }
                val thumbFile = File(tmpDir, "thumb.jpg")
                val thumbDim = if (sourceFile != null && isVideoName(sourceFile.name)) {
                    extractVideoThumbFromFile(outFile, thumbFile, targetPath)
                } else null

                val caption = buildString {
                    append("📁 ").append(targetPath)
                    if (totalParts > 1) append(" (parte $partIndex/$totalParts)")
                    append("\n#td-sha256:").append(sha256)
                }
                return tg.sendDocumentDetailed(
                    chatId = chatId,
                    file = outFile,
                    caption = caption,
                    thumbFile = if (thumbDim != null) thumbFile else null,
                    thumbWidth = thumbDim?.first ?: 0,
                    thumbHeight = thumbDim?.second ?: 0,
                    onProgress = onProgress,
                )
            } finally {
                runCatching { tmpDir.deleteRecursively() }
            }
        }

        override fun isNetworkAllowed(): Boolean = BackupScanner.isNetworkAllowed(ctx, settings.value.netMode)
        override fun networkBlockedReason(): String = BackupScanner.networkBlockMessage(ctx, settings.value.netMode)
    }

    init {
        engine = BackupEngine(
            store = historyStore,
            gateway = gateway,
            scanner = { BackupScanner.scanSelectedSafFolders(ctx, settings.value) },
            indexMutex = tg.indexMutex,
            maxParallelUploadsProvider = { AppPrefsStore.state.value.maxConcurrentUploads },
            onMirrorTransfer = { meta, event ->
                downloads.mirrorBackupTransfer(meta, event)
                if (event is BackupEngine.BackupTransferMirrorEvent.Queued || event is BackupEngine.BackupTransferMirrorEvent.Running) {
                    val now = System.currentTimeMillis()
                    if (now - lastForegroundNotifyMs >= 2_500L) {
                        lastForegroundNotifyMs = now
                        runCatching { ContextCompat.startForegroundService(ctx, Intent(ctx, DownloadService::class.java)) }
                    }
                }
            },
            shouldKeepRemoteOnLocalDelete = { settings.value.keepRemoteOnLocalDelete },
            onEntriesDeletedLocally = { removed ->
                tg.indexMutex.withLock {
                    val latest = tg.fetchLatestIndexJson()
                    val parsed = IndexParser.parse(latest)
                    val targetPaths = removed.map { it.targetPath }.filter { it in parsed.nodes }
                    if (targetPaths.isNotEmpty()) {
                        val nodesToTrash = targetPaths.mapNotNull { parsed.nodes[it] }
                        val res = IndexEditor.delete(latest, targetPaths)
                        tg.publishIndex(res.json, res.newRev)
                        TrashStore.add("Sincronização de exclusão local", nodesToTrash)
                        downloads.indexChanged.tryEmit(Unit)
                    }
                }
            },
        )
        BackupStore.refreshFolderStatuses(ctx)
    }

    val progress = engine.progress

    private fun isVideoName(name: String): Boolean =
        com.teledisco.explorer.index.Node(name, false, 0L, 0L, emptyList()).isVideo()

    private fun extractVideoThumbFromFile(file: File, dst: File, targetPath: String): Pair<Int, Int>? = runCatching {
        val r = MediaMetadataRetriever()
        try {
            r.setDataSource(file.absolutePath)
            val raw = r.getFrameAtTime(1_000_000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                ?: r.getFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                ?: return@runCatching null
            val ratio = minOf(320f / raw.width, 320f / raw.height, 1f)
            val w = (raw.width * ratio).toInt().coerceAtLeast(1)
            val h = (raw.height * ratio).toInt().coerceAtLeast(1)
            val bmp = if (w == raw.width && h == raw.height) raw else Bitmap.createScaledBitmap(raw, w, h, true).also { raw.recycle() }
            FileOutputStream(dst).use { os -> bmp.compress(Bitmap.CompressFormat.JPEG, 82, os) }
            ThumbLoader.put(targetPath, bmp)
            w to h
        } finally {
            runCatching { r.release() }
        }
    }.getOrNull()

    fun scheduleOrCancel() {
        val cfg = settings.value
        val wm = WorkManager.getInstance(ctx)
        if (!cfg.enabled) {
            wm.cancelUniqueWork(WORK_NAME)
            return
        }
        val netType = when (cfg.netMode) {
            BackupNetMode.WIFI_ONLY -> NetworkType.UNMETERED
            BackupNetMode.MOBILE_ONLY, BackupNetMode.ANY -> NetworkType.CONNECTED
        }
        val req = PeriodicWorkRequestBuilder<BackupWorker>(15, TimeUnit.MINUTES)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(netType).build())
            .build()
        wm.enqueueUniquePeriodicWork(WORK_NAME, ExistingPeriodicWorkPolicy.UPDATE, req)
    }

    fun pauseBackup() {
        engine.requestPause()
    }

    fun resumeOrStartAsync() {
        App.instance.appScope.launch { runBackupNow(manual = true) }
    }

    fun triggerAsync(manual: Boolean = false) {
        App.instance.appScope.launch { runBackupNow(manual) }
    }

    suspend fun runBackupNow(manual: Boolean = false): String {
        val cfg = settings.value
        if (!manual && !cfg.enabled) return "Backup automático desativado."
        if (!manual && !cfg.isWithinScheduleNow()) return "Fora da janela de dias e horários configurada."
        if (tg.auth.value !is TdClient.Auth.Ready) return "Entre na conta do Telegram primeiro."
        if (cfg.sourceFolders.isEmpty()) {
            val msg = "Adicione pelo menos uma pasta de origem para fazer backup."
            BackupStore.update { it.copy(lastStatus = msg) }
            return msg
        }

        AppLogger.log("Backup", "Iniciando backup (${if (manual) "manual" else "automático"}) com ${cfg.sourceFolders.size} pasta(s)")
        lastForegroundNotifyMs = System.currentTimeMillis()
        runCatching { ContextCompat.startForegroundService(ctx, Intent(ctx, DownloadService::class.java)) }

        val rec = try {
            engine.runBackup(allowResumeIfPaused = true)
        } catch (e: CancellationException) {
            _runs.value = historyStore.listRuns()
            _confirmedCount.value = historyStore.confirmedCount()
            throw e
        }
        AppLogger.log("Backup", "Finalizado: ${rec.summary}")
        _runs.value = historyStore.listRuns()
        _confirmedCount.value = historyStore.confirmedCount()
        BackupStore.update {
            it.copy(lastRunAt = rec.finishedAt, lastStatus = rec.summary)
        }
        return rec.summary
    }

    /** Compara as pastas locais selecionadas com o índice atual no Telegram sem enviar arquivos. */
    data class LocalRemoteDiffReport(
        val syncedCount: Int,
        val localOnlyCount: Int,
        val modifiedCount: Int,
        val duplicateLocalCount: Int,
        val remoteOnlyCount: Int,
        val sampleLocalOnly: List<String>,
        val sampleModified: List<String>,
    )

    suspend fun compareLocalWithRemote(latestIndexJson: String): LocalRemoteDiffReport {
        val cfg = settings.value
        val scan = BackupScanner.scanSelectedSafFolders(ctx, cfg)
        val idx = IndexParser.parse(latestIndexJson)
        val now = System.currentTimeMillis()
        var synced = 0
        var localOnly = 0
        var modified = 0
        var dupes = scan.skippedOverlaps
        val localOnlyList = ArrayList<String>()
        val modifiedList = ArrayList<String>()
        val matchedRemotePaths = HashSet<String>()

        for (file in scan.files) {
            val sourceKey = "${file.sourceId}|${file.relativePath.lowercase()}"
            val sha = historyStore.lookupSafeHash(sourceKey, file.size, file.mtimeMs, now)
                ?: com.teledisco.explorer.backup.HashUtil.sha256(file.openStream())
            val confirmed = historyStore.entryForHash(sha)
            if (confirmed != null && confirmed.status == com.teledisco.explorer.backup.BackupEntryStatus.CONFIRMED) {
                matchedRemotePaths += confirmed.targetPath
                if (confirmed.sourceId == file.sourceId && confirmed.sourceRelativePath.equals(file.relativePath, ignoreCase = true)) {
                    synced++
                } else {
                    dupes++
                }
            } else {
                val prev = historyStore.entryForSource(file.sourceId, file.relativePath)
                if (prev != null && prev.sha256 != sha) {
                    modified++
                    if (modifiedList.size < 25) modifiedList += file.relativePath
                } else if (file.targetPath in idx.nodes) {
                    matchedRemotePaths += file.targetPath
                    synced++
                } else {
                    localOnly++
                    if (localOnlyList.size < 25) localOnlyList += file.relativePath
                }
            }
        }
        val remoteOnly = idx.nodes.values.count { !it.isDir && it.path !in matchedRemotePaths }
        return LocalRemoteDiffReport(
            syncedCount = synced,
            localOnlyCount = localOnly,
            modifiedCount = modified,
            duplicateLocalCount = dupes,
            remoteOnlyCount = remoteOnly,
            sampleLocalOnly = localOnlyList,
            sampleModified = modifiedList,
        )
    }

    fun listConfirmedEntries(): List<BackupHistoryEntry> = historyStore.allEntries()

    fun tgReadyForSync(): Boolean = tg.auth.value is TdClient.Auth.Ready

    suspend fun awaitAuthReady(timeoutMs: Long = 25_000L): Boolean {
        if (tg.auth.value is TdClient.Auth.Ready) return true
        val settled = withTimeoutOrNull(timeoutMs) {
            tg.auth.first { it !is TdClient.Auth.Loading }
        }
        return settled is TdClient.Auth.Ready || tg.auth.value is TdClient.Auth.Ready
    }

    val downloadsRef: DownloadManager get() = downloads

    fun shouldAutoRecoverOnStart(): Boolean =
        historyStore.isPaused() || historyStore.loadPendingTxs().isNotEmpty()

    companion object {
        private const val WORK_NAME = "teledrive_auto_backup"
    }
}

class BackupWorker(appContext: Context, params: WorkerParameters) : CoroutineWorker(appContext, params) {
    override suspend fun doWork(): Result = coroutineScope {
        val backup = App.instance.backup
        if (!backup.settings.value.enabled) return@coroutineScope Result.success()
        if (!BackupScanner.isNetworkAllowed(applicationContext, backup.settings.value.netMode)) {
            return@coroutineScope Result.retry()
        }
        val nm = applicationContext.getSystemService(NotificationManager::class.java)
        DownloadService.ensureChannel(nm)
        runCatching {
            setForeground(
                ForegroundInfo(
                    DownloadService.NOTIF_ID,
                    DownloadService.buildBackupNotification(applicationContext, backup.progress.value),
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
                ),
            )
        }
        val progressJob = launch {
            var lastPush = 0L
            backup.progress.collect { bp ->
                val now = System.currentTimeMillis()
                if (DownloadService.isBackupActive(bp.state) && now - lastPush >= 1_000L) {
                    lastPush = now
                    setForegroundAsync(
                        ForegroundInfo(
                            DownloadService.NOTIF_ID,
                            DownloadService.buildBackupNotification(applicationContext, bp),
                            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
                        ),
                    )
                }
            }
        }
        try {
            backup.awaitAuthReady(timeoutMs = 25_000L)
            val prefs = AppPrefsStore.state.value
            if (prefs.backgroundIndexingEnabled && backup.tgReadyForSync()) {
                runCatching { backup.downloadsRef.indexChanged.tryEmit(Unit) }
            }
            if (backup.settings.value.isWithinScheduleNow() && backup.tgReadyForSync()) {
                backup.runBackupNow(manual = false)
            }
            val st = backup.progress.value.state
            if (st == BackupExecutionState.WAITING_NETWORK) Result.retry() else Result.success()
        } finally {
            progressJob.cancel()
        }
    }
}
