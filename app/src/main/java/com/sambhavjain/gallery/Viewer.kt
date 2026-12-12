@file:kotlin.OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
package com.sambhavjain.gallery

import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.exifinterface.media.ExifInterface
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.PlayerView
import coil.compose.AsyncImage
import coil.request.ImageRequest
import coil.size.Size
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ViewerScreen(list: List<Media>, start: Int, onBack: () -> Unit, onEdit: (Media) -> Unit, onPlay: (Media) -> Unit, onVault: (Media) -> Unit) {
    val ctx = LocalContext.current
    var items by remember { mutableStateOf(list) }
    val all by MediaRepo.items.collectAsState()
    LaunchedEffect(all) { if (all.isNotEmpty()) { val ids = all.mapTo(HashSet()) { it.id }; items = items.filter { it.id in ids } } }
    if (items.isEmpty()) { LaunchedEffect(Unit) { onBack() }; return }
    val pager = rememberPagerState(start.coerceIn(0, items.size - 1)) { items.size }
    var chrome by remember { mutableStateOf(true) }
    var zoomed by remember { mutableStateOf(false) }
    var info by remember { mutableStateOf(false) }
    var del by remember { mutableStateOf(false) }
    val cur = items[pager.currentPage.coerceIn(0, items.size - 1)]
    val fav = cur.id in Favs.ids

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        HorizontalPager(pager, Modifier.fillMaxSize(), userScrollEnabled = !zoomed, key = { items[it].id }, beyondViewportPageCount = 1) { p ->
            val m = items[p]
            if (m.isVideo) VideoPage(m, onPlay) { chrome = !chrome }
            else ZoomableImage(m.uri, m.name, { z -> if (p == pager.currentPage) zoomed = z }) { chrome = !chrome }
        }
        if (chrome) {
            TopAppBar(
                title = { Text(Fmt.full(cur.taken), style = MaterialTheme.typography.titleSmall) },
                navigationIcon = { IconButton(onBack) { Icon(Icons.Default.ArrowBack, "Back") } },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color(0x99000000), titleContentColor = Color.White, navigationIconContentColor = Color.White),
                modifier = Modifier.align(Alignment.TopCenter),
            )
            Row(Modifier.align(Alignment.BottomCenter).fillMaxWidth().background(Color(0x99000000)).navigationBarsPadding().padding(vertical = 4.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
                val c = IconButtonDefaults.iconButtonColors(contentColor = Color.White)
                IconButton({ Ops.share(ctx, listOf(cur)) }, colors = c) { Icon(Icons.Outlined.Share, "Share") }
                IconButton({ Favs.toggle(cur.id) }, colors = c) { Icon(if (fav) Icons.Default.Favorite else Icons.Outlined.FavoriteBorder, if (fav) "Remove from favourites" else "Add to favourites", tint = if (fav) Color(0xFFFF6B8B) else Color.White) }
                IconButton({ onEdit(cur) }, colors = c) { Icon(Icons.Outlined.Edit, "Edit") }
                IconButton({ info = true }, colors = c) { Icon(Icons.Outlined.Info, "Info") }
                IconButton({ onVault(cur) }, colors = c) { Icon(Icons.Outlined.Lock, "Move to Private folder") }
                IconButton({ del = true }, colors = c) { Icon(Icons.Outlined.Delete, "Delete") }
            }
        }
    }
    if (del) DeleteDialog(listOf(cur), { del = false }) { ok -> if (ok) { items = items.filter { it.id != cur.id } } }
    if (info) ModalBottomSheet({ info = false }) { InfoSheet(cur) }
}

