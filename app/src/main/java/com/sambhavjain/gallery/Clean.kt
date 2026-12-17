package com.sambhavjain.gallery

import android.content.Context
import android.graphics.Bitmap
import android.util.Size
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.*
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.security.MessageDigest
import kotlin.math.abs

class Feat(val hash: Long, val blur: Float, val lum: Float)

/** Looks at small thumbnails only (fast), keeps the results in a cache file so the next scan only sees new photos. */
object Analyzer {
    private val cache = java.util.concurrent.ConcurrentHashMap<Long, Feat>()
    private var loaded = false
    var running by mutableStateOf(false); private set
    var progress by mutableStateOf(0 to 0); private set
    var version by mutableIntStateOf(0); private set
    fun get(id: Long) = cache[id]

    private fun file(ctx: Context) = File(ctx.filesDir, "analysis.bin")
    @Synchronized private fun ensure(ctx: Context) {
        if (loaded) return; loaded = true
        try { DataInputStream(file(ctx).inputStream().buffered()).use { s -> while (true) { val id = try { s.readLong() } catch (_: java.io.EOFException) { break }; cache[id] = Feat(s.readLong(), s.readFloat(), s.readFloat()) } } } catch (_: Throwable) {}
    }
    @Synchronized private fun persist(ctx: Context) {
        DataOutputStream(file(ctx).outputStream().buffered()).use { s -> for ((k, f) in cache) { s.writeLong(k); s.writeLong(f.hash); s.writeFloat(f.blur); s.writeFloat(f.lum) } }
    }

    suspend fun run(ctx: Context) {
        if (running) return
        running = true
        try {
            ensure(ctx)
            val todo = MediaRepo.items.value.filter { !it.isVideo && !cache.containsKey(it.id) }
            progress = 0 to todo.size
            var done = 0
            withContext(Dispatchers.IO) {
                todo.chunked(4).forEach { chunk ->
                    chunk.map { m -> async { analyze(ctx, m)?.let { f -> synchronized(cache) { cache[m.id] = f } } } }.awaitAll()
                    done += chunk.size; progress = done to todo.size
                    if (done % 400 == 0) { persist(ctx); version++ }
                }
                persist(ctx)
            }
            version++
        } finally { running = false }
    }

    private fun analyze(ctx: Context, m: Media): Feat? = try {
        val b = ctx.contentResolver.loadThumbnail(m.uri, Size(128, 128), null)
        val s = Bitmap.createScaledBitmap(b, 64, 64, true)
        val px = IntArray(64 * 64); s.getPixels(px, 0, 64, 0, 0, 64, 64)
        val g = FloatArray(64 * 64) { i -> val p = px[i]; 0.299f * ((p shr 16) and 255) + 0.587f * ((p shr 8) and 255) + 0.114f * (p and 255) }
        val lum = g.average().toFloat()
        // Laplacian variance = sharpness
        var sum = 0.0; var sq = 0.0; var n = 0
        for (y in 1 until 63) for (x in 1 until 63) { val l = 4 * g[y * 64 + x] - g[y * 64 + x - 1] - g[y * 64 + x + 1] - g[(y - 1) * 64 + x] - g[(y + 1) * 64 + x]; sum += l; sq += l * l; n++ }
        val blur = (sq / n - (sum / n) * (sum / n)).toFloat()
        // dHash 9x8
        val t = Bitmap.createScaledBitmap(s, 9, 8, true); val tp = IntArray(72); t.getPixels(tp, 0, 9, 0, 0, 9, 8)
        fun gr(i: Int) = 0.299f * ((tp[i] shr 16) and 255) + 0.587f * ((tp[i] shr 8) and 255) + 0.114f * (tp[i] and 255)
        var h = 0L; for (y in 0 until 8) for (x in 0 until 8) { h = h shl 1; if (gr(y * 9 + x) > gr(y * 9 + x + 1)) h = h or 1 }
        b.recycle(); s.recycle(); t.recycle()
        Feat(h, blur, lum)
    } catch (_: Throwable) { null }
}

object Junk {
    val forwardFolders = listOf("WhatsApp Images", "WhatsApp/Media/WhatsApp Images", "Telegram", "ShareChat", "Download", "Snapchat", "Facebook", "Instagram", "Status", "Moj", "Hike", "Messenger")
    fun isForward(m: Media): Boolean = !m.isVideo && !m.path.contains("Sent", true) && m.size < 600_000 && forwardFolders.any { m.path.contains(it, true) || m.bucket.contains(it, true) }
    fun blurry(m: Media): Boolean = Analyzer.get(m.id)?.let { it.blur < 30f && !m.isScreenshot } ?: false
    fun dark(m: Media): Boolean = Analyzer.get(m.id)?.let { it.lum < 28f } ?: false

