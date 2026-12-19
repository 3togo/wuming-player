package com.wuming.android.tv.utils

import com.wuming.android.tv.BuildConfig

object Github {
    @JvmStatic
    fun getUpdateFeeds(): List<String> {
        val ref = if (BuildConfig.BUILD_TYPE == "verification") "refs/heads/release/catalog-testing" else "main"
        return listOf(
            "https://raw.githubusercontent.com/${BuildConfig.UPDATE_REPOSITORY}/$ref/channels/${BuildConfig.BUILD_TYPE}.json",
        )
    }
}
