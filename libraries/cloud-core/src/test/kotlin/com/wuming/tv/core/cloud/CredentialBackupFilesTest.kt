package com.wuming.tv.core.cloud

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import com.wuming.tv.core.cloud.CredentialBackupFiles.Entry

class CredentialBackupFilesTest {

    @Test
    fun suggestedFilenameCarriesTimestampAndEnvelopeSuffix() {
        val name = CredentialBackupFiles.suggestFilename(0L)
        assertTrue(name.startsWith("無名-credentials-"))
        assertTrue(name.endsWith(CredentialBackupFiles.FILE_SUFFIX))
        assertTrue(name.matches(Regex("無名-credentials-[0-9]{8}-[0-9]{6}\\.tvbox-credentials\\.json")))
        assertFalse(CredentialBackupFiles.suggestFilename(0L) == CredentialBackupFiles.suggestFilename(1_000L))
    }

    @Test
    fun onlyEnvelopeFilesCountAsCredentialBackups() {
        assertTrue(CredentialBackupFiles.isBackupFileName("無名-credentials-20261007-101112.tvbox-credentials.json"))
        assertTrue(CredentialBackupFiles.isBackupFileName("tvbox-accounts-20261007-101112.tvbox-credentials.json"))
        assertFalse(CredentialBackupFiles.isBackupFileName("config.json"))
        assertFalse(CredentialBackupFiles.isBackupFileName(null))
    }

    @Test
    fun truncatedAndUnreadableCopiesAreTooSmall() {
        assertTrue(CredentialBackupFiles.isTooSmall(0L))
        assertTrue(CredentialBackupFiles.isTooSmall(CredentialBackupFiles.MIN_FILE_BYTES - 1))
        assertFalse(CredentialBackupFiles.isTooSmall(CredentialBackupFiles.MIN_FILE_BYTES))
        assertFalse(CredentialBackupFiles.isTooSmall(1024L))
    }

    @Test
    fun legacyCopiesMoveOnlyWhileTheirNameIsFree() {
        val size = CredentialBackupFiles.MIN_FILE_BYTES
        assertEquals(LegacyCredentialBackupAction.MOVE, CredentialBackupFiles.relocation(size, false))
        assertEquals(LegacyCredentialBackupAction.DISCARD, CredentialBackupFiles.relocation(size, true))
        assertEquals(LegacyCredentialBackupAction.DISCARD, CredentialBackupFiles.relocation(0L, false))
    }

    @Test fun directFolderGrantNeverCreatesNestedCredentials() {
        assertEquals("chosen", CredentialBackupFiles.directory("chosen", "credentials",
            { error("unneeded listing") }, { _, _ -> error("nested directory") }))
    }

    @Test fun parentGrantCreatesOnceAndReusesTheSameDirectoryForRestore() {
        val entries = mutableListOf<Entry<String>>()
        repeat(2) {
            val folder = CredentialBackupFiles.directory("parent", "無名", { entries }) { root, name ->
                entries.add(Entry("$root/$name", name, true))
                entries.single().location
            }
            assertEquals("parent/credentials", folder)
        }
        assertEquals(1, entries.size)
    }

    @Test(expected = IllegalArgumentException::class)
    fun aFileNamedCredentialsIsNeverOverwritten() {
        CredentialBackupFiles.directory("parent", "無名", { listOf(Entry("file", "credentials", false)) },
            { _, _ -> error("would overwrite") })
    }

    @Test fun restoreListsBothScopesNewestFirstAndSkipsUnusableFiles() {
        val account = Entry("a", CredentialBackupScope.APP_ACCOUNTS.suggestFilename(), false, 2, 2048)
        val qr = Entry("b", CredentialBackupScope.AI_DRAMA_QR.suggestFilename(), false, 5)
        val entries = listOf(account, qr, qr.copy(size = 0), qr.copy(directory = true), qr.copy(name = "other.json"))
        assertEquals(listOf(qr, account), CredentialBackupFiles.newestFirst(entries))
    }
}
