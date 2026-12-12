package com.sambhavjain.gallery

import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.util.Size
import androidx.compose.runtime.Immutable
import coil.ImageLoader
import coil.decode.DataSource
import coil.fetch.DrawableResult
import coil.fetch.FetchResult
import coil.fetch.Fetcher
import coil.key.Keyer
import coil.request.Options
import coil.size.pxOrElse
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.text.SimpleDateFormat
import java.util.*

@Immutable
data class Media(
    val id: Long, val uri: Uri, val name: String, val mime: String, val isVideo: Boolean,
    val taken: Long, val added: Long, val size: Long, val w: Int, val h: Int, val duration: Long,
    val bucket: String, val path: String, val expires: Long = 0L,
) {
    val isScreenshot get() = path.contains("Screenshot", true) || name.startsWith("Screenshot", true) || bucket.equals("Screenshots", true)
}

object MediaRepo {
    private val _items = MutableStateFlow<List<Media>>(emptyList())
    val items: StateFlow<List<Media>> = _items
    private val _loaded = MutableStateFlow(false)
    val loaded: StateFlow<Boolean> = _loaded
    private var job: Job? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val files = MediaStore.Files.getContentUri("external")
    private val proj = arrayOf(
        MediaStore.Files.FileColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.MIME_TYPE,
        MediaStore.Files.FileColumns.MEDIA_TYPE, MediaStore.MediaColumns.DATE_TAKEN, MediaStore.MediaColumns.DATE_ADDED,
        MediaStore.MediaColumns.DATE_MODIFIED, MediaStore.MediaColumns.SIZE, MediaStore.MediaColumns.WIDTH,
        MediaStore.MediaColumns.HEIGHT, MediaStore.MediaColumns.DURATION, MediaStore.MediaColumns.BUCKET_DISPLAY_NAME,
        MediaStore.MediaColumns.RELATIVE_PATH,
    ) + (if (Build.VERSION.SDK_INT >= 30) arrayOf(MediaStore.MediaColumns.DATE_EXPIRES) else emptyArray())

    @Volatile private var gone: Set<Long> = emptySet()
    /** Take items off the screen at once; settle() brings them back if the system said no. */
    fun hideNow(list: Collection<Media>) { val ids = list.map { it.id }.toSet(); gone = gone + ids; _items.value = _items.value.filter { it.id !in ids } }
    fun settle(ctx: Context, ok: Boolean) { if (!ok) gone = emptySet(); refresh(ctx) }

    fun refresh(ctx: Context, delayMs: Long = 0) {
        val app = ctx.applicationContext
        job?.cancel()
        job = scope.launch {
            if (delayMs > 0) delay(delayMs)
            val list = query(app, trashed = false)
            val g = gone
            _items.value = if (g.isEmpty()) list else list.filter { it.id !in g }; _loaded.value = true
        }
    }

    fun query(ctx: Context, trashed: Boolean, includeHidden: Boolean = false): List<Media> {
        val out = ArrayList<Media>()
        val sel = "${MediaStore.Files.FileColumns.MEDIA_TYPE} IN (1,3)"
        val c = if (Build.VERSION.SDK_INT >= 30) {
            val b = Bundle().apply {
                putString(android.content.ContentResolver.QUERY_ARG_SQL_SELECTION, sel)
                putStringArray(android.content.ContentResolver.QUERY_ARG_SORT_COLUMNS, arrayOf(MediaStore.MediaColumns.DATE_MODIFIED))
                putInt(android.content.ContentResolver.QUERY_ARG_SORT_DIRECTION, android.content.ContentResolver.QUERY_SORT_DIRECTION_DESCENDING)
                putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, if (trashed) MediaStore.MATCH_ONLY else MediaStore.MATCH_EXCLUDE)
            }
            ctx.contentResolver.query(files, proj, b, null)
        } else if (trashed) null else ctx.contentResolver.query(files, proj, sel, null, "${MediaStore.MediaColumns.DATE_MODIFIED} DESC")
        c?.use {
            while (it.moveToNext()) {
                val id = it.getLong(0); val type = it.getInt(3)
                val video = type == MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO
                val base = if (video) MediaStore.Video.Media.EXTERNAL_CONTENT_URI else MediaStore.Images.Media.EXTERNAL_CONTENT_URI
                val taken = it.getLong(4).takeIf { t -> t > 0 } ?: (it.getLong(6) * 1000)
                out.add(Media(
                    id, ContentUris.withAppendedId(base, id), it.getString(1) ?: "item_$id", it.getString(2) ?: "", video,
                    taken, it.getLong(5) * 1000, it.getLong(7), it.getInt(8), it.getInt(9), it.getLong(10),
                    it.getString(11) ?: "Other", it.getString(12) ?: "",
                    if (Build.VERSION.SDK_INT >= 30) it.getLong(13) * 1000 else 0L,
                ))
            }
        }
        if (!includeHidden) { val h = Hidden.ids(ctx); if (h.isNotEmpty()) out.removeAll { it.id in h } }
        out.sortByDescending { m -> m.taken }
        return out
    }
}

