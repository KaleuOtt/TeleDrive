@file:OptIn(ExperimentalMaterial3Api::class)

package com.teledisco.explorer.ui

import android.content.Intent
import android.graphics.BitmapFactory
import android.media.ExifInterface
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.CalendarToday
import androidx.compose.material.icons.outlined.Camera
import androidx.compose.material.icons.outlined.CloudUpload
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.InsertDriveFile
import com.teledisco.explorer.viewer.FormatRegistry
import com.teledisco.explorer.viewer.ViewerCacheManager
import com.teledisco.explorer.viewer.ViewerHistoryStore
import androidx.compose.material.icons.outlined.LocationOn
import androidx.compose.material.icons.outlined.Movie
import androidx.compose.material.icons.outlined.Photo
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.teledisco.explorer.App
import com.teledisco.explorer.ThumbLoader
import com.teledisco.explorer.index.Node
import com.teledisco.explorer.index.isImage
import com.teledisco.explorer.index.isVideo
import com.teledisco.explorer.index.parentOf
import com.teledisco.explorer.tg.TdClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.math.roundToInt

data class FileDetailsInfo(
    val width: Int = 0,
    val height: Int = 0,
    val durationMs: Long = 0L,
    val originalDateMs: Long? = null,
    val originalDateSource: String? = null,
    val uploadDateMs: Long? = null,
    val cameraDevice: String? = null,
    val cameraSpecs: String? = null,
    val latitude: Double? = null,
    val longitude: Double? = null,
    val backupSourcePath: String? = null,
    val mimeType: String? = null,
    val captureFps: String? = null,
    val bitrateBps: Long = 0L,
)

private val LOCALE_BR = Locale("pt", "BR")

