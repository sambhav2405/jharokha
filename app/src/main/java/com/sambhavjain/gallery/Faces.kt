package com.sambhavjain.gallery

import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.util.Size
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.facesorter.core.FaceEngine
import com.facesorter.core.FaceGrouper
import com.facesorter.core.Rgb
import com.facesorter.core.Tidy
import kotlinx.coroutines.*
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File

class LinkedPerson(val id: String, val name: String, val count: Int, val mediaIds: List<Long>, val fromOrbit: Boolean, val thumb: Uri?, val coverMediaId: Long?)

/**
 * People albums. First choice: Face Orbit (same signing key; read through a signature-protected ContentProvider, nothing goes online).
 * Fallback: our own on-device scan with the same InsightFace models (buffalo_s via facecore).
 */
object FaceLink {
    const val ORBIT_PKG = "com.sambhavjain.faceorbit"
    private const val AUTH = "content://com.sambhavjain.faceorbit.people"
    var list by mutableStateOf<List<LinkedPerson>>(emptyList()); private set
    var orbitState by mutableStateOf("checking")   // linked | not_installed | denied | error | checking
    fun people(): List<LinkedPerson> = list

    fun orbitInstalled(ctx: Context) = try { ctx.packageManager.getPackageInfo(ORBIT_PKG, 0); true } catch (_: PackageManager.NameNotFoundException) { false }

    suspend fun refresh(ctx: Context) = withContext(Dispatchers.IO) {
        val own = OwnFaces.load(ctx)
        if (!orbitInstalled(ctx)) { orbitState = "not_installed"; list = own; return@withContext }
        try {
            val out = ArrayList<LinkedPerson>()
            val byPerson = HashMap<String, ArrayList<Long>>()
            ctx.contentResolver.query(Uri.parse("$AUTH/links"), arrayOf("id", "key"), null, null, null)?.use { k ->
                while (k.moveToNext()) { val key = k.getString(1); if (key.startsWith("m:")) key.substring(2).toLongOrNull()?.let { byPerson.getOrPut(k.getString(0)) { ArrayList() }.add(it) } }
            }
            ctx.contentResolver.query(Uri.parse("$AUTH/people"), arrayOf("id", "name", "count"), null, null, null)?.use { c ->
                while (c.moveToNext()) {
                    val id = c.getString(0)
                    val ids = byPerson[id] ?: emptyList<Long>()
                    out.add(LinkedPerson("o:$id", c.getString(1), ids.size, ids, true, Uri.parse("$AUTH/people/$id/thumb"), null))
                }
            } ?: run { orbitState = "error"; list = own; return@withContext }
            orbitState = "linked"
            list = out.filter { it.count > 0 }.sortedByDescending { it.count } + own
        } catch (_: SecurityException) { orbitState = "denied"; list = own }
        catch (_: Throwable) { orbitState = "error"; list = own }
    }
}

/** Our own scan, used when Face Orbit is not installed. Data is stored sealed with the hardware key. */
object OwnFaces {
    class P(val id: String, var name: String, val sum: FloatArray, var centroid: FloatArray, val ids: LinkedHashSet<Long>)
    private var persons = ArrayList<P>()
    private var done = HashSet<Long>()
    private var loaded = false
    var scanning by mutableStateOf(false); private set
    var progress by mutableStateOf(0 to 0); private set
    private var job: Job? = null
    private fun file(ctx: Context) = File(ctx.filesDir, "own_faces.bin")

    @Synchronized private fun ensure(ctx: Context) {
        if (loaded) return
        loaded = true
        try {
            val raw = VaultCrypto.open(VaultCrypto.wrapKey(), file(ctx).readBytes(), "sg-faces".toByteArray())
            DataInputStream(ByteArrayInputStream(raw)).use { s ->
                val n = s.readInt()
                repeat(n) {
                    val id = s.readUTF(); val name = s.readUTF()
                    val sum = FloatArray(512) { s.readFloat() }
                    val m = s.readInt(); val ids = LinkedHashSet<Long>(); repeat(m) { ids.add(s.readLong()) }
                    persons.add(P(id, name, sum, FaceEngine.l2(sum), ids))
                }
                val d = s.readInt(); repeat(d) { done.add(s.readLong()) }
            }
        } catch (_: Throwable) { persons = ArrayList(); done = HashSet() }
    }
    @Synchronized private fun save(ctx: Context) {
        val bo = ByteArrayOutputStream()
        DataOutputStream(bo).use { s ->
            s.writeInt(persons.size)
            for (p in persons) { s.writeUTF(p.id); s.writeUTF(p.name); p.sum.forEach { s.writeFloat(it) }; s.writeInt(p.ids.size); p.ids.forEach { s.writeLong(it) } }
            s.writeInt(done.size); done.forEach { s.writeLong(it) }
        }
        VaultCrypto.atomicWrite(file(ctx), VaultCrypto.seal(VaultCrypto.wrapKey(), bo.toByteArray(), "sg-faces".toByteArray()))
    }

