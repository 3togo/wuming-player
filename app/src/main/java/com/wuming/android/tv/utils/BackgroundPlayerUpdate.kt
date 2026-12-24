package com.wuming.android.tv.utils

import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import com.wuming.android.tv.R
import com.wuming.tv.core.design.update.UpdateArtifact
import java.io.File

/** Owns an opted-in player update across activity changes in the app process. */
object BackgroundPlayerUpdate {
    data class State(val artifact: UpdateArtifact, val progress: Int = 0, val apk: File? = null)

    private val state = MutableLiveData<State?>()
    private var activeDownload: UpdateDownload? = null

    @JvmStatic fun observeState(): LiveData<State?> = state

    @JvmStatic
    fun start(artifact: UpdateArtifact, download: UpdateDownload) {
        if (state.value != null) return
        activeDownload = download
        state.value = State(artifact)
        download.start(object : Download.Callback {
            override fun progress(value: Int) {
                state.value = State(artifact, value)
            }

            override fun error(message: String) {
                cancel()
                Notify.show(R.string.update_failed)
            }

            override fun success(result: File) {
                activeDownload = null
                state.value = State(artifact, 100, result)
                Notify.show(R.string.update_background_ready)
            }
        })
        Notify.show(R.string.update_background_started)
    }

    @JvmStatic
    fun cancel() {
        activeDownload?.cancel()
        activeDownload = null
        state.value = null
    }
}
