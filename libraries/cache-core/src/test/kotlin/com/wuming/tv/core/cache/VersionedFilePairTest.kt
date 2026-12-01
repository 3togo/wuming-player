package com.wuming.tv.core.cache

import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class VersionedFilePairTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun incompleteReplacementLeavesTheActivePairAndTypeIntact() {
        val store = VersionedFilePair(temporary.root.toPath())
        publish(store, "old")
        val incomplete = store.stage()
        Files.write(incomplete.source, byteArrayOf(5))
        val rejection = runCatching { store.publish(incomplete, 2) }
        assertTrue(rejection.exceptionOrNull() is IllegalArgumentException)
        store.open()!!.use { current ->
            assertEquals(1, current.type)
            assertEquals("old-source", Files.readString(current.files.source))
            assertEquals("old-preview", Files.readString(current.files.preview))
        }
    }

    @Test fun replacementKeepsBothOldFilesAvailableToAnActiveReader() {
        val directory = temporary.root.toPath()
        val store = VersionedFilePair(directory)
        publish(store, "old")
        lateinit var previous: VersionedFilePair.Fileset
        store.open()!!.use { old ->
            previous = old.files
            publish(store, "new")
            VersionedFilePair(directory).open()!!.use { current ->
                assertEquals("new-source", Files.readString(current.files.source))
                assertEquals("new-preview", Files.readString(current.files.preview))
            }
            assertEquals("old-source", Files.readString(previous.source))
            assertEquals("old-preview", Files.readString(previous.preview))
        }
        assertFalse(Files.exists(previous.directory))
    }

    private fun publish(store: VersionedFilePair, name: String) {
        val staged = store.stage()
        Files.writeString(staged.source, "$name-source")
        Files.writeString(staged.preview, "$name-preview")
        store.publish(staged, 1)
    }
}