@Composable
fun FileDetailsOverlay(
    node: Node,
    channelId: Long?,
    onClose: () -> Unit,
) {
    BackHandler { onClose() }
    val ctx = LocalContext.current
    var info by remember(node.path) { mutableStateOf<FileDetailsInfo?>(null) }
    var loading by remember(node.path) { mutableStateOf(true) }
    var dragDown by remember { mutableFloatStateOf(0f) }

    LaunchedEffect(node.path) {
        loading = true
        info = loadDetailsInfo(node)
        loading = false
    }

    val details = info ?: FileDetailsInfo(
        originalDateMs = parseOriginalDateFromFileName(node.name),
        originalDateSource = if (parseOriginalDateFromFileName(node.name) != null) "nome do arquivo" else null,
        uploadDateMs = node.mtime.takeIf { it > 0L },
    )

    Surface(
        color = Color(0xFF121D27),
        contentColor = Color(0xFFEAEFF4),
        modifier = Modifier
            .fillMaxSize()
            .pointerInput(Unit) {
                detectVerticalDragGestures(
                    onDragEnd = {
                        if (dragDown > 140f) onClose()
                        dragDown = 0f
                    },
                    onDragCancel = { dragDown = 0f },
                    onVerticalDrag = { _, dy -> dragDown += dy },
                )
            },
    ) {
        Column(
            Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding(),
        ) {
            TopAppBar(
                title = { Text("Informações", color = Color(0xFFEAEFF4)) },
                navigationIcon = {
                    IconButton(onClick = onClose) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, "Voltar", tint = Color(0xFFEAEFF4))
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color(0xFF121D27)),
            )

            if (loading) {
                LinearProgressIndicator(
                    modifier = Modifier.fillMaxWidth().height(2.dp),
                    color = TdPalette.AccentBlue,
                    trackColor = Color(0xFF1A2936),
                )
            }

            Column(
                Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(20.dp),
            ) {
                Text(
                    "DETALHES",
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Medium),
                    color = Color(0xFF8FA1B2),
                )

                // 1. Pasta + caminho completo no TeleDrive
                val dir = parentOf(node.path)
                val folderTitle = if (dir == "/") "TeleDrive (Raiz)" else dir.substringAfterLast('/')
                val folderSub = buildString {
                    append(node.path)
                    if (channelId != null) append("\nCanal dedicado no Telegram")
                    if (!details.backupSourcePath.isNullOrBlank()) {
                        append("\nOrigem no aparelho: ").append(details.backupSourcePath)
                    }
                }
                DetailRow(
                    icon = Icons.Outlined.Folder,
                    title = folderTitle,
                    subtitle = folderSub,
                )

                // 2. Data original (se disponível)
                details.originalDateMs?.let { origMs ->
                    val (dayStr, timeStr) = formatDayAndTime(origMs)
                    val srcHint = details.originalDateSource?.let { " ($it)" }.orEmpty()
                    DetailRow(
                        icon = Icons.Outlined.CalendarToday,
                        title = dayStr,
                        subtitle = "$timeStr$srcHint",
                    )
                }

                // 3. Data de envio / upload no Telegram
                val uploadMs = details.uploadDateMs ?: node.mtime.takeIf { it > 0L }
                if (uploadMs != null) {
                    val (dayStr, timeStr) = formatDayAndTime(uploadMs)
                    val partsNote = if (node.parts.size > 1) " · ${node.parts.size} partes" else ""
                    DetailRow(
                        icon = Icons.Outlined.CloudUpload,
                        title = "Enviado em $dayStr",
                        subtitle = "$timeStr$partsNote",
                    )
                }

                // 4. Nome com extensão + MP / resolução / duração / tamanho
                val fileIcon = when {
                    node.isImage() -> Icons.Outlined.Photo
                    node.isVideo() -> Icons.Outlined.Movie
                    else -> Icons.Outlined.InsertDriveFile
                }
                val fileSpecs = buildFileSpecsLine(node, details)
                DetailRow(
                    icon = fileIcon,
                    title = node.name,
                    subtitle = fileSpecs,
                )

                if (!node.isDir) {
                    val fmt = remember(node.path) { FormatRegistry.identify(node) }
                    val cachedLocal = remember(node.path) { ViewerCacheManager.findCachedFileSync(ctx, node) }
                    val lastPos = remember(node.path) { ViewerHistoryStore.getPosition(node.path) }
                    val techLines = buildString {
                        append("Tipo: ").append(fmt.label).append('\n')
                        append("MIME: ").append(details.mimeType ?: fmt.mime).append('\n')
                        append("Visualizador: ").append(fmt.viewerName).append('\n')
                        append("Cache local: ").append(
                            if (cachedLocal != null) "Disponível offline (${fmtSize(cachedLocal.length())})" else "Sob demanda (Telegram)",
                        )
                        lastPos?.positionLabel?.takeIf { it.isNotBlank() }?.let { pos ->
                            append("\nÚltima posição salva: ").append(pos)
                        }
                        if (fmt.convertibleTo.isNotEmpty()) {
                            append("\nConversões locais: ").append(fmt.convertibleTo.joinToString(", ") { ".${it.uppercase()}" })
                        }
                    }
                    DetailRow(
                        icon = Icons.Outlined.Info,
                        title = "Informações técnicas",
                        subtitle = techLines,
                    )
                }

                // 5. Informações de câmera / aparelho / ISO / abertura / foco (EXIF ou vídeo)
                if (!details.cameraDevice.isNullOrBlank() || !details.cameraSpecs.isNullOrBlank()) {
                    DetailRow(
                        icon = Icons.Outlined.Camera,
                        title = details.cameraDevice ?: "Dados da câmera",
                        subtitle = details.cameraSpecs ?: "Sem parâmetros de exposição registrados",
                    )
                }

                // 6. Localização GPS (se disponível)
                if (details.latitude != null && details.longitude != null) {
                    val coordText = String.format(LOCALE_BR, "%.5f, %.5f", details.latitude, details.longitude)
                    DetailRow(
                        icon = Icons.Outlined.LocationOn,
                        title = "Ver local",
                        subtitle = "$coordText · toque para abrir no mapa",
                        onClick = {
                            val uri = Uri.parse(
                                "geo:${details.latitude},${details.longitude}?q=${details.latitude},${details.longitude}(${Uri.encode(node.name)})",
                            )
                            runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, uri)) }
                        },
                    )
                }

                Spacer(Modifier.height(16.dp))
            }
        }
    }
}

@Composable
private fun DetailRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    onClick: (() -> Unit)? = null,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(TdRadius.md))
            .let { if (onClick != null) it.clickable(onClick = onClick) else it }
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = Color(0xFF8FA1B2),
            modifier = Modifier.padding(top = 2.dp).size(22.dp),
        )
        Spacer(Modifier.width(18.dp))
        Column(Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium),
                color = Color(0xFFEAEFF4),
            )
            if (subtitle.isNotBlank()) {
                Spacer(Modifier.height(2.dp))
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodyMedium,
                    color = Color(0xFF8FA1B2),
                )
            }
        }
    }
}

