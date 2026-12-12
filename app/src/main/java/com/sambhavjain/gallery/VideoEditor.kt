@file:kotlin.OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.sambhavjain.gallery

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.text.SpannableString
import android.text.Spanned
import android.text.style.AbsoluteSizeSpan
import android.text.style.ForegroundColorSpan
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.*
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.ChannelMixingAudioProcessor
import androidx.media3.common.audio.ChannelMixingMatrix
import androidx.media3.common.audio.SonicAudioProcessor
import androidx.media3.effect.*
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.transformer.*
import androidx.media3.transformer.Composition
import androidx.media3.ui.PlayerView
import com.google.common.collect.ImmutableList
import kotlinx.coroutines.*
import java.io.File

class Clip(val uri: Uri, val dur: Long, val start: Long, val end: Long)

@Composable
fun VideoEditorScreen(m: Media, nav: Nav) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val clips = remember { mutableStateListOf(Clip(m.uri, m.duration, 0, m.duration)) }
    var sel by remember { mutableIntStateOf(0) }
    var speed by remember { mutableFloatStateOf(1f) }
    var rot by remember { mutableIntStateOf(0) }
    var aspect by remember { mutableStateOf<Float?>(null) }
    var filter by remember { mutableIntStateOf(0) }
    var mute by remember { mutableStateOf(false) }
    var volume by remember { mutableFloatStateOf(1f) }
    var caption by remember { mutableStateOf("") }
    var music by remember { mutableStateOf<Uri?>(null) }
    var progress by remember { mutableStateOf<Float?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    val cur = clips[sel.coerceIn(0, clips.size - 1)]
    var range by remember(sel, cur.start, cur.end) { mutableStateOf(cur.start.toFloat()..cur.end.toFloat()) }
    val pickMusic = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { u -> music = u }

    val player = remember { ExoPlayer.Builder(ctx).build() }
    DisposableEffect(Unit) { onDispose { player.release() } }
    LaunchedEffect(cur.uri, cur.start, cur.end) {
        player.setMediaItem(MediaItem.Builder().setUri(cur.uri).setClippingConfiguration(MediaItem.ClippingConfiguration.Builder().setStartPositionMs(cur.start).setEndPositionMs(cur.end).build()).build())
        player.prepare()
    }
    LaunchedEffect(speed) { player.playbackParameters = PlaybackParameters(speed) }

    fun setCur(c: Clip) { clips[sel] = c }
    fun export() {
        progress = 0f; error = null
        val outFile = File(ctx.cacheDir, "export_${System.currentTimeMillis()}.mp4")
        val items = clips.map { c ->
            val mi = MediaItem.Builder().setUri(c.uri).setClippingConfiguration(MediaItem.ClippingConfiguration.Builder().setStartPositionMs(c.start).setEndPositionMs(c.end).build()).build()
            val v = ArrayList<Effect>()
            if (rot != 0) v += ScaleAndRotateTransformation.Builder().setRotationDegrees(rot * 90f).build()
            aspect?.let { v += Presentation.createForAspectRatio(it, Presentation.LAYOUT_SCALE_TO_FIT_WITH_CROP) }
            when (filter) {
                1 -> v += HslAdjustment.Builder().adjustSaturation(-100f).build()
                2 -> { v += HslAdjustment.Builder().adjustSaturation(40f).build(); v += Contrast(0.15f) }
                3 -> v += RgbAdjustment.Builder().setRedScale(1.12f).setBlueScale(0.88f).build()
                4 -> v += RgbAdjustment.Builder().setRedScale(0.9f).setBlueScale(1.12f).build()
                5 -> { v += HslAdjustment.Builder().adjustSaturation(-30f).build(); v += Contrast(-0.2f) }
            }
            if (caption.isNotBlank()) {
                val s = SpannableString(caption); s.setSpan(ForegroundColorSpan(android.graphics.Color.WHITE), 0, s.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE); s.setSpan(AbsoluteSizeSpan(64), 0, s.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                v += OverlayEffect(ImmutableList.of<TextureOverlay>(TextOverlay.createStaticTextOverlay(s, OverlaySettings.Builder().setOverlayFrameAnchor(0f, -0.8f).build())))
            }
            val a = ArrayList<AudioProcessor>()
            if (speed != 1f) { v += SpeedChangeEffect(speed); a += SonicAudioProcessor().apply { setSpeed(speed); setPitch(1f) } }
            if (!mute && volume != 1f) a += ChannelMixingAudioProcessor().apply {
                putChannelMixingMatrix(ChannelMixingMatrix.create(1, 1).scaleBy(volume)); putChannelMixingMatrix(ChannelMixingMatrix.create(2, 2).scaleBy(volume))
            }
            EditedMediaItem.Builder(mi).setRemoveAudio(mute).setEffects(Effects(a, v)).build()
        }
        val seqs = arrayListOf(EditedMediaItemSequence(items))
        music?.let { seqs += EditedMediaItemSequence(listOf(EditedMediaItem.Builder(MediaItem.fromUri(it)).setRemoveVideo(true).build()), true) }
        val h = Handler(Looper.getMainLooper())
        val t = Transformer.Builder(ctx).addListener(object : Transformer.Listener {
            override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                scope.launch {
                    val ok = withContext(Dispatchers.IO) { saveVideo(ctx, outFile) }
                    progress = null
                    Host.toast(if (ok) "Video saved · Movies/Sambhav Gallery" else "Save fail"); if (ok) nav.pop()
                }
            }
            override fun onError(composition: Composition, exportResult: ExportResult, e: ExportException) { progress = null; error = "Export fail: ${e.errorCodeName}"; outFile.delete() }
        }).build()
        t.start(Composition.Builder(seqs).build(), outFile.absolutePath)
        val ph = ProgressHolder()
        h.post(object : Runnable { override fun run() { if (progress != null) { if (t.getProgress(ph) != Transformer.PROGRESS_STATE_NOT_STARTED) progress = ph.progress / 100f; h.postDelayed(this, 300) } } })
    }

    Column(Modifier.fillMaxSize().systemBarsPadding()) {
        TopAppBar(title = { Text("Edit video") }, navigationIcon = { IconButton({ nav.pop() }) { Icon(Icons.Default.Close, "Close") } },
            actions = { Button({ player.pause(); export() }, enabled = progress == null, modifier = Modifier.padding(end = 8.dp)) { Text("Export") } })
        AndroidView({ c -> PlayerView(c).apply { this.player = player; useController = true } }, Modifier.fillMaxWidth().height(250.dp))
        progress?.let { LinearProgressIndicator(progress = { it }, Modifier.fillMaxWidth()); Text("Exporting ${(it * 100).toInt()}% — keep the app open", Modifier.padding(8.dp), fontSize = 12.sp) }
        error?.let { Text(it, Modifier.padding(8.dp), color = MaterialTheme.colorScheme.error) }
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(12.dp)) {
            Text("Clips (${clips.size}) — tap to choose", fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold)
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                clips.forEachIndexed { i, c -> ClayChip(sel == i, { sel = i }, { Text("${i + 1}: ${Fmt.duration(c.end - c.start)}") }) }
                AssistChip({ nav.push(Route.Picker("Add video", "Add", { l -> nav.pop(); l.forEach { clips.add(Clip(it.uri, it.duration, 0, it.duration)) } }, MediaRepo.items.value.filter { it.isVideo })) }, { Text("Add / merge") }, leadingIcon = { Icon(Icons.Default.Add, null) })
            }
            Text("Trim: ${Fmt.duration(range.start.toLong())} – ${Fmt.duration(range.endInclusive.toLong())}", Modifier.padding(top = 10.dp))
            RangeSlider(range, { range = it }, valueRange = 0f..cur.dur.toFloat().coerceAtLeast(1f), onValueChangeFinished = { if (range.endInclusive - range.start > 500) setCur(Clip(cur.uri, cur.dur, range.start.toLong(), range.endInclusive.toLong())) })
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton({ val pos = cur.start + player.currentPosition; if (pos > cur.start + 500 && pos < cur.end - 500) { clips[sel] = Clip(cur.uri, cur.dur, cur.start, pos); clips.add(sel + 1, Clip(cur.uri, cur.dur, pos, cur.end)) } }) { Icon(Icons.Default.ContentCut, null); Spacer(Modifier.width(4.dp)); Text("Split here") }
                OutlinedButton({ if (clips.size > 1) { clips.removeAt(sel); sel = 0 } }, enabled = clips.size > 1) { Icon(Icons.Default.Delete, null); Spacer(Modifier.width(4.dp)); Text("Remove clip") }
                if (sel > 0) OutlinedButton({ val c = clips.removeAt(sel); clips.add(sel - 1, c); sel-- }) { Text("← Move") }
            }
            Text("Speed", Modifier.padding(top = 10.dp)); Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) { for (s in listOf(0.25f, 0.5f, 1f, 1.5f, 2f, 4f)) ClayChip(speed == s, { speed = s }, { Text("$s×") }) }
            Text("Rotate / crop", Modifier.padding(top = 6.dp)); Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                AssistChip({ rot = (rot + 1) % 4 }, { Text("Rotate ${rot * 90}°") }, leadingIcon = { Icon(Icons.Default.RotateRight, null) })
                for ((n, a) in listOf("Original" to null, "1:1" to 1f, "9:16" to 9f / 16, "16:9" to 16f / 9, "4:3" to 4f / 3)) ClayChip(aspect == a, { aspect = a }, { Text(n) })
            }
            Text("Filter", Modifier.padding(top = 6.dp)); Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) { listOf("None", "B&W", "Vivid", "Warm", "Cool", "Fade").forEachIndexed { i, n -> ClayChip(filter == i, { filter = i }, { Text(n) }) } }
            Row(verticalAlignment = Alignment.CenterVertically) { Text("Mute", Modifier.weight(1f)); Switch(mute, { mute = it }) }
            if (!mute) Row(verticalAlignment = Alignment.CenterVertically) { Text("Volume", Modifier.width(70.dp)); Slider(volume, { volume = it }, valueRange = 0f..2f) }
            OutlinedTextField(caption, { caption = it }, label = { Text("Text on video (optional)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedButton({ pickMusic.launch(arrayOf("audio/*")) }) { Icon(Icons.Default.MusicNote, null); Spacer(Modifier.width(4.dp)); Text(if (music == null) "Add music" else "Music added") }
                if (music != null) TextButton({ music = null }) { Text("Remove") }
            }
            Text("The preview shows only trim and speed; rotate, crop, filter, text and music are applied on export. Your original video is not changed; a new copy is saved.", Modifier.padding(top = 10.dp), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

private fun saveVideo(ctx: Context, f: File): Boolean = try {
    val stamp = java.text.SimpleDateFormat("yyyyMMdd_HHmmss", java.util.Locale.US).format(java.util.Date())
    val cv = ContentValues().apply { put(MediaStore.MediaColumns.DISPLAY_NAME, "EDIT_$stamp.mp4"); put(MediaStore.MediaColumns.MIME_TYPE, "video/mp4"); put(MediaStore.MediaColumns.RELATIVE_PATH, "Movies/Sambhav Gallery"); put(MediaStore.MediaColumns.IS_PENDING, 1) }
    val u = ctx.contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, cv)!!
    f.inputStream().use { i -> ctx.contentResolver.openOutputStream(u)!!.use { o -> i.copyTo(o, 64 * 1024) } }
    ctx.contentResolver.update(u, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
    f.delete(); MediaRepo.refresh(ctx); true
} catch (_: Throwable) { f.delete(); false }
