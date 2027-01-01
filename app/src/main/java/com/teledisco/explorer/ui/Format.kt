package com.teledisco.explorer.ui

import com.teledisco.explorer.DlStatus
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val BR = Locale("pt", "BR")
const val TOTAL_STORAGE_BYTES: Long = 1024L * 1024L * 1024L * 1024L * 1024L

fun fmtStoragePercent(usedBytes: Long): String {
    if (usedBytes <= 0L) return "0%"
    val pct = (usedBytes.toDouble() / TOTAL_STORAGE_BYTES.toDouble()) * 100.0
    return when {
        pct < 0.01 -> "< 0,01%"
        pct < 1.0 -> String.format(BR, "%.2f%%", pct)
        else -> String.format(BR, "%.1f%%", pct)
    }
}

fun fmtSize(bytes: Long): String {
    if (bytes < 1024) return "$bytes B"
    val units = arrayOf("KB", "MB", "GB", "TB", "PB")
    var v = bytes / 1024.0
    var i = 0
    while (v >= 1024 && i < units.lastIndex) { v /= 1024; i++ }
    return String.format(BR, "%.1f %s", v, units[i])
}

fun fmtSpeed(bytesPerSec: Long): String {
    if (bytesPerSec <= 0L) return ""
    return "${fmtSize(bytesPerSec)}/s"
}

fun fmtDate(ms: Long): String =
    if (ms <= 0) "" else SimpleDateFormat("dd/MM/yyyy", BR).format(Date(ms))

fun fmtDurationSec(sec: Long): String {
    if (sec <= 0L) return ""
    val h = sec / 3600L
    val m = (sec % 3600L) / 60L
    val s = sec % 60L
    return when {
        h > 0L -> "${h}h ${m}m"
        m > 0L -> "${m}m ${s}s"
        else -> "${s}s"
    }
}

fun statusLabel(s: DlStatus): String = when (s) {
    DlStatus.QUEUED -> "Na fila"
    DlStatus.RUNNING -> "Em andamento"
    DlStatus.PAUSED -> "Pausado"
    DlStatus.DONE -> "Concluído"
    DlStatus.FAILED -> "Falhou"
    DlStatus.CANCELED -> "Cancelado"
}
