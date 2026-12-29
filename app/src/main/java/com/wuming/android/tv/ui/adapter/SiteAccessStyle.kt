package com.wuming.android.tv.ui.adapter

import com.google.android.material.color.MaterialColors
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.widget.TextView
import com.wuming.android.tv.R
import com.wuming.android.tv.api.HomeRequest
import com.wuming.android.tv.bean.Site
import com.wuming.tv.core.catalog.SiteAccess

/** Keep focus, touch targets, accessibility and selection independent of the last load. */
internal object SiteAccessStyle {
    private enum class Label(val status: SiteAccess, val text: Int, val attr: Int) {
        EMPTY(SiteAccess.EMPTY, R.string.access_empty, R.attr.dialogOnSurfaceVariant),
        MISSING(SiteAccess.MISSING, R.string.access_missing, R.attr.siteMissing),
        TIMEOUT(SiteAccess.TIMEOUT, R.string.access_timeout, R.attr.siteTimeout),
        FAILED(SiteAccess.FAILED, R.string.access_failed, R.attr.siteFailed);

        fun color(view: TextView): Int = MaterialColors.getColor(view, attr, view.currentTextColor)
    }

    fun legend(view: TextView) {
        val text = SpannableStringBuilder(view.context.getString(R.string.access_legend))
        for (label in Label.entries) {
            text.append("   ")
            text.append(view.context.getString(label.text), ForegroundColorSpan(label.color(view)), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        view.text = text
    }

    fun bind(view: TextView, site: Site, name: String) {
        show(view, HomeRequest.status(site), name)
    }

    fun show(view: TextView, status: SiteAccess, name: String) {
        val label = Label.entries.firstOrNull { it.status == status }
        view.alpha = if (label == null) 1f else 0.8f
        view.text = if (label == null) name else SpannableStringBuilder()
            .append("[" + view.context.getString(label.text) + "] " + name,
                ForegroundColorSpan(label.color(view)), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    }
}
