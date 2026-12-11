package com.vipervision.editor

import android.content.Context
import android.net.Uri
import android.provider.MediaStore

/**
 * The new copy an editor just saved, so the gallery's viewer (which opened the editor) shows it
 * when you come back, like other gallery apps do, instead of the original. The viewer takes it
 * with [take] (gallery: ViewPagerActivity, same preference file and key).
 */
object EditedCopy {
    private const val PREFS = "vv_edited_copy"
    private const val KEY = "path"

    /** Remembers [uri] (a file or a MediaStore entry) as the copy just saved. */
    fun remember(context: Context, uri: Uri) {
        val path = when (uri.scheme) {
            "file" -> uri.path
            else -> runCatching {
                context.contentResolver.query(uri, arrayOf(MediaStore.MediaColumns.DATA), null, null, null)?.use {
                    if (it.moveToFirst()) it.getString(0) else null
                }
            }.getOrNull()
        } ?: return
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY, path).putLong("at", System.currentTimeMillis()).apply()
        ViperLog.i("SAVE", "New copy to show when back in the viewer: $path")
    }
}
