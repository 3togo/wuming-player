package com.wuming.tv.core.source.config

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.io.InputStream
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.StandardOpenOption.CREATE
import java.nio.file.StandardOpenOption.WRITE
import java.util.Base64

/** An edition supplies its own private directory. Player state lives outside this file. */
class SourceCatalogStore(private val file: Path) {
    enum class Mode { REPLACE, REPLACE_HIDE_BUILT_INS, APPEND, APPEND_UPDATE }

    data class Installed(val catalog: SourceCatalogPack, val showBuiltIns: Boolean)

    fun installed(): SourceCatalogPack? = state()?.catalog

    fun state(): Installed? {
        if (!Files.exists(file)) return null
        require(Files.size(file) <= MAX_STORED_BYTES) { "Invalid stored catalog size." }
        val bytes = Files.readAllBytes(file)
        val wrapper = JsonParser.parseString(bytes.toString(Charsets.UTF_8)).asJsonObject
        val hidden = wrapper.keySet() == setOf(HIDDEN_CATALOG)
        val payload = if (hidden) Base64.getDecoder().decode(wrapper.get(HIDDEN_CATALOG).asString) else bytes
        return Installed(SourceCatalogPack.read(payload.inputStream()).second, showBuiltIns = !hidden)
    }

    fun install(input: InputStream) = install(input, Mode.REPLACE)

    fun install(input: InputStream, mode: Mode) {
        val (incomingBytes, incoming) = SourceCatalogPack.read(input)
        synchronized(writeLock) {
            val directory = file.parent
            Files.createDirectories(directory)
            FileChannel.open(directory.resolve(".catalog.lock"), CREATE, WRITE).use { channel ->
                channel.lock().use {
                    val append = mode == Mode.APPEND || mode == Mode.APPEND_UPDATE
                    val previous = if (append) state() else null
                    val bytes = if (previous == null) incomingBytes
                        else previous.catalog.append(incoming, mode == Mode.APPEND_UPDATE) ?: return
                    val hideBuiltIns = mode == Mode.REPLACE_HIDE_BUILT_INS || previous?.showBuiltIns == false
                    write(if (hideBuiltIns) JsonObject().apply {
                        addProperty(HIDDEN_CATALOG, Base64.getEncoder().encodeToString(bytes))
                    }.toString().toByteArray(Charsets.UTF_8) else bytes)
                }
            }
        }
    }

    private fun write(bytes: ByteArray) {
        val pending = Files.createTempFile(file.parent, "source-catalog-", ".tmp")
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

    private companion object {
        const val HIDDEN_CATALOG = "catalogWithoutBuiltIns"
        const val MAX_STORED_BYTES = 700 * 1024L
        val writeLock = Any()
    }
}
