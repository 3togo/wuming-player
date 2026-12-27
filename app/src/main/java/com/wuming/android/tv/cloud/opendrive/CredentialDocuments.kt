package com.wuming.android.tv.cloud.opendrive

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract as Documents
import android.provider.DocumentsContract.Document
import com.wuming.tv.core.cloud.CredentialBackupFiles
import com.wuming.tv.core.cloud.CredentialBackupFiles.Entry
import java.io.IOException

/** Mobile SAF access. A picker hint alone can silently send the user to Downloads. */
class CredentialDocuments(context: Context) {
    private val resolver = context.applicationContext.contentResolver
    private val preferences = context.getSharedPreferences("credential_documents", Context.MODE_PRIVATE)

    data class Folder(val uri: Uri, val backups: List<Entry<Uri>>)

    /** Run on the I/O executor. Only remember a grant after the directory can be listed. */
    fun open(selection: Uri?): Folder? {
        val saved = preferences.getString("tree", null)?.let(Uri::parse)
        val tree = selection ?: saved ?: return null
        val root = Documents.buildDocumentUriUsingTree(tree, Documents.getTreeDocumentId(tree))
        val name = resolver.query(root, arrayOf(Document.COLUMN_DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        } ?: throw IOException("Backup folder unavailable")
        val directory = CredentialBackupFiles.directory(root, name, ::children) { parent, child ->
            checkNotNull(Documents.createDocument(resolver, parent, Document.MIME_TYPE_DIR, child))
        }
        val backups = CredentialBackupFiles.newestFirst(children(directory))
        if (selection != null) {
            val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            resolver.takePersistableUriPermission(tree, flags)
            preferences.edit().putString("tree", tree.toString()).apply()
            if (saved != null && saved != tree) {
                try {
                    resolver.releasePersistableUriPermission(saved, flags)
                } catch (_: SecurityException) {
                    // The previous folder grant was already revoked.
                }
            }
        }
        return Folder(directory, backups)
    }

    private fun children(directory: Uri): List<Entry<Uri>> {
        val query = Documents.buildChildDocumentsUriUsingTree(directory, Documents.getDocumentId(directory))
        val columns = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME,
            Document.COLUMN_LAST_MODIFIED, Document.COLUMN_MIME_TYPE, Document.COLUMN_SIZE)
        return resolver.query(query, columns, null, null, null)?.use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    val uri = Documents.buildDocumentUriUsingTree(directory, cursor.getString(0))
                    add(Entry(uri, cursor.getString(1) ?: continue,
                        cursor.getString(3) == Document.MIME_TYPE_DIR, cursor.getLong(2),
                        if (cursor.isNull(4)) null else cursor.getLong(4)))
                }
            }
        } ?: throw IOException("Cannot list backup folder")
    }
}
