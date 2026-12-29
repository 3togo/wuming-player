package com.wuming.android.tv.ui

import android.app.Activity
import android.content.ContentValues
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import com.wuming.android.tv.utils.TvAlertDialogBuilder
import com.wuming.android.tv.utils.UpdateClient
import com.wuming.tv.core.design.update.EncryptedUpdateTransfer
import com.wuming.tv.core.source.config.SourceCatalogPack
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
        if (!catalogChecked.get()) checkCatalog(activity, false)
    }
    @JvmStatic fun showCatalogOptions(activity: Activity) {
        val code = AndroidSourceCatalogs.remoteCode(activity)
        TvAlertDialogBuilder(activity)
            .setTitle(if (code > 0) activity.getString(R.string.catalog_revision, code)
                else activity.getString(R.string.catalog_update_action))
            .setItems(arrayOf(activity.getString(R.string.catalog_update_action),
                activity.getString(R.string.catalog_download_zip))) { _, index ->
                if (index == 0) checkCatalog(activity, true) else downloadZip()
            }.show()
    }

    private fun downloadZip() {
        Notify.show(R.string.catalog_update_checking)
        Task.execute {
            val context = App.get()
            val message = try {
                val (code, bytes) = EncryptedUpdateTransfer(UpdateClient.apkHttp).use {
                    it.downloadCatalogZip(BuildConfig.BUILD_TYPE, SourceCatalogPack.MAX_BYTES.toLong())
                }
                val name = "source-catalog-${BuildConfig.BUILD_TYPE}-$code.zip"
                val path = if (Build.VERSION.SDK_INT >= 29) {
                    val resolver = context.contentResolver
                    val uri = requireNotNull(resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, ContentValues().apply {
                        put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                        put(MediaStore.MediaColumns.MIME_TYPE, "application/zip")
                        put(MediaStore.MediaColumns.IS_PENDING, 1)
                    }))
                    try {
                        requireNotNull(resolver.openOutputStream(uri)).use { it.write(bytes) }
                        check(resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null) == 1)
                    } catch (error: Exception) {
                        resolver.delete(uri, null, null)
                        throw error
                    }
                    Environment.DIRECTORY_DOWNLOADS + "/" + name
                } else {
                    val dir = requireNotNull(context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS))
                    java.io.File.createTempFile(name.removeSuffix(".zip") + "-", ".zip", dir)
                        .apply { writeBytes(bytes) }.absolutePath
                }
                context.getString(R.string.catalog_zip_saved, path)
            } catch (error: Exception) {
                AppLog.w(TAG, "Catalog ZIP failed (${error.javaClass.simpleName})")
                context.getString(R.string.catalog_zip_failed)
            }
            App.post { Notify.show(message) }
        }
    }

    @Synchronized private fun checkCatalog(activity: Activity, manual: Boolean) {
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
