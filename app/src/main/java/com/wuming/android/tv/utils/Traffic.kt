package com.wuming.android.tv.utils

import android.net.TrafficStats
import android.os.Process
import android.os.SystemClock
import android.view.View
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import com.wuming.android.tv.App
import com.wuming.android.tv.databinding.ViewProgressBinding
import com.wuming.tv.core.playback.ReceiveRate
import java.util.Locale

/** The buffering indicator and TV information row share one receive-rate sample per second. */
class Traffic internal constructor(
    private val lifecycle: Lifecycle,
    private val render: (ReceiveRate) -> Unit,
    private val clear: () -> Unit,
    private val post: (Runnable, Long) -> Unit,
    private val remove: (Runnable) -> Unit,
) : DefaultLifecycleObserver, Runnable {
    private var buffering = false
    private var overlayVisible = false
    private var rate: ReceiveRate? = null

    init {
        lifecycle.addObserver(this)
    }

    constructor(owner: LifecycleOwner, progress: ViewProgressBinding, refresh: Runnable?) : this(
        owner.lifecycle,
        { rate ->
            val bytes = TrafficStats.getUidRxBytes(Process.myUid())
            if (bytes != TrafficStats.UNSUPPORTED.toLong()) {
                progress.traffic.text = rate.sample(bytes, SystemClock.elapsedRealtime(), Locale.getDefault())
                progress.traffic.visibility = View.VISIBLE
            }
            refresh?.run()
        },
        {
            progress.traffic.text = ""
            progress.traffic.visibility = View.GONE
        },
        { task, delay -> App.post(task, delay) },
        { App.removeCallbacks(it) },
    )

    fun show() {
        buffering = true
        updatePolling()
    }

    fun hide() {
        // Regression warning: only the spinner is hiding. Calling stop() here cleared the
        // TV status bar's download rate as soon as playback began. Keep its sample history.
        buffering = false
        updatePolling()
    }

    fun setOverlayVisible(visible: Boolean) {
        overlayVisible = visible
        updatePolling()
    }

    private fun updatePolling() {
        if ((buffering || overlayVisible) && lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
            start()
        } else {
            stop()
        }
    }

    override fun onStart(owner: LifecycleOwner) = updatePolling()

    override fun onStop(owner: LifecycleOwner) = stop()

    override fun onDestroy(owner: LifecycleOwner) = stop()

    private fun start() {
        if (rate != null) return
        rate = ReceiveRate()
        post(this, 0)
    }

    private fun stop() {
        if (rate == null) return
        rate = null
        remove(this)
        clear()
    }

    override fun run() {
        val current = rate ?: return
        render(current)
        if (rate === current) post(this, 1000)
    }
}