    fun load(ctx: Context): List<LinkedPerson> { ensure(ctx); return synchronized(this) { persons.filter { it.ids.size >= 2 || !it.name.startsWith("Person ") }.sortedByDescending { it.ids.size }.map { LinkedPerson(it.id, it.name, it.ids.size, it.ids.toList(), false, null, it.ids.first()) } } }
    fun scannedCount() = done.size
    fun rename(ctx: Context, id: String, name: String) { ensure(ctx); persons.find { it.id == id }?.name = name; save(ctx) }
    fun forget(ctx: Context) { ensure(ctx); persons.clear(); done.clear(); file(ctx).delete() }

    fun stop() { job?.cancel() }
    fun start(ctx: Context) {
        if (scanning) return
        val app = ctx.applicationContext
        scanning = true
        job = CoroutineScope(Dispatchers.Default).launch {
            try {
                ensure(app)
                val engine = FaceEngine(app.assets.open("det_500m.onnx").use { it.readBytes() }, app.assets.open("w600k_mbf.onnx").use { it.readBytes() }, 3)
                engine.use { eng ->
                    val todo = MediaRepo.items.value.filter { !it.isVideo && !it.isScreenshot && it.id !in done }
                    progress = 0 to todo.size
                    val fresh = FaceGrouper(0.45f)
                    val freshSeen = HashMap<String, Long>()
                    var sinceSave = 0
                    for ((i, m) in todo.withIndex()) {
                        ensureActive()
                        val bmp = try { app.contentResolver.loadThumbnail(m.uri, Size(1024, 1024), null) } catch (_: Throwable) { null }
                        if (bmp != null) {
                            val rgb = toRgb(bmp); bmp.recycle()
                            val faces = try { eng.facesWithEmbeddings(rgb).filter { it.face.score >= 0.6f && it.face.width / rgb.w >= 0.04f } } catch (_: Throwable) { emptyList() }
                            fresh.newPhoto()
                            val usedP = HashSet<P>()
                            for (f in faces) {
                                var best: P? = null; var bs = 0.45f
                                synchronized(this@OwnFaces) { for (p in persons) { if (p in usedP) continue; val s = FaceEngine.dot(p.centroid, f.emb); if (s > bs) { bs = s; best = p } } }
                                val b = best
                                if (b != null) { synchronized(this@OwnFaces) { for (k in 0 until 512) b.sum[k] += f.emb[k]; b.centroid = FaceEngine.l2(b.sum); b.ids.add(m.id) }; usedP.add(b) }
                                else { fresh.add("m${m.id}", f.emb, f.face.score) }
                            }
                        }
                        synchronized(this@OwnFaces) { done.add(m.id) }
                        progress = (i + 1) to todo.size
                        if (++sinceSave >= 400) { sinceSave = 0; commitFresh(app, fresh); mergeSimilar(); save(app); FaceLink.refresh(app) }
                    }
                    commitFresh(app, fresh); mergeSimilar(); save(app)
                }
            } catch (_: CancellationException) {
            } catch (_: Throwable) {
            } finally { scanning = false; FaceLink.refresh(app) }
        }
    }

    /**
     * One person often ends up as two albums (sunglasses, angle, age). Albums whose faces are clearly alike are joined,
     * unless the two were seen together in a photo (two faces in one photo are two people) or carry different names.
     */
    @Synchronized private fun mergeSimilar(): Int {
        if (persons.size < 2) return 0
        val named = { p: P -> !p.name.startsWith("Person ") }
        val infos = persons.map { Tidy.Info(it.id, it.centroid, listOf(it.centroid), it.ids.size, (if (named(it)) 10_000_000 else 0) + it.ids.size) }
        val byId = persons.associateBy { it.id }
        val plan = Tidy.plan(infos, blocked = { x, y ->
            val a = byId.getValue(x); val b = byId.getValue(y)
            if (named(a) && named(b) && !a.name.equals(b.name, true)) true
            else {
                val (small, large) = if (a.ids.size <= b.ids.size) a to b else b to a
                small.ids.count { it in large.ids } > maxOf(1, small.ids.size * 3 / 100)
            }
        })
        var removed = 0
        for (group in plan.merges) {
            val keep = byId.getValue(group.first())
            for (id in group.drop(1)) {
                val other = byId.getValue(id)
                for (k in 0 until 512) keep.sum[k] += other.sum[k]
                keep.ids.addAll(other.ids)
                persons.remove(other); removed++
            }
            keep.centroid = FaceEngine.l2(keep.sum)
        }
        return removed
    }

    private fun commitFresh(ctx: Context, g: FaceGrouper) {
        synchronized(this) {
            var n = persons.count { it.name.startsWith("Person ") }
            for (grp in g.groups) {
                if (grp.keys.size < 2) continue
                persons.add(P(java.util.UUID.randomUUID().toString(), "Person ${++n}", grp.sum.copyOf(), grp.centroid, LinkedHashSet(grp.keys.map { it.substring(1).toLong() })))
            }
            g.groups.removeAll { it.keys.size >= 2 }   // those became people; single-photo faces wait for more matches
        }
    }

