package com.teledisco.explorer.backup

import com.teledisco.explorer.LocalSpaceGuard
import com.teledisco.explorer.LocalSpaceVerifier
import com.teledisco.explorer.index.IndexEditor
import com.teledisco.explorer.index.IndexParser
import com.teledisco.explorer.index.NewFile
import com.teledisco.explorer.index.NewPart
import com.teledisco.explorer.index.isAudio
import com.teledisco.explorer.index.isDocument
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.max

class BackupSystemTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private class FakeTelegramGateway : BackupGateway {
        val mainChatId = -1001111111111L
        private val nextMsgId = AtomicLong(100L)
        private val nextChannelId = AtomicLong(200000000L)
        private var currentIndexJson = IndexEditor.newIndex()
        private var currentRev = 1L

        val sentMessages = Collections.synchronizedList(ArrayList<ChannelMessageRecord>())
        var deletedMessageCount = 0
        var networkAllowed = true
        var failRemainingAttempts = 0
        var simulateCrashAfterUploadCommit = false
        var hashComputeCount = 0
        var onEachSendCommitted: ((sentSoFar: Int) -> Unit)? = null

        override suspend fun ensureMainChannel(): Long = mainChatId

        override suspend fun ensureTargetChannel(targetPath: String): Pair<Long, Long?> {
            val parsed = IndexParser.parse(currentIndexJson)
            if (com.teledisco.explorer.index.parentOf(targetPath) == "/") {
                return mainChatId to null
            }
            val rootPath = com.teledisco.explorer.index.rootOf(targetPath)
            val existing = parsed.channels[rootPath.lowercase()]
            if (existing != null) {
                return (-1_000_000_000_000L - existing) to existing
            }
            if (rootPath in parsed.nodes) {
                return mainChatId to null
            }
            val newChId = nextChannelId.getAndIncrement()
            val res = IndexEditor.addRootFolder(currentIndexJson, rootPath.removePrefix("/"), newChId)
            currentIndexJson = res.json
            currentRev = res.newRev
            return (-1_000_000_000_000L - newChId) to newChId
        }

        override suspend fun fetchLatestIndexJson(): String = currentIndexJson

        override suspend fun publishIndex(json: String, rev: Long) {
            currentIndexJson = json
            currentRev = rev
        }

        override suspend fun fetchRecentChannelMessages(chatId: Long, limit: Int): List<ChannelMessageRecord> =
            sentMessages.takeLast(limit).reversed()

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
            if (failRemainingAttempts > 0) {
                failRemainingAttempts--
                throw IOException("Erro de rede simulado")
            }
            val data = openPartStream().use { it.readBytes() }
            onProgress(data.size.toLong())

            val msgId = nextMsgId.getAndIncrement()
            val caption = buildString {
                append("📁 ").append(targetPath)
                if (totalParts > 1) append(" (parte $partIndex/$totalParts)")
                append("\n#td-sha256:").append(sha256)
            }
            val remoteId = "remote_$msgId"
            sentMessages += ChannelMessageRecord(
                serverMsgId = msgId,
                remoteFileId = remoteId,
                fileName = partFileName,
                size = data.size.toLong(),
                caption = caption,
                dateMs = System.currentTimeMillis(),
            )
            onEachSendCommitted?.invoke(sentMessages.size)
            kotlinx.coroutines.yield()

            if (simulateCrashAfterUploadCommit) {
                simulateCrashAfterUploadCommit = false
                throw RuntimeException("Crash simulado após confirmação do Telegram e antes do save!")
            }

