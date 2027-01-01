package com.teledisco.explorer

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import com.teledisco.explorer.backup.FolderAccessState
import com.teledisco.explorer.backup.SourceFolderReport
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.util.Calendar

enum class BackupNetMode(val label: String) {
    WIFI_ONLY("Só Wi-Fi"),
    MOBILE_ONLY("Só dados móveis"),
    ANY("Wi-Fi e dados móveis"),
}

data class SourceFolder(
    val id: String,
    val uri: String,
    val label: String,
    val telegramDestDir: String,
    val treeDocId: String,
    val addedAt: Long,
    val deleteLocalAfterBackup: Boolean = false,
)

data class BackupSettings(
    val enabled: Boolean = false,
    val sourceFolders: List<SourceFolder> = emptyList(),
    val defaultTelegramDest: String = "/",
    val netMode: BackupNetMode = BackupNetMode.WIFI_ONLY,
    val onboarded: Boolean = false,
    val lastRunAt: Long = 0L,
    val lastStatus: String = "Selecione as pastas de origem e destino para iniciar",
    val allowedDays: Set<Int> = ALL_DAYS,
    val useScheduleWindow: Boolean = false,
    val windowStartHour: Int = 0,
    val windowEndHour: Int = 23,
    val excludedExtensions: Set<String> = emptySet(),
    val minFileSizeBytes: Long = 0L,
    val maxFileSizeBytes: Long = 0L,
    val keepRemoteOnLocalDelete: Boolean = true,
) {
    fun isWithinScheduleNow(cal: Calendar = Calendar.getInstance()): Boolean {
        val dow = cal.get(Calendar.DAY_OF_WEEK)
        if (allowedDays.isNotEmpty() && dow !in allowedDays) return false
        if (!useScheduleWindow) return true
        val h = cal.get(Calendar.HOUR_OF_DAY)
        return if (windowStartHour <= windowEndHour) {
            h in windowStartHour..windowEndHour
        } else {
            h >= windowStartHour || h <= windowEndHour
        }
    }

    companion object {
        val ALL_DAYS: Set<Int> = setOf(
            Calendar.SUNDAY,
            Calendar.MONDAY,
            Calendar.TUESDAY,
            Calendar.WEDNESDAY,
            Calendar.THURSDAY,
            Calendar.FRIDAY,
            Calendar.SATURDAY,
        )
    }
}

object BackupStore {
    private val prefs by lazy { App.instance.getSharedPreferences("backup_prefs", Context.MODE_PRIVATE) }
    private val BAD = Regex("[<>:\"|?*\\\\\\u0000-\\u001f]")

    val settings = MutableStateFlow(loadSettings())
    val folderStatuses = MutableStateFlow<List<SourceFolderReport>>(emptyList())

    fun normalizeTelegramDir(raw: String): String {
        val segs = raw.replace('\\', '/')
            .split('/')
            .map { it.replace(BAD, "_").trim() }
            .filter { it.isNotEmpty() && it != "." && it != ".." }
        return if (segs.isEmpty()) "/" else "/" + segs.joinToString("/")
    }

    private fun safeSegment(raw: String): String =
        raw.replace(Regex("[<>:\"|?*\\\\/\\u0000-\\u001f]"), "_").trim().ifEmpty { "Pasta" }

    private fun loadSettings(): BackupSettings {
        val p = prefs
        val folders = parseFolders(p.getString("source_folders_v2", "[]") ?: "[]")
        val modeName = p.getString("net_mode", BackupNetMode.WIFI_ONLY.name)
        val mode = BackupNetMode.entries.firstOrNull { it.name == modeName } ?: BackupNetMode.WIFI_ONLY
        val defaultDest = normalizeTelegramDir(p.getString("default_tg_dest", "/") ?: "/")
        val daysSet = p.getStringSet("allowed_days", null)
            ?.mapNotNull { it.toIntOrNull() }
            ?.toSet()
            ?.takeIf { it.isNotEmpty() }
            ?: BackupSettings.ALL_DAYS
        val extsSet = p.getStringSet("excluded_exts", emptySet()).orEmpty()
            .map { it.trim().trimStart('.').lowercase() }
            .filter { it.isNotBlank() }
            .toSet()
        return BackupSettings(
            enabled = p.getBoolean("enabled", false),
            sourceFolders = folders,
            defaultTelegramDest = defaultDest,
            netMode = mode,
            onboarded = p.getBoolean("onboarded", false),
            lastRunAt = p.getLong("last_run_at", 0L),
            lastStatus = p.getString("last_status", "Selecione as pastas de origem e destino para iniciar")
                ?: "Selecione as pastas de origem e destino para iniciar",
            allowedDays = daysSet,
            useScheduleWindow = p.getBoolean("use_schedule_window", false),
            windowStartHour = p.getInt("win_start_hour", 0).coerceIn(0, 23),
            windowEndHour = p.getInt("win_end_hour", 23).coerceIn(0, 23),
            excludedExtensions = extsSet,
            minFileSizeBytes = p.getLong("min_file_bytes", 0L).coerceAtLeast(0L),
            maxFileSizeBytes = p.getLong("max_file_bytes", 0L).coerceAtLeast(0L),
            keepRemoteOnLocalDelete = p.getBoolean("keep_remote_on_delete", true),
        )
    }

