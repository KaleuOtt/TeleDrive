package com.teledisco.explorer

import com.teledisco.explorer.backup.BackupEntryStatus
import com.teledisco.explorer.backup.BackupHistoryEntry
import com.teledisco.explorer.backup.BackupHistoryStore
import com.teledisco.explorer.index.IndexEditor
import com.teledisco.explorer.index.IndexParser
import com.teledisco.explorer.index.NewFile
import com.teledisco.explorer.index.NewPart
import com.teledisco.explorer.tg.TdClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class CatalogMigrationTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun cleanInstallCreatesTeleDriveDirectoryWithoutLegacyErrors() {
        val filesDir = tmp.newFolder("clean_files")
        val report = CatalogStorageMigrator.migrateIfNeeded(filesDir)

        assertFalse(report.oldFolderDetected)
        assertTrue(report.integrityVerified)
        assertEquals(0, report.copiedFiles)
        assertEquals(0, report.preservedConflicts)
        assertTrue(File(filesDir, "TeleDrive").isDirectory)

        // Segunda execução imediata é idempotente e não repete trabalho
        val repeat = CatalogStorageMigrator.migrateIfNeeded(filesDir)
        assertTrue(repeat.skippedAlreadyMigrated)
        assertEquals(0, repeat.copiedFiles)
    }

    @Test
    fun upgradesFromLegacyFlatFilesAndXerifeTelediscoFolderPreservingAllData() {
        val filesDir = tmp.newFolder("upgrade_files")

        // 1. Simula índice antigo criado pelo TeleDisco dentro de pasta "xerife teledisco"
        val legacyDir = File(filesDir, "xerife teledisco").apply { mkdirs() }
        var oldIdxJson = IndexEditor.newIndex()
        oldIdxJson = IndexEditor.mkdir(oldIdxJson, "/", "Fotos").json
        oldIdxJson = IndexEditor.addFiles(
            oldIdxJson,
            listOf(NewFile("/Fotos/viagem.jpg", 2048L, listOf(NewPart(9001L, 2048L, null)))),
        ).json
        File(legacyDir, "teledisco-indice.json").writeText(oldIdxJson, Charsets.UTF_8)

        // 2. Simula dados auxiliares soltos em filesDir (backup_v2, trash, transfers, prefs, logs)
        val oldBackupDir = File(filesDir, "backup_v2").apply { mkdirs() }
        val oldStore = BackupHistoryStore(oldBackupDir)
        oldStore.recordConfirmed(
            BackupHistoryEntry(
                sha256 = "abc123def456",
                originalName = "viagem.jpg",
                sourceId = "src_cam",
                sourceRelativePath = "viagem.jpg",
                targetPath = "/Fotos/viagem.jpg",
                size = 2048L,
                mtimeMs = 1_700_000_000_000L,
                processedAt = 1_700_000_001_000L,
                telegramMsgId = 9001L,
                telegramFileId = "remote_9001",
                chatId = -1001L,
                partMsgIds = listOf(9001L),
                partSizes = listOf(2048L),
                status = BackupEntryStatus.CONFIRMED,
            ),
        )
        File(filesDir, "trash.json").writeText("[]", Charsets.UTF_8)
        File(filesDir, "transfers_v1.json").writeText("[]", Charsets.UTF_8)
        File(filesDir, "teledisco_support.log").writeText("2026-01-01 [App] log antigo\n", Charsets.UTF_8)

        val report = CatalogStorageMigrator.migrateIfNeeded(filesDir)
        assertTrue(report.oldFolderDetected)
        assertTrue(report.integrityVerified)
        assertEquals(0, report.preservedConflicts)
        assertTrue(report.copiedFiles >= 4)

        val newRoot = File(filesDir, "TeleDrive")
        val migratedIdxFile = File(newRoot, "cached_index_v1.json")
        assertTrue(migratedIdxFile.exists())
        val parsed = IndexParser.parse(migratedIdxFile.readText(Charsets.UTF_8))
        assertNotNull(parsed.nodes["/Fotos/viagem.jpg"])
        assertEquals(oldIdxJson.length.toLong(), migratedIdxFile.length())

        val newStore = BackupHistoryStore(File(newRoot, "backup_v2"))
        assertEquals(1, newStore.confirmedCount())
        assertTrue(File(newRoot, "trash.json").exists())
        assertTrue(File(newRoot, "transfers_v1.json").exists())
        val logMigrated = File(newRoot, "teledrive_support.log")
        assertTrue(logMigrated.exists())
        assertTrue(logMigrated.readText(Charsets.UTF_8).contains("log antigo"))

        // Migração verificada limpa as origens antigas sem deixar duplicatas e não repete depois
        assertFalse(legacyDir.exists())
        assertFalse(oldBackupDir.exists())
        val secondRun = CatalogStorageMigrator.migrateIfNeeded(filesDir)
        assertTrue(secondRun.skippedAlreadyMigrated)
        assertEquals(0, secondRun.copiedFiles)
    }

    @Test
    fun existingTeleDriveFolderRecognizedWithoutOverwritingNewerIndexAndPreservesConflicts() {
        val filesDir = tmp.newFolder("conflict_files")
        val newDir = File(filesDir, "TeleDrive").apply { mkdirs() }
        val legacyDir = File(filesDir, "xerife teledisco").apply { mkdirs() }

        // TeleDrive já possui rev 5 (mais recente)
        var newerJson = IndexEditor.newIndex()
        repeat(4) { i ->
            newerJson = IndexEditor.addFiles(
                newerJson,
                listOf(NewFile("/Novo/arq_$i.txt", 100L, listOf(NewPart(10L + i, 100L, null)))),
            ).json
        }
        val newerFile = File(newDir, "cached_index_v1.json").apply { writeText(newerJson, Charsets.UTF_8) }

        // Pasta antiga possui rev 2 diferente (conflito)
        val olderJson = IndexEditor.addFiles(
            IndexEditor.newIndex(),
            listOf(NewFile("/Antigo/legado.txt", 50L, listOf(NewPart(1L, 50L, null)))),
        ).json
        File(legacyDir, "teledisco-indice.json").writeText(olderJson, Charsets.UTF_8)

        val report = CatalogStorageMigrator.migrateIfNeeded(filesDir)
        assertTrue(report.newFolderAlreadyExisted)
        assertTrue(report.oldFolderDetected)
        assertTrue(report.integrityVerified)
        assertEquals(1, report.preservedConflicts)
        assertEquals(1, report.keptNewerTargetCount)

        // Índice mais recente (rev 5) NÃO foi sobrescrito!
        val primaryParsed = IndexParser.parse(newerFile.readText(Charsets.UTF_8))
        assertEquals(5L, primaryParsed.rev)
        assertNotNull(primaryParsed.nodes["/Novo/arq_3.txt"])

        // Versão conflitante foi preservada ao lado E pasta antiga não foi apagada em conflito!
        val conflicts = newDir.listFiles { _, name -> name.contains(".conflict.") }.orEmpty()
        assertEquals(1, conflicts.size)
        val archivedParsed = IndexParser.parse(conflicts[0].readText(Charsets.UTF_8))
        assertEquals(2L, archivedParsed.rev)
        assertNotNull(archivedParsed.nodes["/Antigo/legado.txt"])
        assertTrue(legacyDir.exists())
    }

    @Test
    fun indexParserSupportsBothLegacyAndTeleDriveAppHeadersAndUsesTeleDriveAsPrimary() {
        val indexJson = IndexEditor.newIndex()
        val legacyJson = indexJson.replace("\"teledrive\"", "\"xerife-teledisco\"")

        assertTrue(indexJson.contains("\"app\":\"teledrive\""))
        assertEquals(1L, IndexParser.parse(indexJson).rev)
        assertEquals(1L, IndexParser.parse(legacyJson).rev)
        assertEquals("TeleDrive", TdClient.MAIN_CHANNEL_TITLE)
    }
}
