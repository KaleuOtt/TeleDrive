package com.teledisco.explorer

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Registrador persistente de eventos, diagnósticos e estatísticas de tráfego do app.
 * Mantém log rotativo local exportável para suporte.
 */
object AppLogger {
    private const val MAX_LINES = 600
    private val lock = Any()
    private val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)

    private fun logFile(): File = File(CatalogStorageMigrator.catalogDir(App.instance.filesDir), "teledrive_support.log")

    fun log(tag: String, message: String) {
        val line = "${fmt.format(Date())} [$tag] $message"
        runCatching {
            synchronized(lock) {
                val f = logFile()
                val existing = if (f.exists()) f.readLines(Charsets.UTF_8) else emptyList()
                val next = (existing + line).takeLast(MAX_LINES)
                f.writeText(next.joinToString("\n") + "\n", Charsets.UTF_8)
            }
        }
    }

    fun error(tag: String, message: String, t: Throwable? = null) {
        val suffix = t?.let { " | ${it.javaClass.simpleName}: ${it.message}" }.orEmpty()
        log(tag, "ERRO: $message$suffix")
    }

    fun readAll(): String = synchronized(lock) {
        val f = logFile()
        if (!f.exists()) "Nenhum log registrado ainda." else f.readText(Charsets.UTF_8)
    }

    fun clear() = synchronized(lock) {
        runCatching { logFile().delete() }
    }
}

data class TransferStats(
    val uploadedBytes: Long = 0L,
    val downloadedBytes: Long = 0L,
    val uploadedFiles: Int = 0,
    val downloadedFiles: Int = 0,
    val failedTransfers: Int = 0,
    val peakUploadBps: Long = 0L,
    val peakDownloadBps: Long = 0L,
    val lastSyncAtMs: Long = 0L,
    val lastRemoteCheckAtMs: Long = 0L,
    val lastRemoteMissingCount: Int = 0,
)

class TransferStatsStore(private val file: File) {
    private var cached: TransferStats = loadFromDisk()

    @Synchronized
    fun get(): TransferStats = cached

    @Synchronized
    private fun save(next: TransferStats) {
        cached = next
        runCatching {
            val o = JSONObject()
                .put("uploadedBytes", next.uploadedBytes)
                .put("downloadedBytes", next.downloadedBytes)
                .put("uploadedFiles", next.uploadedFiles)
                .put("downloadedFiles", next.downloadedFiles)
                .put("failedTransfers", next.failedTransfers)
                .put("peakUploadBps", next.peakUploadBps)
                .put("peakDownloadBps", next.peakDownloadBps)
                .put("lastSyncAtMs", next.lastSyncAtMs)
                .put("lastRemoteCheckAtMs", next.lastRemoteCheckAtMs)
                .put("lastRemoteMissingCount", next.lastRemoteMissingCount)
            val tmp = File(file.parentFile ?: File("."), "${file.name}.tmp")
            tmp.writeText(o.toString(), Charsets.UTF_8)
            if (!tmp.renameTo(file)) {
                file.writeText(o.toString(), Charsets.UTF_8)
                tmp.delete()
            }
        }
    }

    private fun loadFromDisk(): TransferStats {
        if (!file.exists()) return TransferStats()
        return runCatching {
            val o = JSONObject(file.readText(Charsets.UTF_8))
            TransferStats(
                uploadedBytes = o.optLong("uploadedBytes", 0L),
                downloadedBytes = o.optLong("downloadedBytes", 0L),
                uploadedFiles = o.optInt("uploadedFiles", 0),
                downloadedFiles = o.optInt("downloadedFiles", 0),
                failedTransfers = o.optInt("failedTransfers", 0),
                peakUploadBps = o.optLong("peakUploadBps", 0L),
                peakDownloadBps = o.optLong("peakDownloadBps", 0L),
                lastSyncAtMs = o.optLong("lastSyncAtMs", 0L),
                lastRemoteCheckAtMs = o.optLong("lastRemoteCheckAtMs", 0L),
                lastRemoteMissingCount = o.optInt("lastRemoteMissingCount", 0),
            )
        }.getOrDefault(TransferStats())
    }

