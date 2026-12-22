package com.sambhavjain.gallery

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.MediaStore
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.json.JSONObject
import java.io.File

/**
 * An optional mirror of ONE vault in Documents/SambhavSafe/<random id>/, still encrypted. It stays on the phone if the app is
 * uninstalled. Only the vault's recovery key opens it (the PIN cannot: its hardware key dies with the app).
 */
object SafetyCopy {
    var status by mutableStateOf<String?>(null); private set
    var compress: Boolean
        get() = Prefs.bool("safety_small", true)
        set(v) = Prefs.put("safety_small", v)
    private fun marker(ctx: Context) = File(VaultCrypto.root(ctx), "safety.txt")
    fun folder(ctx: Context): String? = marker(ctx).takeIf { it.exists() }?.readText()?.trim()?.takeIf { it.isNotEmpty() }
    fun enable(ctx: Context) {
        if (folder(ctx) != null) return
        val id = File(VaultCrypto.root(ctx), "safety.id")
        if (!id.exists()) id.writeText("Documents/SambhavSafe/" + VaultCrypto.random(4).joinToString("") { "%02x".format(it) })
        marker(ctx).writeText(id.readText())
    }
    fun disable(ctx: Context) {
        folder(ctx)?.let { base ->
            File(VaultCrypto.root(ctx), "safety.id").writeText(base)
            existing(ctx, base).values.forEach { runCatching { ctx.contentResolver.delete(it.first, null, null) } }
        }
        marker(ctx).delete()
    }

    private val coll: Uri = MediaStore.Files.getContentUri("external")

