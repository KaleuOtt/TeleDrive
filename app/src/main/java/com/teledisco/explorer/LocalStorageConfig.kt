package com.teledisco.explorer

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.os.StatFs
import android.provider.DocumentsContract
import android.system.Os
import kotlinx.coroutines.flow.MutableStateFlow
import java.io.File

data class LocalStorageSettings(
    val useCustomDir: Boolean = false,
    val treeUri: String? = null,
    val label: String = "Downloads/TeleDrive (Padrão)",
)

data class DestinationStatus(
    val accessible: Boolean,
    val permissionGranted: Boolean,
    val availableBytes: Long,
    val label: String,
    val detail: String,
)

/** Verifica se há espaço livre antes de alocar/gravar arquivo local (interface testável em JVM). */
fun interface LocalSpaceVerifier {
    fun checkSpace(requiredBytes: Long): Pair<Boolean, Long> // ok, availableBytes
}

object LocalSpaceGuard {
    fun verifySpaceWith(requiredBytes: Long, verifier: LocalSpaceVerifier): Pair<Boolean, Long> =
        verifier.checkSpace(requiredBytes)
}

/**
 * Configuração do destino de armazenamento LOCAL do TeleDrive.
 * Totalmente independente das pastas de origem do Backup.
 * Não altera nem apaga arquivos existentes ao mudar ou restaurar o padrão, nem invalida o histórico de backup.
 */
object LocalStorageConfig {
    private val prefs by lazy { App.instance.getSharedPreferences("local_storage_prefs", Context.MODE_PRIVATE) }

    val settings: MutableStateFlow<LocalStorageSettings> by lazy { MutableStateFlow(load()) }

    private fun load(): LocalStorageSettings {
        val useCustom = prefs.getBoolean("use_custom_dir", false)
        val uri = prefs.getString("tree_uri", null)?.takeIf { it.isNotBlank() }
        val rawLabel = prefs.getString("label", "Downloads/TeleDrive (Padrão)") ?: "Downloads/TeleDrive (Padrão)"
        val label = if (rawLabel == "Downloads/TeleDisco (Padrão)") "Downloads/TeleDrive (Padrão)" else rawLabel
        return if (useCustom && uri != null) {
            LocalStorageSettings(true, uri, label)
        } else {
            LocalStorageSettings(false, null, "Downloads/TeleDrive (Padrão)")
        }
    }

    fun setCustomDestination(ctx: Context, uri: Uri): DestinationStatus {
        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        runCatching { ctx.contentResolver.takePersistableUriPermission(uri, flags) }

        val label = friendlyTreeLabel(uri)
        val candidate = LocalStorageSettings(useCustomDir = true, treeUri = uri.toString(), label = label)
        val check = inspectStatus(ctx, candidate)
        if (check.accessible && check.permissionGranted) {
            settings.value = candidate
            prefs.edit()
                .putBoolean("use_custom_dir", true)
                .putString("tree_uri", uri.toString())
                .putString("label", label)
                .apply()
        }
        return check
    }

    fun restoreDefault() {
        val def = LocalStorageSettings(useCustomDir = false, treeUri = null, label = "Downloads/TeleDrive (Padrão)")
        settings.value = def
        prefs.edit()
            .putBoolean("use_custom_dir", false)
            .remove("tree_uri")
            .putString("label", def.label)
            .apply()
    }

