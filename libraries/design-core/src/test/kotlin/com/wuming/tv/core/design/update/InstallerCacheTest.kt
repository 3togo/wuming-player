package com.wuming.tv.core.design.update

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.nio.file.Files

class InstallerCacheTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun removesOnlyInstalledPlayerCopiesAndCanRunAgain() {
        val hash = "a".repeat(64)
        val old = folder.newFile(InstallerCache.fileName(689, hash))
        val installed = folder.newFile("update-690-$hash.apk")
        val pending = folder.newFile(InstallerCache.fileName(691, hash))
        val keep = listOf("update.apk", "update-controls-fixture.apk", "update-690-bad.apk",
            "update-690-$hash.apk.part", "update-999999999999-$hash.apk", "update-0-$hash.apk")
            .map { folder.newFile(it) }
        val directory = folder.newFolder(InstallerCache.fileName(666, hash))
        val nested = directory.resolve(old.name).apply { createNewFile() }
        repeat(2) { InstallerCache.cleanOnStartup(folder.root, 690, 0) }
        assertFalse(old.exists())
        assertFalse(installed.exists())
        assertTrue(pending.exists() && nested.exists() && keep.all { it.exists() })
        InstallerCache.cleanOnStartup(folder.root, 691, 0)
        assertFalse(pending.exists())
    }

    @Test fun removesInterruptedStagingFilesButKeepsCurrentDownloads() {
        val patch = folder.newFile("player-1234567890123456780.wmd")
        val apk = folder.newFile("player-1234567890123456781.apk")
        val other = folder.newFile("player-fixture.apk")
        val active = folder.newFile("player-1234567890123456789.wmd")
        for (file in listOf(patch, apk, other)) assertTrue(file.setLastModified(10000))
        InstallerCache.cleanOnStartup(folder.root, 691, active.lastModified())
        assertFalse(patch.exists())
        assertFalse(apk.exists())
        assertTrue(other.exists() && active.exists())
    }

    @Test fun skipsLinksAndMissingCaches() {
        val target = folder.newFile()
        val link = folder.root.resolve(InstallerCache.fileName(1, "b".repeat(64)))
        Files.createSymbolicLink(link.toPath(), target.toPath())
        InstallerCache.cleanOnStartup(folder.root.resolve("missing"), 1, 0)
        InstallerCache.cleanOnStartup(folder.root, 1, 0)
        assertTrue(target.exists() && Files.isSymbolicLink(link.toPath()))
    }
}
