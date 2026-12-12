package com.sambhavjain.gallery

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.ColorMatrixColorFilter
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke as DStroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.*
import kotlin.math.max
import kotlin.math.min

private enum class Tool(val label: String, val icon: androidx.compose.ui.graphics.vector.ImageVector) {
    Crop("Crop", Icons.Default.Crop), Adjust("Adjust", Icons.Default.Tune), Filters("Filters", Icons.Default.AutoAwesome),
    Draw("Draw", Icons.Default.Brush), Text("Text", Icons.Default.TextFields), Sticker("Sticker", Icons.Default.EmojiEmotions),
    Blur("Blur", Icons.Default.BlurOn), Resize("Resize", Icons.Default.PhotoSizeSelectLarge),
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PhotoEditorScreen(m: Media, nav: Nav) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val src by produceState<Bitmap?>(null, m.id) { value = withContext(Dispatchers.IO) { PhotoOps.load(ctx, m.uri, 1600) } }
    var p by remember { mutableStateOf(Params()) }
    val history = remember { mutableStateListOf<Params>() }
    var tool by remember { mutableStateOf(Tool.Adjust) }
    var preview by remember { mutableStateOf<Bitmap?>(null) }
    var saving by remember { mutableStateOf(false) }
    var aspect by remember { mutableStateOf<Float?>(null) }
    var pen by remember { mutableStateOf(Color(0xFFFF3B6B)) }
    var penW by remember { mutableFloatStateOf(0.012f) }
    var live by remember { mutableStateOf<List<Pair<Float, Float>>>(emptyList()) }
    var textDlg by remember { mutableStateOf<String?>(null) }   // "" text / emoji mode
    var dlgIsEmoji by remember { mutableStateOf(false) }
    var blurPixel by remember { mutableStateOf(false) }
    var dragStart by remember { mutableStateOf<Offset?>(null) }
    var dragNow by remember { mutableStateOf<Offset?>(null) }
    var disp by remember { mutableStateOf(IntSize(1, 1)) }