// ------------------------------------------------------------------ Coil: fast thumbnails from MediaStore's own cache
class Thumb(val uri: Uri)
class ThumbKeyer : Keyer<Thumb> {
    override fun key(data: Thumb, options: Options) = "th:${data.uri}:${options.size.width.pxOrElse { 0 }}"
}
class ThumbFetcher(private val data: Thumb, private val options: Options) : Fetcher {
    override suspend fun fetch(): FetchResult? {
        val w = options.size.width.pxOrElse { 400 }.coerceIn(96, 1024)
        val h = options.size.height.pxOrElse { 400 }.coerceIn(96, 1024)
        val bmp = withContext(Dispatchers.IO) {
            try { options.context.contentResolver.loadThumbnail(data.uri, Size(w, h), null) } catch (_: Throwable) { null }
        } ?: return null
        return DrawableResult(android.graphics.drawable.BitmapDrawable(options.context.resources, bmp), false, DataSource.DISK)
    }
    class Factory : Fetcher.Factory<Thumb> {
        override fun create(data: Thumb, options: Options, imageLoader: ImageLoader): Fetcher = ThumbFetcher(data, options)
    }
}

// ------------------------------------------------------------------ small helpers
object Fmt {
    fun size(b: Long): String = when {
        b >= 1L shl 30 -> String.format(Locale.US, "%.2f GB", b / 1073741824.0)
        b >= 1L shl 20 -> String.format(Locale.US, "%.1f MB", b / 1048576.0)
        b >= 1L shl 10 -> String.format(Locale.US, "%d KB", b shr 10)
        else -> "$b B"
    }
    fun duration(ms: Long): String {
        val s = ms / 1000; val h = s / 3600; val m = (s % 3600) / 60; val sec = s % 60
        return if (h > 0) String.format(Locale.US, "%d:%02d:%02d", h, m, sec) else String.format(Locale.US, "%d:%02d", m, sec)
    }
    private val dayFmt = SimpleDateFormat("EEE, d MMM", Locale.getDefault())
    private val dayYearFmt = SimpleDateFormat("EEE, d MMM yyyy", Locale.getDefault())
    private val monthFmt = SimpleDateFormat("MMM yyyy", Locale.getDefault())
    private val fullFmt = SimpleDateFormat("d MMM yyyy, h:mm a", Locale.getDefault())
    fun dayKey(t: Long): Long { val c = Calendar.getInstance(); c.timeInMillis = t; c.set(Calendar.HOUR_OF_DAY, 0); c.set(Calendar.MINUTE, 0); c.set(Calendar.SECOND, 0); c.set(Calendar.MILLISECOND, 0); return c.timeInMillis }
    fun dayLabel(dayStart: Long): String {
        val today = dayKey(System.currentTimeMillis())
        val d = Date(dayStart)
        return when {
            dayStart == today -> "Today"
            dayStart == today - 86_400_000L -> "Yesterday"
            Calendar.getInstance().get(Calendar.YEAR) == Calendar.getInstance().apply { time = d }.get(Calendar.YEAR) -> dayFmt.format(d)
            else -> dayYearFmt.format(d)
        }
    }
    fun month(t: Long): String = monthFmt.format(Date(t))
    fun full(t: Long): String = fullFmt.format(Date(t))
}

fun freeSpace(): Long = try { android.os.Environment.getExternalStorageDirectory().usableSpace } catch (_: Throwable) { 0L }

/** Items that are already encrypted in the vault but whose original could not be deleted yet: never shown in the gallery. */
object Hidden {
    private var cache: Set<Long>? = null
    fun ids(ctx: Context): Set<Long> = cache ?: (ctx.getSharedPreferences("hidden", Context.MODE_PRIVATE).getStringSet("ids", emptySet())!!.mapNotNull { it.toLongOrNull() }.toSet().also { cache = it })
    fun add(ctx: Context, list: Collection<Long>) { val n = ids(ctx) + list; cache = n; ctx.getSharedPreferences("hidden", Context.MODE_PRIVATE).edit().putStringSet("ids", n.map { it.toString() }.toSet()).apply(); MediaRepo.refresh(ctx) }
}
