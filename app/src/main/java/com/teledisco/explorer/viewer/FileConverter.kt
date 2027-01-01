package com.teledisco.explorer.viewer

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import com.teledisco.explorer.ThumbLoader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream

data class ConversionOutput(
    val displayLocation: String,
    val createdFiles: List<File>,
    val outputUri: Uri?,
)

/**
 * Conversões locais reais sem alterar o arquivo original no Telegram:
 * - Imagens (PNG/JPG/WEBP/BMP) -> PNG, JPG, WEBP ou PDF
 * - PDF -> Imagens PNG por página (até 30 páginas)
 * - Texto / Código / DOCX / ODT / RTF / MD -> TXT ou PDF paginado; MD -> HTML
 * - JSON <-> CSV, CSV <-> TSV, XLSX -> CSV
 */
object FileConverter {

    suspend fun convert(
        ctx: Context,
        srcFile: File,
        srcName: String,
        targetExt: String,
    ): ConversionOutput = withContext(Dispatchers.IO) {
        val srcExt = FormatRegistry.extOf(srcName)
        val base = srcName.substringBeforeLast('.', srcName)
        val tgt = targetExt.lowercase()
        val stagingDir = File(ctx.cacheDir, "converted_${System.nanoTime()}").also { it.mkdirs() }

        val producedFiles = ArrayList<File>()
        when {
            // Imagem -> Imagem
            srcExt in setOf("png", "jpg", "jpeg", "webp", "bmp", "heic", "heif", "gif") &&
                tgt in setOf("png", "jpg", "webp") -> {
                val bmp = ThumbLoader.decodeOrientedBitmap(srcFile.absolutePath, maxDim = 4096)
                    ?: throw IllegalStateException("Não foi possível decodificar a imagem.")
                val out = File(stagingDir, "$base.$tgt")
                val fmt = when (tgt) {
                    "png" -> Bitmap.CompressFormat.PNG
                    "webp" -> if (Build.VERSION.SDK_INT >= 30) Bitmap.CompressFormat.WEBP_LOSSY else @Suppress("DEPRECATION") Bitmap.CompressFormat.WEBP
                    else -> Bitmap.CompressFormat.JPEG
                }
                FileOutputStream(out).use { bmp.compress(fmt, 92, it) }
                bmp.recycle()
                producedFiles += out
            }

            // Imagem -> PDF
            srcExt in setOf("png", "jpg", "jpeg", "webp", "bmp", "heic", "heif") && tgt == "pdf" -> {
                val bmp = ThumbLoader.decodeOrientedBitmap(srcFile.absolutePath, maxDim = 3000)
                    ?: throw IllegalStateException("Não foi possível decodificar a imagem.")
                val pdf = PdfDocument()
                val info = PdfDocument.PageInfo.Builder(bmp.width, bmp.height, 1).create()
                val page = pdf.startPage(info)
                page.canvas.drawBitmap(bmp, 0f, 0f, null)
                pdf.finishPage(page)
                bmp.recycle()
                val out = File(stagingDir, "$base.pdf")
                FileOutputStream(out).use { pdf.writeTo(it) }
                pdf.close()
                producedFiles += out
            }

            // PDF -> PNGs
            srcExt == "pdf" && tgt == "png" -> {
                ParcelFileDescriptor.open(srcFile, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                    PdfRenderer(pfd).use { renderer ->
                        val count = renderer.pageCount.coerceAtMost(30)
                        for (i in 0 until count) {
                            renderer.openPage(i).use { page ->
                                val w = (page.width * 2).coerceAtLeast(1)
                                val h = (page.height * 2).coerceAtLeast(1)
                                val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                                android.graphics.Canvas(bmp).drawColor(Color.WHITE)
                                page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                                val out = File(stagingDir, "${base}_pag${i + 1}.png")
                                FileOutputStream(out).use { bmp.compress(Bitmap.CompressFormat.PNG, 95, it) }
                                producedFiles += out
                            }
                        }
                    }
                }
            }

            // Documento/Markdown/Código -> TXT
            tgt == "txt" -> {
                val txt = when (srcExt) {
                    "docx", "odt", "rtf", "md", "markdown" ->
                        parseDocumentBlocks(srcFile, srcExt).joinToString("\n\n") { it.text }
                    "xlsx" ->
                        parseXlsxSheets(srcFile).joinToString("\n\n") { sh ->
                            "=== ${sh.name} ===\n" + sh.rows.joinToString("\n") { it.joinToString(" | ") }
                        }
                    else -> readTextCapped(srcFile, Charsets.UTF_8, 1_500_000)
                }
                val out = File(stagingDir, "$base.txt")
                out.writeText(txt, Charsets.UTF_8)
                producedFiles += out
            }

            // Markdown -> HTML
            srcExt in setOf("md", "markdown") && tgt == "html" -> {
                val blocks = parseDocumentBlocks(srcFile, srcExt)
                val html = buildString {
                    appendLine("<!DOCTYPE html><html><head><meta charset=\"utf-8\"><title>$base</title>")
                    appendLine("<style>body{font-family:sans-serif;max-width:820px;margin:24px auto;padding:0 16px;background:#121D27;color:#EAEFF4;} pre{background:#1A2936;padding:12px;border-radius:8px;overflow:auto;}</style>")
                    appendLine("</head><body>")
                    for (b in blocks) {
                        val esc = b.text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                        when (b.style) {
                            BlockStyle.H1 -> appendLine("<h1>$esc</h1>")
                            BlockStyle.H2 -> appendLine("<h2>$esc</h2>")
                            BlockStyle.BULLET -> appendLine("<p>• $esc</p>")
                            BlockStyle.CODE -> appendLine("<pre><code>$esc</code></pre>")
                            BlockStyle.BODY -> appendLine("<p>$esc</p>")
                        }
                    }
                    appendLine("</body></html>")
                }
                val out = File(stagingDir, "$base.html")
                out.writeText(html, Charsets.UTF_8)
                producedFiles += out
            }

            // Texto / Código / DOCX / ODT / MD -> PDF paginado
            tgt == "pdf" -> {
                val text = when (srcExt) {
                    "docx", "odt", "rtf", "md", "markdown" ->
                        parseDocumentBlocks(srcFile, srcExt).joinToString("\n\n") { it.text }
                    else -> readTextCapped(srcFile, Charsets.UTF_8, 400_000)
                }
                val out = File(stagingDir, "$base.pdf")
                writeTextPdf(text, out)
                producedFiles += out
            }

            // JSON -> CSV
            srcExt == "json" && tgt == "csv" -> {
                val csv = jsonArrayToCsv(readTextCapped(srcFile, Charsets.UTF_8, 2_000_000))
                val out = File(stagingDir, "$base.csv")
                out.writeText(csv, Charsets.UTF_8)
                producedFiles += out
            }

            // CSV/TSV <-> JSON/TSV/CSV
            srcExt in setOf("csv", "tsv") && tgt == "json" -> {
                val delim = if (srcExt == "tsv") '\t' else ','
                val sheet = parseDelimitedSheet("data", srcFile, delim)
                val headers = sheet.rows.firstOrNull().orEmpty()
                val arr = JSONArray()
                for (r in sheet.rows.drop(1)) {
                    val obj = JSONObject()
                    headers.forEachIndexed { idx, h -> obj.put(h.ifBlank { "col_$idx" }, r.getOrElse(idx) { "" }) }
                    arr.put(obj)
                }
                val out = File(stagingDir, "$base.json")
                out.writeText(arr.toString(2), Charsets.UTF_8)
                producedFiles += out
            }

            srcExt in setOf("csv", "tsv", "xlsx") && tgt in setOf("csv", "tsv") -> {
                val sep = if (tgt == "tsv") '\t' else ','
                val rows = when (srcExt) {
                    "xlsx" -> parseXlsxSheets(srcFile).firstOrNull()?.rows.orEmpty()
                    "tsv" -> parseDelimitedSheet("s", srcFile, '\t').rows
                    else -> parseDelimitedSheet("s", srcFile, ',').rows
                }
                val out = File(stagingDir, "$base.$tgt")
                out.writeText(rowsToDelimited(rows, sep), Charsets.UTF_8)
                producedFiles += out
            }

            else -> throw IllegalArgumentException("Conversão de .$srcExt para .$tgt não é suportada.")
        }

        // Exporta arquivos convertidos para Downloads/TeleDrive/Convertidos
        var lastUri: Uri? = null
        val savedNames = ArrayList<String>()
        for (f in producedFiles) {
            val uri = saveConvertedToDownloads(ctx, f)
            if (uri != null) lastUri = uri
            savedNames += f.name
        }
        val desc = if (savedNames.size == 1) "Downloads/TeleDrive/Convertidos/${savedNames[0]}"
        else "${savedNames.size} arquivo(s) em Downloads/TeleDrive/Convertidos"
        ConversionOutput(desc, producedFiles, lastUri)
    }