@Composable
fun VideoPage(m: Media, onPlay: (Media) -> Unit, onTap: () -> Unit) {
    val ctx = LocalContext.current
    Box(Modifier.fillMaxSize().clickable { onPlay(m) }, contentAlignment = Alignment.Center) {
        val req = remember(m.uri) { ImageRequest.Builder(ctx).data(Thumb(m.uri)).size(Size(1080, 1080)).build() }
        AsyncImage(req, m.name, Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
        Surface(shape = androidx.compose.foundation.shape.CircleShape, color = Color(0x99000000)) { Icon(Icons.Default.PlayArrow, "Play video", Modifier.padding(16.dp).size(44.dp), tint = Color.White) }
    }
}

/** Pinch / double-tap zoom. One finger only pans while zoomed in, so the pager still swipes at 1x. */
@Composable
fun ZoomableImage(model: Any, desc: String, onZoomed: (Boolean) -> Unit, onTap: () -> Unit) {
    val ctx = LocalContext.current
    var scale by remember { mutableFloatStateOf(1f) }
    var ox by remember { mutableFloatStateOf(0f) }
    var oy by remember { mutableFloatStateOf(0f) }
    var w by remember { mutableIntStateOf(1) }
    var h by remember { mutableIntStateOf(1) }
    fun clamp() { val mx = (w * (scale - 1)) / 2; val my = (h * (scale - 1)) / 2; ox = ox.coerceIn(-mx, mx); oy = oy.coerceIn(-my, my) }
    val req = remember(model) { ImageRequest.Builder(ctx).data(model).size(Size(2160, 2160)).build() }
    Box(Modifier.fillMaxSize().onSizeChanged { w = it.width; h = it.height }
        .pointerInput(Unit) {
            detectTapGestures(onTap = { onTap() }, onDoubleTap = { p ->
                if (scale > 1.05f) { scale = 1f; ox = 0f; oy = 0f } else { scale = 3f; ox = (w / 2f - p.x) * 2f; oy = (h / 2f - p.y) * 2f; clamp() }
                onZoomed(scale > 1.05f)
            })
        }
        .pointerInput(Unit) {
            awaitEachGesture {
                awaitFirstDown(requireUnconsumed = false)
                do {
                    val ev = awaitPointerEvent()
                    val multi = ev.changes.count { it.pressed } > 1
                    if (multi || scale > 1.01f) {
                        val z = ev.calculateZoom(); val pan = ev.calculatePan()
                        scale = (scale * z).coerceIn(1f, 8f)
                        if (scale <= 1.01f) { scale = 1f; ox = 0f; oy = 0f } else { ox += pan.x; oy += pan.y; clamp() }
                        onZoomed(scale > 1.01f)
                        ev.changes.forEach { if (it.positionChanged()) it.consume() }
                    }
                } while (ev.changes.any { it.pressed })
            }
        }) {
        AsyncImage(req, desc, Modifier.fillMaxSize().graphicsLayer { scaleX = scale; scaleY = scale; translationX = ox; translationY = oy }, contentScale = ContentScale.Fit)
    }
}

@Composable
fun InfoSheet(m: Media) {
    val ctx = LocalContext.current
    val extra by produceState<List<Pair<String, String>>>(emptyList(), m.id) { value = withContext(Dispatchers.IO) { exifRows(ctx, m) } }
    Column(Modifier.padding(horizontal = 20.dp).padding(bottom = 28.dp).navigationBarsPadding()) {
        Text("Details", style = MaterialTheme.typography.titleLarge)
        Spacer(Modifier.height(10.dp))
        val rows = listOf("Name" to m.name, "Date" to Fmt.full(m.taken), "Size" to Fmt.size(m.size),
            "Resolution" to if (m.w > 0) "${m.w} × ${m.h}  (${"%.1f".format(m.w * m.h / 1_000_000f)} MP)" else "—",
            "Album" to m.bucket, "Path" to m.path.ifEmpty { "—" }) +
            (if (m.isVideo) listOf("Duration" to Fmt.duration(m.duration)) else emptyList()) + extra
        for ((k, v) in rows) Row(Modifier.padding(vertical = 4.dp)) {
            Text(k, Modifier.width(100.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(v)
        }
    }
}

private fun exifRows(ctx: Context, m: Media): List<Pair<String, String>> {
    if (m.isVideo) return emptyList()
    return try {
        val uri = try { MediaStore.setRequireOriginal(m.uri) } catch (_: Throwable) { m.uri }
        val out = ArrayList<Pair<String, String>>()
        ctx.contentResolver.openInputStream(uri)?.use { s ->
            val e = ExifInterface(s)
            val cam = listOfNotNull(e.getAttribute(ExifInterface.TAG_MAKE), e.getAttribute(ExifInterface.TAG_MODEL)).joinToString(" ")
            if (cam.isNotBlank()) out += "Camera" to cam
            val parts = listOfNotNull(e.getAttribute(ExifInterface.TAG_F_NUMBER)?.let { "f/$it" }, e.getAttribute(ExifInterface.TAG_EXPOSURE_TIME)?.let { "${it}s" },
                e.getAttribute(ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY)?.let { "ISO $it" }, e.getAttribute(ExifInterface.TAG_FOCAL_LENGTH)?.let { f -> f.split("/").let { p -> if (p.size == 2) "%.0f mm".format(p[0].toFloat() / p[1].toFloat()) else f } })
            if (parts.isNotEmpty()) out += "Exposure" to parts.joinToString("  ")
            e.latLong?.let { out += "Location" to "%.5f, %.5f".format(it[0], it[1]) }
        }
        out
    } catch (_: Throwable) { emptyList() }
}

// ------------------------------------------------------------------ video player (play, seek, speed)
@OptIn(UnstableApi::class)
@Composable
fun VideoPlayerScreen(m: Media, onBack: () -> Unit) {
    val ctx = LocalContext.current
    val player = remember { ExoPlayer.Builder(ctx).build().apply { setMediaItem(MediaItem.fromUri(m.uri)); prepare(); playWhenReady = true } }
    DisposableEffect(Unit) { onDispose { player.release() } }
    PlayerBox(player, m.name, onBack)
}

@OptIn(UnstableApi::class)
@Composable
fun VaultVideoScreen(item: VItem, onBack: () -> Unit) {
    val ctx = LocalContext.current
    val player = remember {
        val f = DataSource.Factory { VaultDataSource(ctx) }
        ExoPlayer.Builder(ctx).setMediaSourceFactory(DefaultMediaSourceFactory(f)).build().apply {
            setMediaItem(MediaItem.Builder().setUri(Uri.parse("vault://${item.id}")).setMimeType(item.mime).build()); prepare(); playWhenReady = true
        }
    }
    DisposableEffect(Unit) { onDispose { player.release() } }
    PlayerBox(player, "Private video", onBack)
}

@OptIn(UnstableApi::class)
@Composable
private fun PlayerBox(player: ExoPlayer, title: String, onBack: () -> Unit) {
    val owner = androidx.compose.ui.platform.LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val o = androidx.lifecycle.LifecycleEventObserver { _, e -> if (e == androidx.lifecycle.Lifecycle.Event.ON_STOP) player.pause() }
        owner.lifecycle.addObserver(o); onDispose { owner.lifecycle.removeObserver(o) }
    }
    var speed by remember { mutableFloatStateOf(1f) }
    var speedMenu by remember { mutableStateOf(false) }
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        AndroidView({ c -> PlayerView(c).apply { this.player = player; useController = true; setShowNextButton(false); setShowPreviousButton(false); setShowFastForwardButton(true); setShowRewindButton(true) } }, Modifier.fillMaxSize())
        Row(Modifier.align(Alignment.TopStart).statusBarsPadding().fillMaxWidth().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onBack) { Icon(Icons.Default.ArrowBack, "Back", tint = Color.White) }
            Text(title, color = Color.White, modifier = Modifier.weight(1f), maxLines = 1)
            Box {
                AssistChip({ speedMenu = true }, { Text("${if (speed % 1f == 0f) speed.toInt().toString() else speed.toString()}×", color = Color.White) }, leadingIcon = { Icon(Icons.Default.Speed, "Playback speed", tint = Color.White) })
                DropdownMenu(speedMenu, { speedMenu = false }) {
                    for (s in listOf(0.25f, 0.5f, 0.75f, 1f, 1.25f, 1.5f, 2f, 3f)) DropdownMenuItem({ Text("$s×") }, { speed = s; player.playbackParameters = PlaybackParameters(s); speedMenu = false })
                }
            }
        }
    }
}
