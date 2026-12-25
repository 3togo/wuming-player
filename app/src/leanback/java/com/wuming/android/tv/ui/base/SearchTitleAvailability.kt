package com.wuming.android.tv.ui.base

import android.view.View
import com.wuming.android.tv.api.DetailPlaybackAvailability
import com.wuming.android.tv.bean.Vod

internal fun View.bindSearchTitleAvailability(vod: Vod) {
    val available = !DetailPlaybackAvailability.isKnownEmpty(vod)
    isEnabled = available
    isFocusable = available
    alpha = if (available) 1f else 0.45f
}
