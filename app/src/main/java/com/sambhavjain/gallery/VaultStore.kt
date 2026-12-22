package com.sambhavjain.gallery

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.util.Size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.exifinterface.media.ExifInterface
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSpec
import coil.ImageLoader
import coil.decode.DataSource
import coil.fetch.DrawableResult
import coil.fetch.FetchResult
import coil.fetch.Fetcher
import coil.key.Keyer
import coil.request.Options
import coil.size.pxOrElse
import com.google.crypto.tink.subtle.AesGcmHkdfStreaming
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.channels.SeekableByteChannel
import java.nio.file.StandardOpenOption
import java.security.MessageDigest

class VItem(val id: String, val name: String, val mime: String, val video: Boolean, val taken: Long, val size: Long, val w: Int, val h: Int, val dur: Long, val added: Long, val path: String = "", val hash: String = "")

/** The unlocked state lives only here, in memory. lock() wipes the key. */
object VaultSession {
    private var mk: ByteArray? = null
    var unlocked by mutableStateOf(false); private set
    var items by mutableStateOf<List<VItem>>(emptyList()); private set
    var pendingImport: List<Media>? = null
    private lateinit var app: Context
    private val h = Handler(Looper.getMainLooper())
    private val lockRunnable = Runnable { lock() }

    fun key(): ByteArray? = mk
    /** Text of the running hide/unhide job, null when idle. */
    var job by mutableStateOf<String?>(null)
    fun unlock(ctx: Context, key: ByteArray) {
        app = ctx.applicationContext
        mk = key.copyOf(); key.fill(0)
        items = VaultStore.loadIndex(ctx, mk!!)
        unlocked = true
    }
    fun lock() {
        mk?.fill(0); mk = null; items = emptyList(); unlocked = false
        if (::app.isInitialized) coil.Coil.imageLoader(app).memoryCache?.clear()
    }
    private var shareHold = false
    fun holdForShare() { shareHold = true }
    fun onBackground(ctx: Context) {
        app = ctx.applicationContext
        if (!unlocked) return
        val t = Prefs.int("vault_timeout", 30)
        val ms = if (shareHold) maxOf(t * 1000L, 180_000L) else t * 1000L
        if (ms <= 0) lock() else h.postDelayed(lockRunnable, ms)
    }
    fun onForeground() { h.removeCallbacks(lockRunnable); shareHold = false }
    fun refresh(ctx: Context) { mk?.let { items = VaultStore.loadIndex(ctx, it) } }
}

