@file:OptIn(UnstableApi::class)

package com.teledisco.explorer.tg

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSpec
import com.teledisco.explorer.App
import kotlinx.coroutines.runBlocking
import java.io.IOException
import java.io.InterruptedIOException
import java.io.RandomAccessFile

/**
 * Lê um arquivo do Telegram enquanto o TDLib o baixa (tdfile://<fileId>).
 * Se o player pular para um ponto ainda não baixado, o download recomeça dali.
 */
class TdDataSource : BaseDataSource(true) {
    private val tg = App.instance.tg
    private var uri: Uri? = null
    private var fileId = 0
    private var raf: RandomAccessFile? = null
    private var rafPath: String? = null
    private var position = 0L
    private var remaining = 0L
    private var lastRestart = 0L

    override fun open(dataSpec: DataSpec): Long {
        uri = dataSpec.uri
        fileId = dataSpec.uri.host?.toIntOrNull() ?: throw IOException("URI inválida")
        transferInitializing(dataSpec)
        val f = runBlocking { tg.getFile(fileId) }
        val total = if (f.size > 0) f.size else f.expectedSize
        position = dataSpec.position
        runBlocking { tg.startDownloadAt(fileId, position) }
        lastRestart = System.currentTimeMillis()
        remaining = if (dataSpec.length != C.LENGTH_UNSET.toLong()) dataSpec.length else total - position
        transferStarted(dataSpec)
        return remaining
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (remaining <= 0L) return C.RESULT_END_OF_INPUT
        val want = minOf(length.toLong(), remaining).toInt()
        var idle = 0
        while (true) {
            val f = runBlocking { tg.getFile(fileId) }
            val l = f.local
            val path = l.path
            val start = if (l.isDownloadingCompleted) 0L else l.downloadOffset
            val end = if (l.isDownloadingCompleted) f.size else l.downloadOffset + l.downloadedPrefixSize
            if (!path.isNullOrEmpty() && position >= start && position < end) {
                if (rafPath != path) {
                    raf?.close()
                    raf = RandomAccessFile(path, "r")
                    rafPath = path
                }
                val r = raf!!
                r.seek(position)
                val n = r.read(buffer, offset, minOf(want.toLong(), end - position).toInt())
                if (n <= 0) throw IOException("Falha ao ler o arquivo em cache")
                position += n
                remaining -= n
                bytesTransferred(n)
                return n
            }
            // ponto fora da janela baixada: recomeça o download dele (no máx. a cada 1,5 s)
            val now = System.currentTimeMillis()
            if ((position < start || position > end + 4L * 1024 * 1024) && now - lastRestart > 1500) {
                runBlocking { tg.startDownloadAt(fileId, position) }
                lastRestart = now
            }
            try {
                Thread.sleep(120)
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                throw InterruptedIOException()
            }
            idle += 120
            if (idle > 90_000) throw IOException("Tempo esgotado esperando o Telegram enviar o vídeo.")
        }
    }

    override fun getUri(): Uri? = uri

    override fun close() {
        try {
            raf?.close()
        } catch (_: IOException) {
        }
        raf = null
        rafPath = null
        if (uri != null) {
            uri = null
            transferEnded()
        }
    }
}
