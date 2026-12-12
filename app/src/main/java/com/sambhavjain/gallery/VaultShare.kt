package com.sambhavjain.gallery

import android.content.ClipData
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import java.io.FileNotFoundException

/**
 * Lets the user share a vault file to another app WITHOUT writing a plain copy to disk: the file is decrypted in memory and
 * streamed through a pipe. Not exported; only the app the user picked in the share sheet gets a one-time read grant.
 */
class VaultShareProvider : ContentProvider() {
    override fun onCreate() = true
    private fun item(uri: Uri) = VaultSession.items.find { it.id == uri.lastPathSegment }
    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor? {
        val v = item(uri) ?: return null
        return MatrixCursor(arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)).also { it.addRow(arrayOf(v.name, v.size)) }
    }
    override fun getType(uri: Uri): String? = item(uri)?.mime
    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (mode != "r") throw FileNotFoundException()
        val mk = VaultSession.key() ?: throw FileNotFoundException("locked")
        val v = item(uri) ?: throw FileNotFoundException()
        val ctx = context!!
        val pipe = ParcelFileDescriptor.createPipe()
        Thread {
            try { ParcelFileDescriptor.AutoCloseOutputStream(pipe[1]).use { out -> VaultStore.decryptStream(ctx, mk, v.id).use { it.copyTo(out, 64 * 1024) } } } catch (_: Throwable) { try { pipe[1].close() } catch (_: Throwable) {} }
        }.start()
        return pipe[0]
    }
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0

    companion object {
        fun share(ctx: Context, items: List<VItem>) {
            VaultSession.holdForShare()
            val uris = ArrayList(items.map { Uri.parse("content://${ctx.packageName}.vshare/${it.id}") })
            val i = Intent(if (uris.size == 1) Intent.ACTION_SEND else Intent.ACTION_SEND_MULTIPLE)
            i.type = if (items.map { it.mime.substringBefore('/') }.toSet().size == 1) (if (items.size == 1) items[0].mime else items[0].mime.substringBefore('/') + "/*") else "*/*"
            if (uris.size == 1) i.putExtra(Intent.EXTRA_STREAM, uris[0]) else i.putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
            i.clipData = ClipData.newRawUri("vault", uris[0]).also { c -> uris.drop(1).forEach { c.addItem(ClipData.Item(it)) } }
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            ctx.startActivity(Intent.createChooser(i, "Share").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }
}
