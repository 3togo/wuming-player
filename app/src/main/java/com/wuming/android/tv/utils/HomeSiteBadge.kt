package com.wuming.android.tv.utils

import android.view.View
import android.widget.TextView
import com.wuming.tv.core.design.HomeSiteTitle

internal fun TextView.bindHomeSiteBadge(name: String?) {
    val label = HomeSiteTitle.badge(name)
    text = label
    visibility = if (label.isBlank()) View.GONE else View.VISIBLE
}
