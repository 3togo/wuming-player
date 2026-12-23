package com.wuming.tv.core.design.update

import com.wuming.tv.core.base.Digests
import net.lingala.zip4j.ZipFile
import net.lingala.zip4j.model.ZipParameters
import net.lingala.zip4j.model.enums.EncryptionMethod
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException

class EncryptedUpdateArchiveTest {
    @get:Rule val temp = TemporaryFolder()
    private val password = "fixture-password".toCharArray()
    private val bytes = "fixture APK contents".toByteArray()
    private fun archive(name: String = "companion.apk", encrypted: Boolean = true, extra: Boolean = false): Pair<File, EncryptedSdkUpdate> {
        val apk = temp.newFile(); apk.writeBytes(bytes)
        val archive = File(temp.newFolder(), "update.zip")
        ZipFile(archive, password).use { zip ->
            val parameters = ZipParameters().apply {
                fileNameInZip = name; isEncryptFiles = encrypted
                if (encrypted) encryptionMethod = EncryptionMethod.AES
            }
            zip.addFile(apk, parameters)
            if (extra) { parameters.fileNameInZip = "extra.apk"; zip.addFile(apk, parameters) }
        }
        val url = "https://github.com/3togo/wuming-player/releases/download/v/sdk.zip"
        val update = EncryptedSdkUpdate(UpdateArtifact(2, "SDK", "", url, Digests.sha256Hex(bytes),
            "a".repeat(64), "fixture.verification", listOf(url,
                "https://github.com/3togo/TV-updates/releases/download/v/sdk.zip")),
            archive.inputStream().use { Digests.sha256Hex(it) }, archive.length(), bytes.size.toLong(), "fixture-key")
        return archive to update
    }
    @Test fun decryptsOneApkAndPreservesTheExactOriginalBytes() {
        val (archive, update) = archive()
        val result = temp.newFile()
        EncryptedUpdateArchive.extract(archive, result, update, password)
        assertArrayEquals(bytes, result.readBytes())
    }
    @Test fun decryptsCatalogThroughTheSameBoundedTransferAndRechecksCachedBytes() {
        val (archive, sdk) = archive(name = "catalog.json")
        val catalog = EncryptedCatalogUpdate(7, sdk.archiveSha256, sdk.archiveSize,
            sdk.apk.sha256, sdk.apkSize, sdk.apk.urls, sdk.keyId)
        var requests = 0
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            requests++
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("fixture")
                .body(archive.readBytes().toResponseBody()).build()
        }.build()
        val directory = temp.newFolder()
        EncryptedUpdateTransfer(client).use { transfer ->
            val file = transfer.prepareCatalog(catalog, directory, password) { assertArrayEquals(bytes, it.readBytes()) }
            assertArrayEquals(bytes, file.readBytes())
            transfer.prepareCatalog(catalog, directory, password) {}
            assertEquals(1, requests)
            file.writeText("damaged cache")
            assertArrayEquals(bytes, transfer.prepareCatalog(catalog, directory, password) {}.readBytes())
            assertEquals(2, requests)
        }
    }
    @Test fun readsTheSevenZipPublicationFormat() {
        val executable = File(System.getenv("WUMING_SEVENZIP") ?: "/usr/bin/7z")
        org.junit.Assume.assumeTrue("7-Zip publication interoperability requires 7z", executable.canExecute())
        val folder = temp.newFolder()
        File(folder, "companion.apk").writeBytes(bytes)
        val archive = File(folder, "published.zip")
        val process = ProcessBuilder(executable.path, "a", "-tzip", "-mem=AES256", "-p", archive.path, "companion.apk")
            .directory(folder).redirectErrorStream(true).start()
        process.outputStream.bufferedWriter().use { it.write(String(password) + "\n" + String(password) + "\n") }
        assertTrue(process.waitFor(30, java.util.concurrent.TimeUnit.SECONDS))
        assertEquals(0, process.exitValue())
        val (_, fixture) = archive()
        val update = fixture.copy(archiveSha256 = archive.inputStream().use { Digests.sha256Hex(it) }, archiveSize = archive.length())
        val result = File(folder, "verified.apk")
        EncryptedUpdateArchive.extract(archive, result, update, password)
        assertArrayEquals(bytes, result.readBytes())
    }
    @Test fun wrongPasswordAndAlteredMetadataNeverLeaveADecryptedFile() {
        val (archive, update) = archive()
        for ((candidate, key) in listOf(update to "wrong".toCharArray(), update.copy(apk = update.apk.copy(sha256 = "b".repeat(64))) to password,
            update.copy(apkSize = bytes.size + 1L) to password)) {
            val result = File(temp.newFolder(), "result.apk")
            assertThrows(Exception::class.java) { EncryptedUpdateArchive.extract(archive, result, candidate, key) }
            assertFalse(result.exists())
        }
    }
    @Test fun refusesPlaintextArchivesExtraEntriesAndArchivePaths() {
        for ((archive, update) in listOf(archive(encrypted = false), archive(extra = true), archive(name = "other.apk"))) {
            val output = File(temp.newFolder(), "result.apk")
            assertThrows(IllegalArgumentException::class.java) { EncryptedUpdateArchive.extract(archive, output, update, password) }
            assertFalse(output.exists())
        }
    }
    @Test fun archiveChecksumIsVerifiedBeforeOpeningThePayload() {
        val (archive, update) = archive(); archive.appendBytes(byteArrayOf(1))
        val output = File(temp.newFolder(), "result.apk")
        assertThrows(IllegalArgumentException::class.java) { EncryptedUpdateArchive.extract(archive, output, update, password) }
        assertFalse(output.exists())
    }
    @Test fun aFailedMirrorDoesNotPreventAValidVerifiedDownload() {
        val (archive, update) = archive()
        var attempts = 0; var verifications = 0
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            attempts++
            val body = if (chain.request().url.toString() == update.apk.url) "bad".toByteArray() else archive.readBytes()
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("fixture").body(body.toResponseBody()).build()
        }.build()
        EncryptedUpdateTransfer(client).use { transfer ->
            val result = transfer.prepare(update, temp.newFolder(), password, { file, _ ->
                verifications++; assertArrayEquals(bytes, file.readBytes())
            }, {})
            assertArrayEquals(bytes, result.readBytes())
        }
        assertEquals(2, attempts); assertEquals(1, verifications)
    }
    @Test fun cancelledTransferAndRejectedApkCannotProduceAnInstallableResult() {
        val (archive, update) = archive()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("fixture")
                .body(archive.readBytes().toResponseBody()).build()
        }.build()
        val folder = temp.newFolder()
        EncryptedUpdateTransfer(client).use { transfer ->
            assertThrows(IOException::class.java) { transfer.prepare(update, folder, password, { _, _ -> throw IOException("rejected signer") }, {}) }
        }
        assertTrue(folder.listFiles()!!.isEmpty())
        val transfer = EncryptedUpdateTransfer(client); transfer.close()
        assertThrows(InterruptedIOException::class.java) { transfer.prepare(update, folder, password, { _, _ -> }, {}) }
    }
}