    fun update(transform: (BackupSettings) -> BackupSettings) {
        val next = transform(settings.value)
        settings.value = next
        prefs.edit()
            .putBoolean("enabled", next.enabled)
            .putString("source_folders_v2", serializeFolders(next.sourceFolders))
            .putString("default_tg_dest", normalizeTelegramDir(next.defaultTelegramDest))
            .putString("net_mode", next.netMode.name)
            .putBoolean("onboarded", next.onboarded)
            .putLong("last_run_at", next.lastRunAt)
            .putString("last_status", next.lastStatus)
            .putStringSet("allowed_days", next.allowedDays.map { it.toString() }.toSet())
            .putBoolean("use_schedule_window", next.useScheduleWindow)
            .putInt("win_start_hour", next.windowStartHour.coerceIn(0, 23))
            .putInt("win_end_hour", next.windowEndHour.coerceIn(0, 23))
            .putStringSet("excluded_exts", next.excludedExtensions)
            .putLong("min_file_bytes", next.minFileSizeBytes.coerceAtLeast(0L))
            .putLong("max_file_bytes", next.maxFileSizeBytes.coerceAtLeast(0L))
            .putBoolean("keep_remote_on_delete", next.keepRemoteOnLocalDelete)
            .apply()
    }

    fun addSourceFolder(ctx: Context, uri: Uri, customTelegramDest: String? = null): SourceFolder? {
        runCatching {
            ctx.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val uriStr = uri.toString()
        val treeDocId = runCatching { DocumentsContract.getTreeDocumentId(uri) }.getOrDefault("")
        val existing = settings.value.sourceFolders
        if (existing.any { it.uri == uriStr }) {
            if (customTelegramDest != null) {
                setSourceFolderTelegramDest(ctx, uriStr, customTelegramDest)
            } else {
                refreshFolderStatuses(ctx)
            }
            return settings.value.sourceFolders.firstOrNull { it.uri == uriStr }
        }

        val rawLabel = LocalStorageConfig.friendlyTreeLabel(uri)
        val displayLeaf = safeSegment(rawLabel.substringAfterLast('/').ifBlank { rawLabel })

        val resolvedDest = if (!customTelegramDest.isNullOrBlank()) {
            normalizeTelegramDir(customTelegramDest)
        } else {
            val baseDest = normalizeTelegramDir(settings.value.defaultTelegramDest)
            if (baseDest == "/") "/$displayLeaf" else "$baseDest/$displayLeaf"
        }

        val folder = SourceFolder(
            id = "${uri.authority.orEmpty()}|$treeDocId",
            uri = uriStr,
            label = rawLabel,
            telegramDestDir = resolvedDest,
            treeDocId = treeDocId,
            addedAt = System.currentTimeMillis(),
        )
        update { it.copy(sourceFolders = it.sourceFolders + folder) }
        refreshFolderStatuses(ctx)
        return folder
    }

    fun setSourceFolderTelegramDest(ctx: Context, uri: String, destDir: String) {
        val norm = normalizeTelegramDir(destDir)
        update { cfg ->
            cfg.copy(
                sourceFolders = cfg.sourceFolders.map {
                    if (it.uri == uri) it.copy(telegramDestDir = norm) else it
                },
            )
        }
        refreshFolderStatuses(ctx)
    }

    fun setDefaultTelegramDest(destDir: String) {
        val norm = normalizeTelegramDir(destDir)
        update { it.copy(defaultTelegramDest = norm) }
    }

    fun setSourceFolderDeleteAfterBackup(uri: String, enabled: Boolean) {
        update { cfg ->
            cfg.copy(
                sourceFolders = cfg.sourceFolders.map {
                    if (it.uri == uri) it.copy(deleteLocalAfterBackup = enabled) else it
                },
            )
        }
    }

    fun removeSourceFolder(ctx: Context, uri: String) {
        // Regra KEEP: remover pasta de origem NÃO apaga arquivos no Telegram e NÃO apaga o histórico persistente.
        update { cfg -> cfg.copy(sourceFolders = cfg.sourceFolders.filterNot { it.uri == uri }) }
        refreshFolderStatuses(ctx)
    }

    fun refreshFolderStatuses(ctx: Context): List<SourceFolderReport> {
        val reports = inspectSourceFolders(ctx, settings.value.sourceFolders)
        folderStatuses.value = reports
        return reports
    }

    fun inspectSourceFolders(ctx: Context, folders: List<SourceFolder>): List<SourceFolderReport> {
        val persisted = ctx.contentResolver.persistedUriPermissions
            .filter { it.isReadPermission }
            .map { it.uri.toString() }
            .toSet()

        return folders.map { f ->
            if (f.uri !in persisted) {
                SourceFolderReport(
                    sourceId = f.id,
                    uri = f.uri,
                    label = f.label,
                    telegramDestDir = f.telegramDestDir,
                    state = FolderAccessState.PERMISSION_REVOKED,
                    detail = "Permissão de acesso revogada pelo Android. Toque para reautorizar ou remova.",
                )
            } else {
                probeFolderAccess(ctx, f)
            }
        }
    }

    private fun probeFolderAccess(ctx: Context, f: SourceFolder): SourceFolderReport {
        return try {
            val uri = Uri.parse(f.uri)
            val docId = DocumentsContract.getTreeDocumentId(uri)
            val docUri = DocumentsContract.buildDocumentUriUsingTree(uri, docId)
            val proj = arrayOf(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_MIME_TYPE,
            )
            var isDir = false
            ctx.contentResolver.query(docUri, proj, null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    isDir = c.getString(1) == DocumentsContract.Document.MIME_TYPE_DIR
                }
            }
            if (isDir) {
                SourceFolderReport(
                    sourceId = f.id,
                    uri = f.uri,
                    label = f.label,
                    telegramDestDir = f.telegramDestDir,
                    state = FolderAccessState.ACCESSIBLE,
                    detail = "Permissão ativa",
                )
            } else {
                SourceFolderReport(
                    sourceId = f.id,
                    uri = f.uri,
                    label = f.label,
                    telegramDestDir = f.telegramDestDir,
                    state = FolderAccessState.INACCESSIBLE,
                    detail = "Pasta não encontrada ou indisponível no momento.",
                )
            }
        } catch (e: SecurityException) {
            SourceFolderReport(
                sourceId = f.id,
                uri = f.uri,
                label = f.label,
                telegramDestDir = f.telegramDestDir,
                state = FolderAccessState.PERMISSION_REVOKED,
                detail = "Permissão negada (${e.message ?: "SecurityException"}).",
            )
        } catch (e: Exception) {
            SourceFolderReport(
                sourceId = f.id,
                uri = f.uri,
                label = f.label,
                telegramDestDir = f.telegramDestDir,
                state = FolderAccessState.INACCESSIBLE,
                detail = "Inacessível: ${e.message ?: e.javaClass.simpleName}",
            )
        }
    }