    fun recordUploadSuccess(bytes: Long, bps: Long) {
        val c = get()
        save(
            c.copy(
                uploadedBytes = c.uploadedBytes + bytes.coerceAtLeast(0L),
                uploadedFiles = c.uploadedFiles + 1,
                peakUploadBps = maxOf(c.peakUploadBps, bps),
            ),
        )
    }

    fun recordDownloadSuccess(bytes: Long, bps: Long) {
        val c = get()
        save(
            c.copy(
                downloadedBytes = c.downloadedBytes + bytes.coerceAtLeast(0L),
                downloadedFiles = c.downloadedFiles + 1,
                peakDownloadBps = maxOf(c.peakDownloadBps, bps),
            ),
        )
    }

    fun recordFailure() {
        val c = get()
        save(c.copy(failedTransfers = c.failedTransfers + 1))
    }

    fun recordSync(atMs: Long = System.currentTimeMillis()) {
        save(get().copy(lastSyncAtMs = atMs))
    }

    fun recordRemoteAudit(missingCount: Int, atMs: Long = System.currentTimeMillis()) {
        save(get().copy(lastRemoteCheckAtMs = atMs, lastRemoteMissingCount = missingCount))
    }
}

data class TransferHistoryRecord(
    val id: Long,
    val path: String,
    val name: String,
    val kind: Kind,
    val total: Long,
    val done: Long,
    val status: DlStatus,
    val error: String? = null,
    val uri: String? = null,
    val srcUri: String? = null,
    val chatId: Long? = null,
    val channelId: Long? = null,
    val partsJson: String = "[]",
    val finishedAtMs: Long = System.currentTimeMillis(),
    val avgBps: Long = 0L,
)

class TransferPersistenceStore(private val file: File) {
    @Synchronized
    fun load(): List<TransferHistoryRecord> {
        if (!file.exists()) return emptyList()
        return runCatching {
            val arr = JSONArray(file.readText(Charsets.UTF_8))
            (0 until arr.length()).mapNotNull { i ->
                val o = arr.optJSONObject(i) ?: return@mapNotNull null
                TransferHistoryRecord(
                    id = o.optLong("id"),
                    path = o.optString("path"),
                    name = o.optString("name"),
                    kind = runCatching { Kind.valueOf(o.optString("kind")) }.getOrDefault(Kind.DOWN),
                    total = o.optLong("total"),
                    done = o.optLong("done"),
                    status = runCatching { DlStatus.valueOf(o.optString("status")) }.getOrDefault(DlStatus.FAILED),
                    error = o.optString("error").takeIf { it.isNotBlank() },
                    uri = o.optString("uri").takeIf { it.isNotBlank() },
                    srcUri = o.optString("srcUri").takeIf { it.isNotBlank() },
                    chatId = if (o.isNull("chatId")) null else o.optLong("chatId"),
                    channelId = if (o.isNull("channelId")) null else o.optLong("channelId"),
                    partsJson = o.optString("partsJson", "[]"),
                    finishedAtMs = o.optLong("finishedAtMs", System.currentTimeMillis()),
                    avgBps = o.optLong("avgBps", 0L),
                )
            }
        }.getOrDefault(emptyList())
    }

    @Synchronized
    fun save(records: List<TransferHistoryRecord>) {
        runCatching {
            val trimmed = records.takeLast(200)
            val arr = JSONArray()
            for (r in trimmed) {
                arr.put(
                    JSONObject()
                        .put("id", r.id)
                        .put("path", r.path)
                        .put("name", r.name)
                        .put("kind", r.kind.name)
                        .put("total", r.total)
                        .put("done", r.done)
                        .put("status", r.status.name)
                        .put("error", r.error ?: JSONObject.NULL)
                        .put("uri", r.uri ?: JSONObject.NULL)
                        .put("srcUri", r.srcUri ?: JSONObject.NULL)
                        .put("chatId", r.chatId ?: JSONObject.NULL)
                        .put("channelId", r.channelId ?: JSONObject.NULL)
                        .put("partsJson", r.partsJson)
                        .put("finishedAtMs", r.finishedAtMs)
                        .put("avgBps", r.avgBps),
                )
            }
            val tmp = File(file.parentFile ?: File("."), "${file.name}.tmp")
            tmp.writeText(arr.toString(), Charsets.UTF_8)
            if (!tmp.renameTo(file)) {
                file.writeText(arr.toString(), Charsets.UTF_8)
                tmp.delete()
            }
        }
    }
}
