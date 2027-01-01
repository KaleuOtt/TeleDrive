package com.teledisco.explorer.backup

import com.teledisco.explorer.index.NewPart
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Armazenamento persistente atômico (em arquivo JSON) para:
 * - histórico confirmado de arquivos enviados (chaveado por sha256 e origem),
 * - cache seguro (size + mtime) de hashes,
 * - WAL de transações em andamento (PendingUploadTx) para reconciliação pós-queda,
 * - histórico de execuções e diagnósticos.
 */
class BackupHistoryStore(private val baseDir: File) {

    private val entriesFile = File(baseDir, "backup_history_v2.json")
    private val txFile = File(baseDir, "backup_pending_tx.json")
    private val runsFile = File(baseDir, "backup_runs_v2.json")

    private val entries = ArrayList<BackupHistoryEntry>()
    private val bySha256 = HashMap<String, BackupHistoryEntry>()
    private val bySourcePath = HashMap<String, BackupHistoryEntry>()
    private val statCache = HashMap<String, StatHashEntry>()
    private val pendingTxs = LinkedHashMap<String, PendingUploadTx>()
    private val runs = ArrayList<BackupRunRecord>()
    private var pausedCheckpoint = false
    private var statCacheDirty = false

    init {
        baseDir.mkdirs()
        loadAll()
    }

    @Synchronized
    fun hasConfirmedHash(sha256: String): Boolean {
        val e = bySha256[sha256.lowercase()] ?: return false
        return e.status == BackupEntryStatus.CONFIRMED
    }

    @Synchronized
    fun entryForHash(sha256: String): BackupHistoryEntry? = bySha256[sha256.lowercase()]

    @Synchronized
    fun entryForSource(sourceId: String, relativePath: String): BackupHistoryEntry? =
        bySourcePath["$sourceId|${relativePath.lowercase()}"]

    @Synchronized
    fun allEntries(): List<BackupHistoryEntry> = entries.toList()

    @Synchronized
    fun confirmedCount(): Int = bySha256.size

    @Synchronized
    fun lookupSafeHash(sourceKey: String, size: Long, mtimeMs: Long, nowMs: Long): String? {
        val cached = statCache[sourceKey] ?: return null
        if (cached.size != size || cached.mtimeMs != mtimeMs) return null
        if (size <= 0L || mtimeMs <= 0L) return null
        // Janela anti-corrida: só confia no cache de stat se a modificação foi há mais de 2s antes da verificação.
        if (mtimeMs > cached.verifiedAt - 2_000L && (nowMs - mtimeMs) < 2_000L) return null
        return cached.sha256
    }

    @Synchronized
    fun putStatHash(
        sourceKey: String,
        size: Long,
        mtimeMs: Long,
        sha256: String,
        nowMs: Long,
        persistImmediately: Boolean = true,
    ) {
        statCache[sourceKey] = StatHashEntry(sourceKey, size, mtimeMs, sha256.lowercase(), nowMs)
        statCacheDirty = true
        if (persistImmediately) {
            saveEntriesAtomic()
            statCacheDirty = false
        }
    }

    @Synchronized
    fun flushStatCacheIfDirty() {
        if (!statCacheDirty) return
        saveEntriesAtomic()
        statCacheDirty = false
    }

    @Synchronized
    fun recordConfirmed(entry: BackupHistoryEntry) {
        val normalized = entry.copy(sha256 = entry.sha256.lowercase(), status = BackupEntryStatus.CONFIRMED)
        val prev = bySourcePath["${normalized.sourceId}|${normalized.sourceRelativePath.lowercase()}"]
        val mergedVersions = if (prev != null && prev.sha256 != normalized.sha256 && prev.partMsgIds.isNotEmpty()) {
            val archived = BackupFileVersion(
                sha256 = prev.sha256,
                size = prev.size,
                mtimeMs = prev.mtimeMs,
                archivedAt = normalized.processedAt,
                partMsgIds = prev.partMsgIds,
                partSizes = prev.partSizes,
                chatId = prev.chatId,
            )
            (prev.previousVersions + normalized.previousVersions + archived)
                .distinctBy { it.sha256 }
                .takeLast(10)
        } else {
            (prev?.previousVersions.orEmpty() + normalized.previousVersions)
                .distinctBy { it.sha256 }
                .takeLast(10)
        }
        val finalEntry = normalized.copy(previousVersions = mergedVersions)
        entries.removeAll {
            it.sha256 == finalEntry.sha256 ||
                (it.sourceId == finalEntry.sourceId && it.sourceRelativePath.equals(finalEntry.sourceRelativePath, ignoreCase = true))
        }
        entries += finalEntry
        bySha256[finalEntry.sha256] = finalEntry
        bySourcePath["${finalEntry.sourceId}|${finalEntry.sourceRelativePath.lowercase()}"] = finalEntry
        statCache["${finalEntry.sourceId}|${finalEntry.sourceRelativePath.lowercase()}"] = StatHashEntry(
            "${finalEntry.sourceId}|${finalEntry.sourceRelativePath.lowercase()}",
            finalEntry.size,
            finalEntry.mtimeMs,
            finalEntry.sha256,
            finalEntry.processedAt,
        )
        saveEntriesAtomic()
    }