private suspend fun loadDetailsInfo(node: Node): FileDetailsInfo {
    val backupMatch = runCatching {
        App.instance.backup.historyStore.allEntries().firstOrNull { it.targetPath == node.path }
    }.getOrNull()

    val firstPart = node.parts.firstOrNull()
    val tg = App.instance.tg
    val chatId = firstPart?.channelId?.let { TdClient.chatIdOfChannel(it) } ?: tg.mainChatId
    val msgMeta = if (firstPart != null && chatId != null) {
        tg.getMessageMeta(chatId, firstPart.msgId)
    } else null

    val uploadDateMs = msgMeta?.uploadDateMs?.takeIf { it > 0L } ?: node.mtime.takeIf { it > 0L }
    var localPath = msgMeta?.localCompletedPath

    // Para imagens de uma parte até 40 MB, baixa somente se estiver online para ler o EXIF completo.
    if (localPath == null && !tg.isTdlibOffline() && node.isImage() && node.parts.size == 1 && node.size in 1L..(40L * 1024 * 1024) && msgMeta != null && msgMeta.fileId != 0) {
        localPath = runCatching {
            val done = tg.download(msgMeta.fileId, priority = 20, timeoutMs = 20_000L)
            done.local.path?.takeIf { done.local.isDownloadingCompleted && it.isNotEmpty() }
        }.getOrNull()
    }

    if (node.isImage() && !localPath.isNullOrEmpty()) {
        val exif = withContext(Dispatchers.IO) { readImageExif(localPath, node.name) }
        return exif.copy(
            uploadDateMs = uploadDateMs,
            backupSourcePath = backupMatch?.sourceRelativePath,
            mimeType = msgMeta?.mimeType,
        )
    }

    if (node.isVideo()) {
        val probe = if (localPath != null || !tg.isTdlibOffline()) {
            runCatching { ThumbLoader.probeVideoMetadata(node, localPath) }.getOrNull()
        } else null
        val parsedDate = probe?.captureDateRaw?.let { parseVideoMetadataDate(it) }
            ?: parseOriginalDateFromFileName(node.name)
        val dateSource = when {
            probe?.captureDateRaw != null && parsedDate != null -> "metadados do vídeo"
            parsedDate != null -> "nome do arquivo"
            else -> null
        }
        val coords = parseIso6709Location(probe?.locationRaw)
        val w = probe?.width?.takeIf { it > 0 } ?: (msgMeta?.width ?: 0)
        val h = probe?.height?.takeIf { it > 0 } ?: (msgMeta?.height ?: 0)
        val dur = probe?.durationMs?.takeIf { it > 0L } ?: ((msgMeta?.durationSec ?: 0) * 1000L)
        val videoSpecs = buildList {
            probe?.captureFps?.toFloatOrNull()?.let { fps ->
                if (fps > 0f) add(String.format(LOCALE_BR, "%.0f fps", fps))
            }
            if ((probe?.bitrateBps ?: 0L) > 0L) {
                add(String.format(LOCALE_BR, "%.1f Mbps", probe!!.bitrateBps / 1_000_000.0))
            }
            probe?.mimeType?.substringAfter('/')?.uppercase()?.let { add(it) }
        }.joinToString(" · ").ifBlank { null }

        return FileDetailsInfo(
            width = w,
            height = h,
            durationMs = dur,
            originalDateMs = parsedDate,
            originalDateSource = dateSource,
            uploadDateMs = uploadDateMs,
            cameraDevice = if (videoSpecs != null) "Vídeo capturado" else null,
            cameraSpecs = videoSpecs,
            latitude = coords?.first,
            longitude = coords?.second,
            backupSourcePath = backupMatch?.sourceRelativePath,
            mimeType = probe?.mimeType ?: msgMeta?.mimeType,
            captureFps = probe?.captureFps,
            bitrateBps = probe?.bitrateBps ?: 0L,
        )
    }

    val nameDate = parseOriginalDateFromFileName(node.name)
    return FileDetailsInfo(
        width = msgMeta?.width ?: 0,
        height = msgMeta?.height ?: 0,
        durationMs = (msgMeta?.durationSec ?: 0) * 1000L,
        originalDateMs = nameDate,
        originalDateSource = if (nameDate != null) "nome do arquivo" else null,
        uploadDateMs = uploadDateMs,
        backupSourcePath = backupMatch?.sourceRelativePath,
        mimeType = msgMeta?.mimeType,
    )
}

