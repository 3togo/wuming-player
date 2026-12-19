package com.wuming.android.tv.packages

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import com.wuming.android.tv.R
import com.wuming.android.tv.utils.Task
import com.wuming.android.tv.utils.TvAlertDialogBuilder
import com.wuming.tv.core.source.config.SourceCatalogPack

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
        TvAlertDialogBuilder(this, R.style.DarkDialogStyle)
            .setTitle(R.string.source_catalog_import)
            .setMessage(R.string.source_catalog_confirm)
            .setNegativeButton(android.R.string.cancel) { _, _ -> finish() }
            .setPositiveButton(android.R.string.ok) { _, _ -> install(uri) }
            .setOnCancelListener { finish() }
            .show()
    }

    private fun install(uri: Uri) {
        val context = applicationContext
        Task.execute {
            val installed = runCatching {
                requireNotNull(context.contentResolver.openInputStream(uri)).use(AndroidSourceCatalogs.store(context)::install)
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
