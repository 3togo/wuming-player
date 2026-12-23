package com.wuming.android.tv.utils

import com.wuming.android.tv.BuildConfig
import com.wuming.tv.core.design.update.UpdateManifest

object Github {
    @JvmStatic
    fun getUpdateFeeds(): List<String> =
        UpdateManifest.playerFeeds(BuildConfig.UPDATE_REPOSITORY, BuildConfig.BUILD_TYPE)
}