private fun readImageExif(path: String, fileName: String): FileDetailsInfo {
    val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(path, opts)
    var w = opts.outWidth.coerceAtLeast(0)
    var h = opts.outHeight.coerceAtLeast(0)

    val exif = runCatching { ExifInterface(path) }.getOrNull()
    if (exif != null) {
        val orientation = exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
        val rotated = orientation == ExifInterface.ORIENTATION_ROTATE_90 ||
            orientation == ExifInterface.ORIENTATION_ROTATE_270 ||
            orientation == ExifInterface.ORIENTATION_TRANSPOSE ||
            orientation == ExifInterface.ORIENTATION_TRANSVERSE
        if (w == 0 || h == 0) {
            w = exif.getAttributeInt(ExifInterface.TAG_IMAGE_WIDTH, 0)
            h = exif.getAttributeInt(ExifInterface.TAG_IMAGE_LENGTH, 0)
        }
        if (rotated && w > 0 && h > 0) {
            val tmp = w
            w = h
            h = tmp
        }
    }

    val make = exif?.getAttribute(ExifInterface.TAG_MAKE)?.trim().orEmpty()
    val model = exif?.getAttribute(ExifInterface.TAG_MODEL)?.trim().orEmpty()
    val device = when {
        model.isNotEmpty() && make.isNotEmpty() && model.startsWith(make, ignoreCase = true) -> model
        model.isNotEmpty() && make.isNotEmpty() -> "$make $model"
        model.isNotEmpty() -> model
        make.isNotEmpty() -> make
        else -> null
    }

    val specs = buildList {
        exif?.getAttribute(ExifInterface.TAG_F_NUMBER)?.let(::parseExifDouble)?.let { f ->
            if (f > 0.0) add("f/${formatDecimalCompact(f)}")
        }
        exif?.getAttribute(ExifInterface.TAG_EXPOSURE_TIME)?.let(::parseExifDouble)?.let { exp ->
            if (exp > 0.0) {
                if (exp < 1.0) add("1/${(1.0 / exp).roundToInt().coerceAtLeast(1)}")
                else add("${formatDecimalCompact(exp)} s")
            }
        }
        exif?.getAttribute(ExifInterface.TAG_FOCAL_LENGTH)?.let(::parseExifDouble)?.let { fl ->
            if (fl > 0.0) add("${formatDecimalCompact(fl)} mm")
        }
        val iso = exif?.getAttribute("PhotographicSensitivity")
            ?: exif?.getAttribute(ExifInterface.TAG_ISO_SPEED_RATINGS)
        iso?.trim()?.takeIf { it.isNotEmpty() }?.let { add("ISO $it") }
    }.joinToString(" · ").ifBlank { null }

    val exifDateRaw = exif?.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL)
        ?: exif?.getAttribute(ExifInterface.TAG_DATETIME_DIGITIZED)
        ?: exif?.getAttribute(ExifInterface.TAG_DATETIME)
    val exifDateMs = exifDateRaw?.let { parseExifDate(it) }
    val finalOrigDate = exifDateMs ?: parseOriginalDateFromFileName(fileName)
    val dateSource = when {
        exifDateMs != null -> "captura EXIF"
        finalOrigDate != null -> "nome do arquivo"
        else -> null
    }

    val latLong = FloatArray(2)
    val hasGps = exif?.getLatLong(latLong) == true

    return FileDetailsInfo(
        width = w,
        height = h,
        originalDateMs = finalOrigDate,
        originalDateSource = dateSource,
        cameraDevice = device,
        cameraSpecs = specs,
        latitude = if (hasGps) latLong[0].toDouble() else null,
        longitude = if (hasGps) latLong[1].toDouble() else null,
    )
}