    /** groups of byte-identical files (size+dimensions first, then SHA-256) */
    suspend fun duplicates(ctx: Context, items: List<Media>): List<List<Media>> = withContext(Dispatchers.IO) {
        val out = ArrayList<List<Media>>()
        items.filter { it.size > 0 }.groupBy { Triple(it.size, it.w, it.h) }.values.filter { it.size > 1 }.forEach { cand ->
            val byHash = cand.groupBy { m -> try { ctx.contentResolver.openInputStream(m.uri)?.use { s -> val md = MessageDigest.getInstance("SHA-256"); val b = ByteArray(65536); while (true) { val n = s.read(b); if (n < 0) break; md.update(b, 0, n) }; md.digest().joinToString("") { "%02x".format(it) } } } catch (_: Throwable) { null } ?: "x${m.id}" }
            byHash.values.filter { it.size > 1 }.forEach { out.add(it.sortedBy { m -> m.added }) }
        }
        out
    }

    fun similar(items: List<Media>): List<List<Media>> {
        val imgs = items.filter { !it.isVideo && Analyzer.get(it.id) != null }.sortedBy { it.taken }
        val parent = IntArray(imgs.size) { it }
        fun find(x: Int): Int { var a = x; while (parent[a] != a) { parent[a] = parent[parent[a]]; a = parent[a] }; return a }
        for (i in imgs.indices) { val hi = Analyzer.get(imgs[i].id)!!.hash
            var j = i + 1
            while (j < imgs.size && j < i + 30 && imgs[j].taken - imgs[i].taken < 3_600_000) {
                if (java.lang.Long.bitCount(hi xor Analyzer.get(imgs[j].id)!!.hash) <= 6) parent[find(j)] = find(i)
                j++ }
        }
        return imgs.indices.groupBy { find(it) }.values.filter { it.size > 1 }.map { g -> g.map { imgs[it] } }.sortedByDescending { it.size }
    }
    fun best(g: List<Media>): Media = g.maxByOrNull { m -> val f = Analyzer.get(m.id); (f?.blur ?: 0f).coerceAtMost(2000f) * (m.w.toLong() * m.h).coerceAtLeast(1) + (if (m.id in Favs.ids) 1e12f else 0f) } ?: g.first()
}

