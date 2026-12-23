package com.wuming.tv.engine.bridge

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.*
import com.wuming.tv.core.source.EngineCompanionProtocol as Protocol
import java.io.IOException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** Signed, explicitly bound IPC. Blocking operations are only permitted on worker threads. */
class EngineClient(context: Context, verification: Boolean) {
    private val context = context.applicationContext
    private val companionPackage = Protocol.packageName(verification)
    private val lock = Any()
    private val nextId = AtomicInteger()
    private val pending = ConcurrentHashMap<Int, CompletableFuture<String>>()
    private val callbackThread = HandlerThread("engine-replies").apply { start() }
    private val replies = Messenger(Handler(callbackThread.looper) { message ->
        val request = pending.remove(message.arg1)
        if (message.arg2 == Protocol.FAILED) request?.completeExceptionally(IOException("Private engine operation failed"))
        else if (message.arg2 == Protocol.RESTART) request?.completeExceptionally(RestartRequired())
        else if (message.arg2 == Protocol.ARM32_REQUIRED) request?.completeExceptionally(IOException("This source requires the ARM32 private engine companion"))
        else if (message.arg2 == Protocol.PERMISSION_REQUIRED) request?.completeExceptionally(PermissionRequired())
        else {
            val result = message.data.getString("result").orEmpty()
            if (result.toByteArray(Charsets.UTF_8).size > Protocol.MAX_REPLY) {
                request?.completeExceptionally(IOException("Private engine reply is too large"))
            } else request?.complete(result)
        }
        true
    })
    private var connection: Connection? = null

    fun available(): Boolean = try {
        val info = context.packageManager.getServiceInfo(ComponentName(companionPackage, Protocol.SERVICE_CLASS), 0)
        info.enabled && info.exported && info.permission == "$companionPackage.permission.BIND" &&
            context.packageManager.checkSignatures(context.packageName, companionPackage) == PackageManager.SIGNATURE_MATCH
    } catch (_: PackageManager.NameNotFoundException) { false }

    fun request(command: Int, url: String = "", configuration: String = "", torrent: ParcelFileDescriptor? = null, downloads: Map<String, String> = emptyMap(), catalogCode: Long = 0): String {
        check(Looper.myLooper() != Looper.getMainLooper()) { "Engine requests must run off the main thread" }
        if (command == Protocol.FETCH || command == Protocol.PARSE) Protocol.validate(url, configuration)
        try {
            repeat(2) { attempt ->
                val target = connect()
                val id = nextId.updateAndGet { if (it == Int.MAX_VALUE) 1 else it + 1 }
                val reply = CompletableFuture<String>()
                pending[id] = reply
                try {
                    (target.remote ?: throw IOException("Private engine disconnected")).send(message(command, id, url, configuration, torrent, downloads, catalogCode))
                    return reply.get(if (command == Protocol.UPDATE_CATALOG) 120 else 30, TimeUnit.SECONDS)
                } catch (failure: ExecutionException) {
                    if (failure.cause is RestartRequired && attempt == 0) {
                        if (!target.dead.await(3, TimeUnit.SECONDS)) throw IOException("Private engine did not restart")
                    } else throw (failure.cause as? IOException ?: IOException("Private engine operation failed", failure.cause))
                } finally {
                    pending.remove(id)
                    if (!reply.isDone) runCatching { target.remote?.send(message(Protocol.CANCEL, id, "", "")) }
                }
            }
            throw IOException("Private engine could not restart")
        } catch (failure: InterruptedException) {
            Thread.currentThread().interrupt()
            throw java.io.InterruptedIOException("Private engine request interrupted").apply { initCause(failure) }
        } catch (failure: java.util.concurrent.TimeoutException) {
            throw java.net.SocketTimeoutException("Private engine request timed out").apply { initCause(failure) }
        } catch (failure: RemoteException) {
            throw IOException("Private engine disconnected", failure)
        }
    }

    private class RestartRequired : IOException()
    class PermissionRequired : IOException("Allow Nearby devices access for the private engine companion, then retry playback")
    fun permissionIntent(): Intent = Intent().setComponent(ComponentName(companionPackage, Protocol.PERMISSION_ACTIVITY))

