package com.teledisco.explorer.backup

import org.json.JSONObject
import java.io.File

/**
 * Registro atômico e thread-safe para deduplicação de envios manuais por conteúdo (SHA-256 + pasta).
 * Garante que múltiplos workers paralelos (ex.: 7 envios simultâneos) nunca enviem o mesmo
 * conteúdo duplicado para o Telegram ao mesmo tempo nem repitam conteúdo já existente na pasta.
 */
class UploadDeduplicator(private val stateFile: File? = null) {

    sealed interface ReserveResult {
        data object Reserved : ReserveResult
        data object DuplicateInFlight : ReserveResult
        data class AlreadySent(val existingPath: String) : ReserveResult
    }

    private val inFlightKeys = HashSet<String>()
    private val confirmedByKey = HashMap<String, String>()

    init {
        loadFromDisk()
    }

    private fun normalizeDir(dir: String): String {
        val trimmed = dir.trim()
        return if (trimmed.isEmpty()) "/" else trimmed.lowercase()
    }

    private fun keyOf(sha256: String, targetDir: String): String =
        "${sha256.lowercase()}|${normalizeDir(targetDir)}"

    @Synchronized
    fun tryReserve(
        sha256: String,
        targetDir: String,
        existingIndexPaths: Set<String>? = null,
        backupEntryTargetPath: String? = null,
    ): ReserveResult {
        val key = keyOf(sha256, targetDir)
        if (key in inFlightKeys) return ReserveResult.DuplicateInFlight

        val normDir = normalizeDir(targetDir)
        if (backupEntryTargetPath != null) {
            val backupParent = backupEntryTargetPath.substringBeforeLast('/', "").ifEmpty { "/" }.lowercase()
            if (backupParent == normDir && (existingIndexPaths == null || backupEntryTargetPath in existingIndexPaths)) {
                return ReserveResult.AlreadySent(backupEntryTargetPath)
            }
        }

        val knownPath = confirmedByKey[key]
        if (knownPath != null) {
            if (existingIndexPaths == null || knownPath in existingIndexPaths) {
                return ReserveResult.AlreadySent(knownPath)
            } else {
                // Arquivo foi removido do índice pelo usuário: permite reenvio manual.
                confirmedByKey.remove(key)
                saveToDisk()
            }
        }

        inFlightKeys += key
        return ReserveResult.Reserved
    }

    @Synchronized
    fun markConfirmed(sha256: String, targetDir: String, finalTargetPath: String) {
        val key = keyOf(sha256, targetDir)
        inFlightKeys.remove(key)
        confirmedByKey[key] = finalTargetPath
        saveToDisk()
    }

    @Synchronized
    fun releaseReservation(sha256: String, targetDir: String) {
        inFlightKeys.remove(keyOf(sha256, targetDir))
    }

    @Synchronized
    fun confirmedSize(): Int = confirmedByKey.size

    private fun loadFromDisk() {
        val f = stateFile ?: return
        if (!f.exists()) return
        runCatching {
            val root = JSONObject(f.readText(Charsets.UTF_8))
            val map = root.optJSONObject("entries") ?: return
            for (k in map.keys()) {
                val p = map.optString(k)
                if (p.isNotBlank()) confirmedByKey[k] = p
            }
        }
    }

    private fun saveToDisk() {
        val f = stateFile ?: return
        runCatching {
            f.parentFile?.mkdirs()
            val obj = JSONObject()
            for ((k, v) in confirmedByKey) obj.put(k, v)
            val json = JSONObject().put("version", 1).put("entries", obj).toString()
            val tmp = File(f.parentFile, "${f.name}.tmp")
            tmp.writeText(json, Charsets.UTF_8)
            if (!tmp.renameTo(f)) {
                f.writeText(json, Charsets.UTF_8)
                tmp.delete()
            }
        }
    }
}
