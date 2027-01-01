package com.teledisco.explorer

import com.teledisco.explorer.index.IndexParser
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.security.MessageDigest

/**
 * Gerencia a criação da nova pasta de catálogo/índice `TeleDrive` e a migração segura a partir de:
 * 1. Pastas legadas nomeadas `xerife teledisco` / `Xerife TeleDisco` / `TeleDisco`;
 * 2. Arquivos soltos no root de `filesDir` usados pelas versões anteriores (`cached_index_v1.json`, `backup_v2`, `trash.json`, etc.).
 *
 * Regras de segurança:
 * - Nunca sobrescreve arquivos mais recentes;
 * - Verifica integridade via tamanho + SHA-256 antes de confirmar cada item;
 * - Em caso de conflito (conteúdos diferentes), preserva ambas as versões;
 * - Não apaga arquivos/pastas de origem se houver erro ou conflito, e nunca cria dois índices independentes;
 * - Idempotente: grava marcador verificado para não repetir migrações desnecessariamente.
 */
object CatalogStorageMigrator {

    const val CATALOG_DIR_NAME = "TeleDrive"
    private const val MARKER_FILE_NAME = ".teledrive_migration_v1.json"

    private val LEGACY_FOLDER_NAMES = setOf(
        "xerife teledisco",
        "xerife_teledisco",
        "xerife-teledisco",
        "xerifeteledisco",
        "teledisco",
    )

    private val LEGACY_ROOT_FILES = mapOf(
        "cached_index_v1.json" to "cached_index_v1.json",
        "teledisco-indice.json" to "cached_index_v1.json",
        "teledrive-indice.json" to "cached_index_v1.json",
        "trash.json" to "trash.json",
        "transfers_v1.json" to "transfers_v1.json",
        "transfer_stats_v1.json" to "transfer_stats_v1.json",
        "manual_uploads_v1.json" to "manual_uploads_v1.json",
        "viewer_history_v1.json" to "viewer_history_v1.json",
        "teledisco_support.log" to "teledrive_support.log",
    )

    data class MigrationReport(
        val oldFolderDetected: Boolean,
        val newFolderAlreadyExisted: Boolean,
        val skippedAlreadyMigrated: Boolean,
        val copiedFiles: Int,
        val preservedConflicts: Int,
        val keptNewerTargetCount: Int,
        val errors: List<String>,
        val legacySourcesRemaining: List<String>,
    ) {
        val integrityVerified: Boolean get() = errors.isEmpty()
    }

    fun catalogDir(filesDir: File): File = File(filesDir, CATALOG_DIR_NAME).apply { mkdirs() }