    private fun writeTextPdf(text: String, dst: File) {
        val pageW = 595
        val pageH = 842
        val margin = 40f
        val lineH = 15f
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.BLACK
            textSize = 10.5f
            typeface = Typeface.MONOSPACE
        }
        val wrapped = ArrayList<String>()
        val maxChars = 76
        for (raw in text.lines()) {
            if (raw.length <= maxChars) {
                wrapped += raw
            } else {
                var idx = 0
                while (idx < raw.length) {
                    wrapped += raw.substring(idx, (idx + maxChars).coerceAtMost(raw.length))
                    idx += maxChars
                }
            }
        }
        val linesPerPage = ((pageH - margin * 2) / lineH).toInt().coerceAtLeast(1)
        val doc = PdfDocument()
        var pageNum = 1
        var cursor = 0
        while (cursor < wrapped.size || pageNum == 1) {
            val info = PdfDocument.PageInfo.Builder(pageW, pageH, pageNum++).create()
            val page = doc.startPage(info)
            var y = margin + lineH
            val end = (cursor + linesPerPage).coerceAtMost(wrapped.size)
            for (i in cursor until end) {
                page.canvas.drawText(wrapped[i], margin, y, paint)
                y += lineH
            }
            doc.finishPage(page)
            cursor = end
            if (cursor >= wrapped.size) break
        }
        FileOutputStream(dst).use { doc.writeTo(it) }
        doc.close()
    }

    fun jsonArrayToCsv(raw: String): String {
        val trimmed = raw.trim()
        val arr = if (trimmed.startsWith("[")) JSONArray(trimmed)
        else JSONArray().put(JSONObject(trimmed))
        val keys = LinkedHashSet<String>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            for (k in o.keys()) keys += k
        }
        val headers = keys.toList()
        val rows = ArrayList<List<String>>()
        rows += headers
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            rows += headers.map { k -> o.opt(k)?.toString().orEmpty() }
        }
        return rowsToDelimited(rows, ',')
    }

    fun rowsToDelimited(rows: List<List<String>>, sep: Char): String = buildString {
        for (row in rows) {
            appendLine(
                row.joinToString(sep.toString()) { cell ->
                    if (sep in cell || '"' in cell || '\n' in cell) {
                        "\"" + cell.replace("\"", "\"\"") + "\""
                    } else cell
                },
            )
        }
    }

    private fun saveConvertedToDownloads(ctx: Context, file: File): Uri? = runCatching {
        if (Build.VERSION.SDK_INT >= 29) {
            val cv = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, file.name)
                put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/TeleDrive/Convertidos")
            }
            val uri = ctx.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv) ?: return@runCatching null
            ctx.contentResolver.openOutputStream(uri)?.use { os ->
                FileInputStream(file).use { it.copyTo(os, 64 * 1024) }
            }
            uri
        } else {
            val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "TeleDrive/Convertidos").also { it.mkdirs() }
            val dst = File(dir, file.name)
            file.copyTo(dst, overwrite = true)
            Uri.fromFile(dst)
        }
    }.getOrNull()
}
