package com.teledisco.explorer

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.teledisco.explorer.backup.BackupExecutionState
import com.teledisco.explorer.backup.BackupProgress
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * Mantém o app ativo em segundo plano e exibe o status em tempo real de
 * downloads, envios manuais e backup automático na barra de notificações.
 */
class DownloadService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var job: Job? = null
    private var hadActiveWork = false
    private var lastBackupState: BackupExecutionState? = null
    private var lastBackupSummary: String = ""

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val nm = getSystemService(NotificationManager::class.java)
        ensureChannel(nm)

        ServiceCompat.startForeground(
            this,
            NOTIF_ID,
            buildActiveNotification(
                ctx = this,
                title = "TeleDrive",
                text = "Preparando transferências…",
                done = 0L,
                total = 0L,
                isUpload = true,
            ),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
        )

        if (job == null) {
            job = scope.launch {
                var lastNotifyMs = 0L
                var lastSig = ""
                combine(App.instance.downloads.items, App.instance.backup.progress) { list, bp ->
                    list to bp
                }.collect { (list, bp) ->
                    val active = list.filter { it.status == DlStatus.QUEUED || it.status == DlStatus.RUNNING }
                    val backupActive = isBackupActive(bp.state)
                    if (active.isEmpty() && !backupActive) {
                        if (hadActiveWork) {
                            postCompletionSummary(nm, list, lastBackupState, bp.state)
                        }
                        stopSelf()
                        return@collect
                    }
                    hadActiveWork = true
                    lastBackupState = bp.state
                    if (bp.uploaded > 0 || bp.errors > 0 || bp.found > 0) {
                        lastBackupSummary = "${bp.uploaded} enviado(s)" + if (bp.errors > 0) ", ${bp.errors} erro(s)" else ""
                    }
                    val sig = "${active.size}|${bp.state}|${bp.processedPending}|${bp.currentFile}"
                    val now = System.currentTimeMillis()
                    if (sig != lastSig || now - lastNotifyMs >= 450L) {
                        lastSig = sig
                        lastNotifyMs = now
                        val notif = buildProgressNotification(this@DownloadService, active, bp)
                        nm.notify(NOTIF_ID, notif)
                    }
                }
            }
        }
        return START_NOT_STICKY
    }

    private fun postCompletionSummary(
        nm: NotificationManager,
        items: List<DlItem>,
        prevBackup: BackupExecutionState?,
        curBackup: BackupExecutionState,
    ) {
        val finishedText = when {
            prevBackup != null && isBackupActive(prevBackup) -> when (curBackup) {
                BackupExecutionState.COMPLETED -> "Backup concluído ($lastBackupSummary)."
                BackupExecutionState.COMPLETED_WITH_ERRORS -> "Backup concluído com alertas ($lastBackupSummary)."
                BackupExecutionState.PAUSED -> "Backup pausado."
                BackupExecutionState.WAITING_NETWORK -> "Backup aguardando rede permitida."
                BackupExecutionState.ERROR -> "Backup interrompido por erro."
                else -> "Backup atualizado."
            }
            items.any { it.status == DlStatus.FAILED } -> "Transferências finalizadas com falhas."
            items.any { it.status == DlStatus.DONE } -> {
                val ups = items.count { it.kind == Kind.UP && it.status == DlStatus.DONE }
                val downs = items.count { it.kind == Kind.DOWN && it.status == DlStatus.DONE }
                when {
                    ups > 0 && downs > 0 -> "$ups envio(s) e $downs download(s) concluídos."
                    ups > 0 -> "$ups envio(s) concluído(s) no Telegram."
                    else -> "$downs download(s) concluído(s)."
                }
            }
            else -> return
        }
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE,
        )
        val n = NotificationCompat.Builder(this, CH)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle("TeleDrive")
            .setContentText(finishedText)
            .setContentIntent(open)
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .build()
        runCatching { nm.notify(NOTIF_DONE_ID, n) }
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        const val CH = "downloads"
        const val NOTIF_ID = 1
        private const val NOTIF_DONE_ID = 2

        fun isBackupActive(state: BackupExecutionState): Boolean =
            state == BackupExecutionState.RECONCILING ||
                state == BackupExecutionState.SCANNING ||
                state == BackupExecutionState.UPLOADING

        fun ensureChannel(nm: NotificationManager) {
            nm.createNotificationChannel(
                NotificationChannel(CH, "Envios, backups e downloads", NotificationManager.IMPORTANCE_LOW),
            )
        }

        fun buildBackupNotification(ctx: Context, bp: BackupProgress): Notification {
            val (title, text, done, total) = when (bp.state) {
                BackupExecutionState.RECONCILING -> Quad(
                    "Backup automático",
                    "Reconciliando envios anteriores no Telegram…",
                    0L,
                    0L,
                )
                BackupExecutionState.SCANNING -> Quad(
                    "Backup automático",
                    "Analisando pastas selecionadas…",
                    0L,
                    0L,
                )
                BackupExecutionState.UPLOADING -> {
                    val filePct = if (bp.currentBytesTotal > 0L) {
                        ((bp.currentBytesDone * 100L) / bp.currentBytesTotal).toInt().coerceIn(0, 100)
                    } else 0
                    val doneUnits = bp.processedPending.toLong() * 1000L +
                        (if (bp.currentBytesTotal > 0L) (bp.currentBytesDone * 1000L / bp.currentBytesTotal).coerceIn(0L, 1000L) else 0L)
                    val totalUnits = bp.totalPending.toLong().coerceAtLeast(1L) * 1000L
                    val countPart = if (bp.totalPending > 0) "${bp.processedPending}/${bp.totalPending}" else "Enviando"
                    val fileName = bp.currentFile ?: "preparando…"
                    Quad(
                        "Backup automático · $countPart ($filePct%)",
                        fileName,
                        doneUnits.coerceAtMost(totalUnits),
                        totalUnits,
                    )
                }
                else -> Quad("Backup automático", bp.state.label, 0L, 0L)
            }
            return buildActiveNotification(ctx, title, text, done, total, isUpload = true)
        }

        fun buildProgressNotification(
            ctx: Context,
            active: List<DlItem>,
            bp: BackupProgress,
        ): Notification {
            val manualActive = active.filter { it.backupKey == null }
            if (isBackupActive(bp.state) && manualActive.isEmpty()) {
                return buildBackupNotification(ctx, bp)
            }

            val list = if (manualActive.isNotEmpty()) manualActive else active
            val current = list.firstOrNull { it.status == DlStatus.RUNNING } ?: list.first()
            val ups = list.count { it.kind == Kind.UP }
            val downs = list.count { it.kind == Kind.DOWN }
            val total = list.sumOf { it.total }
            val done = list.sumOf { it.done }
            val pct = if (total > 0L) ((done * 100L) / total).toInt().coerceIn(0, 100) else 0

            val title = when {
                ups > 0 && downs > 0 -> "TeleDrive · $ups envio(s), $downs download(s) · $pct%"
                ups > 0 -> "Enviando $ups arquivo(s) para o Telegram · $pct%"
                else -> "Baixando $downs arquivo(s) do Telegram · $pct%"
            }
            val text = if (isBackupActive(bp.state)) {
                "${current.node.name} · Backup ativo (${bp.processedPending}/${bp.totalPending})"
            } else {
                current.node.name
            }
            return buildActiveNotification(
                ctx = ctx,
                title = title,
                text = text,
                done = done,
                total = total,
                isUpload = ups > 0 && downs == 0,
            )
        }

        private fun buildActiveNotification(
            ctx: Context,
            title: String,
            text: String,
            done: Long,
            total: Long,
            isUpload: Boolean,
        ): Notification {
            val open = PendingIntent.getActivity(
                ctx, 0, Intent(ctx, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE,
            )
            val icon = if (isUpload) android.R.drawable.stat_sys_upload else android.R.drawable.stat_sys_download
            val b = NotificationCompat.Builder(ctx, CH)
                .setSmallIcon(icon)
                .setContentTitle(title)
                .setContentText(text)
                .setContentIntent(open)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
            if (total > 0L) {
                b.setProgress(1000, (done * 1000L / total).toInt().coerceIn(0, 1000), false)
            } else {
                b.setProgress(0, 0, true)
            }
            return b.build()
        }

        private data class Quad(val title: String, val text: String, val done: Long, val total: Long)
    }
}
