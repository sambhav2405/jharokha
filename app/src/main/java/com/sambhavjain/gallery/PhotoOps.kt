package com.sambhavjain.gallery

import android.content.ContentValues
import android.content.Context
import android.graphics.*
import android.graphics.ImageDecoder
import android.net.Uri
import android.provider.MediaStore
import kotlin.math.*

data class Stroke(val pts: List<Pair<Float, Float>>, val color: Int, val width: Float)
data class TextItem(val text: String, val x: Float, val y: Float, val color: Int, val size: Float)
data class BlurBox(val l: Float, val t: Float, val r: Float, val b: Float, val pixel: Boolean)

data class Params(
    val rot: Int = 0, val flipH: Boolean = false, val flipV: Boolean = false, val straighten: Float = 0f,
    val crop: List<Float> = listOf(0f, 0f, 1f, 1f),
    val bright: Float = 0f, val contrast: Float = 0f, val sat: Float = 0f, val warm: Float = 0f, val tint: Float = 0f,
    val sharp: Float = 0f, val vig: Float = 0f, val high: Float = 0f, val shad: Float = 0f, val filter: Int = 0,
    val strokes: List<Stroke> = emptyList(), val texts: List<TextItem> = emptyList(), val blurs: List<BlurBox> = emptyList(),
    val resize: Int = 100,
)

val FILTERS = listOf("Original", "Vivid", "Warm", "Cool", "B&W", "Sepia", "Fade", "Noir", "Vintage", "Drama", "Mint", "Rose")

