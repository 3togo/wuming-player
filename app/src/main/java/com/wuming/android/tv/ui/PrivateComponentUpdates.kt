package com.wuming.android.tv.ui

import android.app.Activity
import com.wuming.android.tv.App
import com.wuming.android.tv.BuildConfig
import com.wuming.android.tv.R
import com.wuming.android.tv.packages.AndroidSourceCatalogs
import com.wuming.android.tv.player.extractor.CompanionEngines
import com.wuming.android.tv.utils.AppLog
import com.wuming.android.tv.utils.Notify
import com.wuming.android.tv.utils.Task
import com.wuming.tv.core.source.config.CatalogUpdateLocation
import com.wuming.tv.engine.bridge.EngineClient
import java.lang.ref.WeakReference
import java.util.concurrent.atomic.AtomicBoolean

/** Public UI ports. Decryption and archive passwords remain in the private companion. */
object PrivateComponentUpdates {
    private const val TAG = "ComponentUpdates"
    private var catalogRunning = false
    private var manualTarget: WeakReference<Activity>? = null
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
                    "current" -> AppLog.i(TAG, "SDK is current")
                    "busy" -> sdkChecked.set(false)
                    else -> error("SDK check unavailable")
                }
            } catch (failure: Exception) {
                sdkChecked.set(false)
                AppLog.w(TAG, "SDK check failed (${failure.javaClass.simpleName})")
                notify(target, R.string.engine_update_check_failed)
            }
        }
        if (!catalogChecked.get()) updateCatalog(activity, false)
    }
    @Synchronized @JvmStatic fun updateCatalog(activity: Activity, manual: Boolean) {
        if (!available(activity)) { if (manual) Notify.show(R.string.engine_update_bootstrap); return }
        val target = WeakReference(activity)
        if (manual) {
            manualTarget = target
            Notify.show(R.string.catalog_update_checking)
        }
        if (catalogRunning) return
        catalogRunning = true
        Task.execute {
            try {
                val context = App.get()
                val address = CompanionEngines.updateCatalog(AndroidSourceCatalogs.remoteCode(context))
                val changed = if (address.isEmpty()) false else AndroidSourceCatalogs.refreshRemote(context,
                    CatalogUpdateLocation.parse(address, BuildConfig.BUILD_TYPE == "verification"))
                catalogChecked.set(true)
                AppLog.i(TAG, "Catalog check complete, changed=$changed")
                finishCatalog(target, if (changed) R.string.catalog_update_complete else R.string.catalog_update_current)
            } catch (failure: Exception) {
                AppLog.w(TAG, "Catalog check failed (${failure.javaClass.simpleName})")
                catalogChecked.set(false)
                finishCatalog(target, R.string.catalog_update_failed)
            }
        }
    }
    @Synchronized private fun finishCatalog(target: WeakReference<Activity>, result: Int) {
        val manual = manualTarget
        manualTarget = null
        catalogRunning = false
        if (manual != null || result != R.string.catalog_update_current) notify(manual ?: target, result)
    }
    private fun notify(target: WeakReference<Activity>, resource: Int) = App.post {
        val current = target.get()
        if (current != null && !current.isFinishing && !current.isDestroyed) Notify.show(resource)
    }
}
