package com.wuming.android.tv.utils

import com.wuming.android.tv.BuildConfig
import com.wuming.tv.core.design.update.UpdateManifest

object Github {
    @JvmStatic
    fun getUpdateFeeds(): List<String> {
        val ref = if (BuildConfig.BUILD_TYPE == "verification") "refs/heads/release/catalog-testing" else "main"
        return listOfNotNull(
            "https://raw.githubusercontent.com/${BuildConfig.UPDATE_REPOSITORY}/$ref/channels/${BuildConfig.BUILD_TYPE}.json",
            UpdateManifest.giteeFeed(BuildConfig.UPDATE_REPOSITORY, BuildConfig.BUILD_TYPE)
                ?: UpdateManifest.githubMirror(BuildConfig.UPDATE_REPOSITORY)?.let {
                    "https://raw.githubusercontent.com/$it/$ref/channels/${BuildConfig.BUILD_TYPE}.json"
                },
        )
    }
}
