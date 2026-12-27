package com.wuming.android.tv.ui.base

import android.view.View
import android.widget.TextView
import com.wuming.android.tv.databinding.ActivityLiveBinding
import com.wuming.android.tv.player.PlayerManager
import com.wuming.android.tv.setting.PlayerSettings
import com.wuming.android.tv.utils.Clock

class LivePlaybackResources(
    owner: Any?,
    clockView: TextView?,
    videoClockView: TextView?,
) {
    companion object {
        @JvmStatic fun renderOverlay(binding: ActivityLiveBinding, player: PlayerManager?) {
            val showInfo = player != null && PlayerSettings.showVideoInfo()
            if (player != null && showInfo) {
                binding.videoInfo.text = PlaybackOverlayState.join(
                    player.getSizeText(), player.getCodecInfo(), player.getDecodeText(),
                    binding.progress.traffic.text.toString(),
                )
            }
            binding.videoInfo.visibility = if (showInfo) View.VISIBLE else View.GONE
            binding.videoClock.visibility =
                if (player != null && PlayerSettings.showVideoClock()) View.VISIBLE else View.GONE
        }
    }

    private val playerHandler = LivePlayerHandler(owner)
    private val clock = if (clockView == null) null else Clock.create(clockView)
    private val videoClock = Clock.create(videoClockView).format("HH:mm")

    fun playerHandler(): LivePlayerHandler = playerHandler

    fun clock(): Clock? = clock

    fun videoClock(): Clock = videoClock

    fun release() {
        clock?.release()
        videoClock.release()
        playerHandler.release()
    }
}