object PhotoOps {
    fun load(ctx: Context, uri: Uri, maxSide: Int): Bitmap? = try {
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(ctx.contentResolver, uri)) { dec, info, _ ->
            dec.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            val big = max(info.size.width, info.size.height)
            if (big > maxSide) { val s = maxSide.toFloat() / big; dec.setTargetSize((info.size.width * s).toInt().coerceAtLeast(1), (info.size.height * s).toInt().coerceAtLeast(1)) }
        }.copy(Bitmap.Config.ARGB_8888, true)
    } catch (_: Throwable) { null }

    private fun filterMatrix(i: Int): ColorMatrix = ColorMatrix().apply {
        when (i) {
            1 -> { setSaturation(1.5f); postConcat(ColorMatrix(floatArrayOf(1.1f, 0f, 0f, 0f, -8f, 0f, 1.1f, 0f, 0f, -8f, 0f, 0f, 1.1f, 0f, -8f, 0f, 0f, 0f, 1f, 0f))) }
            2 -> set(floatArrayOf(1.12f, 0f, 0f, 0f, 8f, 0f, 1.02f, 0f, 0f, 0f, 0f, 0f, 0.85f, 0f, -8f, 0f, 0f, 0f, 1f, 0f))
            3 -> set(floatArrayOf(0.88f, 0f, 0f, 0f, -5f, 0f, 1f, 0f, 0f, 0f, 0f, 0f, 1.15f, 0f, 10f, 0f, 0f, 0f, 1f, 0f))
            4 -> setSaturation(0f)
            5 -> set(floatArrayOf(0.393f, 0.769f, 0.189f, 0f, 0f, 0.349f, 0.686f, 0.168f, 0f, 0f, 0.272f, 0.534f, 0.131f, 0f, 0f, 0f, 0f, 0f, 1f, 0f))
            6 -> { setSaturation(0.7f); postConcat(ColorMatrix(floatArrayOf(0.85f, 0f, 0f, 0f, 38f, 0f, 0.85f, 0f, 0f, 38f, 0f, 0f, 0.85f, 0f, 38f, 0f, 0f, 0f, 1f, 0f))) }
            7 -> { setSaturation(0f); postConcat(ColorMatrix(floatArrayOf(1.5f, 0f, 0f, 0f, -55f, 0f, 1.5f, 0f, 0f, -55f, 0f, 0f, 1.5f, 0f, -55f, 0f, 0f, 0f, 1f, 0f))) }
            8 -> { setSaturation(0.65f); postConcat(ColorMatrix(floatArrayOf(1.1f, 0.05f, 0f, 0f, 14f, 0f, 1f, 0f, 0f, 6f, 0f, 0f, 0.8f, 0f, -4f, 0f, 0f, 0f, 1f, 0f))) }
            9 -> { setSaturation(1.2f); postConcat(ColorMatrix(floatArrayOf(1.35f, 0f, 0f, 0f, -45f, 0f, 1.35f, 0f, 0f, -45f, 0f, 0f, 1.35f, 0f, -45f, 0f, 0f, 0f, 1f, 0f))) }
            10 -> set(floatArrayOf(0.9f, 0f, 0f, 0f, 0f, 0f, 1.08f, 0f, 0f, 10f, 0f, 0f, 1.05f, 0f, 8f, 0f, 0f, 0f, 1f, 0f))
            11 -> set(floatArrayOf(1.1f, 0f, 0f, 0f, 14f, 0f, 0.95f, 0f, 0f, 0f, 0f, 0f, 1f, 0f, 6f, 0f, 0f, 0f, 1f, 0f))
            else -> reset()
        }
    }

    private fun adjustMatrix(p: Params): ColorMatrix {
        val cm = ColorMatrix()
        val b = p.bright * 120f
        val c = 1f + p.contrast
        val t = (1f - c) * 128f
        cm.postConcat(ColorMatrix(floatArrayOf(c, 0f, 0f, 0f, t + b, 0f, c, 0f, 0f, t + b, 0f, 0f, c, 0f, t + b, 0f, 0f, 0f, 1f, 0f)))
        cm.postConcat(ColorMatrix().apply { setSaturation(1f + p.sat) })
        val w = p.warm * 40f; val ti = p.tint * 30f
        cm.postConcat(ColorMatrix(floatArrayOf(1f, 0f, 0f, 0f, w, 0f, 1f, 0f, 0f, -ti, 0f, 0f, 1f, 0f, -w, 0f, 0f, 0f, 1f, 0f)))
        if (p.filter != 0) cm.postConcat(filterMatrix(p.filter))
        return cm
    }

    /** geometry only: rotate / flip / straighten (crop applied separately) */
    fun geometry(src: Bitmap, p: Params): Bitmap {
        var b = src
        if (p.rot != 0 || p.flipH || p.flipV) {
            val m = Matrix(); m.postRotate(p.rot * 90f); m.postScale(if (p.flipH) -1f else 1f, if (p.flipV) -1f else 1f)
            b = Bitmap.createBitmap(b, 0, 0, b.width, b.height, m, true)
        }
        if (abs(p.straighten) > 0.05f) {
            val a = Math.toRadians(abs(p.straighten).toDouble()); val r = max(b.width.toFloat() / b.height, b.height.toFloat() / b.width)
            val s = (cos(a) + sin(a) * r).toFloat()
            val out = Bitmap.createBitmap(b.width, b.height, Bitmap.Config.ARGB_8888)
            val m = Matrix(); m.postRotate(p.straighten, b.width / 2f, b.height / 2f); m.postScale(s, s, b.width / 2f, b.height / 2f)
            Canvas(out).drawBitmap(b, m, Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG))
            b = out
        }
        return b
    }

    fun render(src: Bitmap, p: Params, withCrop: Boolean = true, withOverlays: Boolean = false): Bitmap {
        var b = geometry(src, p)
        if (withCrop) {
            val (l, t, r, bt) = p.crop
            if (l > 0.001f || t > 0.001f || r < 0.999f || bt < 0.999f) {
                val x = (l * b.width).toInt().coerceIn(0, b.width - 2); val y = (t * b.height).toInt().coerceIn(0, b.height - 2)
                b = Bitmap.createBitmap(b, x, y, ((r - l) * b.width).toInt().coerceIn(2, b.width - x), ((bt - t) * b.height).toInt().coerceIn(2, b.height - y))
            }
        }
        // colour
        val cm = adjustMatrix(p)
        var out = Bitmap.createBitmap(b.width, b.height, Bitmap.Config.ARGB_8888)
        Canvas(out).drawBitmap(b, 0f, 0f, Paint().apply { colorFilter = ColorMatrixColorFilter(cm) })
        if (p.high != 0f || p.shad != 0f || p.vig != 0f) pixelPass(out, p)
        if (p.sharp > 0f) out = sharpen(out, p.sharp)
        // blur / pixelate boxes
        for (bx in p.blurs) obscure(out, bx)
        if (withOverlays) drawOverlays(Canvas(out), out.width, out.height, p)
        if (p.resize in 5..99) out = Bitmap.createScaledBitmap(out, (out.width * p.resize / 100).coerceAtLeast(1), (out.height * p.resize / 100).coerceAtLeast(1), true)
        return out
    }

    private fun pixelPass(bm: Bitmap, p: Params) {
        val w = bm.width; val h = bm.height; val px = IntArray(w * h); bm.getPixels(px, 0, w, 0, 0, w, h)
        val cx = w / 2f; val cy = h / 2f; val maxD = sqrt(cx * cx + cy * cy)
        for (y in 0 until h) for (x in 0 until w) {
            val c = px[y * w + x]
            var r = (c shr 16) and 255; var g = (c shr 8) and 255; var b = c and 255
            val l = (0.299f * r + 0.587f * g + 0.114f * b) / 255f
            var add = 0f
            if (p.shad != 0f) add += p.shad * 60f * (1f - l) * (1f - l)
            if (p.high != 0f) add += p.high * 60f * l * l
            var k = 1f
            if (p.vig > 0f) { val d = hypot(x - cx, y - cy) / maxD; k = 1f - p.vig * d * d * 1.1f }
            r = ((r + add) * k).toInt().coerceIn(0, 255); g = ((g + add) * k).toInt().coerceIn(0, 255); b = ((b + add) * k).toInt().coerceIn(0, 255)
            px[y * w + x] = (c and 0xFF000000.toInt()) or (r shl 16) or (g shl 8) or b
        }
        bm.setPixels(px, 0, w, 0, 0, w, h)
    }

    private fun sharpen(bm: Bitmap, amount: Float): Bitmap {
        val w = bm.width; val h = bm.height; val src = IntArray(w * h); bm.getPixels(src, 0, w, 0, 0, w, h)
        val dst = src.copyOf(); val a = amount * 1.2f
        for (y in 1 until h - 1) for (x in 1 until w - 1) {
            val i = y * w + x
            var rgb = 0
            for (sh in intArrayOf(16, 8, 0)) {
                val v = (src[i] shr sh and 255) * (1 + 4 * a) - a * ((src[i - 1] shr sh and 255) + (src[i + 1] shr sh and 255) + (src[i - w] shr sh and 255) + (src[i + w] shr sh and 255))
                rgb = rgb or (v.toInt().coerceIn(0, 255) shl sh)
            }
            dst[i] = (src[i] and 0xFF000000.toInt()) or rgb
        }
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888); out.setPixels(dst, 0, w, 0, 0, w, h); return out
    }

    private fun obscure(bm: Bitmap, bx: BlurBox) {
        val l = (bx.l * bm.width).toInt().coerceIn(0, bm.width - 2); val t = (bx.t * bm.height).toInt().coerceIn(0, bm.height - 2)
        val w = ((bx.r - bx.l) * bm.width).toInt().coerceIn(2, bm.width - l); val h = ((bx.b - bx.t) * bm.height).toInt().coerceIn(2, bm.height - t)
        val region = Bitmap.createBitmap(bm, l, t, w, h)
        val f = if (bx.pixel) max(w, h) / 14 else max(w, h) / 6
        val small = Bitmap.createScaledBitmap(region, max(2, w / max(f, 2)), max(2, h / max(f, 2)), true)
        val back = Bitmap.createScaledBitmap(small, w, h, bx.pixel.not())
        Canvas(bm).drawBitmap(back, l.toFloat(), t.toFloat(), null)
    }

    fun drawOverlays(c: Canvas, w: Int, h: Int, p: Params) {
        val sp = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
        for (s in p.strokes) {
            sp.color = s.color; sp.strokeWidth = s.width * w
            val path = Path(); s.pts.forEachIndexed { i, (x, y) -> if (i == 0) path.moveTo(x * w, y * h) else path.lineTo(x * w, y * h) }
            if (s.pts.size == 1) { sp.style = Paint.Style.FILL; c.drawCircle(s.pts[0].first * w, s.pts[0].second * h, s.width * w / 2, sp); sp.style = Paint.Style.STROKE } else c.drawPath(path, sp)
        }
        val tp = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
        for (t in p.texts) { tp.color = t.color; tp.textSize = t.size * w; tp.setShadowLayer(t.size * w * 0.06f, 0f, 0f, 0x88000000.toInt()); c.drawText(t.text, t.x * w, t.y * h + tp.textSize / 3, tp) }
    }

    fun saveJpeg(ctx: Context, bm: Bitmap, takenMs: Long, album: String = "Sambhav Gallery"): Uri? = try {
        val stamp = java.text.SimpleDateFormat("yyyyMMdd_HHmmss", java.util.Locale.US).format(java.util.Date())
        val cv = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "EDIT_$stamp.jpg"); put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
            put(MediaStore.MediaColumns.RELATIVE_PATH, "Pictures/$album"); put(MediaStore.MediaColumns.IS_PENDING, 1)
            if (takenMs > 0) put(MediaStore.MediaColumns.DATE_TAKEN, takenMs)
        }
        val u = ctx.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cv)!!
        ctx.contentResolver.openOutputStream(u)!!.use { bm.compress(Bitmap.CompressFormat.JPEG, 95, it) }
        ctx.contentResolver.update(u, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        MediaRepo.refresh(ctx); u
    } catch (_: Throwable) { null }
}