    private fun toRgb(b: android.graphics.Bitmap): Rgb {
        val w = b.width; val h = b.height; val px = IntArray(w * h); b.getPixels(px, 0, w, 0, 0, w, h)
        val out = ByteArray(w * h * 3)
        for (i in px.indices) { val p = px[i]; out[i * 3] = (p shr 16).toByte(); out[i * 3 + 1] = (p shr 8).toByte(); out[i * 3 + 2] = p.toByte() }
        return Rgb(w, h, out)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PeopleTab(nav: Nav) {
    val ctx = LocalContext.current
    val all by MediaRepo.items.collectAsState()
    LaunchedEffect(Unit) { FaceLink.refresh(ctx) }
    val people = FaceLink.list
    val st = FaceLink.orbitState
    Column(Modifier.fillMaxSize()) {
        TopAppBar(title = { Text("People") }, colors = TopAppBarDefaults.topAppBarColors(containerColor = androidx.compose.ui.graphics.Color.Transparent))
        Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = .6f))) {
            Column(Modifier.padding(14.dp)) {
                when (st) {
                    "linked" -> Row(verticalAlignment = Alignment.CenterVertically) { Icon(Icons.Default.Link, null, tint = MaterialTheme.colorScheme.primary); Spacer(Modifier.width(8.dp)); Text("Linked with Face Orbit. People scanned there show up here automatically.", fontSize = 13.sp) }
                    "denied" -> Text("Face Orbit found, but permission was not granted. Update Face Orbit to the latest version (same signing key needed).", fontSize = 13.sp)
                    "not_installed" -> Text("Face Orbit is not installed. You can run a face scan here on the phone (everything stays on the device, no internet).", fontSize = 13.sp)
                    "error" -> Text("Could not read data from Face Orbit. Open Face Orbit once and install its latest version.", fontSize = 13.sp)
                    else -> Text("Checking…", fontSize = 13.sp)
                }
                if (st != "not_installed" && st != "checking" && (people.isEmpty() || st != "linked")) { Spacer(Modifier.height(8.dp)); Button({ ctx.packageManager.getLaunchIntentForPackage(FaceLink.ORBIT_PKG)?.let { ctx.startActivity(it) } }) { Text("Open Face Orbit") } }
                if (st == "not_installed") {
                    Spacer(Modifier.height(8.dp))
                    if (OwnFaces.scanning) {
                        val (a, b) = OwnFaces.progress
                        LinearProgressIndicator(progress = { if (b == 0) 0f else a.toFloat() / b }, Modifier.fillMaxWidth())
                        Text("Scanning $a / $b — keep the app open", fontSize = 12.sp)
                        TextButton({ OwnFaces.stop() }) { Text("Stop") }
                    } else Button({ OwnFaces.start(ctx) }) { Text(if (OwnFaces.scannedCount() > 0) "Scan new photos" else "Scan faces in this app") }
                }
            }
        }
        if (people.isEmpty()) EmptyState(Icons.Default.Face, "No people albums yet", "Scan in Face Orbit, or run a scan here")
        else LazyVerticalGrid(GridCells.Fixed(3), contentPadding = PaddingValues(12.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            items(people, key = { it.id }) { p ->
                Column(Modifier.clickable { nav.push(Route.Person(p.id)) }, horizontalAlignment = Alignment.CenterHorizontally) {
                    val mod = Modifier.fillMaxWidth().aspectRatio(1f).clip(CircleShape)
                    if (p.thumb != null) AsyncImage(p.thumb, p.name, mod, contentScale = ContentScale.Crop)
                    else all.firstOrNull { it.id == p.coverMediaId }?.let { Thumbnail(it, 300, mod) }
                    Text(p.name, maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 13.sp, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 4.dp))
                    Text("${p.count}", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PersonScreen(id: String, nav: Nav) {
    val ctx = LocalContext.current
    val all by MediaRepo.items.collectAsState()
    val p = FaceLink.list.find { it.id == id }
    var rename by remember { mutableStateOf(false) }
    var name by remember { mutableStateOf(p?.name ?: "") }
    val items = remember(all, p) { val s = p?.mediaIds?.toSet() ?: emptySet(); all.filter { it.id in s } }
    Column(Modifier.fillMaxSize()) {
        TopAppBar(title = { Text(p?.name ?: "Person") }, navigationIcon = { IconButton({ nav.pop() }) { Icon(Icons.Default.ArrowBack, "Back") } },
            actions = { if (p != null && !p.fromOrbit) IconButton({ rename = true }) { Icon(Icons.Default.Edit, "Rename") } })
        MediaListScreen(items, nav, modifier = Modifier.weight(1f))
    }
    if (rename && p != null) Pop({ rename = false }, title = { Text("Name") }, text = { OutlinedTextField(name, { name = it }, singleLine = true) },
        confirmButton = { TextButton({ OwnFaces.rename(ctx, p.id, name.trim().ifEmpty { p.name }); rename = false; nav.pop() }) { Text("Save") } }, dismissButton = { TextButton({ rename = false }) { Text("Cancel") } })
}
