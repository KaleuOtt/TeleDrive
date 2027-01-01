package com.teledisco.explorer

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.provider.DocumentsContract
import com.teledisco.explorer.backup.FolderAccessState
import com.teledisco.explorer.backup.ScannedBackupFile
import com.teledisco.explorer.backup.SourceFolderReport
import com.teledisco.explorer.backup.SourceScanResult
import java.io.IOException

object BackupScanner {

    private val BAD = Regex("[<>:\"|?*\\\\/\\u0000-\\u001f]")

    private fun safeName(raw: String): String =
        raw.replace(BAD, "_").trim().ifEmpty { "arquivo" }

    fun isNetworkAllowed(ctx: Context, mode: BackupNetMode): Boolean {
        val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val net = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(net) ?: return false
        if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) return false
        return when (mode) {
            BackupNetMode.WIFI_ONLY ->
                caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
            BackupNetMode.MOBILE_ONLY ->
                caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) &&
                    !caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
            BackupNetMode.ANY -> true
        }
    }

    fun networkBlockMessage(ctx: Context, mode: BackupNetMode): String {
        val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val caps = cm.activeNetwork?.let { cm.getNetworkCapabilities(it) }
        if (caps == null || !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) {
            return "Sem conexão com a internet."
        }
        return when (mode) {
            BackupNetMode.WIFI_ONLY -> "Aguardando rede Wi-Fi (configurado: Só Wi-Fi)."
            BackupNetMode.MOBILE_ONLY -> "Aguardando dados móveis (configurado: Só dados móveis)."
            BackupNetMode.ANY -> "Rede indisponível."
        }
    }

    /**
     * Escaneia EXCLUSIVAMENTE as pastas selecionadas manualmente via SAF.
     * Não inclui automaticamente pastas não autorizadas e elimina sobreposições pelo docId canônico.
     */
    fun scanSelectedSafFolders(ctx: Context, cfg: BackupSettings): SourceScanResult {
        val reports = BackupStore.refreshFolderStatuses(ctx)
        val reportMap = reports.associateBy { it.uri }
        val folderErrors = reports.filter { it.state != FolderAccessState.ACCESSIBLE }

        // Ordena raízes mais curtas (pais antes de filhos) para priorizar caminhos mais estáveis em sobreposições.
        val orderedFolders = cfg.sourceFolders.sortedBy { it.treeDocId.length }
        val visitedCanonicalKeys = HashSet<String>()
        val files = ArrayList<ScannedBackupFile>()
        var skippedOverlaps = 0

        for (folder in orderedFolders) {
            val rep = reportMap[folder.uri]
            if (rep != null && rep.state != FolderAccessState.ACCESSIBLE) continue
            try {
                val treeUri = Uri.parse(folder.uri)
                val auth = treeUri.authority.orEmpty()
                val rootDocId = DocumentsContract.getTreeDocumentId(treeUri)
                val baseTarget = BackupStore.normalizeTelegramDir(folder.telegramDestDir)
                val count = scanTreeRecursive(
                    ctx = ctx,
                    sourceId = folder.id,
                    authority = auth,
                    treeUri = treeUri,
                    docId = rootDocId,
                    relDir = "",
                    baseTarget = baseTarget,
                    deleteLocalAfterBackup = folder.deleteLocalAfterBackup,
                    cfg = cfg,
                    visitedCanonicalKeys = visitedCanonicalKeys,
                    out = files,
                    depth = 0,
                )
                skippedOverlaps += count
            } catch (e: SecurityException) {
                // Caso a permissão seja revogada durante o scan
                val existingErr = folderErrors.any { it.uri == folder.uri }
                if (!existingErr) {
                    return SourceScanResult(
                        files = files.sortedBy { it.mtimeMs },
                        folderErrors = folderErrors + SourceFolderReport(
                            sourceId = folder.id,
                            uri = folder.uri,
                            label = folder.label,
                            telegramDestDir = folder.telegramDestDir,
                            state = FolderAccessState.PERMISSION_REVOKED,
                            detail = "Permissão revogada durante a leitura.",
                        ),
                        skippedOverlaps = skippedOverlaps,
                    )
                }
            } catch (_: Exception) {
            }
        }

        return SourceScanResult(
            files = files.sortedBy { it.mtimeMs },
            folderErrors = folderErrors,
            skippedOverlaps = skippedOverlaps,
        )
    }

    private fun scanTreeRecursive(
        ctx: Context,
        sourceId: String,
        authority: String,
        treeUri: Uri,
        docId: String,
        relDir: String,
        baseTarget: String,
        deleteLocalAfterBackup: Boolean,
        cfg: BackupSettings,
        visitedCanonicalKeys: MutableSet<String>,
        out: MutableList<ScannedBackupFile>,
        depth: Int,
    ): Int {
        if (depth > 16) return 0
        var overlaps = 0
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, docId)
        val proj = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_SIZE,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED,
        )
        ctx.contentResolver.query(childrenUri, proj, null, null, null)?.use { c ->
            val iId = c.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
            val iName = c.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
            val iMime = c.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_MIME_TYPE)
            val iSize = c.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_SIZE)
            val iMod = c.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_LAST_MODIFIED)
            while (c.moveToNext()) {
                val childDocId = c.getString(iId) ?: continue
                val rawName = c.getString(iName) ?: continue
                if (rawName.startsWith(".")) continue
                val name = safeName(rawName)
                val mime = c.getString(iMime)
                val childRel = if (relDir.isEmpty()) name else "$relDir/$name"

                if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                    // Evita reenviar arquivos locais baixados pelo próprio TeleDrive caso usuário selecione Download/
                    if (name.equals("TeleDrive", ignoreCase = true) && relDir.isEmpty()) continue
                    overlaps += scanTreeRecursive(
                        ctx = ctx,
                        sourceId = sourceId,
                        authority = authority,
                        treeUri = treeUri,
                        docId = childDocId,
                        relDir = childRel,
                        baseTarget = baseTarget,
                        deleteLocalAfterBackup = deleteLocalAfterBackup,
                        cfg = cfg,
                        visitedCanonicalKeys = visitedCanonicalKeys,
                        out = out,
                        depth = depth + 1,
                    )
                } else {
                    val ext = name.substringAfterLast('.', "").lowercase()
                    if (ext.isNotEmpty() && ext in cfg.excludedExtensions) continue
                    val canonicalKey = "$authority|$childDocId"
                    if (!visitedCanonicalKeys.add(canonicalKey)) {
                        overlaps++
                        continue
                    }
                    val size = c.getLong(iSize)
                    if (size <= 0L) continue
                    if (cfg.minFileSizeBytes > 0L && size < cfg.minFileSizeBytes) continue
                    if (cfg.maxFileSizeBytes > 0L && size > cfg.maxFileSizeBytes) continue
                    val mtime = c.getLong(iMod)
                    val targetPath = if (baseTarget == "/") "/$childRel" else "$baseTarget/$childRel"
                    val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, childDocId)
                    out += ScannedBackupFile(
                        sourceId = sourceId,
                        canonicalKey = canonicalKey,
                        relativePath = childRel,
                        targetPath = targetPath,
                        name = name,
                        size = size,
                        mtimeMs = mtime,
                        openStream = {
                            ctx.contentResolver.openInputStream(docUri)
                                ?: throw IOException("Não foi possível abrir \"$name\" na pasta de origem.")
                        },
                        deleteLocalAfterBackup = deleteLocalAfterBackup,
                        deleteLocalFile = {
                            runCatching { DocumentsContract.deleteDocument(ctx.contentResolver, docUri) }.getOrDefault(false)
                        },
                    )
                }
            }
        }
        return overlaps
    }
}