    @Synchronized
    fun savePendingTx(tx: PendingUploadTx) {
        pendingTxs[tx.txId] = tx
        saveTxAtomic()
    }

    @Synchronized
    fun clearPendingTx(txId: String) {
        if (pendingTxs.remove(txId) != null) saveTxAtomic()
    }

    @Synchronized
    fun loadPendingTxs(): List<PendingUploadTx> = pendingTxs.values.toList()

    @Synchronized
    fun isPaused(): Boolean = pausedCheckpoint

    @Synchronized
    fun setPaused(paused: Boolean) {
        pausedCheckpoint = paused
        saveEntriesAtomic()
    }

    @Synchronized
    fun appendRun(run: BackupRunRecord) {
        runs.add(0, run)
        while (runs.size > 50) runs.removeAt(runs.lastIndex)
        saveRunsAtomic()
    }

    @Synchronized
    fun listRuns(): List<BackupRunRecord> = runs.toList()

    @Synchronized
    fun clearAllForReset() {
        entries.clear()
        bySha256.clear()
        bySourcePath.clear()
        statCache.clear()
        pendingTxs.clear()
        pausedCheckpoint = false
        saveEntriesAtomic()
        saveTxAtomic()
    }

    private fun writeAtomic(target: File, content: String) {
        baseDir.mkdirs()
        val tmp = File(baseDir, "${target.name}.tmp")
        tmp.writeText(content, Charsets.UTF_8)
        if (target.exists() && !tmp.renameTo(target)) {
            target.writeText(content, Charsets.UTF_8)
            tmp.delete()
        } else if (!target.exists()) {
            if (!tmp.renameTo(target)) {
                target.writeText(content, Charsets.UTF_8)
                tmp.delete()
            }
        }
    }

    private fun saveEntriesAtomic() {
        val root = JSONObject()
        root.put("version", 2)
        root.put("paused", pausedCheckpoint)
        val arr = JSONArray()
        for (e in entries) {
            val partsArr = JSONArray()
            e.partMsgIds.forEach { partsArr.put(it) }
            val sizesArr = JSONArray()
            e.partSizes.forEach { sizesArr.put(it) }
            val versArr = JSONArray()
            for (v in e.previousVersions) {
                val vp = JSONArray().apply { v.partMsgIds.forEach { put(it) } }
                val vs = JSONArray().apply { v.partSizes.forEach { put(it) } }
                versArr.put(
                    JSONObject()
                        .put("sha256", v.sha256)
                        .put("size", v.size)
                        .put("mtimeMs", v.mtimeMs)
                        .put("archivedAt", v.archivedAt)
                        .put("partMsgIds", vp)
                        .put("partSizes", vs)
                        .put("chatId", v.chatId ?: JSONObject.NULL),
                )
            }
            arr.put(
                JSONObject()
                    .put("sha256", e.sha256)
                    .put("originalName", e.originalName)
                    .put("sourceId", e.sourceId)
                    .put("sourceRelativePath", e.sourceRelativePath)
                    .put("targetPath", e.targetPath)
                    .put("size", e.size)
                    .put("mtimeMs", e.mtimeMs)
                    .put("processedAt", e.processedAt)
                    .put("telegramMsgId", e.telegramMsgId ?: JSONObject.NULL)
                    .put("telegramFileId", e.telegramFileId ?: JSONObject.NULL)
                    .put("chatId", e.chatId ?: JSONObject.NULL)
                    .put("partMsgIds", partsArr)
                    .put("partSizes", sizesArr)
                    .put("status", e.status.name)
                    .put("previousVersions", versArr),
            )
        }
        root.put("entries", arr)

        val scArr = JSONArray()
        for (s in statCache.values) {
            scArr.put(
                JSONObject()
                    .put("sourceKey", s.sourceKey)
                    .put("size", s.size)
                    .put("mtimeMs", s.mtimeMs)
                    .put("sha256", s.sha256)
                    .put("verifiedAt", s.verifiedAt),
            )
        }
        root.put("statCache", scArr)
        writeAtomic(entriesFile, root.toString())
    }

