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
        repeat(2) { InstallerCache.removeInstalled(folder.root, 690) }
        assertFalse(old.exists())
        assertFalse(installed.exists())
        assertTrue(pending.exists() && nested.exists() && keep.all { it.exists() })
        InstallerCache.removeInstalled(folder.root, 691)
        assertFalse(pending.exists())
    }

    @Test fun skipsLinksAndMissingCaches() {
        val target = folder.newFile()
        val link = folder.root.resolve(InstallerCache.fileName(1, "b".repeat(64)))
        Files.createSymbolicLink(link.toPath(), target.toPath())
        InstallerCache.removeInstalled(folder.root.resolve("missing"), 1)
        InstallerCache.removeInstalled(folder.root, 1)
        assertTrue(target.exists() && Files.isSymbolicLink(link.toPath()))
    }
}
