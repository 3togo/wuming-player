package com.wuming.tv.engine.bridge

import android.content.ContentProvider
import android.content.ContentValues
import android.content.res.AssetFileDescriptor
import android.database.Cursor
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.os.ParcelFileDescriptor
import com.wuming.tv.core.source.EngineCompanionProtocol as Protocol
import com.wuming.tv.core.source.NativeEngineConfiguration
import okhttp3.Call
import java.io.FileNotFoundException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/** Read-only, process-local leases. URLs, headers and account cookies are never placed in URIs. */
class EngineNetworkProvider : ContentProvider() {
    override fun onCreate() = true
    override fun openAssetFile(uri: Uri, mode: String): AssetFileDescriptor {
        if (mode != "r") throw FileNotFoundException("Read-only engine transport")
        val context = requireNotNull(context)
        val companion = Protocol.PACKAGE + if (context.packageName.endsWith(".verification")) ".verification" else ""
        val callers = context.packageManager.getPackagesForUid(Binder.getCallingUid()).orEmpty()
        if (companion !in callers || context.packageManager.checkSignatures(context.packageName, companion) != android.content.pm.PackageManager.SIGNATURE_MATCH) {
            throw SecurityException("Engine transport caller is not trusted")
        }
        val token = uri.pathSegments.singleOrNull() ?: throw FileNotFoundException("Invalid engine lease")
        val lease = leases[token] ?: throw FileNotFoundException("Engine lease expired")
        val call = lease.requests.newCall(lease.url)
        lease.add(call)
        val response = try { call.execute() } catch (failure: Exception) { lease.remove(call); throw FileNotFoundException("Engine download unavailable") }
        val body = response.body
        if (!response.isSuccessful || body.contentLength() > lease.limit) {
            response.close(); lease.remove(call)
            throw FileNotFoundException("Engine download unavailable")
        }
        val pipe = try { ParcelFileDescriptor.createReliablePipe() } catch (failure: Exception) {
            response.close(); lease.remove(call); throw failure
        }
        try { lease.add(pipe[1]) } catch (failure: Exception) {
            pipe.forEach { it.close() }; response.close(); lease.remove(call); throw failure
        }
        val metadata = Bundle().apply {
            putString("contentType", body.contentType()?.toString().orEmpty().take(1024))
            putLong("contentLength", body.contentLength())
        }
        try { transfers.execute {
            val output = ParcelFileDescriptor.AutoCloseOutputStream(pipe[1])
            try {
                response.use {
                    body.byteStream().use { input ->
                        val buffer = ByteArray(16384)
                        var total = 0L
                        while (true) {
                            val count = input.read(buffer)
                            if (count < 0) break
                            total += count
                            check(total <= lease.limit) { "Engine transfer is too large" }
                            output.write(buffer, 0, count)
                        }
                    }
                }
                output.close()
            } catch (_: Exception) {
                runCatching { pipe[1].closeWithError("Engine transfer failed") }
            } finally {
                runCatching { output.close() }
                lease.remove(call); lease.remove(pipe[1])
            }
        } } catch (_: RuntimeException) {
            pipe.forEach { runCatching { it.close() } }
            response.close(); lease.remove(call); lease.remove(pipe[1])
            throw FileNotFoundException("Engine transport is shutting down")
        }
        return AssetFileDescriptor(pipe[0], 0, AssetFileDescriptor.UNKNOWN_LENGTH, metadata)
    }
    override fun getType(uri: Uri) = "application/octet-stream"
    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = throw UnsupportedOperationException()
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = throw UnsupportedOperationException()
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = throw UnsupportedOperationException()

    fun interface Requests { fun newCall(url: String): Call }

    class Session internal constructor(private val entries: Map<String, Lease>) : AutoCloseable {
        val uris = entries.mapValues { (_, lease) -> lease.uri.toString() }
        override fun close() { entries.values.forEach { leases.remove(it.token); it.close() } }
    }
    internal class Lease(val url: String, val limit: Long, packageName: String, val requests: Requests) {
        val token = UUID.randomUUID().toString()
        val uri: Uri = Uri.parse("content://${packageName}.engine-network/$token")
        private val calls = mutableSetOf<Call>()
        private val pipes = mutableSetOf<ParcelFileDescriptor>()
        private var closed = false
        @Synchronized fun add(call: Call) { check(!closed); calls.add(call) }
        @Synchronized fun add(pipe: ParcelFileDescriptor) { check(!closed); pipes.add(pipe) }
        @Synchronized fun remove(call: Call) { calls.remove(call) }
        @Synchronized fun remove(pipe: ParcelFileDescriptor) { pipes.remove(pipe) }
        @Synchronized fun close() {
            closed = true
            calls.forEach { it.cancel() }
            pipes.forEach { runCatching { it.closeWithError("Engine request ended") } }
            calls.clear(); pipes.clear()
        }
    }
    companion object {
        private val leases = ConcurrentHashMap<String, Lease>()
        private val transfers = Executors.newFixedThreadPool(3)
        fun session(context: android.content.Context, command: Int, url: String, configuration: String, requests: Requests): Session {
            val urls = when {
                command == Protocol.PARSE && (url.startsWith("http://", true) || url.startsWith("https://", true)) -> listOf(url)
                command == Protocol.FETCH && url.startsWith("tvbus:", true) -> {
                    val config = NativeEngineConfiguration(configuration)
                    listOf("so", "name", "pass", "domain", "resp").map { config.raw(it) }
                }
                else -> emptyList()
            }.filter { it.startsWith("http://", true) || it.startsWith("https://", true) }.distinct()
            val entries = urls.associateWith {
                Lease(it, if (command == Protocol.PARSE) Protocol.MAX_TORRENT_BYTES else 64L * 1024 * 1024, context.packageName, requests).also { lease -> leases[lease.token] = lease }
            }
            return Session(entries)
        }
    }
}
