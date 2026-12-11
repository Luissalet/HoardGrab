package com.luissalet.hoardgrab

import android.content.ContentProvider
import android.content.ContentValues
import android.database.MatrixCursor
import android.net.Uri
import android.os.Binder
import android.os.Process

/** Read-only source list for the desktop bridge. Never expose gallery URIs or sessions. */
class SourcesProvider : ContentProvider() {
    override fun onCreate() = true

    override fun query(
        uri: Uri, projection: Array<out String>?, selection: String?,
        selectionArgs: Array<out String>?, sortOrder: String?,
    ): MatrixCursor {
        if (Binder.getCallingUid() != Process.SHELL_UID && Binder.getCallingUid() != Process.myUid()) {
            throw SecurityException("Only the paired shell can request sources")
        }
        require(uri.path == "/history")
        val rows = MatrixCursor(arrayOf("source"))
        History.sources(requireNotNull(context)).forEach { rows.addRow(arrayOf(it)) }
        return rows
    }

    override fun getType(uri: Uri) = "vnd.android.cursor.dir/vnd.hoardgrab.source"
    override fun insert(uri: Uri, values: ContentValues?): Nothing = throw UnsupportedOperationException()
    override fun delete(uri: Uri, selection: String?, args: Array<out String>?): Nothing = throw UnsupportedOperationException()
    override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<out String>?): Nothing =
        throw UnsupportedOperationException()
}
