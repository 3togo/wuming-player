package com.wuming.tv.core.cache

import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

/** Publishes two immutable files and their metadata through a single atomic pointer. */
class VersionedFilePair(private val directory: Path) {
    data class Fileset(val directory: Path) {
        val source: Path get() = directory.resolve("source")
        val preview: Path get() = directory.resolve("preview")
    }

    class Snapshot internal constructor(val files: Fileset, val type: Int, private val release: () -> Unit) : AutoCloseable {
        private val closed = AtomicBoolean()

        override fun close() {
            if (closed.compareAndSet(false, true)) release()
        }
    }

    private val pointer = directory.resolve("current")
    private val readers = mutableMapOf<Path, Int>()

    fun stage(): Fileset = Fileset(Files.createTempDirectory(Files.createDirectories(directory), ".stage-"))

    @Synchronized
    fun publish(staged: Fileset, type: Int) {
        val name = staged.directory.fileName.toString()
        require(staged.directory.parent == directory && name.startsWith(".stage-"))
        require(Files.isRegularFile(staged.source) && Files.isRegularFile(staged.preview)) {
            "Both files must exist before publication"
        }
        val version = directory.resolve("version-" + UUID.randomUUID())
        val marker = Files.createTempFile(directory, ".current-", "")
        var installed = false
        try {
            Files.write(marker, "${version.fileName} $type\n".toByteArray(Charsets.UTF_8))
            Files.move(staged.directory, version, ATOMIC_MOVE)
            Files.move(marker, pointer, ATOMIC_MOVE, REPLACE_EXISTING)
            installed = true
            prune(version)
        } finally {
            runCatching { Files.deleteIfExists(marker) }
            if (!installed) version.toFile().deleteRecursively()
        }
    }

    @Synchronized
    fun open(): Snapshot? {
        val (version, type) = current() ?: return null
        val files = Fileset(version)
        if (!Files.isRegularFile(files.source) || !Files.isRegularFile(files.preview)) return null
        readers[version] = (readers[version] ?: 0) + 1
        return Snapshot(files, type) { release(version) }
    }

    private fun current(): Pair<Path, Int>? {
        val fields = try {
            String(Files.readAllBytes(pointer), Charsets.UTF_8).trim().split(' ', limit = 2)
        } catch (_: IOException) {
            return null
        }
        val name = fields.firstOrNull()?.takeIf { it.matches(VERSION_NAME) } ?: return null
        val type = fields.getOrNull(1)?.toIntOrNull() ?: return null
        return directory.resolve(name) to type
    }

    @Synchronized
    private fun release(version: Path) {
        val count = readers.getValue(version) - 1
        if (count == 0) {
            readers.remove(version)
            // Leave files alone if the pointer cannot be read. The next successful
            // publication can prune them without guessing which version is current.
            val active = current()?.first
            if (active != null && version != active) version.toFile().deleteRecursively()
        } else {
            readers[version] = count
        }
    }

    private fun prune(active: Path) {
        runCatching {
            Files.newDirectoryStream(directory, "version-*").use { versions ->
                for (version in versions) {
                    if (version != active && version !in readers && version.fileName.toString().matches(VERSION_NAME)) {
                        version.toFile().deleteRecursively()
                    }
                }
            }
        }
    }

    private companion object {
        val VERSION_NAME = Regex("version-[0-9a-f-]{36}")
    }
}