@Composable
private fun AnalyzeBar() {
    val ctx = LocalContext.current
    LaunchedEffect(Unit) { Analyzer.run(ctx) }
    if (Analyzer.running) Column(Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) {
        val (a, b) = Analyzer.progress
        LinearProgressIndicator(progress = { if (b == 0) 0f else a.toFloat() / b }, Modifier.fillMaxWidth())
        Text("Checking photos $a / $b …", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** Preview grid + confirm bar used by every cleaning screen. Nothing is deleted without the dialog. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CleanScaffold(title: String, nav: Nav, items: List<Media>, initial: Set<Long> = emptySet(), note: String? = null, extraTop: @Composable () -> Unit = {}, busy: Boolean = false, empty: String = "All clean ✨ Nothing found") {
    var sel by remember(items) { mutableStateOf(initial) }
    var del by remember { mutableStateOf(false) }
    val chosen = items.filter { it.id in sel }
    Scaffold(topBar = { TopAppBar(title = { Text(title) }, navigationIcon = { IconButton({ nav.pop() }) { Icon(Icons.Default.ArrowBack, "Back") } },
        actions = { if (items.isNotEmpty()) TextButton({ sel = if (sel.size == items.size) emptySet() else items.map { it.id }.toSet() }) { Text(if (sel.size == items.size) "Clear" else "Select all") } }) },
        bottomBar = { if (items.isNotEmpty()) Surface(tonalElevation = 3.dp) { Row(Modifier.navigationBarsPadding().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) { Text("${sel.size} selected", fontWeight = FontWeight.SemiBold); Text(Fmt.size(chosen.sumOf { it.size }) + " free hoga", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            Button({ del = true }, enabled = sel.isNotEmpty(), colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)) { Icon(Icons.Default.Delete, null); Spacer(Modifier.width(6.dp)); Text("Delete") }
        } } }) { pad ->
        Column(Modifier.padding(pad)) {
            extraTop(); AnalyzeBar()
            note?.let { Text(it, Modifier.padding(16.dp, 4.dp), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            if (items.isEmpty()) EmptyState(Icons.Default.CheckCircle, empty)
            else MediaGrid(items, sel, { i, m -> if (sel.isNotEmpty() && false) Unit else sel = if (m.id in sel) sel - m.id else sel + m.id }, { m -> nav.push(Route.Viewer(items, items.indexOf(m))) }, grouped = false)
        }
    }
    if (del) DeleteDialog(chosen, { del = false }) { if (it) sel = emptySet() }
}

@Composable
fun ScreenshotsScreen(nav: Nav) {
    val all by MediaRepo.items.collectAsState()
    val shots = remember(all) { all.filter { it.isScreenshot } }
    CleanScaffold("Screenshots", nav, shots, note = "Tap to select · long-press for a bigger preview.")
}

@Composable
fun LargeVideosScreen(nav: Nav) {
    val all by MediaRepo.items.collectAsState()
    val vids = remember(all) { all.filter { it.isVideo }.sortedByDescending { it.size }.take(200) }
    val free = remember { freeSpace() }
    CleanScaffold("Large videos", nav, vids, note = "Free now: ${Fmt.size(free)} · ${vids.size} largest videos (total ${Fmt.size(vids.sumOf { it.size })}). Select some to see how much space you will get back.")
}

@Composable
fun JunkScreen(nav: Nav) {
    val ctx = LocalContext.current
    val all by MediaRepo.items.collectAsState()
    val v = Analyzer.version
    var cat by remember { mutableIntStateOf(0) }
    var dups by remember { mutableStateOf<List<List<Media>>?>(null) }
    LaunchedEffect(all) { dups = Junk.duplicates(ctx, all.filter { !it.isVideo }) }
    val lists = remember(all, v, dups) { listOf(
        all.filter { it.isScreenshot },
        all.filter { Junk.blurry(it) },
        all.filter { Junk.dark(it) },
        all.filter { Junk.isForward(it) },
        dups.orEmpty().flatMap { g -> g.drop(1) },
    ) }
    val names = listOf("Screenshots", "Blurry", "Dark", "Forwards/memes", "Duplicates")
    CleanScaffold("Remove junk", nav, lists[cat], initial = emptySet(),
        note = when (cat) { 3 -> "Guessed from folder and small size (WhatsApp, Telegram…). It can be wrong, so check before deleting."; 4 -> "Exactly identical files. One copy (the oldest) of each group is kept."; 1 -> "Estimated from a small preview; some artistic photos may appear here."; else -> null },
        extraTop = { LazyRow(Modifier.padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) { items(names.size) { i -> ClayChip(cat == i, { cat = i }, { Text("${names[i]} (${lists[i].size})") }) } } })
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SimilarScreen(nav: Nav) {
    val all by MediaRepo.items.collectAsState()
    val v = Analyzer.version
    val ctx = LocalContext.current
    LaunchedEffect(Unit) { Analyzer.run(ctx) }
    val groups = remember(all, v) { Junk.similar(all) }
    var sel by remember(groups) { mutableStateOf(groups.flatMap { g -> val b = Junk.best(g); g.filter { it.id != b.id }.map { it.id } }.toSet()) }
    var del by remember { mutableStateOf(false) }
    val chosen = all.filter { it.id in sel }
    Scaffold(topBar = { TopAppBar(title = { Text("Similar photos") }, navigationIcon = { IconButton({ nav.pop() }) { Icon(Icons.Default.ArrowBack, "Back") } }) },
        bottomBar = { if (groups.isNotEmpty()) Surface(tonalElevation = 3.dp) { Row(Modifier.navigationBarsPadding().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) { Text("${sel.size} to delete", fontWeight = FontWeight.SemiBold); Text(Fmt.size(chosen.sumOf { it.size }), fontSize = 12.sp) }
            Button({ del = true }, enabled = sel.isNotEmpty(), colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)) { Text("Delete") } } } }) { pad ->
        Column(Modifier.padding(pad)) {
            AnalyzeBar()
            if (groups.isEmpty()) EmptyState(Icons.Default.CheckCircle, if (Analyzer.running) "Searching…" else "No similar photos found")
            else LazyColumn(contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                item { Text("The best photo in each group is kept (✓ Keep). Tap a photo to change it, long-press for a bigger preview.", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                items(groups.size) { gi ->
                    val g = groups[gi]
                    Column {
                        Text("${g.size} similar · ${Fmt.dayLabel(Fmt.dayKey(g[0].taken))}", fontWeight = FontWeight.Medium, fontSize = 13.sp)
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(top = 4.dp)) {
                            items(g.size) { i -> val m = g[i]; val del1 = m.id in sel
                                Box(Modifier.size(120.dp).clip(RoundedCornerShape(12.dp)).combinedClick({ sel = if (del1) sel - m.id else sel + m.id }, { nav.push(Route.Viewer(g, i)) })) {
                                    Thumbnail(m, 360, Modifier.fillMaxSize())
                                    Box(Modifier.fillMaxSize().background(if (del1) Color(0x77B00020) else Color.Transparent))
                                    Text(if (del1) "Delete" else "✓ Keep", Modifier.align(Alignment.BottomStart).padding(6.dp).background(if (del1) Color(0xFFB00020) else Color(0xFF1B8A4B), RoundedCornerShape(8.dp)).padding(horizontal = 6.dp, vertical = 2.dp), color = Color.White, fontSize = 11.sp)
                                } }
                        }
                    }
                }
            }
        }
    }
    if (del) DeleteDialog(chosen, { del = false }) { if (it) sel = emptySet() }
}

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
private fun Modifier.combinedClick(onClick: () -> Unit, onLong: () -> Unit) = this.then(Modifier.combinedClickable(onClick = onClick, onLongClick = onLong))

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OrganiseScreen(nav: Nav) {
    val ctx = LocalContext.current
    val all by MediaRepo.items.collectAsState()
    val v = Analyzer.version
    LaunchedEffect(Unit) { Analyzer.run(ctx) }
    var dupCount by remember { mutableStateOf<Pair<Int, Long>?>(null) }
    LaunchedEffect(all) { val d = Junk.duplicates(ctx, all.filter { !it.isVideo }).flatMap { it.drop(1) }; dupCount = d.size to d.sumOf { it.size } }
    data class Row(val icon: androidx.compose.ui.graphics.vector.ImageVector, val title: String, val count: Int, val size: Long, val route: Route)
    val shots = all.filter { it.isScreenshot }
    val blurry = remember(all, v) { all.filter { Junk.blurry(it) } }
    val dark = remember(all, v) { all.filter { Junk.dark(it) } }
    val fwd = all.filter { Junk.isForward(it) }
    val big = all.filter { it.isVideo }.sortedByDescending { it.size }.take(20)
    val sim = remember(all, v) { Junk.similar(all) }
    val rows = listOf(
        Row(Icons.Default.Screenshot, "Screenshots", shots.size, shots.sumOf { it.size }, Route.Screenshots),
        Row(Icons.Default.BlurOn, "Blurry photos", blurry.size, blurry.sumOf { it.size }, Route.Junk),
        Row(Icons.Default.DarkMode, "Dark photos", dark.size, dark.sumOf { it.size }, Route.Junk),
        Row(Icons.Default.Forward, "Forwards / memes", fwd.size, fwd.sumOf { it.size }, Route.Junk),
        Row(Icons.Default.ContentCopy, "Exact duplicates", dupCount?.first ?: 0, dupCount?.second ?: 0, Route.Junk),
        Row(Icons.Default.Compare, "Similar photo groups", sim.size, sim.flatMap { it.drop(1) }.sumOf { it.size }, Route.Similar),
        Row(Icons.Default.VideoLibrary, "Top 20 large videos", big.size, big.sumOf { it.size }, Route.LargeVideos),
    )
    Scaffold(topBar = { TopAppBar(title = { Text("Quick organise") }, navigationIcon = { IconButton({ nav.pop() }) { Icon(Icons.Default.ArrowBack, "Back") } }) }) { pad ->
        Column(Modifier.padding(pad)) {
            AnalyzeBar()
            Text("Free storage: ${Fmt.size(freeSpace())}", Modifier.padding(16.dp, 6.dp), fontWeight = FontWeight.SemiBold)
            LazyColumn(contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(rows) { r -> Card(Modifier.fillMaxWidth().clickable { nav.push(r.route) }) { Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(r.icon, null, tint = MaterialTheme.colorScheme.primary); Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f)) { Text(r.title, fontWeight = FontWeight.Medium); Text("${r.count} items · ${Fmt.size(r.size)}", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    Text("Review", color = MaterialTheme.colorScheme.primary) } } }
                item { Text("You will always get a preview and a confirmation before anything is deleted.", Modifier.padding(8.dp), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
        }
    }
}
