package com.teledisco.explorer.viewer

import com.teledisco.explorer.index.Node
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.GZIPOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class UniversalViewerTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun identifiesKnownExtensionsAndMagicBytes() {
        val pdfNode = Node(path = "/Docs/manual.pdf", isDir = false, size = 1024L, mtime = 0L, parts = emptyList())
        assertEquals(ViewerKind.PDF, FormatRegistry.identify(pdfNode).kind)

        val xlsxNode = Node(path = "/Planilhas/gastos.xlsx", isDir = false, size = 2048L, mtime = 0L, parts = emptyList())
        assertEquals(ViewerKind.SPREADSHEET, FormatRegistry.identify(xlsxNode).kind)

        val glbNode = Node(path = "/3D/peca.glb", isDir = false, size = 512L, mtime = 0L, parts = emptyList())
        assertEquals(ViewerKind.MODEL_3D, FormatRegistry.identify(glbNode).kind)

        val ktNode = Node(path = "/Src/Main.kt", isDir = false, size = 300L, mtime = 0L, parts = emptyList())
        assertEquals(ViewerKind.CODE_TEXT, FormatRegistry.identify(ktNode).kind)

        val zipNode = Node(path = "/Arq/backup.7z", isDir = false, size = 900L, mtime = 0L, parts = emptyList())
        assertEquals(ViewerKind.ARCHIVE, FormatRegistry.identify(zipNode).kind)

        val disguisedPdf = tmp.newFile("sem_extensao.blob")
        disguisedPdf.writeBytes(byteArrayOf(0x25, 0x50, 0x44, 0x46, 0x2D, 0x31, 0x2E, 0x37))
        val detected = FormatRegistry.identifyByName("sem_extensao.blob", disguisedPdf)
        assertEquals(ViewerKind.PDF, detected.kind)
        assertEquals("application/pdf", detected.mime)

        val disguisedPng = tmp.newFile("disfarce.bin")
        disguisedPng.writeBytes(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A))
        val detectedPng = FormatRegistry.identifyByName("disfarce.bin", disguisedPng)
        assertEquals(ViewerKind.IMAGE, detectedPng.kind)
        assertEquals("image/png", detectedPng.mime)
    }

    @Test
    fun parsesCsvQuotedCellsAndGeneratesDelimitedAndCsvFromJson() {
        val row = parseCsvLine("10,\"Silva, João\",\"Disse \"\"oi\"\"\",Ok", ',')
        assertEquals(listOf("10", "Silva, João", "Disse \"oi\"", "Ok"), row)

        val csv = FileConverter.jsonArrayToCsv("""[{"nome":"Ana","idade":30},{"nome":"Bruno","nota":"A,B"}]""")
        val lines = csv.trim().lines().map { parseCsvLine(it, ',') }
        assertEquals(3, lines.size)
        val headers = lines[0]
        assertEquals(setOf("nome", "idade", "nota"), headers.toSet())
        val row1 = headers.zip(lines[1]).toMap()
        val row2 = headers.zip(lines[2]).toMap()
        assertEquals("Ana", row1["nome"])
        assertEquals("30", row1["idade"])
        assertEquals("Bruno", row2["nome"])
        assertEquals("A,B", row2["nota"])

        val tsv = FileConverter.rowsToDelimited(listOf(listOf("col1", "col2"), listOf("a\tb", "c")), '\t')
        assertTrue(tsv.contains("\"a\tb\"\tc"))
    }

    @Test
    fun parsesMarkdownAndRtfDocumentsSafely() {
        val mdFile = tmp.newFile("README.md")
        mdFile.writeText("# Título\n\nParágrafo inicial com texto.\n\n- Item 1\n- Item 2\n")
        val mdBlocks = parseDocumentBlocks(mdFile, "md")
        assertTrue(mdBlocks.any { it.style == BlockStyle.H1 && it.text == "Título" })
        assertTrue(mdBlocks.any { it.text.contains("Parágrafo inicial") })
        assertTrue(mdBlocks.any { it.style == BlockStyle.BULLET && it.text == "Item 1" })

        val rtfFile = tmp.newFile("nota.rtf")
        rtfFile.writeText("""{\rtf1\ansi {\fonttbl\f0 Arial;} Ola TeleDisco\par Segunda linha }""")
        val rtfBlocks = parseDocumentBlocks(rtfFile, "rtf")
        assertTrue(rtfBlocks.any { it.text.contains("Ola TeleDisco") })
        assertTrue(rtfBlocks.any { it.text.contains("Segunda linha") })
    }

    @Test
    fun listsZipEntriesAndFiltersPathTraversal() {
        val zipFile = tmp.newFile("pacote.zip")
        ZipOutputStream(zipFile.outputStream()).use { zos ->
            zos.putNextEntry(ZipEntry("docs/ola.txt"))
            zos.write("Conteudo seguro".toByteArray())
            zos.closeEntry()

            zos.putNextEntry(ZipEntry("../../etc/passwd"))
            zos.write("malicioso".toByteArray())
            zos.closeEntry()
        }

        val entries = listArchiveEntries(zipFile, "zip")
        assertEquals(1, entries.size)
        assertEquals("docs/ola.txt", entries.first().fullPath)
        assertFalse(entries.any { it.fullPath.contains("..") })

        val gzFile = tmp.newFile("log.txt.gz")
        ByteArrayOutputStream().use { bos ->
            GZIPOutputStream(bos).use { it.write("linha gz\n".toByteArray()) }
            gzFile.writeBytes(bos.toByteArray())
        }
        val gzEntries = listArchiveEntries(gzFile, "gz")
        assertEquals(1, gzEntries.size)
        assertEquals("log.txt", gzEntries.first().fullPath)
    }

    @Test
    fun loadsObjAndBinaryStlMeshesWithNormalizedBounds() {
        val objFile = tmp.newFile("cubo.obj")
        objFile.writeText(
            """
            v 0 0 0
            v 2 0 0
            v 2 2 0
            v 0 2 0
            f 1 2 3 4
            """.trimIndent(),
        )
        val objMesh = loadMesh3D(objFile, "obj")
        assertEquals(2, objMesh.triangleCount)
        assertEquals(6, objMesh.vertexCount)
        assertNotNull(objMesh.positions)

        val stlFile = tmp.newFile("tri.stl")
        val buf = ByteBuffer.allocate(80 + 4 + 50).order(ByteOrder.LITTLE_ENDIAN)
        buf.position(80)
        buf.putInt(1)
        // Normal (3 floats)
        buf.putFloat(0f); buf.putFloat(0f); buf.putFloat(1f)
        // V1, V2, V3 (9 floats)
        buf.putFloat(-10f); buf.putFloat(0f); buf.putFloat(0f)
        buf.putFloat(10f); buf.putFloat(0f); buf.putFloat(0f)
        buf.putFloat(0f); buf.putFloat(10f); buf.putFloat(0f)
        buf.putShort(0)
        stlFile.writeBytes(buf.array())

        val stlMesh = loadMesh3D(stlFile, "stl")
        assertEquals(1, stlMesh.triangleCount)
        assertEquals(9, stlMesh.positions.size)
        // Normalized mesh must fit within [-1.1, 1.1]
        assertTrue(stlMesh.positions.all { kotlin.math.abs(it) <= 1.1f })
    }

    @Test
    fun readTextCappedBoundsLargeFileAndAvoidsFullRead() {
        val large = tmp.newFile("grande.txt")
        val line = "0123456789ABCDEF\n"
        large.bufferedWriter(Charsets.UTF_8).use { w ->
            repeat(500) { w.write(line) }
        }
        val capped = readTextCapped(large, Charsets.UTF_8, maxChars = 128)
        assertEquals(128, capped.length)
        assertTrue(capped.startsWith("0123456789ABCDEF"))
    }
}
