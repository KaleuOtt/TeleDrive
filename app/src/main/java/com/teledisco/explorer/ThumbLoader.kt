package com.teledisco.explorer

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.pdf.PdfRenderer
import android.media.ExifInterface
import android.media.MediaDataSource
import android.media.MediaMetadataRetriever
import android.os.ParcelFileDescriptor
import android.util.LruCache
import com.teledisco.explorer.index.Node
import com.teledisco.explorer.index.ext
import com.teledisco.explorer.index.isImage
import com.teledisco.explorer.index.isVideo
import com.teledisco.explorer.tg.TdClient
import com.teledisco.explorer.viewer.ViewerCacheManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.drinkless.tdlib.TdApi
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/** Miniaturas vindas do Telegram ou extraídas sob demanda de vídeos, com cache em memória e em disco. */
object ThumbLoader {
    private const val MAX_DISK_THUMB_BYTES = 128L * 1024L * 1024L
    private val cacheMaxKb = ((Runtime.getRuntime().maxMemory() / 1024L) / 10L).toInt().coerceIn(12_288, 48_192)
    private val cache = object : LruCache<String, Bitmap>(cacheMaxKb) {
        override fun sizeOf(key: String, value: Bitmap): Int = (value.allocationByteCount / 1024).coerceAtLeast(1)
    }
    private val diskWritesSincePrune = AtomicInteger(0)
    private val sem = Semaphore(2)
    private val videoSem = Semaphore(1)
    private val failed = ConcurrentHashMap.newKeySet<String>()
    val generation = MutableStateFlow(0)

    private fun diskDir(): File = File(App.instance.cacheDir, "vthumbs").also { it.mkdirs() }

    private fun diskFile(path: String, msgId: Long): File {
        val digest = MessageDigest.getInstance("SHA-1").digest("$path:$msgId".toByteArray())
        val hex = digest.joinToString("") { "%02x".format(it) }
        return File(diskDir(), "$hex.jpg")
    }

    fun peek(path: String): Bitmap? = cache.get(path)

    fun put(path: String, bmp: Bitmap) {
        failed.remove(path)
        cache.put(path, bmp)
    }

    fun clear() {
        cache.evictAll()
        failed.clear()
        runCatching { diskDir().deleteRecursively() }
        generation.value++
    }

    fun clearFailed() {
        failed.clear()
        generation.value++
    }

    fun hasCachedDisk(node: Node): Boolean {
        val part = node.parts.firstOrNull() ?: return false
        val f = diskFile(node.path, part.msgId)
        return f.exists() && f.length() > 0L
    }

