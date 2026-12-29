package com.wuming.android.tv.api

import android.content.Context
import com.wuming.android.tv.App
import com.wuming.android.tv.api.config.VodConfig
import com.wuming.android.tv.bean.Result
import com.wuming.android.tv.bean.Site
import com.wuming.android.tv.utils.AppLog
import com.wuming.tv.core.catalog.SiteAccess
import com.wuming.tv.core.catalog.SiteAccessHistory
import com.wuming.tv.core.catalog.SiteAccessKey
import java.util.concurrent.Callable

/** Snapshot the provider before dispatch. Only the accepted completion may change its row. */
class HomeRequest(private val site: Site) : Callable<Result?> {
    private val attempt = if (site.key.isBlank()) null else history.begin(identity(site))

    override fun call(): Result = SiteApi.homeContent(site)

    fun finish(result: Result?, error: Throwable?) {
        val request = attempt ?: return
        val outcome = when {
            error != null -> SiteAccess.failure(error)
            result == null -> SiteAccess.FAILED
            else -> SiteAccess.home(result.list.isNotEmpty(), result.types.isNotEmpty(), result.parseFailed() || result.hasMsg())
        }
        if (history.finish(request, outcome)) AppLog.d("SiteAccess", "Home outcome=$outcome")
    }

    fun prefetch(): Result = try {
        call().also { finish(it, null) }
    } catch (failure: Exception) {
        finish(null, failure)
        throw failure
    }

    companion object {
        private val history by lazy {
            val prefs = App.get().getSharedPreferences("site_access", Context.MODE_PRIVATE)
            SiteAccessHistory({ prefs.getString(it, null) }, { key, value -> prefs.edit().putString(key, value).apply() })
        }

        private fun identity(site: Site) = SiteAccessKey(
            VodConfig.getUrl(), site.key, site.type.toString(), site.api, site.jar, site.configuredExt(),
            site.playUrl, site.click, site.categories.toString(), site.header.toSortedMap().toString(),
        )

        @JvmStatic fun status(site: Site): SiteAccess = history.status(identity(site))
    }
}
