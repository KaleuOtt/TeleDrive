package com.teledisco.explorer

import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Empacotador em streaming para compartilhamento de pastas como ZIP sem carregar arquivos em RAM.
 */
object SharePackager {

    data class ZipSourceEntry(
        val relativePath: String,
        val file: File,
    )

    data class ZipBuildResult(
        val zipFile: File,
        val includedCount: Int,
        val skippedErrors: List<String>,
    )

    fun buildZipFromFiles(
        entries: List<ZipSourceEntry>,
        outputZip: File,
        shouldCancel: () -> Boolean = { false },
        onProgress: (done: Int, total: Int, currentName: String) -> Unit = { _, _, _ -> },
    ): ZipBuildResult {
        outputZip.parentFile?.mkdirs()
        val tmp = File(outputZip.parentFile ?: File("."), "${outputZip.name}.tmp")
        val usedNames = HashSet<String>()
        val skipped = ArrayList<String>()
        var included = 0
        val buf = ByteArray(64 * 1024)

        try {
            ZipOutputStream(BufferedOutputStream(FileOutputStream(tmp), 64 * 1024)).use { zos ->
                val total = entries.size
                for ((idx, item) in entries.withIndex()) {
                    if (shouldCancel()) throw InterruptedException("Geração do ZIP cancelada.")
                    val cleanRel = item.relativePath.replace('\\', '/').trimStart('/')
                    if (cleanRel.isEmpty() || !item.file.exists() || !item.file.isFile) {
                        skipped += item.relativePath
                        continue
                    }
                    val uniqueRel = ensureUniqueZipPath(cleanRel, usedNames)
                    onProgress(idx, total, uniqueRel.substringAfterLast('/'))
                    try {
                        zos.putNextEntry(ZipEntry(uniqueRel))
                        FileInputStream(item.file).use { ins ->
                            while (true) {
                                if (shouldCancel()) throw InterruptedException("Geração do ZIP cancelada.")
                                val n = ins.read(buf)
                                if (n < 0) break
                                zos.write(buf, 0, n)
                            }
                        }
                        zos.closeEntry()
                        included++
                    } catch (e: InterruptedException) {
                        throw e
                    } catch (e: Exception) {
                        runCatching { zos.closeEntry() }
                        skipped += "${item.relativePath}: ${e.message ?: e.javaClass.simpleName}"
                    }
                }
            }
            if (outputZip.exists()) outputZip.delete()
            if (!tmp.renameTo(outputZip)) {
                tmp.copyTo(outputZip, overwrite = true)
                tmp.delete()
            }
            return ZipBuildResult(outputZip, included, skipped)
        } catch (e: Exception) {
            runCatching { tmp.delete() }
            throw e
        }
    }

    private fun ensureUniqueZipPath(rel: String, used: MutableSet<String>): String {
        if (used.add(rel.lowercase())) return rel
        val dir = rel.substringBeforeLast('/', "")
        val name = rel.substringAfterLast('/')
        val base = name.substringBeforeLast('.', name)
        val ext = if ('.' in name) "." + name.substringAfterLast('.') else ""
        var i = 2
        while (true) {
            val cand = if (dir.isEmpty()) "$base ($i)$ext" else "$dir/$base ($i)$ext"
            if (used.add(cand.lowercase())) return cand
            i++
        }
    }
}