object VaultStore {
    private fun dir(ctx: Context) = File(VaultCrypto.root(ctx), "data").also { it.mkdirs() }
    private fun indexFile(ctx: Context) = File(VaultCrypto.root(ctx), "index.bin")
    private fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }
    fun streaming(mk: ByteArray) = AesGcmHkdfStreaming(VaultCrypto.sub(mk, "file"), "HmacSha256", 32, 1 shl 20, 0)
    fun binFile(ctx: Context, id: String) = File(dir(ctx), "$id.bin")

    private fun parseIndex(f: File, mk: ByteArray): List<VItem> {
        val arr = JSONArray(String(VaultCrypto.open(VaultCrypto.softKey(VaultCrypto.sub(mk, "index")), f.readBytes(), "sg-index".toByteArray())))
        return List(arr.length()) { i -> arr.getJSONObject(i).let { o ->
            VItem(o.getString("id"), o.getString("n"), o.getString("m"), o.getBoolean("v"), o.getLong("t"), o.getLong("s"), o.getInt("w"), o.getInt("h"), o.getLong("d"), o.getLong("a"), o.optString("p"), o.optString("h"))
        } }.sortedByDescending { it.added }
    }
    /** Throws if an index exists but cannot be read, so a damaged file is never overwritten with an empty list. */
    private fun readIndex(ctx: Context, mk: ByteArray): List<VItem> {
        val f = indexFile(ctx); val bak = File(f.parentFile, "index.bak")
        if (!f.exists() && !bak.exists()) return emptyList()
        return try { parseIndex(f, mk) } catch (e: Throwable) { parseIndex(bak, mk) }
    }
    fun loadIndex(ctx: Context, mk: ByteArray): List<VItem> = try { readIndex(ctx, mk) } catch (_: Throwable) { emptyList() }

    private fun saveIndex(ctx: Context, mk: ByteArray, list: List<VItem>) {
        val arr = JSONArray()
        for (v in list) arr.put(JSONObject().put("id", v.id).put("n", v.name).put("m", v.mime).put("v", v.video).put("t", v.taken).put("s", v.size).put("w", v.w).put("h", v.h).put("d", v.dur).put("a", v.added).put("p", v.path).put("h", v.hash))
        val cur = indexFile(ctx)
        if (cur.exists() && runCatching { parseIndex(cur, mk) }.isSuccess) cur.copyTo(File(cur.parentFile, "index.bak"), overwrite = true)
        VaultCrypto.atomicWrite(indexFile(ctx), VaultCrypto.seal(VaultCrypto.softKey(VaultCrypto.sub(mk, "index")), arr.toString().toByteArray(), "sg-index".toByteArray(), soft = true))
    }

    /** Encrypts one file into the vault and verifies it by decrypting again. Returns null on any failure (original stays untouched). */
    @Synchronized fun importOne(ctx: Context, m: Media, mk: ByteArray): VItem? {
        val id = hex(VaultCrypto.random(16))
        val aad = id.toByteArray()
        val tmp = File(dir(ctx), "$id.tmp"); val dst = binFile(ctx, id)
        try {
            val st = streaming(mk)
            val md = MessageDigest.getInstance("SHA-256"); var total = 0L
            // without this Android blanks the location inside photos, so the vault copy would not be the true original
            val source = try { ctx.contentResolver.openInputStream(MediaStore.setRequireOriginal(m.uri)) } catch (_: Throwable) { null }
            val ins = source ?: ctx.contentResolver.openInputStream(m.uri) ?: return null
            ins.use { i -> st.newEncryptingStream(FileOutputStream(tmp), aad).use { o ->
                val buf = ByteArray(64 * 1024)
                while (true) { val n = i.read(buf); if (n < 0) break; md.update(buf, 0, n); o.write(buf, 0, n); total += n }
            } }
            val md2 = MessageDigest.getInstance("SHA-256"); var total2 = 0L
            st.newDecryptingStream(FileInputStream(tmp), aad).use { i ->
                val buf = ByteArray(64 * 1024)
                while (true) { val n = i.read(buf); if (n < 0) break; md2.update(buf, 0, n); total2 += n }
            }
            val sum = md.digest()
            if (total == 0L || total != total2 || !sum.contentEquals(md2.digest())) { tmp.delete(); return null }
            val hash = hex(sum)
            val now = readIndex(ctx, mk)
            now.firstOrNull { it.size == total && sameContent(ctx, mk, it, hash) }?.let { tmp.delete(); return it }
            if (!tmp.renameTo(dst)) { wipe(tmp); return null }
            // encrypted thumbnail
            try {
                val bmp = ctx.contentResolver.loadThumbnail(m.uri, Size(360, 360), null)
                val bo = java.io.ByteArrayOutputStream(); bmp.compress(Bitmap.CompressFormat.JPEG, 80, bo); bmp.recycle()
                File(dir(ctx), "$id.t").writeBytes(VaultCrypto.seal(VaultCrypto.softKey(VaultCrypto.sub(mk, "thumb")), bo.toByteArray(), aad, soft = true))
            } catch (_: Throwable) {}
            val item = VItem(id, m.name, m.mime, m.isVideo, m.taken, total, m.w, m.h, m.duration, System.currentTimeMillis(), m.path, hash)
            saveIndex(ctx, mk, now + item)
            return item
        } catch (_: Throwable) { wipe(tmp); wipe(dst); return null }
    }

    private fun digest(i: InputStream): String = i.use {
        val md = MessageDigest.getInstance("SHA-256"); val b = ByteArray(256 * 1024)
        while (true) { val n = it.read(b); if (n < 0) break; md.update(b, 0, n) }
        hex(md.digest())
    }
    /** True only if the stored file really decrypts to this content (a damaged copy never counts as "already there"). */
    private fun sameContent(ctx: Context, mk: ByteArray, v: VItem, hash: String) =
        (v.hash.isEmpty() || v.hash == hash) && runCatching { digest(decryptStream(ctx, mk, v.id)) == hash }.getOrDefault(false)

    /** Ids of extra copies of identical content; the oldest copy of each is kept. Unreadable files are never listed. */
    fun duplicates(ctx: Context, mk: ByteArray, progress: (Int, Int) -> Unit): List<String> {
        val groups = loadIndex(ctx, mk).groupBy { it.size }.values.filter { it.size > 1 }
        val total = groups.sumOf { it.size }; var done = 0
        val extra = ArrayList<String>()
        for (g in groups) {
            val seen = HashSet<String>()
            for (v in g.sortedBy { it.added }) {
                progress(++done, total)
                val h = runCatching { digest(decryptStream(ctx, mk, v.id)) }.getOrNull() ?: continue
                if (!seen.add(h)) extra.add(v.id)
            }
        }
        return extra
    }

    fun decryptStream(ctx: Context, mk: ByteArray, id: String): InputStream = streaming(mk).newDecryptingStream(FileInputStream(binFile(ctx, id)), id.toByteArray())

    fun readThumb(ctx: Context, mk: ByteArray, id: String): Bitmap? = try {
        if (!File(dir(ctx), "$id.t").exists()) rebuildThumb(ctx, mk, id)
        val b = VaultCrypto.open(VaultCrypto.softKey(VaultCrypto.sub(mk, "thumb")), File(dir(ctx), "$id.t").readBytes(), id.toByteArray())
        BitmapFactory.decodeByteArray(b, 0, b.size)
    } catch (_: Throwable) { null }

    /** After a restore from a safety copy: make the small preview again, in memory, and store it encrypted. */
    private fun rebuildThumb(ctx: Context, mk: ByteArray, id: String) {
        val item = loadIndex(ctx, mk).find { it.id == id } ?: return
        val bmp = if (!item.video) readImage(ctx, mk, id, 360) else {
            val channel = streaming(mk).newSeekableDecryptingChannel(FileChannel.open(binFile(ctx, id).toPath(), StandardOpenOption.READ), id.toByteArray())
            val source = object : android.media.MediaDataSource() {
                override fun getSize() = channel.size()
                @Synchronized override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int { channel.position(position); return channel.read(ByteBuffer.wrap(buffer, offset, size)) }
                override fun close() = channel.close()
            }
            val r = android.media.MediaMetadataRetriever()
            try { r.setDataSource(source); r.getScaledFrameAtTime(0, android.media.MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 360, 360) } finally { r.release(); source.close() }
        } ?: return
        val bo = java.io.ByteArrayOutputStream(); bmp.compress(Bitmap.CompressFormat.JPEG, 80, bo)
        File(dir(ctx), "$id.t").writeBytes(VaultCrypto.seal(VaultCrypto.softKey(VaultCrypto.sub(mk, "thumb")), bo.toByteArray(), id.toByteArray(), soft = true))
    }

    /** Decrypts into memory only and decodes at a size that fits the screen. */
    fun readImage(ctx: Context, mk: ByteArray, id: String, maxSide: Int): Bitmap? = try {
        val bytes = decryptStream(ctx, mk, id).use { it.readBytes() }
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o)
        var s = 1; while (maxOf(o.outWidth, o.outHeight) / (s * 2) >= maxSide) s *= 2
        var bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = s })
        val rot = try { ExifInterface(ByteArrayInputStream(bytes)).getAttributeInt(ExifInterface.TAG_ORIENTATION, 1) } catch (_: Throwable) { 1 }
        val deg = when (rot) { 6 -> 90f; 3 -> 180f; 8 -> 270f; else -> 0f }
        if (bmp != null && deg != 0f) bmp = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, Matrix().apply { postRotate(deg) }, true)
        bytes.fill(0)
        bmp
    } catch (_: Throwable) { null }

    @Synchronized fun remove(ctx: Context, mk: ByteArray, ids: Collection<String>, overwrite: Boolean = true) {
        // index first: a crash in between leaves an unused file behind, never a listed item without its file
        saveIndex(ctx, mk, readIndex(ctx, mk).filter { it.id !in ids })
        for (id in ids) for (f in listOf(binFile(ctx, id), File(dir(ctx), "$id.t"))) if (overwrite) wipe(f) else f.delete()
    }

    /**
     * Decrypts back into the normal gallery and removes it from the vault.
     * folder == null: the folder it came from, with its original date. Otherwise a folder of that name; today = stamp it with today's date.
     */
    fun restore(ctx: Context, mk: ByteArray, item: VItem, folder: String?, today: Boolean): Boolean {
        val base = if (item.video) "Movies/" else "Pictures/"
        val wanted = if (folder != null) base + folder else item.path.trimEnd('/').ifEmpty { base + "Jharokha Restored" }
        // Android only lets an app write into some folders (not e.g. another app's own folder): fall back to a safe one
        val dst = insertInto(ctx, item, wanted, today) ?: insertInto(ctx, item, base + "Jharokha Restored", today) ?: return false
        return try {
            val md = MessageDigest.getInstance("SHA-256")
            java.security.DigestInputStream(decryptStream(ctx, mk, item.id), md).use { i -> ctx.contentResolver.openOutputStream(dst)!!.use { o -> i.copyTo(o, 256 * 1024) } }
            val hash = hex(md.digest())
            // the file in the gallery is read back; the vault copy is removed only if it is byte for byte the same
            check(digest(ctx.contentResolver.openInputStream(dst)!!) == hash) { "copy differs" }
            val now = System.currentTimeMillis()
            if (today && !item.video) try {
                ctx.contentResolver.openFileDescriptor(dst, "rw")!!.use { fd ->
                    val e = ExifInterface(fd.fileDescriptor)
                    val s = java.text.SimpleDateFormat("yyyy:MM:dd HH:mm:ss", java.util.Locale.US).format(java.util.Date(now))
                    e.setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL, s); e.setAttribute(ExifInterface.TAG_DATETIME, s); e.setAttribute(ExifInterface.TAG_DATETIME_DIGITIZED, s)
                    e.saveAttributes()
                }
                val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                ctx.contentResolver.openInputStream(dst)!!.use { BitmapFactory.decodeStream(it, null, o) }
                check(o.outWidth > 0) { "date edit broke the file" }
            } catch (_: Throwable) {
                // changing the date is not worth a damaged photo: put the exact original bytes back
                decryptStream(ctx, mk, item.id).use { i -> ctx.contentResolver.openOutputStream(dst, "wt")!!.use { o -> i.copyTo(o, 256 * 1024) } }
                check(digest(ctx.contentResolver.openInputStream(dst)!!) == hash) { "copy differs" }
            }
            ctx.contentResolver.update(dst, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
            if (!today && item.taken > 0) try {
                // photos without a camera date would otherwise jump to today
                ctx.contentResolver.query(dst, arrayOf(MediaStore.MediaColumns.DATA), null, null, null)?.use { c ->
                    if (c.moveToFirst()) { val p = c.getString(0); if (File(p).setLastModified(item.taken)) android.media.MediaScannerConnection.scanFile(ctx, arrayOf(p), null, null) }
                }
            } catch (_: Throwable) {}
            remove(ctx, mk, listOf(item.id), overwrite = false); true
        } catch (_: Throwable) { try { ctx.contentResolver.delete(dst, null, null) } catch (_: Throwable) {}; false }
    }
    private fun insertInto(ctx: Context, item: VItem, rel: String, today: Boolean): Uri? = try {
        val coll = if (rel.startsWith("Download")) MediaStore.Downloads.EXTERNAL_CONTENT_URI else if (item.video) MediaStore.Video.Media.EXTERNAL_CONTENT_URI else MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        ctx.contentResolver.insert(coll, ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, item.name); put(MediaStore.MediaColumns.MIME_TYPE, item.mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, rel); put(MediaStore.MediaColumns.IS_PENDING, 1)
            val t = if (today) System.currentTimeMillis() else item.taken
            if (t > 0) put(MediaStore.MediaColumns.DATE_TAKEN, t)
        })
    } catch (_: Throwable) { null }

    /** Copies the still-encrypted vault (header, index, files) to Downloads/SambhavVaultBackup so it can be opened on a computer with the recovery key. */
    fun exportBackup(ctx: Context): Int {
        val coll = MediaStore.Downloads.EXTERNAL_CONTENT_URI
        try { ctx.contentResolver.delete(coll, "${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ?", arrayOf("Download/SambhavVaultBackup%")) } catch (_: Throwable) {}
        var n = 0
        fun put(sub: String, name: String, f: File) {
            val cv = ContentValues().apply { put(MediaStore.MediaColumns.DISPLAY_NAME, name); put(MediaStore.MediaColumns.MIME_TYPE, "application/octet-stream"); put(MediaStore.MediaColumns.RELATIVE_PATH, "Download/SambhavVaultBackup" + sub) }
            val u = ctx.contentResolver.insert(coll, cv) ?: return
            f.inputStream().use { i -> ctx.contentResolver.openOutputStream(u)!!.use { o -> i.copyTo(o, 64 * 1024) } }; n++
        }
        val root = VaultCrypto.root(ctx)
        File(root, "vault.hdr").takeIf { it.exists() }?.let { put("", "vault.hdr", it) }
        File(root, "index.bin").takeIf { it.exists() }?.let { put("", "index.bin", it) }
        dir(ctx).listFiles { f -> f.name.endsWith(".bin") }?.forEach { put("/data", it.name, it) }
        return n
    }

    /** Best-effort overwrite, then delete (flash storage may keep old blocks; the data was ciphertext anyway). */
    fun wipe(f: File) {
        try {
            if (f.exists()) {
                val len = f.length()
                if (len in 1..(512L shl 20)) java.io.RandomAccessFile(f, "rw").use { r -> val z = ByteArray(64 * 1024); var left = len; while (left > 0) { val n = minOf(left, z.size.toLong()).toInt(); r.write(z, 0, n); left -= n }; r.fd.sync() }
            }
        } catch (_: Throwable) {}
        f.delete()
    }

    private fun wipeTree(d: File) { d.listFiles()?.forEach { if (it.isDirectory) wipeTree(it) else wipe(it) }; d.delete() }
    /** Erases only the folder that is open now; the others are not touched. */
    fun wipeCurrent(ctx: Context) {
        val d = VaultCrypto.root(ctx)
        if (VaultCrypto.isMain()) VaultCrypto.setBioWrap(ctx, null)
        VaultSession.lock(); wipeTree(d)
        if (!VaultCrypto.exists(ctx)) VaultCrypto.deleteAllKeys()
    }
    fun wipeAll(ctx: Context) {
        VaultSession.lock()
        wipeTree(File(ctx.filesDir, "v1")); wipeTree(File(ctx.filesDir, "vx")); File(ctx.filesDir, "vault_state.bin").delete()
        VaultCrypto.deleteAllKeys()
    }
}

