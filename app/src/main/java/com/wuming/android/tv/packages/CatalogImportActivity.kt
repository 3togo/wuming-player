package com.wuming.android.tv.packages

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import com.wuming.android.tv.R
import com.wuming.android.tv.utils.Task
import com.wuming.android.tv.utils.TvAlertDialogBuilder
import com.wuming.android.tv.utils.TvDialogFocus
import com.wuming.android.tv.utils.Util
import com.wuming.tv.core.source.config.SourceCatalogPack
import com.wuming.tv.core.source.config.SourceCatalogStore.Mode

class CatalogImportActivity : AppCompatActivity() {
    private val picker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) finish() else confirm(uri)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val restoredUri = savedInstanceState?.getString("catalog_uri")
        when {
            restoredUri != null -> confirm(Uri.parse(restoredUri))
            intent.action == Intent.ACTION_VIEW -> {
                val uri = intent.data
                if (callingPackage == UPDATER && uri == Uri.parse("content://$UPDATER.catalog/source-catalog.json") &&
                    intent.type == SourceCatalogPack.MIME_TYPE
                ) confirm(uri) else finish()
            }
            savedInstanceState == null -> picker.launch(arrayOf("application/json", SourceCatalogPack.MIME_TYPE))
        }
    }

    private var pending: Uri? = null

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        pending?.let { outState.putString("catalog_uri", it.toString()) }
    }

    private fun confirm(uri: Uri) {
        if (uri.scheme != "content") {
            finish()
            return
        }
        pending = uri
        val choices = listOf(
            R.string.source_catalog_replace to Mode.REPLACE,
            R.string.source_catalog_replace_hide_built_ins to Mode.REPLACE_HIDE_BUILT_INS,
            R.string.source_catalog_append to Mode.APPEND,
            R.string.source_catalog_append_update to Mode.APPEND_UPDATE,
        )
        val dialog = TvAlertDialogBuilder(this, R.style.DarkDialogStyle)
            .setTitle(R.string.source_catalog_import)
            .setItems(choices.map { getString(it.first) }.toTypedArray()) { _, position ->
                install(uri, choices[position].second)
            }
            .setOnCancelListener { finish() }
            .show()
        val metrics = resources.displayMetrics
        val maxSize = resources.getDimensionPixelSize(R.dimen.vs_480)
        val width = minOf(metrics.widthPixels * 9 / 10, maxSize)
        // A floating wrap-content dialog can clip enlarged list rows on a tablet.
        val height = if (!Util.isLeanback() && resources.configuration.smallestScreenWidthDp >= 600)
            minOf(metrics.heightPixels * 9 / 10, maxSize) else WRAP_CONTENT
        dialog.window?.setLayout(width, height)
        TvDialogFocus.list(dialog)
    }

    private fun install(uri: Uri, mode: Mode) {
        val context = applicationContext
        Task.execute {
            val installed = runCatching {
                requireNotNull(context.contentResolver.openInputStream(uri)).use { input ->
                    AndroidSourceCatalogs.store(context).install(input, mode)
                }
            }.isSuccess
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                Toast.makeText(this, if (installed) R.string.source_catalog_installed else R.string.source_catalog_invalid,
                    Toast.LENGTH_LONG).show()
                if (installed) setResult(RESULT_OK)
                finish()
            }
        }
    }

    private companion object {
        const val UPDATER = "com.wuming.android.tv.catalogupdater"
    }
}
