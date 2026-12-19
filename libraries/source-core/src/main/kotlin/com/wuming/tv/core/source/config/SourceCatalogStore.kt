package com.wuming.tv.core.source.config

import java.io.InputStream
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING

/** An edition supplies its own private directory. Player state lives outside this file. */
class SourceCatalogStore(private val file: Path) {
    fun installed(): SourceCatalogPack? = if (Files.exists(file)) {
        Files.newInputStream(file).use { SourceCatalogPack.read(it).second }
    } else null

    fun install(input: InputStream) {
        val (bytes, _) = SourceCatalogPack.read(input)
        val directory = file.parent
        Files.createDirectories(directory)
        val pending = Files.createTempFile(directory, "source-catalog-", ".tmp")
        try {
            pending.toFile().outputStream().use { stream ->
                stream.write(bytes)
                stream.fd.sync()
            }
            Files.move(pending, file, ATOMIC_MOVE, REPLACE_EXISTING)
        } finally {
            Files.deleteIfExists(pending)
        }
    }
}