    fun inspectStatus(ctx: Context, cfg: LocalStorageSettings = settings.value): DestinationStatus {
        if (!cfg.useCustomDir || cfg.treeUri.isNullOrBlank()) {
            val avail = defaultAvailableBytes(ctx)
            return DestinationStatus(
                accessible = true,
                permissionGranted = true,
                availableBytes = avail,
                label = "Downloads/TeleDrive (Padrão)",
                detail = "Pasta padrão do sistema",
            )
        }
        val uri = Uri.parse(cfg.treeUri)
        val hasPerm = ctx.contentResolver.persistedUriPermissions.any {
            it.uri == uri && it.isReadPermission && it.isWritePermission
        }
        if (!hasPerm) {
            return DestinationStatus(
                accessible = false,
                permissionGranted = false,
                availableBytes = -1L,
                label = cfg.label,
                detail = "Permissão de gravação revogada para este destino.",
            )
        }
        return try {
            val docId = DocumentsContract.getTreeDocumentId(uri)
            val docUri = DocumentsContract.buildDocumentUriUsingTree(uri, docId)
            val proj = arrayOf(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_MIME_TYPE,
                DocumentsContract.Document.COLUMN_FLAGS,
            )
            var existsDir = false
            var flags = 0
            ctx.contentResolver.query(docUri, proj, null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val mime = c.getString(1)
                    flags = c.getInt(2)
                    existsDir = mime == DocumentsContract.Document.MIME_TYPE_DIR
                }
            }
            if (!existsDir) {
                return DestinationStatus(false, true, -1L, cfg.label, "Pasta de destino não encontrada.")
            }
            val writable = (flags and DocumentsContract.Document.FLAG_DIR_SUPPORTS_CREATE) != 0
            if (!writable) {
                return DestinationStatus(false, true, -1L, cfg.label, "Pasta selecionada não permite criar arquivos.")
            }
            val avail = treeAvailableBytes(ctx, docUri)
            DestinationStatus(true, true, avail, cfg.label, "Pasta SAF acessível e autorizada")
        } catch (e: SecurityException) {
            DestinationStatus(false, false, -1L, cfg.label, "Acesso negado pelo sistema (${e.message ?: "SecurityException"}). ")
        } catch (e: Exception) {
            DestinationStatus(false, true, -1L, cfg.label, "Destino inacessível: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    fun checkSpace(ctx: Context, requiredBytes: Long, cfg: LocalStorageSettings = settings.value): Pair<Boolean, Long> {
        val status = inspectStatus(ctx, cfg)
        if (!status.accessible) return false to status.availableBytes
        val avail = status.availableBytes
        if (avail < 0L) return true to -1L // provedor SAF externo que não expõe espaço livre
        if (requiredBytes <= 0L) return true to avail
        return (avail >= requiredBytes) to avail
    }

    fun verifySpaceWith(requiredBytes: Long, verifier: LocalSpaceVerifier): Pair<Boolean, Long> =
        verifier.checkSpace(requiredBytes)

    fun friendlyTreeLabel(uri: Uri): String {
        val docId = runCatching { DocumentsContract.getTreeDocumentId(uri) }.getOrNull().orEmpty()
        return when {
            docId.startsWith("primary:", ignoreCase = true) -> {
                val rel = docId.substringAfter(':').trim('/')
                if (rel.isEmpty()) "Armazenamento interno (Raiz)" else rel
            }
            docId.contains(':') -> {
                val vol = docId.substringBefore(':')
                val rel = docId.substringAfter(':').trim('/')
                if (rel.isEmpty()) vol else "$vol/$rel"
            }
            docId.isNotBlank() -> docId
            else -> uri.lastPathSegment ?: "Pasta selecionada"
        }
    }

    /** Cria/resolve subpastas e cria arquivo na árvore SAF escolhida sem apagar existentes. */
    fun createOutputInCustomTree(ctx: Context, treeUri: Uri, relativeDir: String, displayName: String, mimeType: String): Uri {
        var curDocId = DocumentsContract.getTreeDocumentId(treeUri)
        val segments = relativeDir.trim('/').split('/').filter { it.isNotBlank() }
        for (seg in segments) {
            curDocId = ensureChildDir(ctx, treeUri, curDocId, seg)
        }
        val parentUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, curDocId)
        val finalName = resolveAvailableName(ctx, treeUri, curDocId, displayName)
        return DocumentsContract.createDocument(ctx.contentResolver, parentUri, mimeType, finalName)
            ?: throw java.io.IOException("Não foi possível criar \"$finalName\" na pasta de destino escolhida.")
    }

    private fun ensureChildDir(ctx: Context, treeUri: Uri, parentDocId: String, name: String): String {
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId)
        val proj = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
        )
        ctx.contentResolver.query(childrenUri, proj, null, null, null)?.use { c ->
            while (c.moveToNext()) {
                val dName = c.getString(1) ?: continue
                val mime = c.getString(2)
                if (mime == DocumentsContract.Document.MIME_TYPE_DIR && dName.equals(name, ignoreCase = true)) {
                    return c.getString(0)
                }
            }
        }
        val parentUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, parentDocId)
        val created = DocumentsContract.createDocument(
            ctx.contentResolver,
            parentUri,
            DocumentsContract.Document.MIME_TYPE_DIR,
            name,
        ) ?: throw java.io.IOException("Não foi possível criar subpasta \"$name\" no destino local.")
        return DocumentsContract.getDocumentId(created)
    }

    private fun resolveAvailableName(ctx: Context, treeUri: Uri, parentDocId: String, displayName: String): String {
        val existing = HashSet<String>()
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId)
        val proj = arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
        ctx.contentResolver.query(childrenUri, proj, null, null, null)?.use { c ->
            while (c.moveToNext()) {
                c.getString(0)?.lowercase()?.let { existing += it }
            }
        }
        if (displayName.lowercase() !in existing) return displayName
        val base = displayName.substringBeforeLast('.', displayName)
        val ext = if ('.' in displayName) "." + displayName.substringAfterLast('.') else ""
        var i = 1
        while (true) {
            val cand = "$base ($i)$ext"
            if (cand.lowercase() !in existing) return cand
            i++
        }
    }

    private fun defaultAvailableBytes(ctx: Context): Long = runCatching {
        val dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
            ?: ctx.getExternalFilesDir(null)
            ?: ctx.filesDir
        StatFs(dir.absolutePath).availableBytes
    }.getOrDefault(-1L)

    private fun treeAvailableBytes(ctx: Context, docUri: Uri): Long {
        val docId = runCatching { DocumentsContract.getDocumentId(docUri) }.getOrNull().orEmpty()
        if (docId.startsWith("primary:", ignoreCase = true)) {
            val rel = docId.substringAfter(':').trim('/')
            val candidate = File(Environment.getExternalStorageDirectory(), rel)
            val probe = if (candidate.exists()) candidate else Environment.getExternalStorageDirectory()
            runCatching { return StatFs(probe.absolutePath).availableBytes }
        }
        runCatching {
            ctx.contentResolver.openFileDescriptor(docUri, "r")?.use { pfd ->
                val st = Os.fstatvfs(pfd.fileDescriptor)
                return st.f_bavail * st.f_bsize
            }
        }
        return defaultAvailableBytes(ctx)
    }
}