    private fun parseFolders(raw: String): List<SourceFolder> = runCatching {
        val arr = JSONArray(raw)
        (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val u = o.optString("uri")
            if (u.isBlank()) return@mapNotNull null
            val lbl = o.optString("label").ifBlank { "Pasta" }
            val legacySub = o.optString("backupSubdirName").ifBlank { safeSegment(lbl.substringAfterLast('/')) }
            val dest = o.optString("telegramDestDir").takeIf { it.isNotBlank() }
                ?.let { normalizeTelegramDir(it) }
                ?: "/$legacySub"
            SourceFolder(
                id = o.optString("id").ifBlank { u },
                uri = u,
                label = lbl,
                telegramDestDir = dest,
                treeDocId = o.optString("treeDocId"),
                addedAt = o.optLong("addedAt", 0L),
                deleteLocalAfterBackup = o.optBoolean("deleteLocalAfterBackup", false),
            )
        }
    }.getOrDefault(emptyList())

    private fun serializeFolders(list: List<SourceFolder>): String {
        val arr = JSONArray()
        for (f in list) {
            arr.put(
                JSONObject()
                    .put("id", f.id)
                    .put("uri", f.uri)
                    .put("label", f.label)
                    .put("telegramDestDir", f.telegramDestDir)
                    .put("treeDocId", f.treeDocId)
                    .put("addedAt", f.addedAt)
                    .put("deleteLocalAfterBackup", f.deleteLocalAfterBackup),
            )
        }
        return arr.toString()
    }
}
