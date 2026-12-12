package com.sambhavjain.gallery

import android.app.PendingIntent
import android.app.RecoverableSecurityException
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Connects the system confirmation dialogs (MediaStore requests) to whichever screen asked. */
object Host {
    var launcher: ((android.content.IntentSender, (Boolean) -> Unit) -> Unit)? = null
    var toast: (String) -> Unit = {}
    fun launch(pi: PendingIntent, done: (Boolean) -> Unit) = launcher?.invoke(pi.intentSender, done) ?: done(false)
}

object Ops {
    private fun uris(items: Collection<Media>) = items.map { it.uri }

    val hasBin get() = Build.VERSION.SDK_INT >= 30
    /** Move to the system Recycle bin (kept 30 days by Android). */
    fun trash(ctx: Context, items: Collection<Media>, trash: Boolean = true, done: (Boolean) -> Unit) {
        if (items.isEmpty()) { done(true); return }
        if (Build.VERSION.SDK_INT >= 30) { if (trash) MediaRepo.hideNow(items); Host.launch(MediaStore.createTrashRequest(ctx.contentResolver, uris(items), trash)) { ok -> MediaRepo.settle(ctx, ok); done(ok) } }
        else deleteForever(ctx, items, done)
    }

    fun deleteForever(ctx: Context, items: Collection<Media>, done: (Boolean) -> Unit) {
        if (items.isEmpty()) { done(true); return }
        if (Build.VERSION.SDK_INT >= 30) {
            MediaRepo.hideNow(items); Host.launch(MediaStore.createDeleteRequest(ctx.contentResolver, uris(items))) { ok -> MediaRepo.settle(ctx, ok); done(ok) }
        } else legacyDelete(ctx, items.toList(), 0, done)
    }

    private fun legacyDelete(ctx: Context, list: List<Media>, from: Int, done: (Boolean) -> Unit) {
        var i = from
        while (i < list.size) {
            try { ctx.contentResolver.delete(list[i].uri, null, null) }
            catch (e: RecoverableSecurityException) {
                val idx = i
                Host.launch(e.userAction.actionIntent) { ok -> if (ok) legacyDelete(ctx, list, idx, done) else done(false) }
                return
            } catch (_: Throwable) {}
            i++
        }
        MediaRepo.refresh(ctx); done(true)
    }

    /** Move files to another album: needs the user's one-time OK, then only changes the folder (no copying). */
    fun moveTo(ctx: Context, items: Collection<Media>, album: String, done: (Boolean) -> Unit) {
        if (items.isEmpty()) { done(true); return }
        val apply = {
            for (m in items) {
                val cv = ContentValues().apply { put(MediaStore.MediaColumns.RELATIVE_PATH, relFor(m, album)) }
                try { ctx.contentResolver.update(m.uri, cv, null, null) } catch (_: Throwable) {}
            }
        }
        if (Build.VERSION.SDK_INT >= 30) Host.launch(MediaStore.createWriteRequest(ctx.contentResolver, uris(items))) { ok -> if (ok) { apply(); MediaRepo.refresh(ctx); done(true) } else done(false) }
        else { apply(); MediaRepo.refresh(ctx); done(true) }
    }

    suspend fun copyTo(ctx: Context, items: Collection<Media>, album: String): Int = withContext(Dispatchers.IO) {
        var n = 0
        for (m in items) try {
            val coll = if (m.isVideo) MediaStore.Video.Media.EXTERNAL_CONTENT_URI else MediaStore.Images.Media.EXTERNAL_CONTENT_URI
            val cv = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, m.name); put(MediaStore.MediaColumns.MIME_TYPE, m.mime)
                put(MediaStore.MediaColumns.RELATIVE_PATH, relFor(m, album)); put(MediaStore.MediaColumns.IS_PENDING, 1)
                put(MediaStore.MediaColumns.DATE_TAKEN, m.taken)
            }
            val dst = ctx.contentResolver.insert(coll, cv) ?: continue
            ctx.contentResolver.openInputStream(m.uri)!!.use { i -> ctx.contentResolver.openOutputStream(dst)!!.use { o -> i.copyTo(o, 64 * 1024) } }
            ctx.contentResolver.update(dst, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
            n++
        } catch (_: Throwable) {}
        MediaRepo.refresh(ctx)
        n
    }

    private fun relFor(m: Media, album: String) = (if (m.isVideo) "Movies/" else "Pictures/") + album

    fun share(ctx: Context, items: Collection<Media>) {
        if (items.isEmpty()) return
        val i = android.content.Intent(if (items.size == 1) android.content.Intent.ACTION_SEND else android.content.Intent.ACTION_SEND_MULTIPLE)
        val mixed = items.map { it.mime.substringBefore('/') }.toSet().size > 1
        i.type = if (items.size == 1) items.first().mime else if (mixed) "*/*" else items.first().mime.substringBefore('/') + "/*"
        if (items.size == 1) i.putExtra(android.content.Intent.EXTRA_STREAM, items.first().uri)
        else i.putParcelableArrayListExtra(android.content.Intent.EXTRA_STREAM, ArrayList<Uri>(uris(items)))
        i.addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
        ctx.startActivity(android.content.Intent.createChooser(i, "Share").addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}

/** Every delete in the app goes through this: bin or permanent, then the system's own confirmation. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DeleteDialog(items: List<Media>, onDismiss: () -> Unit, onDone: (Boolean) -> Unit) {
    val ctx = LocalContext.current
    val n = items.size
    val what = if (n == 1) "this ${if (items[0].isVideo) "video" else "photo"}" else "$n items"
    ModalBottomSheet(onDismissRequest = onDismiss, dragHandle = null, containerColor = Clay.cream, shape = androidx.compose.foundation.shape.RoundedCornerShape(topStart = 36.dp, topEnd = 36.dp)) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 20.dp).navigationBarsPadding()) {
            Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                Text("Delete $what?", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f).padding(top = 8.dp))
                IconButton(onDismiss) { Icon(Icons.Default.Close, "Close") }
            }
            Text(if (Ops.hasBin) "Delete moves them to the Recycle bin for 30 days. Delete permanently cannot be undone. (Total ${Fmt.size(items.sumOf { it.size })})" else "Deleted items cannot be recovered. (Total ${Fmt.size(items.sumOf { it.size })})",
                color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp, bottom = 18.dp))
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (Ops.hasBin) ClayButton({ onDismiss(); Ops.trash(ctx, items, true, onDone) }, Modifier.fillMaxWidth(), color = Clay.mint) { Icon(Icons.Default.Delete, null); Spacer(Modifier.width(8.dp)); Text("Move to Recycle bin") }
                ClayButton({ onDismiss(); Ops.deleteForever(ctx, items, onDone) }, Modifier.fillMaxWidth(), color = Color(0xFFE5484D)) { Icon(Icons.Default.DeleteForever, null); Spacer(Modifier.width(8.dp)); Text("Delete permanently") }
            }
        }
    }
}
