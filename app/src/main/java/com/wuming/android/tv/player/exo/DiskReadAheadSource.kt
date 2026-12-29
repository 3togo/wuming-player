package com.wuming.android.tv.player.exo

import android.net.NetworkCapabilities
import android.net.Uri
import android.os.SystemClock
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import com.wuming.android.tv.App
import com.wuming.android.tv.setting.AppSettings
import com.wuming.android.tv.setting.PlayerSettings
import com.wuming.android.tv.utils.PlatformCapabilities
import com.wuming.android.tv.utils.VideoNetworkPolicy
import com.wuming.tv.core.playback.DiskReadAhead
import com.wuming.tv.core.playback.DiskReadAheadPolicy
import java.io.File
import java.io.InputStream

/** Only used on a runtime-cache miss, behind the explicit offline store. */
internal class DiskReadAheadSource @JvmOverloads constructor(
    private val factory: DataSource.Factory,
    private val directory: File = App.get().cacheDir,
    private val permitted: () -> Boolean = ::enabled,
    private val health: PlaybackHealthMonitor? = null,
) : DataSource {
    constructor(factory: DataSource.Factory, monitor: PlaybackHealthMonitor) : this(factory, health = monitor)

    private val listeners = mutableSetOf<TransferListener>()
    private var input: InputStream? = null
    private var direct: DataSource? = null
    private var request: DataSpec? = null
    private var delivered = 0L
    private var headers: Map<String, List<String>> = emptyMap()
    private var location: Uri? = null

    override fun addTransferListener(listener: TransferListener) {
        if (listeners.add(listener)) direct?.addTransferListener(listener)
    }

    override fun open(dataSpec: DataSpec): Long {
        close()
        request = dataSpec
        delivered = 0
        return start(dataSpec, true)
    }

    private fun start(spec: DataSpec, ahead: Boolean): Long {
        // A retiring worker must never close the next seek's source.
        val source = factory.createDataSource()
        direct = source
        listeners.forEach(source::addTransferListener)
        if (ahead && source is ParallelRangeDataSource) source.checkDiskEligibilityOnProbe()
        val length = source.open(spec)
        if (!ahead || source !is ParallelRangeDataSource || !source.canReadAhead()) return length
        location = source.uri ?: spec.uri
        headers = source.responseHeaders
        val stream = object : InputStream() {
            override fun read(): Int = error("Bulk reads only")
            override fun read(b: ByteArray, off: Int, len: Int) = source.read(b, off, len)
            override fun close() = source.close()
        }
        val policy = DiskReadAheadPolicy(SystemClock::elapsedRealtime) { health?.lastRebufferMs ?: 0L }
        val wrapped = DiskReadAhead.open(stream, length, directory, policy, permitted)
        if (wrapped !== stream) {
            if (!policy.activated) source.enableRangeReserve(policy) {
                try { permitted() } catch (_: RuntimeException) { false }
            }
            input = wrapped
            direct = null
        }
        return length
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        val active = input ?: return checkNotNull(direct).read(buffer, offset, length)
        try {
            return active.read(buffer, offset, length).also { if (it > 0) delivered += it }
        } catch (_: DiskReadAhead.StorageFailure) {
            val remaining = checkNotNull(request).subrange(delivered)
            close()
            start(remaining, false)
            return checkNotNull(direct).read(buffer, offset, length)
        }
    }

    override fun getUri(): Uri? = direct?.uri ?: location
    override fun getResponseHeaders(): Map<String, List<String>> = direct?.responseHeaders ?: headers

    override fun close() {
        val stream = input
        val source = direct
        request = null
        input = null
        direct = null
        headers = emptyMap()
        location = null
        if (stream != null) stream.close() else source?.close()
    }

    companion object {
        @JvmStatic fun available(): Boolean =
            enabled() && DiskReadAhead.capacityBytes(App.get().cacheDir.usableSpace) > 0

        private fun enabled(): Boolean {
            if (!PlayerSettings.diskReadAhead || AppSettings.isIncognito()) return false
            val caps = PlatformCapabilities.activeNetworkCapabilities(App.get()) ?: return false
            return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) &&
                !caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) && VideoNetworkPolicy.isAllowed()
        }
    }
}