private fun buildFileSpecsLine(node: Node, d: FileDetailsInfo): String = buildList {
    if (node.isDir) {
        add("Pasta")
        return@buildList
    }
    if (d.width > 0 && d.height > 0) {
        val mp = (d.width.toDouble() * d.height.toDouble()) / 1_000_000.0
        if (mp >= 0.1) add(String.format(LOCALE_BR, "%.1f MP", mp))
        add("${d.width} × ${d.height}")
    }
    if (d.durationMs > 0L) {
        add(formatDuration(d.durationMs))
    }
    if (!d.mimeType.isNullOrBlank() && d.width == 0) {
        add(d.mimeType)
    } else if (d.width == 0) {
        val ext = node.name.substringAfterLast('.', "").uppercase()
        if (ext.isNotEmpty() && ext != node.name.uppercase()) add("Arquivo $ext")
    }
    add(fmtSize(node.size))
}.joinToString(" · ")

private fun formatDuration(ms: Long): String {
    val totalSec = (ms / 1000L).coerceAtLeast(0L)
    val h = totalSec / 3600L
    val m = (totalSec % 3600L) / 60L
    val s = totalSec % 60L
    return if (h > 0L) String.format(LOCALE_BR, "%d:%02d:%02d", h, m, s)
    else String.format(LOCALE_BR, "%d:%02d", m, s)
}

private fun formatDayAndTime(ms: Long): Pair<String, String> {
    val date = Date(ms)
    val day = SimpleDateFormat("d 'de' MMM 'de' yyyy", LOCALE_BR).format(date)
    val time = SimpleDateFormat("EEE, HH:mm", LOCALE_BR).format(date)
    return day to time
}

private fun parseExifDouble(raw: String): Double? {
    val s = raw.trim()
    if (s.isEmpty()) return null
    if ('/' in s) {
        val parts = s.split('/')
        if (parts.size == 2) {
            val num = parts[0].toDoubleOrNull() ?: return null
            val den = parts[1].toDoubleOrNull() ?: return null
            if (den == 0.0) return null
            return num / den
        }
    }
    return s.toDoubleOrNull()
}

private fun formatDecimalCompact(v: Double): String {
    val rounded2 = String.format(LOCALE_BR, "%.2f", v)
    return rounded2.trimEnd('0').trimEnd(',')
}

private fun parseExifDate(raw: String): Long? {
    val clean = raw.trim().take(19)
    return runCatching {
        SimpleDateFormat("yyyy:MM:dd HH:mm:ss", Locale.US).parse(clean)?.time
    }.getOrNull()
}

private fun parseVideoMetadataDate(raw: String): Long? {
    val s = raw.trim()
    val formats = listOf(
        "yyyyMMdd'T'HHmmss.SSS'Z'" to true,
        "yyyyMMdd'T'HHmmss'Z'" to true,
        "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'" to true,
        "yyyy-MM-dd'T'HH:mm:ss'Z'" to true,
        "yyyyMMdd'T'HHmmss" to false,
        "yyyy-MM-dd HH:mm:ss" to false,
    )
    for ((fmt, isUtc) in formats) {
        val parsed = runCatching {
            SimpleDateFormat(fmt, Locale.US).apply {
                if (isUtc) timeZone = TimeZone.getTimeZone("UTC")
            }.parse(s)?.time
        }.getOrNull()
        if (parsed != null) return parsed
    }
    return null
}

private fun parseIso6709Location(raw: String?): Pair<Double, Double>? {
    if (raw.isNullOrBlank()) return null
    val match = Regex("([+-]\\d+(?:\\.\\d+)?)([+-]\\d+(?:\\.\\d+)?)").find(raw) ?: return null
    val lat = match.groupValues[1].toDoubleOrNull() ?: return null
    val lon = match.groupValues[2].toDoubleOrNull() ?: return null
    return lat to lon
}

internal fun parseOriginalDateFromFileName(name: String): Long? {
    val m1 = Regex("(?:IMG|VID|PXL|Screenshot|MVIMG|WIN)_(\\d{8})[_-](\\d{6})").find(name)
        ?: Regex("(\\d{4})(\\d{2})(\\d{2})[_-](\\d{2})(\\d{2})(\\d{2})").find(name)
    if (m1 != null) {
        val stamp = if (m1.groupValues.size == 3) {
            "${m1.groupValues[1]}_${m1.groupValues[2]}"
        } else {
            "${m1.groupValues[1]}${m1.groupValues[2]}${m1.groupValues[3]}_${m1.groupValues[4]}${m1.groupValues[5]}${m1.groupValues[6]}"
        }
        return runCatching {
            SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).apply { isLenient = false }.parse(stamp)?.time
        }.getOrNull()
    }
    return null
}
