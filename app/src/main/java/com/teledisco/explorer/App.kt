package com.teledisco.explorer

import android.app.Application
import com.teledisco.explorer.tg.TdClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.io.File

class App : Application() {
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val incoming = kotlinx.coroutines.flow.MutableStateFlow<List<android.net.Uri>>(emptyList())
    lateinit var tg: TdClient
        private set
    lateinit var downloads: DownloadManager
        private set
    lateinit var backup: BackupManager
        private set

    override fun onCreate() {
        super.onCreate()
        instance = this
        val mig = CatalogStorageMigrator.migrateIfNeeded(filesDir, getExternalFilesDir(null))
        tg = TdClient(this).apply {
            setUploadConcurrencyLimit(AppPrefsStore.state.value.maxConcurrentUploads)
        }
        downloads = DownloadManager(this, tg, appScope)
        backup = BackupManager(this, tg, downloads)
        backup.scheduleOrCancel()
        appScope.launch(Dispatchers.IO) { cleanupStaleCacheTemps() }
        if (mig.oldFolderDetected || mig.copiedFiles > 0 || mig.preservedConflicts > 0) {
            AppLogger.log(
                "Migração",
                "Catálogo TeleDrive: copiados=${mig.copiedFiles}, conflitosPreservados=${mig.preservedConflicts}, erros=${mig.errors.size}",
            )
        }
        AppLogger.log("App", "TeleDrive v${BuildConfig.VERSION_NAME} iniciado.")
    }

    private fun cleanupStaleCacheTemps() {
        val cutoff = System.currentTimeMillis() - 6L * 3600L * 1000L
        val prefixes = listOf("bk-", "up-", "idx-", "converted_")
        runCatching {
            cacheDir.listFiles()?.forEach { f ->
                if (f.lastModified() < cutoff &&
                    (prefixes.any { f.name.startsWith(it) } || f.name == "archive_preview")
                ) {
                    f.deleteRecursively()
                }
            }
        }
    }

    companion object {
        lateinit var instance: App
            private set
    }
}
