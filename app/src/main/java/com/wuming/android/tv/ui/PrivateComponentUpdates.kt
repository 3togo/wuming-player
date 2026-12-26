package com.wuming.android.tv.ui

import android.app.Activity
import com.wuming.android.tv.App
import com.wuming.android.tv.BuildConfig
import com.wuming.android.tv.R
import com.wuming.android.tv.packages.AndroidSourceCatalogs
import com.wuming.android.tv.player.extractor.CompanionEngines
import com.wuming.android.tv.utils.Notify
import com.wuming.android.tv.utils.Task
import com.wuming.tv.core.source.config.CatalogUpdateLocation
import com.wuming.tv.engine.bridge.EngineClient
import java.lang.ref.WeakReference
import java.util.concurrent.atomic.AtomicBoolean

/** Public UI ports. Decryption and archive passwords remain in the private companion. */
object PrivateComponentUpdates {
    private val sdkChecked = AtomicBoolean()
    private val catalogChecked = AtomicBoolean()
    private fun available(activity: Activity) = EngineClient.hasUpdateScreen(activity, BuildConfig.BUILD_TYPE == "verification")
    @JvmStatic fun openSdk(activity: Activity) {
        if (!EngineClient.openUpdates(activity, BuildConfig.BUILD_TYPE == "verification")) Notify.show(R.string.engine_update_bootstrap)
    }
    @JvmStatic fun checkAutomatically(activity: Activity) {
        if (!available(activity)) return
        val target = WeakReference(activity)
        if (sdkChecked.compareAndSet(false, true)) Task.execute {
            try {
                when (CompanionEngines.checkForUpdate()) {
                    "available" -> notify(target, R.string.engine_update_available)
                    "unavailable", "busy" -> sdkChecked.set(false)
                }
            } catch (_: Exception) { sdkChecked.set(false) }
        }
        if (catalogChecked.compareAndSet(false, true)) updateCatalog(activity, false)
    }
    @JvmStatic fun updateCatalog(activity: Activity, manual: Boolean) {
        if (!available(activity)) { if (manual) Notify.show(R.string.engine_update_bootstrap); return }
        if (manual) Notify.show(R.string.catalog_update_checking)
        val target = WeakReference(activity)
        Task.execute {
            try {
                val context = App.get()
                val address = CompanionEngines.updateCatalog(AndroidSourceCatalogs.remoteCode(context))
                val changed = if (address.isEmpty()) false else AndroidSourceCatalogs.refreshRemote(context,
                    CatalogUpdateLocation.parse(address, BuildConfig.BUILD_TYPE == "verification"))
                if (changed || manual) notify(target, if (changed) R.string.catalog_update_complete else R.string.catalog_update_current)
            } catch (_: Exception) {
                catalogChecked.set(false)
                if (manual) notify(target, R.string.catalog_update_failed)
            }
        }
    }
    private fun notify(target: WeakReference<Activity>, resource: Int) = App.post {
        val current = target.get()
        if (current != null && !current.isFinishing && !current.isDestroyed) Notify.show(resource)
    }
}
