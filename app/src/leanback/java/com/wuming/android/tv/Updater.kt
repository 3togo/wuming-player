package com.wuming.android.tv

import android.app.Activity
import com.wuming.android.tv.utils.TvAlertDialogBuilder

open class Updater : BaseUpdater() {
    companion object {
        @JvmStatic fun create(): Updater = Updater()
    }

    override fun createDialog(
        activity: Activity,
        title: String,
    ) {
        getBinding().version.text = title
        setDialog(TvAlertDialogBuilder(activity).setView(getBinding().root).setCancelable(true).create())
    }

    override fun confirmButton() = getBinding().confirm

    override fun cancelButton() = getBinding().cancel
}