    /** "sub/name" -> (uri, size) of the files this app already wrote there */
    private fun existing(ctx: Context, base: String): Map<String, Pair<Uri, Long>> {
        val out = HashMap<String, Pair<Uri, Long>>()
        ctx.contentResolver.query(coll, arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.RELATIVE_PATH, MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.SIZE),
            "${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ?", arrayOf("$base/%"), null)?.use { c ->
            while (c.moveToNext()) out[c.getString(1).removePrefix("$base/") + c.getString(2)] = ContentUris.withAppendedId(coll, c.getLong(0)) to c.getLong(3)
        }
        return out
    }

    private fun sha(s: java.io.InputStream): ByteArray = s.use { i ->
        val md = java.security.MessageDigest.getInstance("SHA-256"); val b = ByteArray(64 * 1024)
        while (true) { val n = i.read(b); if (n < 0) break; md.update(b, 0, n) }
        md.digest()
    }

    /** Writes one file, reads it back and compares. It only becomes visible once it is complete and identical. */
    private fun write(ctx: Context, rel: String, name: String, src: File): Uri {
        val cr = ctx.contentResolver
        val u = cr.insert(coll, ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name); put(MediaStore.MediaColumns.MIME_TYPE, "application/octet-stream")
            put(MediaStore.MediaColumns.RELATIVE_PATH, rel); put(MediaStore.MediaColumns.IS_PENDING, 1)
        }) ?: error("cannot create $name")
        try {
            src.inputStream().use { i -> cr.openOutputStream(u)!!.use { o -> i.copyTo(o, 64 * 1024) } }
            check(sha(cr.openInputStream(u)!!).contentEquals(sha(src.inputStream()))) { "copy differs" }
            cr.update(u, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
            return u
        } catch (e: Throwable) { cr.delete(u, null, null); throw e }
    }

    private fun same(ctx: Context, u: Uri, f: File) = runCatching { sha(ctx.contentResolver.openInputStream(u)!!).contentEquals(sha(f.inputStream())) }.getOrDefault(false)

    /**
     * Brings the mirror up to date. Nothing that is already there and unchanged is written again, and an old file is removed
     * only after its replacement has been written and verified. Returns false if something could not be copied.
     */
    @Synchronized fun sync(ctx: Context): Boolean {
        val base = folder(ctx) ?: return true
        return try {
            val cr = ctx.contentResolver
            val root = VaultCrypto.root(ctx)
            // thumbnails are not mirrored: they can be rebuilt and would only take space
            val want = File(root, "data").listFiles()?.filter { it.name.endsWith(".bin") }?.associateBy { "data/" + it.name } ?: emptyMap()
            val have = existing(ctx, base)
            val slot = VaultCrypto.slot
            val mk = VaultSession.key()?.copyOf() ?: return false
            try {
                // what was written for each file last time (a smaller copy has a different size from the vault file)
                val record = File(root, "safety.sizes")
                val sizes = runCatching { JSONObject(record.readText()) }.getOrDefault(JSONObject())
                val items = VaultStore.loadIndex(ctx, mk).associateBy { it.id }
                val small = compress
                var done = 0
                for ((key, f) in want) {
                    done++
                    val id = f.name.removeSuffix(".bin")
                    val old = have[key]
                    val expected = if (small) sizes.optLong(id, -1L) else f.length()
                    if (old != null && old.second == expected) continue          // already there: never written again
                    check(VaultSession.unlocked && VaultCrypto.slot == slot) { "vault closed" }
                    status = "Updating safety copy $done / ${want.size} — keep this screen open"
                    val item = items[id]
                    val shrunk = if (small && item != null) SafetyShrink.shrink(ctx, mk, item) else null
                    try {
                        check(VaultSession.unlocked && VaultCrypto.slot == slot) { "vault closed" }
                        val source = shrunk ?: f
                        if (old == null || old.second != source.length()) {
                            have["$key.new"]?.let { cr.delete(it.first, null, null) }
                            val fresh = write(ctx, "$base/data/", "${f.name}.new", source)
                            old?.let { cr.delete(it.first, null, null) }           // only after the new one is verified
                            cr.update(fresh, ContentValues().apply { put(MediaStore.MediaColumns.DISPLAY_NAME, f.name) }, null, null)
                        }
                        sizes.put(id, source.length()); record.writeText(sizes.toString())
                    } finally { shrunk?.delete() }
                }
            } finally { mk.fill(0); status = null }
            for (n in listOf("vault.hdr", "index.bin")) {
                val f = File(root, n); if (!f.exists()) continue
                val old = have[n]
                if (old != null && same(ctx, old.first, f)) continue
                have["$n.new"]?.let { cr.delete(it.first, null, null) }
                val fresh = write(ctx, "$base/", "$n.new", f)
                old?.let { cr.delete(it.first, null, null) }
                cr.update(fresh, ContentValues().apply { put(MediaStore.MediaColumns.DISPLAY_NAME, n) }, null, null)
            }
            // anything else in our folder is a leftover: old files, half-written ones and "name (1)" copies
            for ((key, v) in existing(ctx, base)) if (key !in want && key != "vault.hdr" && key != "index.bin") cr.delete(v.first, null, null)
            true
        } catch (_: Throwable) { false }
    }

    fun sizeOnDisk(ctx: Context): Long = folder(ctx)?.let { base -> existing(ctx, base).values.sumOf { it.second } } ?: 0L

    /** Copies a safety folder chosen by the user (after a reinstall) back into the app as a vault. Open it with its recovery key. */
    fun importFrom(ctx: Context, tree: Uri): Boolean {
        fun children(docId: String): Map<String, String> {
            val out = HashMap<String, String>()
            ctx.contentResolver.query(DocumentsContract.buildChildDocumentsUriUsingTree(tree, docId), arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME, DocumentsContract.Document.COLUMN_DOCUMENT_ID), null, null, null)?.use { c ->
                while (c.moveToNext()) out[c.getString(0)] = c.getString(1)
            }
            return out
        }
        val slotDir = File(ctx.filesDir, "vx/" + VaultCrypto.random(8).joinToString("") { "%02x".format(it) })
        return try {
            val top = children(DocumentsContract.getTreeDocumentId(tree))
            val hdr = top["vault.hdr"] ?: top["vault.hdr.new"] ?: return false
            val index = top["index.bin"] ?: top["index.bin.new"] ?: return false
            fun copy(docId: String, dst: File) { dst.parentFile?.mkdirs(); ctx.contentResolver.openInputStream(DocumentsContract.buildDocumentUriUsingTree(tree, docId))!!.use { i -> dst.outputStream().use { i.copyTo(it, 64 * 1024) } } }
            top["data"]?.let { d -> val all = children(d); all.forEach { (n, id) -> if (n.contains('/')) return@forEach
                if (n.endsWith(".bin")) copy(id, File(slotDir, "data/$n")) else if (n.endsWith(".bin.new") && n.removeSuffix(".new") !in all) copy(id, File(slotDir, "data/" + n.removeSuffix(".new"))) } }
            copy(index, File(slotDir, "index.bin"))
            copy(hdr, File(slotDir, "vault.hdr.in"))
            val o = JSONObject(File(slotDir, "vault.hdr.in").readText())
            o.remove("wb"); o.put("st", false)           // fingerprint keys of the old install no longer exist
            File(slotDir, "vault.hdr").writeText(o.toString()); File(slotDir, "vault.hdr.in").delete()
            true
        } catch (_: Throwable) { slotDir.deleteRecursively(); false }
    }
}