    /**
     * Executa a migração idempotente para `filesDir/TeleDrive`.
     * Seguro para chamar a cada inicialização do app e testável diretamente em JVM.
     */
    @Synchronized
    fun migrateIfNeeded(filesDir: File, externalFilesDir: File? = null): MigrationReport {
        val targetDir = File(filesDir, CATALOG_DIR_NAME)
        val newFolderAlreadyExisted = targetDir.exists() && targetDir.isDirectory
        if (!targetDir.exists()) targetDir.mkdirs()

        val markerFile = File(targetDir, MARKER_FILE_NAME)
        val legacyDirs = discoverLegacyDirs(filesDir, externalFilesDir)
        val legacyFlatFiles = LEGACY_ROOT_FILES.keys
            .map { File(filesDir, it) }
            .filter { it.exists() && it.isFile }
        val legacyBackupDir = File(filesDir, "backup_v2").takeIf { it.exists() && it.isDirectory }
        val hasAnyLegacy = legacyDirs.isNotEmpty() || legacyFlatFiles.isNotEmpty() || legacyBackupDir != null

        if (markerFile.exists() && !hasAnyLegacy) {
            return MigrationReport(
                oldFolderDetected = false,
                newFolderAlreadyExisted = newFolderAlreadyExisted,
                skippedAlreadyMigrated = true,
                copiedFiles = 0,
                preservedConflicts = 0,
                keptNewerTargetCount = 0,
                errors = emptyList(),
                legacySourcesRemaining = emptyList(),
            )
        }

        // Se o marcador já existe, só reprocessa caso existam novos arquivos ainda não registrados/verificados nas origens antigas.
        val previouslyVerified = loadVerifiedSources(markerFile)
        var copied = 0
        var conflicts = 0
        var keptNewer = 0
        val errors = ArrayList<String>()
        val remaining = ArrayList<String>()

        fun processFile(src: File, destRelPath: String) {
            val mappedRel = LEGACY_ROOT_FILES[destRelPath.lowercase()] ?: destRelPath
            val srcKey = "${src.canonicalPath}|${src.length()}|${src.lastModified()}"
            val dst = File(targetDir, mappedRel)

            // Se já foi verificado antes e destino segue íntegro e não houve mudança posterior na origem, não repete.
            if (srcKey in previouslyVerified && dst.exists() && dst.length() > 0L) {
                return
            }

            dst.parentFile?.mkdirs()
            val srcSha = runCatching { sha256File(src) }.getOrElse {
                errors += "Falha ao ler origem ${src.name}: ${it.message}"
                remaining += src.absolutePath
                return
            }

            if (!dst.exists()) {
                val ok = copyWithIntegrity(src, dst, srcSha)
                if (ok) {
                    copied++
                    previouslyVerified += srcKey
                } else {
                    errors += "Falha de integridade ao copiar ${src.name}"
                    remaining += src.absolutePath
                }
                return
            }

            val dstSha = runCatching { sha256File(dst) }.getOrNull()
            if (dstSha == srcSha) {
                // Conteúdo idêntico já presente em TeleDrive: evita duplicação.
                previouslyVerified += srcKey
                return
            }

            // Conflito detectado: ambos os arquivos existem com conteúdo distinto.
            val useSrcAsPrimary = shouldPreferSourceOverTarget(src, dst, mappedRel)
            val ts = System.currentTimeMillis()
            if (useSrcAsPrimary) {
                val conflictArchive = conflictBackupFile(dst, ts)
                val backupOk = copyWithIntegrity(dst, conflictArchive, dstSha ?: "")
                val replaceOk = backupOk && copyWithIntegrity(src, dst, srcSha)
                if (replaceOk) {
                    conflicts++
                    copied++
                    previouslyVerified += srcKey
                } else {
                    errors += "Falha ao preservar conflito de ${src.name}"
                }
                remaining += src.absolutePath
            } else {
                // Mantém o arquivo mais recente em TeleDrive e preserva a versão antiga ao lado como .conflict.
                val conflictArchive = conflictBackupFile(dst, ts)
                if (copyWithIntegrity(src, conflictArchive, srcSha)) {
                    keptNewer++
                    conflicts++
                    previouslyVerified += srcKey
                } else {
                    errors += "Falha ao arquivar versão conflitante de ${src.name}"
                }
                remaining += src.absolutePath
            }
        }

        // 1. Migra diretórios legados chamados "xerife teledisco" / "TeleDisco"
        for (dir in legacyDirs) {
            val allFiles = dir.walkTopDown().filter { it.isFile && !it.name.endsWith(".tmp") }.toList()
            for (f in allFiles) {
                val rel = f.relativeTo(dir).path.replace('\\', '/')
                processFile(f, rel)
            }
            // Só remove o diretório legado se TODOS os arquivos foram migrados sem erros nem conflitos pendentes
            val stillNeeded = errors.isNotEmpty() || remaining.any { it.startsWith(dir.absolutePath) }
            if (!stillNeeded) {
                val legacyVerified = allFiles.all { f ->
                    val rel = f.relativeTo(dir).path.replace('\\', '/')
                    val mapped = LEGACY_ROOT_FILES[rel.lowercase()] ?: rel
                    val dst = File(targetDir, mapped)
                    dst.exists() && dst.length() == f.length()
                }
                if (legacyVerified) {
                    runCatching { dir.deleteRecursively() }
                } else {
                    remaining += dir.absolutePath
                }
            }
        }

        // 2. Migra arquivos soltos do root de filesDir (TeleDisco v0.20 e anteriores)
        for (f in legacyFlatFiles) {
            processFile(f, f.name)
            val dst = File(targetDir, LEGACY_ROOT_FILES[f.name.lowercase()] ?: f.name)
            val hasConflict = remaining.contains(f.absolutePath)
            if (!hasConflict && errors.isEmpty() && dst.exists() && dst.length() == f.length()) {
                runCatching { f.delete() }
            }
        }

        // 3. Migra pasta legacy backup_v2/ em filesDir
        if (legacyBackupDir != null) {
            val bFiles = legacyBackupDir.walkTopDown().filter { it.isFile && !it.name.endsWith(".tmp") }.toList()
            for (f in bFiles) {
                val rel = "backup_v2/" + f.relativeTo(legacyBackupDir).path.replace('\\', '/')
                processFile(f, rel)
            }
            val stillNeeded = errors.isNotEmpty() || remaining.any { it.startsWith(legacyBackupDir.absolutePath) }
            if (!stillNeeded && bFiles.all { f ->
                    val rel = "backup_v2/" + f.relativeTo(legacyBackupDir).path.replace('\\', '/')
                    val dst = File(targetDir, rel)
                    dst.exists() && dst.length() == f.length()
                }
            ) {
                runCatching { legacyBackupDir.deleteRecursively() }
            }
        }

        saveMarker(
            markerFile = markerFile,
            verifiedSources = previouslyVerified,
            conflicts = conflicts,
            errors = errors,
        )

        return MigrationReport(
            oldFolderDetected = hasAnyLegacy,
            newFolderAlreadyExisted = newFolderAlreadyExisted,
            skippedAlreadyMigrated = false,
            copiedFiles = copied,
            preservedConflicts = conflicts,
            keptNewerTargetCount = keptNewer,
            errors = errors,
            legacySourcesRemaining = remaining.distinct(),
        )
    }

