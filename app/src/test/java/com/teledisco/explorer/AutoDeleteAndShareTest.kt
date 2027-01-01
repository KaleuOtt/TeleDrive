package com.teledisco.explorer

import com.teledisco.explorer.backup.BackupEngine
import com.teledisco.explorer.backup.BackupExecutionState
import com.teledisco.explorer.backup.BackupGateway
import com.teledisco.explorer.backup.BackupHistoryStore
import com.teledisco.explorer.backup.ChannelMessageRecord
import com.teledisco.explorer.backup.DiagnosticOutcome
import com.teledisco.explorer.backup.ScannedBackupFile
import com.teledisco.explorer.backup.SourceScanResult
import com.teledisco.explorer.backup.UploadedPartInfo
import com.teledisco.explorer.index.IndexEditor
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.ZipFile

class AutoDeleteAndShareTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private class SimpleGateway(var shouldFail: Boolean = false) : BackupGateway {
        private var idx = IndexEditor.newIndex()
        private var nextId = 100L
        override suspend fun ensureMainChannel(): Long = -1001L
        override suspend fun ensureTargetChannel(targetPath: String): Pair<Long, Long?> = -1001L to null
        override suspend fun fetchLatestIndexJson(): String = idx
        override suspend fun publishIndex(json: String, rev: Long) { idx = json }
        override suspend fun fetchRecentChannelMessages(chatId: Long, limit: Int): List<ChannelMessageRecord> = emptyList()
        override suspend fun sendPart(
            chatId: Long,
            targetPath: String,
            partIndex: Int,
            totalParts: Int,
            partFileName: String,
            sha256: String,
            openPartStream: () -> InputStream,
            partSize: Long,
            sourceFile: ScannedBackupFile?,
            onProgress: (Long) -> Unit,
        ): UploadedPartInfo {
            if (shouldFail) throw IOException("Falha simulada no envio")
            val bytes = openPartStream().use { it.readBytes() }
            return UploadedPartInfo(nextId++, bytes.size.toLong(), "r_$nextId")
        }
        override fun isNetworkAllowed(): Boolean = true
        override fun networkBlockedReason(): String = ""
    }

    @Test
    fun autoDeleteAfterBackupDisabledPreservesLocalFiles() = runBlocking {
        val store = BackupHistoryStore(tmp.newFolder("st_keep"))
        val gw = SimpleGateway()
        val deletedCount = AtomicInteger(0)
        val file = ScannedBackupFile(
            sourceId = "s1",
            canonicalKey = "k1",
            relativePath = "foto.jpg",
            targetPath = "/Fotos/foto.jpg",
            name = "foto.jpg",
            size = 4,
            mtimeMs = 1000L,
            openStream = { ByteArrayInputStream("DATA".toByteArray()) },
            deleteLocalAfterBackup = false,
            deleteLocalFile = { deletedCount.incrementAndGet(); true },
        )
        val engine = BackupEngine(store, gw, { SourceScanResult(listOf(file), emptyList(), 0) }, retryDelaysMs = emptyList())
        val run = engine.runBackup()
        assertEquals(BackupExecutionState.COMPLETED, run.finalState)
        assertEquals(0, deletedCount.get())
    }

    @Test
    fun autoDeleteAfterBackupEnabledDeletesOnlyOnConfirmedUploadAndMatchingSha256() = runBlocking {
        val store = BackupHistoryStore(tmp.newFolder("st_del"))
        val gw = SimpleGateway()
        val deletedCount = AtomicInteger(0)
        val bytes = "CONTEUDO_SEGURO".toByteArray()
        val file = ScannedBackupFile(
            sourceId = "s1",
            canonicalKey = "k1",
            relativePath = "doc.pdf",
            targetPath = "/Docs/doc.pdf",
            name = "doc.pdf",
            size = bytes.size.toLong(),
            mtimeMs = 1000L,
            openStream = { ByteArrayInputStream(bytes) },
            deleteLocalAfterBackup = true,
            deleteLocalFile = { deletedCount.incrementAndGet(); true },
        )
        val engine = BackupEngine(store, gw, { SourceScanResult(listOf(file), emptyList(), 0) }, retryDelaysMs = emptyList())
        val run = engine.runBackup()
        assertEquals(BackupExecutionState.COMPLETED, run.finalState)
        assertEquals(1, deletedCount.get())
        assertTrue(run.diagnostics.any { it.outcome == DiagnosticOutcome.DELETED_LOCAL_AFTER_BACKUP })
    }

    @Test
    fun autoDeleteNeverDeletesWhenUploadFails() = runBlocking {
        val store = BackupHistoryStore(tmp.newFolder("st_fail"))
        val gw = SimpleGateway(shouldFail = true)
        val deletedCount = AtomicInteger(0)
        val file = ScannedBackupFile(
            sourceId = "s1",
            canonicalKey = "k1",
            relativePath = "fail.bin",
            targetPath = "/Docs/fail.bin",
            name = "fail.bin",
            size = 4,
            mtimeMs = 1000L,
            openStream = { ByteArrayInputStream("FAIL".toByteArray()) },
            deleteLocalAfterBackup = true,
            deleteLocalFile = { deletedCount.incrementAndGet(); true },
        )
        val engine = BackupEngine(store, gw, { SourceScanResult(listOf(file), emptyList(), 0) }, retryDelaysMs = emptyList())
        val run = engine.runBackup()
        assertEquals(BackupExecutionState.COMPLETED_WITH_ERRORS, run.finalState)
        assertEquals(0, deletedCount.get())
    }

    @Test
    fun sharePackagerBuildsStreamingZipPreservingHierarchyAndHandlesMissingFiles() {
        val srcDir = tmp.newFolder("zip_src")
        val f1 = File(srcDir, "a.txt").apply { writeText("ola") }
        val f2 = File(srcDir, "sub_b.txt").apply { writeText("mundo") }
        val missing = File(srcDir, "nao_existe.txt")

        val outZip = File(tmp.newFolder("zip_out"), "Pasta.zip")
        val res = SharePackager.buildZipFromFiles(
            entries = listOf(
                SharePackager.ZipSourceEntry("a.txt", f1),
                SharePackager.ZipSourceEntry("sub/b.txt", f2),
                SharePackager.ZipSourceEntry("sub/nao_existe.txt", missing),
            ),
            outputZip = outZip,
        )

        assertTrue(res.zipFile.exists())
        assertEquals(2, res.includedCount)
        assertEquals(1, res.skippedErrors.size)
        ZipFile(res.zipFile).use { zip ->
            val names = zip.entries().asSequence().map { it.name }.toSet()
            assertTrue("a.txt" in names)
            assertTrue("sub/b.txt" in names)
            assertFalse("sub/nao_existe.txt" in names)
        }
    }
}
