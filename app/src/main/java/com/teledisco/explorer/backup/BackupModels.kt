package com.teledisco.explorer.backup

import com.teledisco.explorer.index.IndexEditor
import com.teledisco.explorer.index.NewFile
import com.teledisco.explorer.index.NewPart
import java.io.InputStream

enum class BackupExecutionState(val label: String) {
    IDLE("Pronto"),
    RECONCILING("Reconciliando envios anteriores"),
    SCANNING("Analisando pastas selecionadas"),
    UPLOADING("Enviando arquivos"),
    PAUSED("Pausado"),
    COMPLETED("Concluído"),
    COMPLETED_WITH_ERRORS("Concluído com erros"),
    WAITING_NETWORK("Aguardando rede permitida"),
    ERROR("Erro"),
}

enum class BackupEntryStatus {
    CONFIRMED,
    PENDING_CONFIRMATION,
    FAILED,
}

enum class DiagnosticOutcome(val label: String) {
    FOUND("Encontrado"),
    NEW("Novo"),
    ALREADY_BACKED_UP("Já enviado"),
    SKIPPED_DUPLICATE("Ignorado (duplicado)"),
    RECONCILED("Reconciliado no Telegram"),
    UPLOADED("Enviado com sucesso"),
    DELETED_LOCAL_AFTER_BACKUP("Enviado e apagado do aparelho"),
    REMOVED_LOCAL("Removido do aparelho (movido para lixeira)"),
    FAILED("Falhou"),
    SOURCE_ERROR("Pasta inacessível"),
}

data class BackupFileVersion(
    val sha256: String,
    val size: Long,
    val mtimeMs: Long,
    val archivedAt: Long,
    val partMsgIds: List<Long>,
    val partSizes: List<Long>,
    val chatId: Long?,
)

data class BackupHistoryEntry(
    val sha256: String,
    val originalName: String,
    val sourceId: String,
    val sourceRelativePath: String,
    val targetPath: String,
    val size: Long,
    val mtimeMs: Long,
    val processedAt: Long,
    val telegramMsgId: Long?,
    val telegramFileId: String?,
    val chatId: Long?,
    val partMsgIds: List<Long> = emptyList(),
    val partSizes: List<Long> = emptyList(),
    val status: BackupEntryStatus = BackupEntryStatus.CONFIRMED,
    val previousVersions: List<BackupFileVersion> = emptyList(),
)

data class StatHashEntry(
    val sourceKey: String,
    val size: Long,
    val mtimeMs: Long,
    val sha256: String,
    val verifiedAt: Long,
)

/** Transação persistida antes de iniciar envio ao Telegram (WAL para reconciliação pós-queda). */
data class PendingUploadTx(
    val txId: String,
    val sha256: String,
    val originalName: String,
    val sourceId: String,
    val sourceRelativePath: String,
    val targetPath: String,
    val size: Long,
    val mtimeMs: Long,
    val chatId: Long,
    val channelId: Long?,
    val startedAt: Long,
    val confirmedParts: List<NewPart> = emptyList(),
)

data class BackupDiagnosticItem(
    val path: String,
    val name: String,
    val sha256Short: String?,
    val outcome: DiagnosticOutcome,
    val detail: String = "",
)

data class BackupRunRecord(
    val runId: String,
    val startedAt: Long,
    val finishedAt: Long,
    val foundCount: Int,
    val newCount: Int,
    val existingCount: Int,
    val skippedDuplicateCount: Int,
    val uploadedCount: Int,
    val reconciledCount: Int,
    val errorCount: Int,
    val finalState: BackupExecutionState,
    val summary: String,
    val diagnostics: List<BackupDiagnosticItem> = emptyList(),
) {
    val durationMs: Long get() = (finishedAt - startedAt).coerceAtLeast(0L)
}

data class BackupProgress(
    val state: BackupExecutionState = BackupExecutionState.IDLE,
    val found: Int = 0,
    val newFiles: Int = 0,
    val existing: Int = 0,
    val skippedDuplicate: Int = 0,
    val uploaded: Int = 0,
    val reconciled: Int = 0,
    val errors: Int = 0,
    val currentFile: String? = null,
    val currentBytesDone: Long = 0L,
    val currentBytesTotal: Long = 0L,
    val totalPending: Int = 0,
    val processedPending: Int = 0,
) {
    val fraction: Float
        get() = when {
            state == BackupExecutionState.COMPLETED || state == BackupExecutionState.COMPLETED_WITH_ERRORS -> 1f
            totalPending > 0 -> (processedPending.toFloat() / totalPending.toFloat()).coerceIn(0f, 1f)
            else -> 0f
        }
}

enum class FolderAccessState(val label: String) {
    ACCESSIBLE("Acessível"),
    PERMISSION_REVOKED("Permissão revogada"),
    INACCESSIBLE("Pasta inacessível"),
}

data class SourceFolderReport(
    val sourceId: String,
    val uri: String,
    val label: String,
    val telegramDestDir: String,
    val state: FolderAccessState,
    val detail: String,
)

data class ScannedBackupFile(
    val sourceId: String,
    val canonicalKey: String,
    val relativePath: String,
    val targetPath: String,
    val name: String,
    val size: Long,
    val mtimeMs: Long,
    val openStream: () -> InputStream,
    val deleteLocalAfterBackup: Boolean = false,
    val deleteLocalFile: (() -> Boolean)? = null,
)

data class SourceScanResult(
    val files: List<ScannedBackupFile>,
    val folderErrors: List<SourceFolderReport>,
    val skippedOverlaps: Int,
)

data class ChannelMessageRecord(
    val serverMsgId: Long,
    val remoteFileId: String?,
    val fileName: String,
    val size: Long,
    val caption: String,
    val dateMs: Long,
) {
    fun extractedSha256(): String? =
        Regex("#td-sha256:([0-9a-fA-F]{64})").find(caption)?.groupValues?.get(1)?.lowercase()

    fun extractedTargetPath(): String? {
        val firstLine = caption.lineSequence().firstOrNull()?.trim() ?: return null
        if (!firstLine.startsWith("📁 ")) return null
        val p = firstLine.removePrefix("📁 ").substringBefore(" (parte ").trim()
        return if (p.startsWith("/")) p else "/$p"
    }

    fun extractedPartIndex(): Int? =
        Regex("\\(parte\\s+(\\d+)/\\d+\\)").find(caption)?.groupValues?.get(1)?.toIntOrNull()
}

data class UploadedPartInfo(
    val serverMsgId: Long,
    val size: Long,
    val remoteFileId: String?,
)

interface BackupGateway {
    suspend fun ensureMainChannel(): Long
    suspend fun ensureTargetChannel(targetPath: String): Pair<Long, Long?> // (chatId, channelId or null if main)
    suspend fun fetchLatestIndexJson(): String
    suspend fun publishIndex(json: String, rev: Long)
    suspend fun publishUpsertedFiles(files: List<NewFile>) {
        if (files.isEmpty()) return
        val latest = fetchLatestIndexJson()
        val res = IndexEditor.upsertFiles(latest, files)
        publishIndex(res.json, res.newRev)
    }
    suspend fun fetchRecentChannelMessages(chatId: Long, limit: Int): List<ChannelMessageRecord>
    suspend fun sendPart(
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
    ): UploadedPartInfo
    fun isNetworkAllowed(): Boolean
    fun networkBlockedReason(): String
    fun hashComputeHook(file: ScannedBackupFile) {} // optional hook for tests
}
