@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.sambhavjain.gallery

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaDataSource
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.Clock
import androidx.media3.datasource.DataSource
import androidx.media3.effect.Presentation
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.transformer.*
import java.io.File
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.StandardOpenOption
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Makes a smaller version of a vault file for the safety copy (the vault itself keeps the full original).
 * Returns the smaller file ENCRYPTED, or null when shrinking does not help or does not work.
 */
object SafetyShrink {
    fun clean(ctx: Context) { ctx.cacheDir.listFiles()?.filter { it.name.startsWith("sc_") }?.forEach { it.delete() } }

    fun shrink(ctx: Context, mk: ByteArray, item: VItem): File? {
        val original = VaultStore.binFile(ctx, item.id)
        if (item.size < (if (item.video) 8L shl 20 else 600L shl 10)) return null
        val plain = File(ctx.cacheDir, "sc_plain.tmp"); val enc = File(ctx.cacheDir, "sc_${item.id}.enc")
        return try {
            val ok = if (item.video) video(ctx, mk, item, plain) else photo(ctx, mk, item, plain)
            if (!ok || plain.length() == 0L || plain.length() > item.size * 8 / 10) null else {
                VaultStore.streaming(mk).newEncryptingStream(enc.outputStream(), item.id.toByteArray()).use { o -> plain.inputStream().use { it.copyTo(o, 64 * 1024) } }
                enc.takeIf { it.length() < original.length() }
            }
        } catch (_: Throwable) { enc.delete(); null } finally { plain.delete() }
    }

    private fun photo(ctx: Context, mk: ByteArray, item: VItem, out: File): Boolean {
        if (item.mime == "image/gif") return false
        var bmp = VaultStore.readImage(ctx, mk, item.id, 3072) ?: return false
        val big = maxOf(bmp.width, bmp.height)
        if (big > 3072) bmp = Bitmap.createScaledBitmap(bmp, bmp.width * 3072 / big, bmp.height * 3072 / big, true)
        out.outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 82, it) }
        return true
    }

    /** width and height as the video is shown on screen */
    private fun shownSize(ctx: Context, mk: ByteArray, item: VItem): Pair<Int, Int>? = try {
        val ch = VaultStore.streaming(mk).newSeekableDecryptingChannel(FileChannel.open(VaultStore.binFile(ctx, item.id).toPath(), StandardOpenOption.READ), item.id.toByteArray())
        val src = object : MediaDataSource() {
            override fun getSize() = ch.size()
            @Synchronized override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int { ch.position(position); return ch.read(ByteBuffer.wrap(buffer, offset, size)) }
            override fun close() = ch.close()
        }
        val r = MediaMetadataRetriever()
        try {
            r.setDataSource(src)
            val w = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)!!.toInt()
            val h = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)!!.toInt()
            val rot = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toInt() ?: 0
            if (rot % 180 != 0) h to w else w to h
        } finally { r.release(); src.close() }
    } catch (_: Throwable) { null }

    /** 720p H.265 at about 2.5 Mbit/s. The video is read straight from the vault; only the small result touches the cache. */
    private fun video(ctx: Context, mk: ByteArray, item: VItem, out: File): Boolean {
        val (w, h) = shownSize(ctx, mk, item) ?: return false
        val latch = CountDownLatch(1)
        var ok = false
        var running: Transformer? = null
        val main = Handler(Looper.getMainLooper())
        out.delete()
        main.post {
            try {
                val sources = DefaultMediaSourceFactory(DataSource.Factory { VaultDataSource(ctx) })
                val t = Transformer.Builder(ctx).setVideoMimeType(MimeTypes.VIDEO_H265)
                    .setAssetLoaderFactory(ExoPlayerAssetLoader.Factory(ctx, DefaultDecoderFactory.Builder(ctx).build(), Clock.DEFAULT, sources))
                    .setEncoderFactory(DefaultEncoderFactory.Builder(ctx).setRequestedVideoEncoderSettings(VideoEncoderSettings.Builder().setBitrate(2_500_000).build()).build())
                    .addListener(object : Transformer.Listener {
                        override fun onCompleted(composition: Composition, exportResult: ExportResult) { ok = true; latch.countDown() }
                        override fun onError(composition: Composition, exportResult: ExportResult, e: ExportException) { latch.countDown() }
                    }).build()
                running = t
                val fx = if (minOf(w, h) > 720) listOf(Presentation.createForHeight(if (h > w) (h * 720 / w) / 2 * 2 else 720)) else emptyList()
                val mi = MediaItem.Builder().setUri(Uri.parse("vault://${item.id}")).setMimeType(item.mime).build()
                t.start(EditedMediaItem.Builder(mi).setEffects(Effects(emptyList(), fx)).build(), out.absolutePath)
            } catch (_: Throwable) { latch.countDown() }
        }
        if (!latch.await(40, TimeUnit.MINUTES)) main.post { running?.cancel() }
        return ok
    }
}