    private fun discoverLegacyDirs(filesDir: File, externalFilesDir: File?): List<File> {
        val roots = listOfNotNull(filesDir, externalFilesDir).distinctBy { runCatching { it.canonicalPath }.getOrDefault(it.absolutePath) }
        val found = ArrayList<File>()
        for (r in roots) {
            r.listFiles()?.forEach { child ->
                if (child.isDirectory && child.name.trim().lowercase() in LEGACY_FOLDER_NAMES) {
                    found += child
                }
            }
        }
        return found
    }

    private fun shouldPreferSourceOverTarget(src: File, dst: File, relPath: String): Boolean {
        if (relPath.endsWith("cached_index_v1.json")) {
            val srcRev = runCatching { IndexParser.parse(src.readText(Charsets.UTF_8)).rev }.getOrDefault(-1L)
            val dstRev = runCatching { IndexParser.parse(dst.readText(Charsets.UTF_8)).rev }.getOrDefault(-1L)
            if (srcRev >= 0L && dstRev >= 0L && srcRev != dstRev) {
                return srcRev > dstRev
            }
        }
        return src.lastModified() > dst.lastModified()
    }

    private fun conflictBackupFile(dst: File, ts: Long): File {
        val parent = dst.parentFile ?: File(".")
        val name = dst.name
        val base = name.substringBeforeLast('.', name)
        val ext = if ('.' in name) "." + name.substringAfterLast('.') else ".bak"
        return File(parent, "${base}.conflict.$ts$ext")
    }

    private fun copyWithIntegrity(src: File, dst: File, expectedSha256: String): Boolean = runCatching {
        dst.parentFile?.mkdirs()
        val tmp = File(dst.parentFile ?: File("."), "${dst.name}.tmp")
        FileInputStream(src).use { ins ->
            FileOutputStream(tmp).use { os ->
                val buf = ByteArray(64 * 1024)
                while (true) {
                    val n = ins.read(buf)
                    if (n < 0) break
                    os.write(buf, 0, n)
                }
                os.fd.sync()
            }
        }
        val copiedLen = tmp.length()
        if (copiedLen != src.length()) {
            tmp.delete()
            return false
        }
        if (expectedSha256.isNotEmpty() && sha256File(tmp) != expectedSha256) {
            tmp.delete()
            return false
        }
        if (dst.exists()) dst.delete()
        if (!tmp.renameTo(dst)) {
            tmp.copyTo(dst, overwrite = true)
            tmp.delete()
        }
        dst.setLastModified(src.lastModified().coerceAtLeast(1L))
        dst.exists() && dst.length() == src.length()
    }.getOrDefault(false)

    fun sha256File(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(64 * 1024)
        FileInputStream(file).use { ins ->
            while (true) {
                val n = ins.read(buf)
                if (n < 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    private fun loadVerifiedSources(markerFile: File): MutableSet<String> {
        val set = HashSet<String>()
        if (!markerFile.exists()) return set
        runCatching {
            val o = JSONObject(markerFile.readText(Charsets.UTF_8))
            val arr = o.optJSONArray("verifiedSources") ?: return@runCatching
            for (i in 0 until arr.length()) {
                arr.optString(i).takeIf { it.isNotBlank() }?.let { set += it }
            }
        }
        return set
    }

    private fun saveMarker(
        markerFile: File,
        verifiedSources: Set<String>,
        conflicts: Int,
        errors: List<String>,
    ) {
        runCatching {
            markerFile.parentFile?.mkdirs()
            val arr = JSONArray()
            verifiedSources.sorted().forEach { arr.put(it) }
            val errArr = JSONArray()
            errors.forEach { errArr.put(it) }
            val obj = JSONObject()
                .put("version", 1)
                .put("migratedAtMs", System.currentTimeMillis())
                .put("preservedConflicts", conflicts)
                .put("errors", errArr)
                .put("verifiedSources", arr)
            val tmp = File(markerFile.parentFile ?: File("."), "${markerFile.name}.tmp")
            tmp.writeText(obj.toString(2), Charsets.UTF_8)
            if (!tmp.renameTo(markerFile)) {
                markerFile.writeText(obj.toString(2), Charsets.UTF_8)
                tmp.delete()
            }
        }
    }
}