// ------------------------------------------------------------------ Coil: encrypted thumbs/images decrypted in memory only
class VaultThumb(val id: String)
class VaultThumbKeyer : Keyer<VaultThumb> { override fun key(data: VaultThumb, options: Options) = "vt:${data.id}" }
class VaultThumbFetcher(private val d: VaultThumb, private val o: Options) : Fetcher {
    override suspend fun fetch(): FetchResult? {
        val mk = VaultSession.key() ?: return null
        val bmp = withContext(Dispatchers.IO) { VaultStore.readThumb(o.context, mk, d.id) } ?: return null
        return DrawableResult(android.graphics.drawable.BitmapDrawable(o.context.resources, bmp), false, DataSource.DISK)
    }
    class Factory : Fetcher.Factory<VaultThumb> { override fun create(data: VaultThumb, options: Options, imageLoader: ImageLoader): Fetcher = VaultThumbFetcher(data, options) }
}
class VaultImage(val id: String)

// ------------------------------------------------------------------ Media3: stream-decrypt a video while it plays (no temp file)
@UnstableApi
class VaultDataSource(private val ctx: Context) : BaseDataSource(false) {
    private var ch: SeekableByteChannel? = null
    private var uri: Uri? = null
    private var remaining = 0L
    override fun open(dataSpec: DataSpec): Long {
        val mk = VaultSession.key() ?: throw java.io.IOException("locked")
        val id = dataSpec.uri.host ?: throw java.io.IOException("bad uri")
        uri = dataSpec.uri
        transferInitializing(dataSpec)
        val raw = FileChannel.open(VaultStore.binFile(ctx, id).toPath(), StandardOpenOption.READ)
        val c = VaultStore.streaming(mk).newSeekableDecryptingChannel(raw, id.toByteArray())
        ch = c
        c.position(dataSpec.position)
        remaining = if (dataSpec.length == C.LENGTH_UNSET.toLong()) c.size() - dataSpec.position else dataSpec.length
        transferStarted(dataSpec)
        return remaining
    }
    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (remaining == 0L) return C.RESULT_END_OF_INPUT
        val n = ch!!.read(ByteBuffer.wrap(buffer, offset, minOf(length.toLong(), remaining).toInt()))
        if (n < 0) return C.RESULT_END_OF_INPUT
        remaining -= n; bytesTransferred(n); return n
    }
    override fun getUri(): Uri? = uri
    override fun close() { try { ch?.close() } finally { ch = null; uri = null; transferEnded() } }
}
