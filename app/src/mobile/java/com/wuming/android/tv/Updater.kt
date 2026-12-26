package com.wuming.android.tv

import android.app.Activity
import android.content.DialogInterface
import com.wuming.android.tv.utils.TvAlertDialogBuilder

open class Updater : BaseUpdater() {
    companion object {
        @JvmStatic fun create(): Updater = Updater()
    }

    override fun createDialog(
        activity: Activity,
        title: String,
    ) {
        setDialog(
            TvAlertDialogBuilder(
                activity,
            ).setTitle(
                title,
            ).setView(
                getBinding().root,
            ).setPositiveButton(
                R.string.update_confirm,
                null,
            ).setNegativeButton(R.string.dialog_negative, null)
                .setCancelable(true)
                .create(),
        )
    }

    override fun confirmButton() = getDialog().getButton(DialogInterface.BUTTON_POSITIVE)

    override fun cancelButton() = getDialog().getButton(DialogInterface.BUTTON_NEGATIVE)
}