    /** Does not bind, wait or perform disk/native work on the UI thread. */
    fun stop() = sendIfConnected(Protocol.STOP)

    fun close() {
        sendIfConnected(Protocol.CLOSE)
        val old = synchronized(lock) { connection.also { connection = null } }
        old?.let { runCatching { context.unbindService(it) } }
        failPending()
    }

    fun dispose() { close(); callbackThread.quitSafely() }

    private fun sendIfConnected(command: Int) {
        val target = synchronized(lock) { connection?.remote } ?: return
        runCatching { target.send(message(command, 0, "", "")) }
    }

    private fun message(command: Int, id: Int, url: String, configuration: String, torrent: ParcelFileDescriptor? = null, downloads: Map<String, String> = emptyMap(), catalogCode: Long = 0) = Message.obtain().apply {
        what = command
        arg1 = id
        replyTo = replies
        data = Bundle().apply {
            putInt("version", Protocol.VERSION)
            putLong("catalogCode", catalogCode)
            putString("url", url)
            putString("configuration", configuration)
            if (torrent != null) putParcelable("torrent", torrent)
            putBundle("downloads", Bundle().apply { downloads.forEach { (url, uri) -> putString(url, uri) } })
        }
    }

    private fun connect(): Connection {
        if (!available()) throw IOException("Install the matching signed private engine companion")
        val current = synchronized(lock) {
            connection ?: Connection().also {
                connection = it
                if (!context.bindService(Intent().setComponent(ComponentName(companionPackage, Protocol.SERVICE_CLASS)),
                        it, Context.BIND_AUTO_CREATE or Context.BIND_IMPORTANT or
                            (if (Build.VERSION.SDK_INT >= 29) Context.BIND_INCLUDE_CAPABILITIES else 0))) {
                    connection = null
                    throw IOException("Private engine companion could not be bound")
                }
            }
        }
        if (!current.ready.await(5, TimeUnit.SECONDS)) {
            close()
            throw IOException("Private engine companion did not connect")
        }
        if (current.remote == null) throw IOException("Private engine companion disconnected")
        return current
    }

    private fun failPending() {
        pending.values.forEach { it.completeExceptionally(IOException("Private engine companion disconnected")) }
        pending.clear()
    }

    private inner class Connection : ServiceConnection {
        val ready = CountDownLatch(1)
        val dead = CountDownLatch(1)
        @Volatile var remote: Messenger? = null
        override fun onServiceConnected(name: ComponentName, service: IBinder) {
            synchronized(lock) {
                if (connection === this) remote = Messenger(service)
            }
            ready.countDown()
        }
        override fun onServiceDisconnected(name: ComponentName) { disconnected() }
        override fun onBindingDied(name: ComponentName) { disconnected() }
        override fun onNullBinding(name: ComponentName) { disconnected() }
        private fun disconnected() {
            val wasCurrent = synchronized(lock) {
                val selected = connection === this
                if (selected) connection = null
                remote = null
                selected
            }
            ready.countDown()
            dead.countDown()
            runCatching { context.unbindService(this) }
            if (wasCurrent) failPending()
        }
    }
    companion object {
        /** Opens only the matching, signature-protected private updater. Does not bind a service. */
        @JvmStatic fun hasUpdateScreen(context: Context, verification: Boolean): Boolean = try {
            val pkg = Protocol.packageName(verification)
            val info = context.packageManager.getActivityInfo(ComponentName(pkg, Protocol.UPDATE_ACTIVITY), 0)
            info.enabled && info.exported && info.permission == "$pkg.permission.BIND" &&
                context.packageManager.checkSignatures(context.packageName, pkg) == PackageManager.SIGNATURE_MATCH
        } catch (_: PackageManager.NameNotFoundException) { false }
          catch (_: SecurityException) { false }

        @JvmStatic fun openUpdates(activity: android.app.Activity, verification: Boolean): Boolean = try {
            if (!hasUpdateScreen(activity, verification)) false
            else {
                activity.startActivity(Intent().setComponent(ComponentName(Protocol.packageName(verification), Protocol.UPDATE_ACTIVITY)))
                true
            }
        } catch (_: android.content.ActivityNotFoundException) { false }
          catch (_: SecurityException) { false }
    }
}