    var lastT by remember { mutableLongStateOf(0L) }
    fun commit(n: Params) { val now = System.currentTimeMillis(); if (now - lastT > 700) history.add(p); lastT = now; p = n }
    // re-render the preview when settings change (geometry / colour only; drawings are painted live on top)
    LaunchedEffect(src, p.rot, p.flipH, p.flipV, p.straighten, p.crop, p.bright, p.contrast, p.sat, p.warm, p.tint, p.sharp, p.vig, p.high, p.shad, p.filter, p.blurs, tool == Tool.Crop) {
        val s = src ?: return@LaunchedEffect
        delay(30)
        preview = withContext(Dispatchers.Default) { PhotoOps.render(s, p.copy(strokes = emptyList(), texts = emptyList()), withCrop = tool != Tool.Crop) }
    }
    val dark = false
    Column(Modifier.fillMaxSize().background(if (dark) Color(0xFF0B0C12) else MaterialTheme.colorScheme.background).systemBarsPadding()) {
        TopAppBar(title = { Text("Edit") }, navigationIcon = { IconButton({ nav.pop() }) { Icon(Icons.Default.Close, "Close editor") } },
            actions = {
                IconButton({ if (history.isNotEmpty()) { p = history.removeAt(history.lastIndex) } }, enabled = history.isNotEmpty()) { Icon(Icons.Default.Undo, "Undo") }
                IconButton({ commit(Params()) }, enabled = p != Params()) { Icon(Icons.Default.RestartAlt, "Reset") }
                Button({ saving = true; scope.launch {
                    val u = withContext(Dispatchers.Default) {
                        val full = PhotoOps.load(ctx, m.uri, 4096) ?: return@withContext null
                        PhotoOps.saveJpeg(ctx, PhotoOps.render(full, p, withCrop = true, withOverlays = true), m.taken)
                    }
                    saving = false
                    Host.toast(if (u != null) "Saved as a copy · Pictures/Sambhav Gallery" else "Save failed"); if (u != null) nav.pop()
                } }, enabled = !saving && src != null, modifier = Modifier.padding(end = 8.dp)) { Text(if (saving) "Saving…" else "Save copy") }
            })
        // image area
        Box(Modifier.weight(1f).fillMaxWidth().padding(8.dp), contentAlignment = Alignment.Center) {
            val bm = preview
            if (bm == null) CircularProgressIndicator() else {
                val ar = bm.width.toFloat() / bm.height
                Box(Modifier.aspectRatio(ar).onSizeChanged { disp = it }) {
                    Image(bm.asImageBitmap(), "Photo being edited", Modifier.fillMaxSize(), contentScale = ContentScale.FillBounds)
                    // live drawings
                    Canvas(Modifier.fillMaxSize()) {
                        if (tool != Tool.Crop) {
                            for (s in p.strokes + (if (live.isNotEmpty()) listOf(Stroke(live, pen.toArgb(), penW)) else emptyList())) {
                                val path = Path(); s.pts.forEachIndexed { i, (x, y) -> if (i == 0) path.moveTo(x * size.width, y * size.height) else path.lineTo(x * size.width, y * size.height) }
                                drawPath(path, Color(s.color), style = DStroke(width = s.width * size.width, cap = StrokeCap.Round, join = androidx.compose.ui.graphics.StrokeJoin.Round))
                                if (s.pts.size == 1) drawCircle(Color(s.color), s.width * size.width / 2, Offset(s.pts[0].first * size.width, s.pts[0].second * size.height))
                            }
                            for (t in p.texts) drawContext.canvas.nativeCanvas.drawText(t.text, t.x * size.width, t.y * size.height + t.size * size.width / 3,
                                android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { color = t.color; textSize = t.size * size.width; textAlign = android.graphics.Paint.Align.CENTER; setShadowLayer(t.size * size.width * 0.06f, 0f, 0f, 0x88000000.toInt()) })
                        }
                        if (tool == Tool.Blur) { val a = dragStart; val b = dragNow; if (a != null && b != null) drawRect(Color.White, Offset(min(a.x, b.x), min(a.y, b.y)), Size(kotlin.math.abs(a.x - b.x), kotlin.math.abs(a.y - b.y)), style = DStroke(2f)) }
                        if (tool == Tool.Crop) {
                            val (l, t, r, b) = p.crop
                            val tl = Offset(l * size.width, t * size.height); val sz = Size((r - l) * size.width, (b - t) * size.height)
                            drawRect(Color(0x99000000), Offset.Zero, Size(size.width, tl.y)); drawRect(Color(0x99000000), Offset(0f, tl.y + sz.height), Size(size.width, size.height - tl.y - sz.height))
                            drawRect(Color(0x99000000), Offset(0f, tl.y), Size(tl.x, sz.height)); drawRect(Color(0x99000000), Offset(tl.x + sz.width, tl.y), Size(size.width - tl.x - sz.width, sz.height))
                            drawRect(Color.White, tl, sz, style = DStroke(3f))
                            for (i in 1..2) { drawLine(Color(0x88FFFFFF), Offset(tl.x + sz.width * i / 3, tl.y), Offset(tl.x + sz.width * i / 3, tl.y + sz.height)); drawLine(Color(0x88FFFFFF), Offset(tl.x, tl.y + sz.height * i / 3), Offset(tl.x + sz.width, tl.y + sz.height * i / 3)) }
                            for (c in listOf(tl, tl + Offset(sz.width, 0f), tl + Offset(0f, sz.height), tl + Offset(sz.width, sz.height))) drawCircle(Color.White, 12f, c)
                        }
                    }
                    // gesture layer
                    Box(Modifier.fillMaxSize().pointerInput(tool, p.crop, aspect, pen, penW, blurPixel, disp) {
                        when (tool) {
                            Tool.Draw -> detectDragGestures(onDragStart = { live = listOf(it.x / size.width to it.y / size.height) },
                                onDragEnd = { if (live.isNotEmpty()) commit(p.copy(strokes = p.strokes + Stroke(live, pen.toArgb(), penW))); live = emptyList() },
                                onDragCancel = { live = emptyList() }) { ch, _ -> ch.consume(); live = live + (ch.position.x / size.width to ch.position.y / size.height) }
                            Tool.Blur -> detectDragGestures(onDragStart = { dragStart = it; dragNow = it }, onDragEnd = {
                                val a = dragStart; val b = dragNow
                                if (a != null && b != null && kotlin.math.abs(a.x - b.x) > 20 && kotlin.math.abs(a.y - b.y) > 20)
                                    commit(p.copy(blurs = p.blurs + BlurBox(min(a.x, b.x) / size.width, min(a.y, b.y) / size.height, max(a.x, b.x) / size.width, max(a.y, b.y) / size.height, blurPixel)))
                                dragStart = null; dragNow = null }, onDragCancel = { dragStart = null; dragNow = null }) { ch, _ -> ch.consume(); dragNow = ch.position }
                            Tool.Crop -> {
                                var mode = 0
                                detectDragGestures(onDragStart = { o ->
                                    val (l, t, r, b) = p.crop
                                    val pts = listOf(Offset(l * size.width, t * size.height), Offset(r * size.width, t * size.height), Offset(l * size.width, b * size.height), Offset(r * size.width, b * size.height))
                                    val near = pts.indexOfFirst { (it - o).getDistance() < 70f }
                                    mode = if (near >= 0) near + 1 else 5
                                }, onDragEnd = { history.add(p) }) { ch, d ->
                                    ch.consume()
                                    var (l, t, r, b) = p.crop
                                    val dx = d.x / size.width; val dy = d.y / size.height
                                    when (mode) {
                                        1 -> { l += dx; t += dy }; 2 -> { r += dx; t += dy }; 3 -> { l += dx; b += dy }; 4 -> { r += dx; b += dy }
                                        5 -> { val w = r - l; val h = b - t; l = (l + dx).coerceIn(0f, 1f - w); t = (t + dy).coerceIn(0f, 1f - h); r = l + w; b = t + h }
                                    }
                                    l = l.coerceIn(0f, 0.95f); t = t.coerceIn(0f, 0.95f); r = r.coerceIn(l + 0.05f, 1f); b = b.coerceIn(t + 0.05f, 1f)
                                    aspect?.let { a -> if (mode in 1..4) { val wpx = (r - l) * size.width; val hpx = wpx / a; val nb = t + hpx / size.height; if (nb <= 1f) b = nb else { val h2 = (1f - t) * size.height; r = (l + h2 * a / size.width).coerceAtMost(1f); b = 1f } } }
                                    p = p.copy(crop = listOf(l, t, r, b))
                                }
                            }
                            else -> {}
                        }
                    })
                }
            }
        }
        // tool panel
        Surface(tonalElevation = 2.dp) {
            Column(Modifier.navigationBarsPadding()) {
                Box(Modifier.heightIn(min = 120.dp).padding(horizontal = 12.dp, vertical = 8.dp)) { ToolPanel(tool, p, ::commit, aspect, { aspect = it }, pen, { pen = it }, penW, { penW = it }, blurPixel, { blurPixel = it }, { textDlg = ""; dlgIsEmoji = it }) }
                Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 6.dp)) {
                    for (t in Tool.values()) Column(Modifier.clip(RoundedCornerShape(12.dp)).clickable { tool = t }.padding(horizontal = 12.dp, vertical = 6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(t.icon, t.label, tint = if (tool == t) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(t.label, fontSize = 11.sp, color = if (tool == t) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
    textDlg?.let { cur ->
        var v by remember { mutableStateOf("") }
        Pop({ textDlg = null }, title = { Text(if (dlgIsEmoji) "Sticker" else "Text") }, text = {
            Column {
                OutlinedTextField(v, { v = it }, singleLine = true, label = { Text(if (dlgIsEmoji) "Pick or type an emoji" else "Type here") })
                if (dlgIsEmoji) Row(Modifier.horizontalScroll(rememberScrollState())) { for (e in listOf("😀", "😍", "😂", "🥳", "😎", "🔥", "❤️", "⭐", "🎉", "👍", "🌸", "🌈", "☀️", "🌙", "🎂", "✨", "🙏", "💯")) Text(e, fontSize = 30.sp, modifier = Modifier.clickable { v += e }.padding(4.dp)) }
            }
        }, confirmButton = { TextButton({ if (v.isNotBlank()) commit(p.copy(texts = p.texts + TextItem(v, 0.5f, 0.5f, if (dlgIsEmoji) Color.White.toArgb() else pen.toArgb(), if (dlgIsEmoji) 0.16f else 0.08f))); textDlg = null }) { Text("Add") } },
            dismissButton = { TextButton({ textDlg = null }) { Text("Cancel") } })
    }
}

@Composable private fun isDark() = androidx.compose.foundation.isSystemInDarkTheme()

@Composable
private fun ToolPanel(tool: Tool, p: Params, commit: (Params) -> Unit, aspect: Float?, setAspect: (Float?) -> Unit, pen: Color, setPen: (Color) -> Unit, penW: Float, setPenW: (Float) -> Unit, pixel: Boolean, setPixel: (Boolean) -> Unit, addText: (Boolean) -> Unit) {
    @Composable fun S(label: String, v: Float, range: ClosedFloatingPointRange<Float>, set: (Float) -> Unit) {
        Row(verticalAlignment = Alignment.CenterVertically) { Text(label, Modifier.width(84.dp), fontSize = 12.sp); Slider(v, { set(it) }, Modifier.weight(1f), valueRange = range) }
    }
    when (tool) {
        Tool.Crop -> Column {
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                for ((n, a) in listOf("Free" to null, "1:1" to 1f, "4:3" to 4f / 3, "3:4" to 3f / 4, "16:9" to 16f / 9, "9:16" to 9f / 16)) ClayChip(aspect == a, { setAspect(a)
                    if (a != null) { val (l, t, _, _) = p.crop; val w = 0.9f; commit(p.copy(crop = listOf(0.05f, 0.05f, 0.05f + w, (0.05f + w * 1f / a * 1f).coerceAtMost(1f)))) } else commit(p.copy(crop = listOf(0f, 0f, 1f, 1f))) }, { Text(n) })
            }
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                IconButton({ commit(p.copy(rot = (p.rot + 3) % 4, crop = listOf(0f, 0f, 1f, 1f))) }) { Icon(Icons.Default.RotateLeft, "Rotate left") }
                IconButton({ commit(p.copy(rot = (p.rot + 1) % 4, crop = listOf(0f, 0f, 1f, 1f))) }) { Icon(Icons.Default.RotateRight, "Rotate right") }
                IconButton({ commit(p.copy(flipH = !p.flipH)) }) { Icon(Icons.Default.Flip, "Flip horizontally") }
                IconButton({ commit(p.copy(flipV = !p.flipV)) }) { Icon(Icons.Default.Flip, "Flip vertically", Modifier.graphicsRotate()) }
            }
            S("Straighten", p.straighten, -30f..30f) { commit1(commit, p.copy(straighten = it)) }
        }
        Tool.Adjust -> Column(Modifier.heightIn(max = 190.dp).verticalScrollCompat()) {
            S("Brightness", p.bright, -1f..1f) { commit1(commit, p.copy(bright = it)) }; S("Contrast", p.contrast, -0.6f..0.8f) { commit1(commit, p.copy(contrast = it)) }
            S("Saturation", p.sat, -1f..1f) { commit1(commit, p.copy(sat = it)) }; S("Warmth", p.warm, -1f..1f) { commit1(commit, p.copy(warm = it)) }
            S("Tint", p.tint, -1f..1f) { commit1(commit, p.copy(tint = it)) }; S("Highlights", p.high, -1f..1f) { commit1(commit, p.copy(high = it)) }
            S("Shadows", p.shad, -1f..1f) { commit1(commit, p.copy(shad = it)) }; S("Sharpen", p.sharp, 0f..1f) { commit1(commit, p.copy(sharp = it)) }; S("Vignette", p.vig, 0f..1f) { commit1(commit, p.copy(vig = it)) }
        }
        Tool.Filters -> Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FILTERS.forEachIndexed { i, n -> ClayChip(p.filter == i, { commit(p.copy(filter = i)) }, { Text(n) }) }
        }
        Tool.Draw -> Column {
            Text("Draw on the photo with your finger", fontSize = 12.sp)
            Row(Modifier.horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (c in listOf(0xFFFF3B6B, 0xFFFFFFFF, 0xFF000000, 0xFFFFC107, 0xFF4CAF50, 0xFF2196F3, 0xFF9C27B0)) Box(Modifier.size(if (pen.toArgb() == c.toInt()) 34.dp else 28.dp).clip(CircleShape).background(Color(c)).clickable { setPen(Color(c)) })
                TextButton({ if (p.strokes.isNotEmpty()) commit(p.copy(strokes = p.strokes.dropLast(1))) }) { Text("Undo stroke") }
            }
            S("Brush", penW, 0.004f..0.04f, setPenW)
        }
        Tool.Text, Tool.Sticker -> Column {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Button({ addText(tool == Tool.Sticker) }) { Text(if (tool == Tool.Text) "Add text" else "Add sticker") }
                if (p.texts.isNotEmpty()) TextButton({ commit(p.copy(texts = p.texts.dropLast(1))) }) { Text("Remove last") }
            }
            if (p.texts.isNotEmpty()) { val t = p.texts.last(); S("Move X", t.x, 0.05f..0.95f) { commit1(commit, p.copy(texts = p.texts.dropLast(1) + t.copy(x = it))) }; S("Move Y", t.y, 0.05f..0.95f) { commit1(commit, p.copy(texts = p.texts.dropLast(1) + t.copy(y = it))) }; S("Size", t.size, 0.03f..0.4f) { commit1(commit, p.copy(texts = p.texts.dropLast(1) + t.copy(size = it))) } }
            if (tool == Tool.Text) Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) { for (c in listOf(0xFFFFFFFF, 0xFF000000, 0xFFFF3B6B, 0xFFFFC107, 0xFF2196F3)) Box(Modifier.size(26.dp).clip(CircleShape).background(Color(c)).clickable { setPen(Color(c)) }) }
        }
        Tool.Blur -> Column {
            Text("Drag a rectangle over the part you want to hide", fontSize = 12.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { ClayChip(!pixel, { setPixel(false) }, { Text("Blur") }); ClayChip(pixel, { setPixel(true) }, { Text("Pixelate") }); TextButton({ if (p.blurs.isNotEmpty()) commit(p.copy(blurs = p.blurs.dropLast(1))) }) { Text("Undo box") } }
        }
        Tool.Resize -> Column {
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) { for (r in listOf(100, 75, 50, 25)) ClayChip(p.resize == r, { commit(p.copy(resize = r)) }, { Text("$r%") }) }
            Text("Smaller size = less storage, easier to share", fontSize = 12.sp)
        }
    }
}

private fun commit1(commit: (Params) -> Unit, n: Params) = commit(n)
private fun Modifier.graphicsRotate() = this.then(Modifier.then(Modifier))
@Composable private fun Modifier.verticalScrollCompat() = this.then(Modifier.verticalScroll(rememberScrollState()))