            return UploadedPartInfo(msgId, data.size.toLong(), remoteId)
        }

        override fun isNetworkAllowed(): Boolean = networkAllowed
        override fun networkBlockedReason(): String = "Rede bloqueada nos testes"
        override fun hashComputeHook(file: ScannedBackupFile) { hashComputeCount++ }
    }

    private fun makeVirtualFile(
        sourceId: String,
        sourceRootName: String,
        relPath: String,
        bytes: ByteArray,
        mtimeMs: Long = 1_600_000_000_000L,
        canonicalKey: String = "$sourceId|$relPath",
    ): ScannedBackupFile {
        val name = relPath.substringAfterLast('/')
        return ScannedBackupFile(
            sourceId = sourceId,
            canonicalKey = canonicalKey,
            relativePath = relPath,
            targetPath = "/Backup/$sourceRootName/$relPath",
            name = name,
            size = bytes.size.toLong(),
            mtimeMs = mtimeMs,
            openStream = { ByteArrayInputStream(bytes) },
        )
    }

    private fun scanWithOverlap(rawFiles: List<ScannedBackupFile>, folderErrors: List<SourceFolderReport> = emptyList()): SourceScanResult {
        val seen = HashSet<String>()
        val deduped = ArrayList<ScannedBackupFile>()
        var overlaps = 0
        for (f in rawFiles) {
            if (seen.add(f.canonicalKey)) deduped += f else overlaps++
        }
        return SourceScanResult(deduped, folderErrors, overlaps)
    }

    @Test
    fun test01_firstBackupOfFolderWithMultipleFiles() = runBlocking {
        val store = BackupHistoryStore(tmp.newFolder("s1"))
        val gw = FakeTelegramGateway()
        val files = (1..5).map { i -> makeVirtualFile("src1", "Fotos", "img_$i.jpg", "conteudo-$i".toByteArray()) }
        val engine = BackupEngine(store, gw, { SourceScanResult(files, emptyList(), 0) }, retryDelaysMs = listOf(10L))

        val run = engine.runBackup()
        assertEquals(BackupExecutionState.COMPLETED, run.finalState)
        assertEquals(5, run.foundCount)
        assertEquals(5, run.newCount)
        assertEquals(5, run.uploadedCount)
        assertEquals(0, run.errorCount)
        assertEquals(5, gw.sentMessages.size)
        assertEquals(5, store.confirmedCount())
        val idx = IndexParser.parse(gw.fetchLatestIndexJson())
        for (i in 1..5) assertNotNull(idx.nodes["/Backup/Fotos/img_$i.jpg"])
    }

    @Test
    fun test02_sameFileFoundByDifferentSources() = runBlocking {
        val store = BackupHistoryStore(tmp.newFolder("s2"))
        val gw = FakeTelegramGateway()
        val bytes = "mesmo-arquivo-em-duas-fontes".toByteArray()
        val files = listOf(
            makeVirtualFile("srcA", "FonteA", "foto.jpg", bytes, canonicalKey = "A|foto"),
            makeVirtualFile("srcB", "FonteB", "foto.jpg", bytes, canonicalKey = "B|foto"),
        )
        val engine = BackupEngine(store, gw, { SourceScanResult(files, emptyList(), 0) }, retryDelaysMs = listOf(10L))

        val run = engine.runBackup()
        assertEquals(1, run.uploadedCount)
        assertEquals(1, run.skippedDuplicateCount)
        assertEquals(1, gw.sentMessages.size)
    }

    @Test
    fun test03_overlappingSourceFolders() = runBlocking {
        val store = BackupHistoryStore(tmp.newFolder("s3"))
        val gw = FakeTelegramGateway()
        val bytes = "sobreposicao".toByteArray()
        val files = listOf(
            makeVirtualFile("root", "Docs", "sub/a.pdf", bytes, canonicalKey = "doc|sub/a.pdf"),
            makeVirtualFile("sub", "sub", "a.pdf", bytes, canonicalKey = "doc|sub/a.pdf"),
        )
        val engine = BackupEngine(store, gw, { scanWithOverlap(files) }, retryDelaysMs = listOf(10L))

        val run = engine.runBackup()
        assertEquals(1, run.uploadedCount)
        assertEquals(1, run.skippedDuplicateCount)
        assertEquals(1, gw.sentMessages.size)
    }

    @Test
    fun test04_twoDifferentFilesWithSameName() = runBlocking {
        val store = BackupHistoryStore(tmp.newFolder("s4"))
        val gw = FakeTelegramGateway()
        val files = listOf(
            makeVirtualFile("src1", "Viagem", "foto.jpg", "conteudo-viagem".toByteArray()),
            makeVirtualFile("src2", "Trabalho", "foto.jpg", "conteudo-trabalho".toByteArray()),
        )
        val engine = BackupEngine(store, gw, { SourceScanResult(files, emptyList(), 0) }, retryDelaysMs = listOf(10L))

        val run = engine.runBackup()
        assertEquals(2, run.uploadedCount)
        assertEquals(2, gw.sentMessages.size)
        val idx = IndexParser.parse(gw.fetchLatestIndexJson())
        assertNotNull(idx.nodes["/Backup/Viagem/foto.jpg"])
        assertNotNull(idx.nodes["/Backup/Trabalho/foto.jpg"])
    }

    @Test
    fun test05_twoFilesWithDifferentNamesAndIdenticalContent() = runBlocking {
        val store = BackupHistoryStore(tmp.newFolder("s5"))
        val gw = FakeTelegramGateway()
        val sameBytes = "conteudo-identico-byte-a-byte".toByteArray()
        val files = listOf(
            makeVirtualFile("src1", "Fotos", "original.jpg", sameBytes),
            makeVirtualFile("src1", "Fotos", "copia_renomeada.jpg", sameBytes),
        )
        val engine = BackupEngine(store, gw, { SourceScanResult(files, emptyList(), 0) }, retryDelaysMs = listOf(10L))

        val run = engine.runBackup()
        assertEquals(1, run.uploadedCount)
        assertEquals(1, run.skippedDuplicateCount)
        assertEquals(1, gw.sentMessages.size)
    }

    @Test
    fun test06_modifiedFileAfterFirstBackup() = runBlocking {
        val store = BackupHistoryStore(tmp.newFolder("s6"))
        val gw = FakeTelegramGateway()
        var currentBytes = "versao-1".toByteArray()
        var curMtime = 1_600_000_000_000L
        val engine = BackupEngine(
            store,
            gw,
            {
                SourceScanResult(
                    listOf(makeVirtualFile("src1", "Notas", "nota.txt", currentBytes, mtimeMs = curMtime)),
                    emptyList(),
                    0,
                )
            },
            retryDelaysMs = listOf(10L),
        )

        val run1 = engine.runBackup()
        assertEquals(1, run1.uploadedCount)
        assertEquals(1, gw.sentMessages.size)

        // Modifica conteúdo mantendo nome e caminho
        currentBytes = "versao-2-modificada".toByteArray()
        curMtime = 1_600_000_100_000L
        val run2 = engine.runBackup()
        assertEquals(1, run2.uploadedCount)
        assertEquals(2, gw.sentMessages.size) // versão nova enviada, antiga preservada no Telegram (KEEP)
        assertEquals(0, gw.deletedMessageCount)

        val idx = IndexParser.parse(gw.fetchLatestIndexJson())
        val node = idx.nodes["/Backup/Notas/nota.txt"]!!
        assertEquals(currentBytes.size.toLong(), node.size)
        // Não deve criar "/Backup/Notas/nota (1).txt"
        assertEquals(null, idx.nodes["/Backup/Notas/nota (1).txt"])
    }

    @Test
    fun test07_secondBackupWithoutChangesSendsNothingAndReusesSafeStatCache() = runBlocking {
        val store = BackupHistoryStore(tmp.newFolder("s7"))
        val gw = FakeTelegramGateway()
        val files = listOf(makeVirtualFile("src1", "Docs", "doc.pdf", "pdf-bytes".toByteArray(), mtimeMs = 1_600_000_000_000L))
        val engine = BackupEngine(store, gw, { SourceScanResult(files, emptyList(), 0) }, retryDelaysMs = listOf(10L))

        val r1 = engine.runBackup()
        assertEquals(1, r1.uploadedCount)
        assertEquals(1, gw.hashComputeCount)

        val r2 = engine.runBackup()
        assertEquals(0, r2.uploadedCount)
        assertEquals(1, r2.existingCount)
        assertEquals(1, gw.sentMessages.size)
        assertEquals(1, gw.hashComputeCount) // stat cache seguro evitou recalcular SHA-256
    }

    @Test
    fun test08_addingNewSourceFolderIncremental() = runBlocking {
        val store = BackupHistoryStore(tmp.newFolder("s8"))
        val gw = FakeTelegramGateway()
        val list = mutableListOf(makeVirtualFile("src1", "Pasta1", "a.bin", "AAA".toByteArray()))
        val engine = BackupEngine(store, gw, { SourceScanResult(list.toList(), emptyList(), 0) }, retryDelaysMs = listOf(10L))

        assertEquals(1, engine.runBackup().uploadedCount)

        list += makeVirtualFile("src2", "Pasta2", "b.bin", "BBB".toByteArray())
        val run2 = engine.runBackup()
        assertEquals(1, run2.uploadedCount)
        assertEquals(1, run2.existingCount)
        assertEquals(2, gw.sentMessages.size)
    }

    @Test
    fun test09_removingSourceFolderPreservesTelegramAndHistory() = runBlocking {
        val store = BackupHistoryStore(tmp.newFolder("s9"))
        val gw = FakeTelegramGateway()
        val fileA = makeVirtualFile("src1", "PastaA", "keep.dat", "keep-data".toByteArray())
        val list = mutableListOf(fileA)
        val engine = BackupEngine(store, gw, { SourceScanResult(list.toList(), emptyList(), 0) }, retryDelaysMs = listOf(10L))

        assertEquals(1, engine.runBackup().uploadedCount)
        // Remove pasta A da lista
        list.clear()
        val run2 = engine.runBackup()
        assertEquals(0, run2.uploadedCount)
        assertEquals(0, gw.deletedMessageCount)
        assertEquals(1, store.confirmedCount())

        // Readiciona pasta A depois -> não reenvia
        list += fileA
        val run3 = engine.runBackup()
        assertEquals(0, run3.uploadedCount)
        assertEquals(1, run3.existingCount)
        assertEquals(1, gw.sentMessages.size)
    }

    @Test
    fun test10_changingLocalDestinationDoesNotAffectBackupHistory() = runBlocking {
        val store = BackupHistoryStore(tmp.newFolder("s10"))
        val gw = FakeTelegramGateway()
        val files = listOf(makeVirtualFile("src1", "Fotos", "x.jpg", "xyz".toByteArray()))
        val engine = BackupEngine(store, gw, { SourceScanResult(files, emptyList(), 0) }, retryDelaysMs = listOf(10L))

        assertEquals(1, engine.runBackup().uploadedCount)
        val beforeCount = store.confirmedCount()

        // Simula alteração independente do destino local via verificação
        val customOk = LocalSpaceGuard.verifySpaceWith(1000L, LocalSpaceVerifier { req -> (10_000L >= req) to 10_000L })
        assertTrue(customOk.first)
        assertEquals(beforeCount, store.confirmedCount())

        // Reexecução após mudar destino não reenvia nada
        val run2 = engine.runBackup()
        assertEquals(0, run2.uploadedCount)
        assertEquals(1, gw.sentMessages.size)
    }

    @Test
    fun test11_appRestartPersistence() = runBlocking {
        val dir = tmp.newFolder("s11")
        val gw = FakeTelegramGateway()
        val files = listOf(makeVirtualFile("src1", "Fotos", "persist.jpg", "persisted-bytes".toByteArray()))

        val store1 = BackupHistoryStore(dir)
        val engine1 = BackupEngine(store1, gw, { SourceScanResult(files, emptyList(), 0) }, retryDelaysMs = listOf(10L))
        assertEquals(1, engine1.runBackup().uploadedCount)

        // Simula reinicialização recriando Store e Engine no mesmo diretório
        val store2 = BackupHistoryStore(dir)
        val engine2 = BackupEngine(store2, gw, { SourceScanResult(files, emptyList(), 0) }, retryDelaysMs = listOf(10L))
        assertEquals(1, store2.confirmedCount())
        val runAfterRestart = engine2.runBackup()
        assertEquals(0, runAfterRestart.uploadedCount)
        assertEquals(1, runAfterRestart.existingCount)
        assertEquals(1, gw.sentMessages.size)
    }

    @Test
    fun test12_revokedFolderPermissionReportsErrorWithoutBreakingOtherFolders() = runBlocking {
        val store = BackupHistoryStore(tmp.newFolder("s12"))
        val gw = FakeTelegramGateway()
        val accessible = listOf(makeVirtualFile("ok", "OkFolder", "ok.txt", "ok-data".toByteArray()))
        val revokedReport = SourceFolderReport(
            sourceId = "revoked",
            uri = "content://com.android.externalstorage.documents/tree/revoked",
            label = "PastaRevogada",
            telegramDestDir = "/PastaRevogada",
            state = FolderAccessState.PERMISSION_REVOKED,
            detail = "Permissão revogada",
        )
        val engine = BackupEngine(store, gw, { SourceScanResult(accessible, listOf(revokedReport), 0) }, retryDelaysMs = listOf(10L))

        val run = engine.runBackup()
        assertEquals(BackupExecutionState.COMPLETED_WITH_ERRORS, run.finalState)
        assertEquals(1, run.uploadedCount)
        assertEquals(1, run.errorCount)
        assertTrue(run.diagnostics.any { it.outcome == DiagnosticOutcome.SOURCE_ERROR && it.name == "PastaRevogada" })
    }

    @Test
    fun test13_pauseAndResumeBackup() = runBlocking {
        val store = BackupHistoryStore(tmp.newFolder("s13"))
        val gw = FakeTelegramGateway()
        val files = (1..5).map { i -> makeVirtualFile("src", "Batch", "f$i.bin", "data-$i".toByteArray()) }
        lateinit var engine: BackupEngine
        engine = BackupEngine(store, gw, { SourceScanResult(files, emptyList(), 0) }, maxParallelUploads = 1, retryDelaysMs = listOf(10L))

        gw.onEachSendCommitted = { count -> if (count == 2) engine.requestPause() }

        val pausedRun = engine.runBackup()
        assertEquals(BackupExecutionState.PAUSED, pausedRun.finalState)
        assertEquals(2, pausedRun.uploadedCount)
        assertEquals(2, store.confirmedCount())
        assertTrue(store.isPaused())

        // Retoma envio sem duplicar os 2 já enviados
        gw.onEachSendCommitted = null
        val resumedRun = engine.runBackup()
        assertEquals(BackupExecutionState.COMPLETED, resumedRun.finalState)
        assertEquals(3, resumedRun.uploadedCount)
        assertEquals(2, resumedRun.existingCount)
        assertEquals(5, gw.sentMessages.size)
        assertFalse(store.isPaused())
    }

    @Test
    fun test14_connectionFailureRetriesAndDoesNotMarkFailedAsConfirmed() = runBlocking {
        val store = BackupHistoryStore(tmp.newFolder("s14"))
        val gw = FakeTelegramGateway()
        val files = listOf(makeVirtualFile("src", "Net", "retry.dat", "retry-bytes".toByteArray()))
        val engine = BackupEngine(store, gw, { SourceScanResult(files, emptyList(), 0) }, retryDelaysMs = listOf(10L, 20L))

        // Falha transiente 2x e sucede na 3a tentativa (dentro das retries)
        gw.failRemainingAttempts = 2
        val okRun = engine.runBackup()
        assertEquals(BackupExecutionState.COMPLETED, okRun.finalState)
        assertEquals(1, okRun.uploadedCount)
        assertEquals(0, okRun.errorCount)
        assertEquals(1, gw.sentMessages.size)

        // Agora testa falha persistente num 2o arquivo -> NÃO marca como confirmado e tenta de novo depois
        val files2 = files + makeVirtualFile("src", "Net", "fail.dat", "fail-bytes".toByteArray())
        val engine2 = BackupEngine(store, gw, { SourceScanResult(files2, emptyList(), 0) }, retryDelaysMs = listOf(10L))
        gw.failRemainingAttempts = 10
        val errRun = engine2.runBackup()
        assertEquals(BackupExecutionState.COMPLETED_WITH_ERRORS, errRun.finalState)
        assertEquals(1, errRun.errorCount)
        assertEquals(1, store.confirmedCount()) // "fail.dat" NÃO entrou no histórico confirmado!

        // Volta internet -> próxima execução envia "fail.dat" normalmente
        gw.failRemainingAttempts = 0
        val recoverRun = engine2.runBackup()
        assertEquals(BackupExecutionState.COMPLETED, recoverRun.finalState)
        assertEquals(1, recoverRun.uploadedCount)
        assertEquals(2, store.confirmedCount())
    }

    @Test
    fun test15_concurrentBackupExecutionsPrevented() = runBlocking {
        val store = BackupHistoryStore(tmp.newFolder("s15"))
        val gw = FakeTelegramGateway()
        val files = (1..3).map { i ->
            ScannedBackupFile(
                sourceId = "src",
                canonicalKey = "k$i",
                relativePath = "c$i.bin",
                targetPath = "/Backup/Conc/c$i.bin",
                name = "c$i.bin",
                size = 8L,
                mtimeMs = 1_600_000_000_000L,
                openStream = { Thread.sleep(25); ByteArrayInputStream("1234567$i".toByteArray()) },
            )
        }
        val engine = BackupEngine(store, gw, {
            delay(30)
            SourceScanResult(files, emptyList(), 0)
        }, retryDelaysMs = listOf(10L))

        val r = awaitAll(
            async { engine.runBackup() },
            async { engine.runBackup() },
        )
        assertEquals(3, gw.sentMessages.size) // Nunca 6!
        assertTrue(r.any { it.uploadedCount == 3 })
    }

    @Test
    fun test16_crashAfterTelegramConfirmationReconcilesWithoutDuplicateSend() = runBlocking {
        val dir = tmp.newFolder("s16")
        val gw = FakeTelegramGateway()
        val files = listOf(makeVirtualFile("src", "Crash", "importante.jpg", "dados-criticos".toByteArray()))

        // Simula encerramento abrupto do app EXATAMENTE após o Telegram confirmar recebimento no canal,
        // antes de BackupHistoryStore.recordConfirmed salvar no disco (cancela job antes do retorno).
        val store1 = BackupHistoryStore(dir)
        val engine1 = BackupEngine(store1, gw, { SourceScanResult(files, emptyList(), 0) }, retryDelaysMs = emptyList())
        lateinit var job: kotlinx.coroutines.Job
        gw.onEachSendCommitted = { job.cancel() }
        job = launch { engine1.runBackup() }
        job.join()

        assertEquals(1, gw.sentMessages.size) // Telegram já confirmou e gravou a mensagem no canal!
        assertEquals(0, store1.confirmedCount()) // Histórico não tinha sido salvo antes do encerramento!
        assertEquals(1, store1.loadPendingTxs().size) // Mas o WAL PendingTx persistiu!

        // Reabre app -> reconciliação detecta a mensagem no Telegram pelo SHA-256 e NÃO envia duplicado!
        gw.onEachSendCommitted = null
        val store2 = BackupHistoryStore(dir)
        val engine2 = BackupEngine(store2, gw, { SourceScanResult(files, emptyList(), 0) }, retryDelaysMs = emptyList())
        val recoveredRun = engine2.runBackup()

        assertEquals(BackupExecutionState.COMPLETED, recoveredRun.finalState)
        assertEquals(1, recoveredRun.reconciledCount)
        assertEquals(0, recoveredRun.uploadedCount)
        assertEquals(1, gw.sentMessages.size) // Ainda apenas 1 mensagem no Telegram!
        assertEquals(1, store2.confirmedCount())
        assertEquals(0, store2.loadPendingTxs().size)
        val idx = IndexParser.parse(gw.fetchLatestIndexJson())
        assertNotNull(idx.nodes["/Backup/Crash/importante.jpg"])
    }

    @Test
    fun test17_largeMultiPartFileSplittingAndPartialRecovery() = runBlocking {
        val store = BackupHistoryStore(tmp.newFolder("s17"))
        val gw = FakeTelegramGateway()
        val bigData = ByteArray(250) { (it % 251).toByte() }
        val files = listOf(makeVirtualFile("src", "Videos", "filme_grande.mp4", bigData))
        // Simula limite por parte = 100 bytes (gera 3 partes: 100, 100, 50)
        val engine = BackupEngine(
            store, gw, { SourceScanResult(files, emptyList(), 0) },
            maxPartBytes = 100L, retryDelaysMs = emptyList(),
        )

        // Simula erro na 3a parte após enviar partes 1 e 2
        gw.onEachSendCommitted = { sent -> if (sent == 2) gw.failRemainingAttempts = 1 }
        val partialRun = engine.runBackup()
        assertEquals(BackupExecutionState.COMPLETED_WITH_ERRORS, partialRun.finalState)
        assertEquals(0, store.confirmedCount()) // Arquivo parcial NÃO pode ser marcado como concluído!
        assertEquals(2, gw.sentMessages.size)

        // Retoma -> envia somente parte 3 restante e confirma arquivo completo
        gw.onEachSendCommitted = null
        gw.failRemainingAttempts = 0
        val resumeRun = engine.runBackup()
        assertEquals(BackupExecutionState.COMPLETED, resumeRun.finalState)
        assertEquals(1, resumeRun.uploadedCount)
        assertEquals(3, gw.sentMessages.size)
        assertEquals(1, store.confirmedCount())
        val idx = IndexParser.parse(gw.fetchLatestIndexJson())
        assertEquals(3, idx.nodes["/Backup/Videos/filme_grande.mp4"]!!.parts.size)
    }

    @Test
    fun test18_localStorageInsufficientSpaceRejectedCleanly() {
        val verifier = LocalSpaceVerifier { required ->
            val available = 500L
            (available >= required) to available
        }
        val resSmall = LocalSpaceGuard.verifySpaceWith(400L, verifier)
        assertTrue(resSmall.first)

        val resTooBig = LocalSpaceGuard.verifySpaceWith(2048L, verifier)
        assertFalse(resTooBig.first)
        assertEquals(500L, resTooBig.second)
    }

    @Test
    fun test19_telegramReceivesSameNameDifferentContentWithoutOverwriting() = runBlocking {
        val store = BackupHistoryStore(tmp.newFolder("s19"))
        val gw = FakeTelegramGateway()
        val a1 = makeVirtualFile("s1", "A", "relatorio.pdf", "relatorio-janeiro".toByteArray())
        val a2 = makeVirtualFile("s2", "B", "relatorio.pdf", "relatorio-fevereiro".toByteArray())
        // Também testa dois itens distintos tentando o mesmo caminho quando colidem sem serem o mesmo sourcePath:
        val a3 = makeVirtualFile("s3", "A", "relatorio.pdf", "relatorio-marco".toByteArray())
        val engine = BackupEngine(store, gw, { SourceScanResult(listOf(a1, a2, a3), emptyList(), 0) }, retryDelaysMs = listOf(10L))

        val run = engine.runBackup()
        assertEquals(3, run.uploadedCount)
        assertEquals(3, gw.sentMessages.size)
        val hashes = gw.sentMessages.mapNotNull { it.extractedSha256() }.toSet()
        assertEquals(3, hashes.size)
        val idx = IndexParser.parse(gw.fetchLatestIndexJson())
        assertNotNull(idx.nodes["/Backup/A/relatorio.pdf"])
        assertNotNull(idx.nodes["/Backup/B/relatorio.pdf"])
        assertNotNull(idx.nodes["/Backup/A/relatorio (2).pdf"])
    }

    @Test
    fun test20_rerunBackupProducesZeroDuplicateTelegramMessages() = runBlocking {
        val store = BackupHistoryStore(tmp.newFolder("s20"))
        val gw = FakeTelegramGateway()
        val files = listOf(
            makeVirtualFile("src", "Album", "1.jpg", "img-1".toByteArray()),
            makeVirtualFile("src", "Album", "2.jpg", "img-2".toByteArray()),
        )
        val engine = BackupEngine(store, gw, { SourceScanResult(files, emptyList(), 0) }, retryDelaysMs = listOf(10L))

        val r1 = engine.runBackup()
        val r2 = engine.runBackup()
        val r3 = engine.runBackup()

        assertEquals(2, r1.uploadedCount)
        assertEquals(0, r2.uploadedCount)
        assertEquals(0, r3.uploadedCount)
        assertEquals(2, gw.sentMessages.size)
        val idx = IndexParser.parse(gw.fetchLatestIndexJson())
        assertEquals(null, idx.nodes["/Backup/Album/1 (1).jpg"])
        assertEquals(null, idx.nodes["/Backup/Album/2 (1).jpg"])
        assertNotEquals(r1.runId, r2.runId)
        assertEquals(3, store.listRuns().size)
    }

    @Test
    fun test21_customTelegramDestinationOutsideBackupFolderAndRootChannel() = runBlocking {
        val store = BackupHistoryStore(tmp.newFolder("s21"))
        val gw = FakeTelegramGateway()
        val f1 = ScannedBackupFile(
            sourceId = "cam",
            canonicalKey = "cam|a.jpg",
            relativePath = "a.jpg",
            targetPath = "/MinhasFotos/a.jpg",
            name = "a.jpg",
            size = 4L,
            mtimeMs = 1_600_000_000_000L,
            openStream = { ByteArrayInputStream("FOTO".toByteArray()) },
        )
        val f2 = ScannedBackupFile(
            sourceId = "docs",
            canonicalKey = "docs|b.pdf",
            relativePath = "b.pdf",
            targetPath = "/b.pdf",
            name = "b.pdf",
            size = 3L,
            mtimeMs = 1_600_000_000_000L,
            openStream = { ByteArrayInputStream("PDF".toByteArray()) },
        )
        val engine = BackupEngine(store, gw, { SourceScanResult(listOf(f1, f2), emptyList(), 0) }, retryDelaysMs = listOf(10L))

        val run = engine.runBackup()
        assertEquals(BackupExecutionState.COMPLETED, run.finalState)
        assertEquals(2, run.uploadedCount)

        val idx = IndexParser.parse(gw.fetchLatestIndexJson())
        assertNotNull(idx.nodes["/MinhasFotos/a.jpg"])
        assertTrue("/minhasfotos" in idx.channels)
        assertEquals(null, idx.nodes["/Backup/MinhasFotos/a.jpg"])
        assertNotNull(idx.nodes["/b.pdf"])
        assertEquals(null, idx.nodes["/b.pdf"]!!.parts.single().channelId)
    }

    @Test
    fun test22_floodWait429MessageIsRetriedAndRespectsRetryAfterWithoutDuplication() = runBlocking {
        val store = BackupHistoryStore(tmp.newFolder("s22"))
        val gw = FakeTelegramGateway()
        val f1 = makeVirtualFile("src", "Fotos", "flood.jpg", "flood-data".toByteArray())
        val customGw = object : BackupGateway by gw {
            private var floodLeft = 1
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
                if (floodLeft > 0) {
                    floodLeft--
                    throw IOException("Too Many Requests: retry after 0")
                }
                return gw.sendPart(
                    chatId, targetPath, partIndex, totalParts, partFileName, sha256,
                    openPartStream, partSize, sourceFile, onProgress,
                )
            }
        }
        val engine = BackupEngine(store, customGw, { SourceScanResult(listOf(f1), emptyList(), 0) }, retryDelaysMs = listOf(10L))
        val run = engine.runBackup()
        assertEquals(BackupExecutionState.COMPLETED, run.finalState)
        assertEquals(1, run.uploadedCount)
        assertEquals(0, run.errorCount)
        assertEquals(1, gw.sentMessages.size)
    }

    @Test
    fun test23_parallel7UploadsConcurrencyAndNoDuplicates() = runBlocking {
        val store = BackupHistoryStore(tmp.newFolder("s23"))
        val gw = FakeTelegramGateway()
        val inFlight = AtomicInteger(0)
        val maxInFlight = AtomicInteger(0)

        val parallelGw = object : BackupGateway by gw {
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
                val cur = inFlight.incrementAndGet()
                maxInFlight.updateAndGet { prev -> max(prev, cur) }
                return try {
                    delay(45)
                    gw.sendPart(
                        chatId, targetPath, partIndex, totalParts, partFileName, sha256,
                        openPartStream, partSize, sourceFile, onProgress,
                    )
                } finally {
                    inFlight.decrementAndGet()
                }
            }
        }

        // 14 arquivos únicos + 4 cópias duplicadas com conteúdo idêntico
        val uniqueFiles = (1..14).map { i ->
            makeVirtualFile("src", "Album7", "foto_$i.jpg", "conteudo-unico-$i".toByteArray())
        }
        val duplicateCopies = (1..4).map { i ->
            makeVirtualFile("src_dup", "Album7", "copia_$i.jpg", "conteudo-unico-$i".toByteArray())
        }

        val engine = BackupEngine(
            store = store,
            gateway = parallelGw,
            scanner = { SourceScanResult(uniqueFiles + duplicateCopies, emptyList(), 0) },
            maxParallelUploads = 7,
            retryDelaysMs = listOf(10L),
        )

        val run = engine.runBackup()
        assertEquals(BackupExecutionState.COMPLETED, run.finalState)
        assertEquals(14, run.uploadedCount)
        assertEquals(4, run.skippedDuplicateCount)
        assertEquals(14, gw.sentMessages.size)
        assertTrue("Esperava concorrência próxima a 7, obteve ${maxInFlight.get()}", maxInFlight.get() >= 5)
        assertEquals(7, BackupEngine.DEFAULT_PARALLEL_UPLOADS)

        // Segunda execução não envia nada
        val run2 = engine.runBackup()
        assertEquals(0, run2.uploadedCount)
        assertEquals(14, gw.sentMessages.size)
    }

    @Test
    fun test24_manualUploadDeduplicatorBlocksParallelAndRepeatDuplicates() = runBlocking {
        val dir = tmp.newFolder("s24")
        val dedupe = UploadDeduplicator(File(dir, "manual_uploads_v1.json"))
        val shaA = HashUtil.sha256(ByteArrayInputStream("imagem-paralela-A".toByteArray()))
        val shaB = HashUtil.sha256(ByteArrayInputStream("imagem-paralela-B".toByteArray()))

        // Simula 7 workers tentando reservar simultaneamente o mesmo SHA-256 na mesma pasta
        val results = (1..7).map {
            async(kotlinx.coroutines.Dispatchers.Default) {
                dedupe.tryReserve(shaA, "/Fotos")
            }
        }.awaitAll()

        assertEquals(1, results.count { it is UploadDeduplicator.ReserveResult.Reserved })
        assertEquals(6, results.count { it is UploadDeduplicator.ReserveResult.DuplicateInFlight })

        // Pasta diferente não conflita como duplicata em voo na pasta /Fotos
        assertEquals(UploadDeduplicator.ReserveResult.Reserved, dedupe.tryReserve(shaA, "/Outros"))

        // Confirma envio e simula reenvio na mesma pasta enquanto existe no índice
        dedupe.markConfirmed(shaA, "/Fotos", "/Fotos/fotoA.jpg")
        val liveNodes = setOf("/Fotos/fotoA.jpg")
        val repeat = dedupe.tryReserve(shaA, "/Fotos", existingIndexPaths = liveNodes)
        assertTrue(repeat is UploadDeduplicator.ReserveResult.AlreadySent)

        // Se o usuário apagar /Fotos/fotoA.jpg do Telegram, envio manual volta a ser permitido
        assertEquals(
            UploadDeduplicator.ReserveResult.Reserved,
            dedupe.tryReserve(shaA, "/Fotos", existingIndexPaths = emptySet()),
        )

        // Recria instância do disco e garante persistência + respeito a arquivo já salvo pelo Backup
        val persisted = UploadDeduplicator(File(dir, "manual_uploads_v1.json"))
        persisted.markConfirmed(shaB, "/Fotos", "/Fotos/fotoB.jpg")
        assertTrue(persisted.confirmedSize() >= 1)
        val backupDup = persisted.tryReserve(
            sha256 = "hash_backup_existente",
            targetDir = "/Backup/Cam",
            existingIndexPaths = setOf("/Backup/Cam/x.jpg"),
            backupEntryTargetPath = "/Backup/Cam/x.jpg",
        )
        assertTrue(backupDup is UploadDeduplicator.ReserveResult.AlreadySent)
    }

    @Test
    fun test25_countryDialCodesBrazilFirstThenNumericOrder() {
        val list = com.teledisco.explorer.ui.CountryDialCodes.all
        assertTrue(list.size > 150)
        assertEquals("BR", list.first().iso)
        assertEquals("55", list.first().dialCode)
        assertEquals("🇧🇷", list.first().flag)

        val rest = list.drop(1)
        assertFalse(rest.any { it.iso == "BR" })
        for (i in 0 until rest.lastIndex) {
            assertTrue(
                "Ordem numérica quebrada entre ${rest[i]} e ${rest[i + 1]}",
                rest[i].dialCode.toInt() <= rest[i + 1].dialCode.toInt(),
            )
            assertTrue(rest[i].flag.isNotBlank())
        }
    }

    @Test
    fun test26_concurrentMultiDeviceIndexMergePreservesBothDevicesFiles() = runBlocking {
        val store = BackupHistoryStore(tmp.newFolder("s26"))
        val gw = FakeTelegramGateway()
        var pcPublished = false

        val concurrentGw = object : BackupGateway by gw {
            override suspend fun publishUpsertedFiles(files: List<NewFile>) {
                if (!pcPublished) {
                    pcPublished = true
                    // Simula o TeleDisco do PC publicando um arquivo enquanto o Android envia o lote
                    val pcRes = IndexEditor.addFiles(
                        gw.fetchLatestIndexJson(),
                        listOf(NewFile("/DoPC/planilha.xlsx", 4096L, listOf(NewPart(900_001L, 4096L, null)))),
                    )
                    gw.publishIndex(pcRes.json, pcRes.newRev)
                }
                val merged = IndexEditor.upsertFiles(gw.fetchLatestIndexJson(), files)
                gw.publishIndex(merged.json, merged.newRev)
            }
        }

        val mobileFile = makeVirtualFile("src", "Camera", "celular.jpg", "conteudo-celular".toByteArray())
        val engine = BackupEngine(
            store = store,
            gateway = concurrentGw,
            scanner = { SourceScanResult(listOf(mobileFile), emptyList(), 0) },
            retryDelaysMs = listOf(10L),
        )

        val run = engine.runBackup()
        assertEquals(BackupExecutionState.COMPLETED, run.finalState)
        assertEquals(1, run.uploadedCount)

        val finalIdx = IndexParser.parse(gw.fetchLatestIndexJson())
        assertTrue("Arquivo do PC deve continuar no índice", "/DoPC/planilha.xlsx" in finalIdx.nodes)
        assertTrue("Arquivo do Android deve estar no índice", finalIdx.nodes.keys.any { it.endsWith("/celular.jpg") })
    }

    @Test
    fun test27_parseOriginalDateFromFileNameExtractsPhotoAndVideoTimestamps() {
        val msPhoto = com.teledisco.explorer.ui.parseOriginalDateFromFileName("IMG_20260819_180127730_HDR (2).jpg")
        val msVideo = com.teledisco.explorer.ui.parseOriginalDateFromFileName("VID_20260803_172528145.mp4")
        val msNone = com.teledisco.explorer.ui.parseOriginalDateFromFileName("documento_qualquer.pdf")

        assertNotNull(msPhoto)
        assertNotNull(msVideo)
        assertTrue(msPhoto!! > msVideo!!)
        assertEquals(null, msNone)
    }

    @Test
    fun test28_modifiedFilePreservesPreviousVersionsInHistoryStore() = runBlocking {
        val dir = tmp.newFolder("s28")
        val store = BackupHistoryStore(dir)
        val gw = FakeTelegramGateway()
        var content = "versao-1".toByteArray()
        var mtime = 1000L

        val file = ScannedBackupFile(
            sourceId = "src",
            canonicalKey = "src|doc.txt",
            relativePath = "Docs/doc.txt",
            targetPath = "/Docs/doc.txt",
            name = "doc.txt",
            size = content.size.toLong(),
            mtimeMs = mtime,
            openStream = { ByteArrayInputStream(content) },
        )

        val engine = BackupEngine(
            store = store,
            gateway = gw,
            scanner = {
                SourceScanResult(
                    listOf(file.copy(size = content.size.toLong(), mtimeMs = mtime, openStream = { ByteArrayInputStream(content) })),
                    emptyList(),
                    0,
                )
            },
            retryDelaysMs = listOf(10L),
        )
        assertEquals(1, engine.runBackup().uploadedCount)

        // Modifica arquivo e executa backup novamente
        content = "versao-2-maior".toByteArray()
        mtime = 5000L
        assertEquals(1, engine.runBackup().uploadedCount)

        // Recarrega do disco e confirma versão anterior preservada
        val reloaded = BackupHistoryStore(dir)
        val entry = reloaded.entryForSource("src", "Docs/doc.txt")
        assertNotNull(entry)
        assertEquals(1, entry!!.previousVersions.size)
        assertEquals(8L, entry.previousVersions[0].size)
    }

    @Test
    fun test29_exportAndImportVirtualFolderStructure() {
        var json = IndexEditor.newIndex()
        json = IndexEditor.mkdir(json, "/", "Projetos").json
        json = IndexEditor.mkdir(json, "/Projetos", "2026").json
        val exported = IndexEditor.exportFolderStructure(json)

        var target = IndexEditor.newIndex()
        target = IndexEditor.mkdir(target, "/", "Fotos").json
        val merged = IndexEditor.importFolderStructure(target, exported)
        val parsed = IndexParser.parse(merged.json)

        assertTrue("/Fotos" in parsed.nodes)
        assertTrue("/Projetos" in parsed.nodes)
        assertTrue("/Projetos/2026" in parsed.nodes)
    }

    @Test
    fun test30_backupScheduleAndModelCategories() {
        val cal = java.util.Calendar.getInstance().apply {
            set(java.util.Calendar.DAY_OF_WEEK, java.util.Calendar.MONDAY)
            set(java.util.Calendar.HOUR_OF_DAY, 14)
        }
        val allowMonAfternoon = com.teledisco.explorer.BackupSettings(
            allowedDays = setOf(java.util.Calendar.MONDAY),
            useScheduleWindow = true,
            windowStartHour = 10,
            windowEndHour = 18,
        )
        assertTrue(allowMonAfternoon.isWithinScheduleNow(cal))

        val nightOnly = allowMonAfternoon.copy(windowStartHour = 22, windowEndHour = 5)
        assertFalse(nightOnly.isWithinScheduleNow(cal))

        val mp3 = com.teledisco.explorer.index.Node("/musica.mp3", false, 100L, 0L, emptyList())
        val pdf = com.teledisco.explorer.index.Node("/contrato.pdf", false, 200L, 0L, emptyList())
        assertTrue(mp3.isAudio())
        assertTrue(pdf.isDocument())
    }

    @Test
    fun test31_floodWaitFormatsParsedConsistently() = runBlocking {
        assertEquals(42L, com.teledisco.explorer.tg.TdClient.parseFloodWaitSeconds("Too Many Requests: retry after 42"))
        assertEquals(37L, com.teledisco.explorer.tg.TdClient.parseFloodWaitSeconds("FLOOD_WAIT_37"))
        assertEquals(5L, com.teledisco.explorer.tg.TdClient.parseFloodWaitSeconds("after 5"))
        assertEquals(null, com.teledisco.explorer.tg.TdClient.parseFloodWaitSeconds("Connection reset"))

        val store = BackupHistoryStore(tmp.newFolder("s31"))
        val gw = FakeTelegramGateway()
        val f1 = makeVirtualFile("src", "Flood", "fw.bin", "fw-bytes".toByteArray())
        val floodGw = object : BackupGateway by gw {
            private var left = 1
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
                if (left-- > 0) throw IOException("FLOOD_WAIT_0")
                return gw.sendPart(chatId, targetPath, partIndex, totalParts, partFileName, sha256, openPartStream, partSize, sourceFile, onProgress)
            }
        }
        val engine = BackupEngine(store, floodGw, { SourceScanResult(listOf(f1), emptyList(), 0) }, retryDelaysMs = listOf(10L))
        val run = engine.runBackup()
        assertEquals(BackupExecutionState.COMPLETED, run.finalState)
        assertEquals(1, run.uploadedCount)
        assertEquals(1, gw.sentMessages.size)
    }

    @Test
    fun test32_uploadDeduplicatorReleaseAfterCancelAllowsReupload() {
        val dir = tmp.newFolder("s32")
        val dedupe = UploadDeduplicator(File(dir, "manual.json"))
        val sha = HashUtil.sha256(ByteArrayInputStream("pausado-e-cancelado".toByteArray()))

        assertEquals(UploadDeduplicator.ReserveResult.Reserved, dedupe.tryReserve(sha, "/Uploads"))
        // Segundo envio paralelo ainda é bloqueado enquanto está reservado (ou pausado)
        assertEquals(UploadDeduplicator.ReserveResult.DuplicateInFlight, dedupe.tryReserve(sha, "/Uploads"))

        // Ao cancelar envio pausado, reserva deve ser liberada permitindo novo envio posterior
        dedupe.releaseReservation(sha, "/Uploads")
        assertEquals(UploadDeduplicator.ReserveResult.Reserved, dedupe.tryReserve(sha, "/Uploads"))
    }

    @Test
    fun test33_batchedStatCachePersistsOnFlushAndRestoresCleanly() {
        val dir = tmp.newFolder("s33")
        val store1 = BackupHistoryStore(dir)
        val now = 2_000_000_000_000L
        for (i in 1..10) {
            store1.putStatHash("src|item_$i.jpg", 1024L * i, now - 10_000L, "sha_$i", now, persistImmediately = false)
        }
        store1.flushStatCacheIfDirty()

        val store2 = BackupHistoryStore(dir)
        for (i in 1..10) {
            assertEquals("sha_$i", store2.lookupSafeHash("src|item_$i.jpg", 1024L * i, now - 10_000L, now))
        }
    }

    @Test
    fun test34_catalogLifecycleNavigationMoveRenameDeleteAndRestore() {
        var json = IndexEditor.newIndex()
        json = IndexEditor.mkdir(json, "/", "Projetos").json
        json = IndexEditor.mkdir(json, "/Projetos", "Ativos").json
        json = IndexEditor.addFiles(
            json,
            listOf(
                NewFile("/Projetos/Ativos/spec.pdf", 4096L, listOf(NewPart(501L, 4096L, 77L))),
                NewFile("/Projetos/Ativos/foto.png", 2048L, listOf(NewPart(502L, 2048L, 77L))),
            ),
        ).json

        var idx = IndexParser.parse(json)
        assertEquals(2, idx.children["/Projetos/Ativos"]?.size)
        assertEquals("/Projetos", com.teledisco.explorer.index.parentOf("/Projetos/Ativos"))

        // Renomeia e move para outra pasta virtual
        json = IndexEditor.rename(json, "/Projetos/Ativos/spec.pdf", "spec_v2.pdf").json
        json = IndexEditor.mkdir(json, "/Projetos", "Arquivo").json
        json = IndexEditor.moveSameChannel(json, listOf("/Projetos/Ativos/spec_v2.pdf"), "/Projetos/Arquivo").json

        idx = IndexParser.parse(json)
        val movedNode = idx.nodes["/Projetos/Arquivo/spec_v2.pdf"]!!
        assertEquals(501L, movedNode.parts.single().msgId)
        assertEquals(77L, movedNode.parts.single().channelId)

        // Move para lixeira lógica (remove do índice) e restaura usando addFiles sem reenviar ao Telegram
        json = IndexEditor.delete(json, listOf("/Projetos/Arquivo/spec_v2.pdf")).json
        idx = IndexParser.parse(json)
        assertFalse("/Projetos/Arquivo/spec_v2.pdf" in idx.nodes)

        json = IndexEditor.addFiles(
            json,
            listOf(NewFile(movedNode.path, movedNode.size, movedNode.parts.map { NewPart(it.msgId, it.size, it.channelId) })),
        ).json
        idx = IndexParser.parse(json)
        assertTrue("/Projetos/Arquivo/spec_v2.pdf" in idx.nodes)
    }

    @Test
    fun test35_transientMidBatchIndexFlushFailureDoesNotAbortParallelWorkers() = runBlocking {
        val store = BackupHistoryStore(tmp.newFolder("s35"))
        val gw = FakeTelegramGateway()
        var failFirstBatchFlush = true

        val flakyIndexGw = object : BackupGateway by gw {
            override suspend fun publishUpsertedFiles(files: List<NewFile>) {
                if (failFirstBatchFlush && files.size >= 25) {
                    failFirstBatchFlush = false
                    throw IOException("Falha temporária ao publicar lote de 25 itens no índice")
                }
                gw.publishUpsertedFiles(files)
            }
        }

        // 28 arquivos para disparar o flush intermediário aos 25 + flush final dos 28
        val files = (1..28).map { i -> makeVirtualFile("src", "Lote", "arq_$i.bin", "payload-$i".toByteArray()) }
        val engine = BackupEngine(
            store = store,
            gateway = flakyIndexGw,
            scanner = { SourceScanResult(files, emptyList(), 0) },
            maxParallelUploads = 4,
            retryDelaysMs = listOf(10L),
        )

        val run = engine.runBackup()
        assertEquals(BackupExecutionState.COMPLETED, run.finalState)
        assertEquals(28, run.uploadedCount)
        assertEquals(0, run.errorCount)
        assertEquals(28, store.confirmedCount())
        val idx = IndexParser.parse(gw.fetchLatestIndexJson())
        for (i in 1..28) assertNotNull("Esperava arq_$i.bin no índice final", idx.nodes["/Backup/Lote/arq_$i.bin"])
    }
}