    private fun saveTxAtomic() {
        val arr = JSONArray()
        for (tx in pendingTxs.values) {
            val partsArr = JSONArray()
            for (p in tx.confirmedParts) {
                partsArr.put(
                    JSONObject()
                        .put("msgId", p.msgId)
                        .put("size", p.size)
                        .put("channelId", p.channelId ?: JSONObject.NULL),
                )
            }
            arr.put(
                JSONObject()
                    .put("txId", tx.txId)
                    .put("sha256", tx.sha256)
                    .put("originalName", tx.originalName)
                    .put("sourceId", tx.sourceId)
                    .put("sourceRelativePath", tx.sourceRelativePath)
                    .put("targetPath", tx.targetPath)
                    .put("size", tx.size)
                    .put("mtimeMs", tx.mtimeMs)
                    .put("chatId", tx.chatId)
                    .put("channelId", tx.channelId ?: JSONObject.NULL)
                    .put("startedAt", tx.startedAt)
                    .put("confirmedParts", partsArr),
            )
        }
        writeAtomic(txFile, JSONObject().put("txs", arr).toString())
    }

    private fun saveRunsAtomic() {
        val arr = JSONArray()
        for (r in runs) {
            val diagArr = JSONArray()
            for (d in r.diagnostics.take(200)) {
                diagArr.put(
                    JSONObject()
                        .put("path", d.path)
                        .put("name", d.name)
                        .put("sha256Short", d.sha256Short ?: JSONObject.NULL)
                        .put("outcome", d.outcome.name)
                        .put("detail", d.detail),
                )
            }
            arr.put(
                JSONObject()
                    .put("runId", r.runId)
                    .put("startedAt", r.startedAt)
                    .put("finishedAt", r.finishedAt)
                    .put("foundCount", r.foundCount)
                    .put("newCount", r.newCount)
                    .put("existingCount", r.existingCount)
                    .put("skippedDuplicateCount", r.skippedDuplicateCount)
                    .put("uploadedCount", r.uploadedCount)
                    .put("reconciledCount", r.reconciledCount)
                    .put("errorCount", r.errorCount)
                    .put("finalState", r.finalState.name)
                    .put("summary", r.summary)
                    .put("diagnostics", diagArr),
            )
        }
        writeAtomic(runsFile, JSONObject().put("runs", arr).toString())
    }

