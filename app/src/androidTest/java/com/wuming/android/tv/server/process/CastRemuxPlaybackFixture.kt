package com.wuming.android.tv.server.process

import android.os.SystemClock
import android.view.ViewGroup
import androidx.media3.common.Player
import com.wuming.android.tv.player.exo.ExoUtil
import com.wuming.android.tv.player.engine.PlayerEngine
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import androidx.test.core.app.ActivityScenario
import com.wuming.android.tv.ui.activity.MemoryTestActivity
import org.junit.Assert.*
import java.io.File

/** Counts decoded, rendered frames from the actual remuxed file on the device. */
object CastRemuxPlaybackFixture {
    @JvmStatic fun verify(file: File) {
        var player: ExoPlayer? = null
        var view: PlayerView? = null
        ActivityScenario.launch(MemoryTestActivity::class.java).use { scenario ->
            try {
                scenario.onActivity { activity ->
                    val surface = PlayerView(activity)
                    activity.findViewById<ViewGroup>(android.R.id.custom).addView(surface,
                        ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
                    view = surface
                    val engine = ExoUtil.buildPlayer(PlayerEngine.HARD, object : Player.Listener {})
                    player = engine
                    surface.player = engine
                    engine.volume = 0f
                    engine.setMediaItem(MediaItem.fromUri(android.net.Uri.fromFile(file)))
                    engine.prepare()
                    engine.play()
                }
                val deadline = SystemClock.elapsedRealtime() + 15000
                var frames = 0
                var progress = 0L
                while (SystemClock.elapsedRealtime() < deadline && (frames < 15 || progress < 2000)) {
                    scenario.onActivity {
                        val engine = player!!
                        engine.playerError?.let { throw AssertionError("Remuxed MP4 must decode", it) }
                        engine.videoDecoderCounters?.let { counters -> counters.ensureUpdated(); frames = counters.renderedOutputBufferCount }
                        progress = engine.currentPosition
                    }
                    SystemClock.sleep(100)
                }
                assertTrue("Remuxed MP4 must render video: $frames", frames >= 15)
                assertTrue("Remuxed MP4 must advance: $progress", progress >= 2000)
            } finally {
                scenario.onActivity { view?.player = null; player?.release() }
            }
        }
    }
}
