package com.wuming.android.tv.utils

import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import com.wuming.tv.core.playback.ReceiveRate
import org.junit.Assert.*
import org.junit.Test

class TrafficTest : LifecycleOwner {
    override val lifecycle = LifecycleRegistry.createUnsafe(this)
    private val queue = mutableListOf<Pair<Runnable, Long>>()
    private val samples = mutableListOf<ReceiveRate>()
    private var clears = 0
    private val traffic = Traffic(
        lifecycle, { samples.add(it) }, { clears++ },
        { task, delay -> queue.add(task to delay) },
        { task -> queue.removeAll { it.first === task } },
    )

    @Test fun bufferingAlonePollsOnlyWhileVisibleAndRestartUsesFreshBaseline() {
        lifecycle.currentState = Lifecycle.State.CREATED
        traffic.show()
        assertTrue(queue.isEmpty())
        lifecycle.currentState = Lifecycle.State.STARTED
        traffic.show()
        assertEquals(0L, queue.single().second)
        queue.removeAt(0).first.run()
        assertEquals(1000L, queue.single().second)
        lifecycle.currentState = Lifecycle.State.CREATED
        assertTrue(queue.isEmpty())
        assertEquals(1, clears)
        lifecycle.currentState = Lifecycle.State.STARTED
        queue.removeAt(0).first.run()
        assertNotSame(samples.first(), samples.last())
        traffic.hide()
        assertTrue(queue.isEmpty())
        lifecycle.currentState = Lifecycle.State.CREATED
        lifecycle.currentState = Lifecycle.State.STARTED
        assertTrue(queue.isEmpty())
        assertEquals(2, clears)
    }

    @Test fun overlayKeepsSamplingAfterBufferingAndSharesOneTimer() {
        lifecycle.currentState = Lifecycle.State.STARTED
        traffic.show()
        queue.removeAt(0).first.run()
        traffic.setOverlayVisible(true)
        traffic.hide()
        traffic.setOverlayVisible(true)
        assertEquals(1000L, queue.single().second)
        queue.removeAt(0).first.run()
        assertSame(samples.first(), samples.last())
        assertEquals(0, clears)
        traffic.show()
        traffic.setOverlayVisible(false)
        assertEquals(1000L, queue.single().second)
        traffic.hide()
        assertTrue(queue.isEmpty())
        assertEquals(1, clears)
    }

    @Test fun overlayAloneRestartsWithFreshCountersAndStopsWhenHidden() {
        lifecycle.currentState = Lifecycle.State.CREATED
        traffic.setOverlayVisible(true)
        assertTrue(queue.isEmpty())
        lifecycle.currentState = Lifecycle.State.STARTED
        queue.removeAt(0).first.run()
        lifecycle.currentState = Lifecycle.State.CREATED
        assertTrue(queue.isEmpty())
        lifecycle.currentState = Lifecycle.State.STARTED
        queue.removeAt(0).first.run()
        assertNotSame(samples.first(), samples.last())
        traffic.setOverlayVisible(false)
        assertTrue(queue.isEmpty())
        assertEquals(2, clears)
    }

    @Test fun destructionRejectsLateDispatchAndNewRequests() {
        lifecycle.currentState = Lifecycle.State.STARTED
        traffic.show()
        val late = queue.single().first
        lifecycle.currentState = Lifecycle.State.DESTROYED
        late.run()
        traffic.show()
        assertTrue(samples.isEmpty())
        assertTrue(queue.isEmpty())
    }
}