    private fun loadAll() {
        if (entriesFile.exists()) {
            runCatching {
                val root = JSONObject(entriesFile.readText(Charsets.UTF_8))
                pausedCheckpoint = root.optBoolean("paused", false)
                val arr = root.optJSONArray("entries") ?: JSONArray()
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    val pArr = o.optJSONArray("partMsgIds") ?: JSONArray()
                    val partIds = (0 until pArr.length()).map { pArr.getLong(it) }
                    val sArr = o.optJSONArray("partSizes") ?: JSONArray()
                    val partSizes = (0 until sArr.length()).map { sArr.getLong(it) }
                    val vArr = o.optJSONArray("previousVersions") ?: JSONArray()
                    val prevVersions = (0 until vArr.length()).mapNotNull { vi ->
                        val vo = vArr.optJSONObject(vi) ?: return@mapNotNull null
                        val vpArr = vo.optJSONArray("partMsgIds") ?: JSONArray()
                        val vsArr = vo.optJSONArray("partSizes") ?: JSONArray()
                        BackupFileVersion(
                            sha256 = vo.optString("sha256").lowercase(),
                            size = vo.optLong("size"),
                            mtimeMs = vo.optLong("mtimeMs"),
                            archivedAt = vo.optLong("archivedAt"),
                            partMsgIds = (0 until vpArr.length()).map { vpArr.getLong(it) },
                            partSizes = (0 until vsArr.length()).map { vsArr.getLong(it) },
                            chatId = if (vo.isNull("chatId")) null else vo.optLong("chatId"),
                        )
                    }
                    val e = BackupHistoryEntry(
                        sha256 = o.getString("sha256").lowercase(),
                        originalName = o.getString("originalName"),
                        sourceId = o.getString("sourceId"),
                        sourceRelativePath = o.getString("sourceRelativePath"),
                        targetPath = o.getString("targetPath"),
                        size = o.getLong("size"),
                        mtimeMs = o.getLong("mtimeMs"),
                        processedAt = o.getLong("processedAt"),
                        telegramMsgId = if (o.isNull("telegramMsgId")) null else o.optLong("telegramMsgId"),
                        telegramFileId = if (o.isNull("telegramFileId")) null else o.optString("telegramFileId"),
                        chatId = if (o.isNull("chatId")) null else o.optLong("chatId"),
                        partMsgIds = partIds,
                        partSizes = partSizes,
                        status = BackupEntryStatus.entries.firstOrNull { it.name == o.optString("status") }
                            ?: BackupEntryStatus.CONFIRMED,
                        previousVersions = prevVersions,
                    )
                    entries += e
                    if (e.status == BackupEntryStatus.CONFIRMED) {
                        bySha256[e.sha256] = e
                        bySourcePath["${e.sourceId}|${e.sourceRelativePath.lowercase()}"] = e
                    }
                }
                val scArr = root.optJSONArray("statCache") ?: JSONArray()
                for (i in 0 until scArr.length()) {
                    val o = scArr.getJSONObject(i)
                    val s = StatHashEntry(
                        sourceKey = o.getString("sourceKey"),
                        size = o.getLong("size"),
                        mtimeMs = o.getLong("mtimeMs"),
                        sha256 = o.getString("sha256").lowercase(),
                        verifiedAt = o.optLong("verifiedAt"),
                    )
                    statCache[s.sourceKey] = s
                }
            }
        }
        if (txFile.exists()) {
            runCatching {
                val root = JSONObject(txFile.readText(Charsets.UTF_8))
                val arr = root.optJSONArray("txs") ?: JSONArray()
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    val pArr = o.optJSONArray("confirmedParts") ?: JSONArray()
                    val parts = (0 until pArr.length()).map { j ->
                        val po = pArr.getJSONObject(j)
                        NewPart(
                            msgId = po.getLong("msgId"),
                            size = po.getLong("size"),
                            channelId = if (po.isNull("channelId")) null else po.optLong("channelId"),
                        )
                    }
                    val tx = PendingUploadTx(
                        txId = o.getString("txId"),
                        sha256 = o.getString("sha256").lowercase(),
                        originalName = o.getString("originalName"),
                        sourceId = o.getString("sourceId"),
                        sourceRelativePath = o.getString("sourceRelativePath"),
                        targetPath = o.getString("targetPath"),
                        size = o.getLong("size"),
                        mtimeMs = o.getLong("mtimeMs"),
                        chatId = o.getLong("chatId"),
                        channelId = if (o.isNull("channelId")) null else o.optLong("channelId"),
                        startedAt = o.getLong("startedAt"),
                        confirmedParts = parts,
                    )
                    pendingTxs[tx.txId] = tx
                }
            }
        }
        if (runsFile.exists()) {
            runCatching {
                val root = JSONObject(runsFile.readText(Charsets.UTF_8))
                val arr = root.optJSONArray("runs") ?: JSONArray()
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    val diagArr = o.optJSONArray("diagnostics") ?: JSONArray()
                    val diags = (0 until diagArr.length()).mapNotNull { j ->
                        val d = diagArr.getJSONObject(j)
                        val outcome = DiagnosticOutcome.entries.firstOrNull { it.name == d.optString("outcome") }
                            ?: return@mapNotNull null
                        BackupDiagnosticItem(
                            path = d.getString("path"),
                            name = d.getString("name"),
                            sha256Short = if (d.isNull("sha256Short")) null else d.optString("sha256Short"),
                            outcome = outcome,
                            detail = d.optString("detail"),
                        )
                    }
                    runs += BackupRunRecord(
                        runId = o.getString("runId"),
                        startedAt = o.getLong("startedAt"),
                        finishedAt = o.getLong("finishedAt"),
                        foundCount = o.getInt("foundCount"),
                        newCount = o.getInt("newCount"),
                        existingCount = o.getInt("existingCount"),
                        skippedDuplicateCount = o.getInt("skippedDuplicateCount"),
                        uploadedCount = o.getInt("uploadedCount"),
                        reconciledCount = o.optInt("reconciledCount", 0),
                        errorCount = o.getInt("errorCount"),
                        finalState = BackupExecutionState.entries.firstOrNull { it.name == o.optString("finalState") }
                            ?: BackupExecutionState.IDLE,
                        summary = o.optString("summary"),
                        diagnostics = diags,
                    )
                }
            }
        }
    }
}