    suspend fun load(node: Node, force: Boolean = false): Bitmap? {
        cache.get(node.path)?.let { return it }
        if (force) failed.remove(node.path) else if (node.path in failed) return null
        val part = node.parts.firstOrNull() ?: return null

        val cachedDisk = diskFile(node.path, part.msgId)
        if (!force && cachedDisk.exists() && cachedDisk.length() > 0) {
            decode(cachedDisk.absolutePath)?.let { bmp ->
                cache.put(node.path, bmp)
                return bmp
            }
        }

        // Pré-visualização de página 1 para PDFs e ícone real de APKs já em cache
        val ext = node.ext()
        if ((ext == "pdf" || ext == "apk") && node.parts.size == 1) {
            val existingCached = ViewerCacheManager.findCachedFileSync(App.instance, node)
            if (existingCached != null) {
                val rendered = if (ext == "pdf") renderPdfThumb(existingCached) else renderApkThumb(existingCached)
                rendered?.let { bmp ->
                    saveThumb(cachedDisk, bmp, isPng = ext == "apk")
                    cache.put(node.path, bmp)
                    return bmp
                }
            }
        }

        val tg = App.instance.tg
        val chatId = part.channelId?.let { TdClient.chatIdOfChannel(it) } ?: tg.mainChatId ?: return null
        val isOffline = tg.isTdlibOffline()

        var miniBytes: ByteArray? = null
        val maxImgBytes = if (force) 15_000_000L else 6_000_000L
        var bmp: Bitmap? = sem.withPermit {
            cache.get(node.path)?.let { return@withPermit it }
            try {
                if (isOffline) {
                    val meta = tg.getMessageMeta(chatId, part.msgId)
                    val localCompleted = meta?.localCompletedPath
                    if (!localCompleted.isNullOrEmpty()) {
                        return@withPermit decode(localCompleted) ?: decodeVideoFrameFile(localCompleted)
                    }
                    return@withPermit null
                }
                val res = tg.thumbnailData(chatId, part.msgId)
                miniBytes = res.miniBytes
                var localPath = res.path
                var tempId: Int? = null
                if (localPath == null && ((node.isImage() && node.parts.size == 1 && node.size in 1..maxImgBytes) ||
                        (ext == "pdf" && node.parts.size == 1 && node.size in 1..3_000_000L) ||
                        (ext == "apk" && node.parts.size == 1 && node.size in 1..40_000_000L))) {
                    val f = tg.partFile(chatId, part.msgId)
                    if (f.local.isDownloadingCompleted && !f.local.path.isNullOrEmpty()) {
                        localPath = f.local.path
                    } else {
                        val done = tg.download(f.id, priority = 4, timeoutMs = 25_000L)
                        localPath = done.local.path?.takeIf { it.isNotEmpty() }
                        tempId = f.id
                    }
                }
                val decoded = localPath?.let { p ->
                    when (ext) {
                        "pdf" -> renderPdfThumb(File(p))
                        "apk" -> renderApkThumb(File(p))
                        else -> decode(p) ?: decodeVideoFrameFile(p)
                    }
                }
                tempId?.let { runCatching { tg.deleteFile(it) } }
                decoded
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
        }

        // Vídeo sem miniatura cadastrada no Telegram: extrai o primeiro frame via streaming de cabeçalho (somente online ou já em cache).
        if (bmp == null && node.isVideo() && !isOffline) {
            bmp = videoSem.withPermit {
                cache.get(node.path)?.let { return@withPermit it }
                try {
                    extractVideoFrameRemote(tg, chatId, part.msgId)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                }
            }
        }

        if (bmp == null && miniBytes != null) {
            bmp = BitmapFactory.decodeByteArray(miniBytes, 0, miniBytes!!.size)
        }

        if (bmp != null) {
            saveThumb(cachedDisk, bmp, isPng = ext == "apk")
            cache.put(node.path, bmp)
        } else if (!isOffline && !tg.isTdlibOffline()) {
            failed.add(node.path)
        }
        return bmp
    }

    private fun saveThumb(dst: File, bmp: Bitmap, isPng: Boolean = false) {
        runCatching {
            val fmt = if (isPng) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG
            val quality = if (isPng) 100 else 82
            FileOutputStream(dst).use { os -> bmp.compress(fmt, quality, os) }
            if (diskWritesSincePrune.incrementAndGet() >= 30) {
                diskWritesSincePrune.set(0)
                pruneDiskThumbsIfNeeded()
            }
        }
    }

    private fun pruneDiskThumbsIfNeeded() {
        runCatching {
            val files = diskDir().listFiles()?.filter { it.isFile } ?: return
            var total = files.sumOf { it.length() }
            if (total <= MAX_DISK_THUMB_BYTES) return
            for (f in files.sortedBy { it.lastModified() }) {
                val sz = f.length()
                if (f.delete()) total -= sz
                if (total <= (MAX_DISK_THUMB_BYTES * 3L) / 4L) break
            }
        }
    }

    private fun scaleThumb(bmp: Bitmap): Bitmap {
        val maxDim = 384
        val w = bmp.width
        val h = bmp.height
        if (w <= maxDim && h <= maxDim) return bmp
        val ratio = minOf(maxDim.toFloat() / w, maxDim.toFloat() / h)
        val nw = (w * ratio).toInt().coerceAtLeast(1)
        val nh = (h * ratio).toInt().coerceAtLeast(1)
        val scaled = Bitmap.createScaledBitmap(bmp, nw, nh, true)
        if (scaled !== bmp) bmp.recycle()
        return scaled
    }

    private fun decodeVideoFrameFile(path: String): Bitmap? = runCatching {
        val r = MediaMetadataRetriever()
        try {
            r.setDataSource(path)
            val raw = r.getFrameAtTime(1_000_000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                ?: r.getFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
            raw?.let { scaleThumb(it) }
        } finally {
            runCatching { r.release() }
        }
    }.getOrNull()

    private suspend fun extractVideoFrameRemote(tg: TdClient, chatId: Long, serverMsgId: Long): Bitmap? {
        val file = tg.partFile(chatId, serverMsgId)
        val total = if (file.size > 0) file.size else file.expectedSize
        if (total <= 0) return null
        if (file.local.isDownloadingCompleted && !file.local.path.isNullOrEmpty()) {
            return withContext(Dispatchers.IO) { decodeVideoFrameFile(file.local.path) }
        }
        val wasActive = file.local.isDownloadingActive
        val src = TdProbeDataSource(tg, file.id, total)
        return withContext(Dispatchers.IO) {
            val r = MediaMetadataRetriever()
            try {
                r.setDataSource(src)
                val raw = r.getFrameAtTime(1_000_000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                    ?: r.getFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                raw?.let { scaleThumb(it) }
            } catch (_: Throwable) {
                null
            } finally {
                runCatching { r.release() }
                runCatching { src.close() }
                if (!wasActive) runCatching { runBlocking { tg.cancelDownload(file.id) } }
            }
        }
    }

    private class TdProbeDataSource(
        private val tg: TdClient,
        private val fileId: Int,
        private val total: Long,
    ) : MediaDataSource() {
        private var raf: RandomAccessFile? = null
        private var rafPath: String? = null
        private var lastRestartPos = -1L
        private var lastRestartMs = 0L

        override fun getSize(): Long = total

        override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
            if (position >= total) return -1
            if (size == 0) return 0
            val want = minOf(size.toLong(), total - position).toInt()
            var waited = 0
            while (waited < 25_000) {
                val f: TdApi.File = runBlocking { tg.getFile(fileId) }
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
                    val fileHandle = raf!!
                    fileHandle.seek(position)
                    val avail = minOf(want.toLong(), end - position).toInt()
                    val n = fileHandle.read(buffer, offset, avail)
                    return if (n > 0) n else -1
                }
                val now = System.currentTimeMillis()
                val jumped = position < start || position > end + 2L * 1024 * 1024
                if ((lastRestartPos < 0 || jumped) && now - lastRestartMs > 900) {
                    runBlocking { tg.startDownloadAt(fileId, position, priority = 2) }
                    lastRestartPos = position
                    lastRestartMs = now
                }
                Thread.sleep(90)
                waited += 90
            }
            return -1
        }

        override fun close() {
            runCatching { raf?.close() }
            raf = null
            rafPath = null
        }
    }

    data class VideoProbeMeta(
        val width: Int,
        val height: Int,
        val durationMs: Long,
        val captureDateRaw: String?,
        val locationRaw: String?,
        val bitrateBps: Long,
        val captureFps: String?,
        val mimeType: String?,
    )

    /** Extrai resolução, duração, FPS e data original de vídeo local ou via streaming de cabeçalho. */
    suspend fun probeVideoMetadata(node: Node, localPath: String? = null): VideoProbeMeta? {
        if (!node.isVideo()) return null
        fun extract(r: MediaMetadataRetriever): VideoProbeMeta {
            val wRaw = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
            val hRaw = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
            val rot = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
            val (w, h) = if (rot == 90 || rot == 270) hRaw to wRaw else wRaw to hRaw
            val dur = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            val date = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DATE)
            val loc = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_LOCATION)
            val br = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_BITRATE)?.toLongOrNull() ?: 0L
            val fps = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_CAPTURE_FRAMERATE)
            val mime = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_MIMETYPE)
            return VideoProbeMeta(w, h, dur, date, loc, br, fps, mime)
        }

        if (!localPath.isNullOrEmpty()) {
            return withContext(Dispatchers.IO) {
                val r = MediaMetadataRetriever()
                try {
                    r.setDataSource(localPath)
                    extract(r)
                } catch (_: Throwable) {
                    null
                } finally {
                    runCatching { r.release() }
                }
            }
        }

        val part = node.parts.singleOrNull() ?: return null
        val tg = App.instance.tg
        val chatId = part.channelId?.let { TdClient.chatIdOfChannel(it) } ?: tg.mainChatId ?: return null
        val file = runCatching { tg.partFile(chatId, part.msgId) }.getOrNull() ?: return null
        if (file.local.isDownloadingCompleted && !file.local.path.isNullOrEmpty()) {
            return probeVideoMetadata(node, file.local.path)
        }
        val total = if (file.size > 0) file.size else file.expectedSize
        if (total <= 0L) return null
        val wasActive = file.local.isDownloadingActive
        return videoSem.withPermit {
            val src = TdProbeDataSource(tg, file.id, total)
            withContext(Dispatchers.IO) {
                val r = MediaMetadataRetriever()
                try {
                    r.setDataSource(src)
                    extract(r)
                } catch (_: Throwable) {
                    null
                } finally {
                    runCatching { r.release() }
                    runCatching { src.close() }
                    if (!wasActive) runCatching { runBlocking { tg.cancelDownload(file.id) } }
                }
            }
        }
    }

    fun renderApkThumb(file: File): Bitmap? = runCatching {
        val pm = App.instance.packageManager
        val info = pm.getPackageArchiveInfo(file.absolutePath, 0) ?: return@runCatching null
        val appInfo = info.applicationInfo ?: return@runCatching null
        appInfo.sourceDir = file.absolutePath
        appInfo.publicSourceDir = file.absolutePath
        val drawable = appInfo.loadIcon(pm) ?: return@runCatching null
        val size = 192
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        drawable.setBounds(0, 0, size, size)
        drawable.draw(canvas)
        bmp
    }.getOrNull()

    fun renderPdfThumb(file: File): Bitmap? = runCatching {
        ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
            PdfRenderer(pfd).use { renderer ->
                if (renderer.pageCount <= 0) null
                else renderer.openPage(0).use { page ->
                    val maxDim = 320
                    val ratio = minOf(maxDim.toFloat() / page.width.coerceAtLeast(1), maxDim.toFloat() / page.height.coerceAtLeast(1))
                    val w = (page.width * ratio).toInt().coerceAtLeast(1)
                    val h = (page.height * ratio).toInt().coerceAtLeast(1)
                    val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                    Canvas(bmp).drawColor(android.graphics.Color.WHITE)
                    page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    bmp
                }
            }
        }
    }.getOrNull()

    private fun decode(path: String): Bitmap? = decodeOrientedBitmap(path, maxDim = 512)

    /** Decodifica imagem local aplicando amostragem e corrigindo rotação/espelhamento EXIF. */
    fun decodeOrientedBitmap(path: String, maxDim: Int): Bitmap? {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, o)
        if (o.outWidth <= 0 || o.outHeight <= 0) return null
        var sample = 1
        while (o.outWidth / sample > maxDim || o.outHeight / sample > maxDim) sample *= 2
        val raw = BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = sample })
            ?: return null
        return applyExifOrientation(path, raw)
    }

    private fun applyExifOrientation(path: String, bmp: Bitmap): Bitmap {
        val orientation = runCatching {
            ExifInterface(path).getAttributeInt(
                ExifInterface.TAG_ORIENTATION,
                ExifInterface.ORIENTATION_NORMAL,
            )
        }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)

        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.setScale(-1f, 1f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.setRotate(180f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.setScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> {
                matrix.setRotate(90f)
                matrix.postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.setRotate(90f)
            ExifInterface.ORIENTATION_TRANSVERSE -> {
                matrix.setRotate(270f)
                matrix.postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.setRotate(270f)
            else -> return bmp
        }

        val transformed = runCatching {
            Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, matrix, true)
        }.getOrNull() ?: return bmp
        if (transformed !== bmp) bmp.recycle()
        return transformed
    }
}
