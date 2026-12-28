package com.wuming.android.tv.ui

import android.widget.TextView
import com.github.catvod.utils.Prefers
import com.wuming.tv.core.design.TextRole
import com.wuming.android.tv.utils.ResUtil
import com.wuming.android.tv.utils.TextScale

/** TV information and clock share a 24 px baseline on a 1080-line display. */
object PlaybackTextSize {
    private const val KEY = "leanback_playback_text_percent"
    @JvmStatic fun percent(): Int = Prefers.getInt(KEY, 100).coerceIn(40, 160)
    @JvmStatic fun save(percent: Int) = Prefers.put(KEY, percent.coerceIn(40, 160))

    // Regression warning: use the full screen height even for letterboxed video. This is the
    // final pixel size. Stacking the old caption reductions made 1080p text only 8 px tall.
    internal fun pixels(height: Int, percent: Int): Float = height * (24f / 1080f) * percent / 100f

    @JvmStatic fun apply(info: TextView, clock: TextView) {
        val size = pixels(ResUtil.getScreenHeight(info.context), percent())
        // Use the same caption baseline as the global typography pass, never the last rendered size.
        val scale = size / TextScale.pixels(info, TextRole.CAPTION)
        ResUtil.applyPlayerOverlayScale(info, scale)
        ResUtil.applyPlayerOverlayScale(clock, scale)
    }

    @JvmStatic fun watchDisplay(info: TextView, clock: TextView) {
        // These activities handle screen changes without recreation. Ignore preview/video bounds.
        info.rootView.addOnLayoutChangeListener { _, _, top, _, bottom, _, oldTop, _, oldBottom ->
            if (bottom - top != oldBottom - oldTop) apply(info, clock)
        }
    }
}
