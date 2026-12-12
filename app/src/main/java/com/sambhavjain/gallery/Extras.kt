package com.sambhavjain.gallery

import android.graphics.*
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.*
import kotlin.math.ceil

// ------------------------------------------------------------------ collage
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CollageScreen(nav: Nav) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var picked by remember { mutableStateOf<List<Media>?>(null) }
    if (picked == null) { PickerScreen(Route.Picker("Pick 2–9 photos for the collage", "Next", { l -> picked = l.take(9) }, MediaRepo.items.value.filter { !it.isVideo }), nav); return }
    val list = picked!!
    var layout by remember { mutableIntStateOf(0) }
    var gap by remember { mutableFloatStateOf(0.015f) }
    var bg by remember { mutableStateOf(Color.White) }
    var saving by remember { mutableStateOf(false) }
    val bitmaps by produceState<List<Bitmap>>(emptyList(), list) { value = withContext(Dispatchers.IO) { list.mapNotNull { PhotoOps.load(ctx, it.uri, 1280) } } }
    val layouts = remember(list.size) { val n = list.size; (1..n).map { r -> r to ceil(n / r.toFloat()).toInt() }.filter { (r, c) -> r * c - n < c }.distinct().ifEmpty { listOf(1 to n) } }
    val (rows, cols) = layouts[layout.coerceIn(0, layouts.size - 1)]
    fun make(side: Int): Bitmap {
        val w = side; val h = (side * rows.toFloat() / cols).toInt().coerceAtLeast(side / 2)
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888); val c = Canvas(out); c.drawColor(bg.toArgb())
        val g = gap * side; val cw = (w - g * (cols + 1)) / cols; val ch = (h - g * (rows + 1)) / rows
        bitmaps.forEachIndexed { i, b ->
            val r = i / cols; val cc = i % cols
            val left = g + cc * (cw + g); val top = g + r * (ch + g)
            val s = maxOf(cw / b.width, ch / b.height)
            c.save(); c.clipRect(left, top, left + cw, top + ch)
            c.drawBitmap(b, Matrix().apply { postScale(s, s); postTranslate(left + (cw - b.width * s) / 2, top + (ch - b.height * s) / 2) }, Paint(Paint.FILTER_BITMAP_FLAG)); c.restore()
        }
        return out
    }
    val prev = remember(bitmaps, layout, gap, bg) { if (bitmaps.isEmpty()) null else make(900) }
    Scaffold(topBar = { TopAppBar(title = { Text("Collage") }, navigationIcon = { IconButton({ nav.pop() }) { Icon(Icons.Default.ArrowBack, "Back") } },
        actions = { Button({ saving = true; scope.launch { val u = withContext(Dispatchers.Default) { PhotoOps.saveJpeg(ctx, make(2400), 0L, "Jharokha") }; saving = false; Host.toast(if (u != null) "Collage saved" else "Save fail"); if (u != null) nav.pop() } }, enabled = !saving && prev != null, modifier = Modifier.padding(end = 8.dp)) { Text("Save") } }) }) { pad ->
        Column(Modifier.padding(pad).padding(12.dp)) {
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) { prev?.let { Image(it.asImageBitmap(), "Collage preview") } ?: CircularProgressIndicator() }
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) { layouts.forEachIndexed { i, (r, c) -> ClayChip(layout == i, { layout = i }, { Text("$r × $c") }) } }
            Row(verticalAlignment = Alignment.CenterVertically) { Text("Spacing", fontSize = 12.sp); Slider(gap, { gap = it }, valueRange = 0f..0.05f) }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) { for (c in listOf(Color.White, Color.Black, Color(0xFFFF8AB0), Color(0xFF5B3FD9), Color(0xFF18B7C9))) Box(Modifier.size(32.dp).clip(CircleShape).background(c).clickable { bg = c }) }
        }
    }
}

// ------------------------------------------------------------------ about / security
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AboutScreen(nav: Nav) {
    val ctx = LocalContext.current
    var dyn by remember { mutableStateOf(Prefs.dynamicColor) }
    @Composable fun H(t: String) = Text(t, Modifier.padding(top = 16.dp, bottom = 4.dp), fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
    @Composable fun B(t: String) = Text("• $t", Modifier.padding(vertical = 2.dp), fontSize = 14.sp)
    Scaffold(topBar = { TopAppBar(title = { Text("Settings & security") }, navigationIcon = { IconButton({ nav.pop() }) { Icon(Icons.Default.ArrowBack, "Back") } }) }) { pad ->
        Column(Modifier.padding(pad).padding(16.dp).verticalScroll(rememberScrollState())) {
            Text("Jharokha  v${BuildConfig.VERSION_NAME}", fontWeight = FontWeight.Bold, fontSize = 18.sp)
            Button({ ctx.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse("https://sambhav2405.github.io/apps/#gallery"))) }, Modifier.padding(vertical = 8.dp)) { Text("Check for update") }
            Text("Your own private gallery. This app has no INTERNET permission at all: nothing ever goes online.", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            H("Private folder: what it protects")
            B("Files are encrypted with AES-256-GCM in 1 MB chunks (large videos too). Original name, date and size exist only inside the encrypted index; files on disk have random names.")
            B("The master key is locked three ways: your PIN (Argon2id, 128 MB memory, 4 rounds) sealed inside the phone's hardware key (${VaultCrypto.hardwareLevel()}); optional fingerprint (hardware key, needed on every use); optional recovery key.")
            B("The PIN layer sits inside the hardware key, so copying the vault files elsewhere does not let anyone guess the PIN.")
            B("Thumbnails are encrypted. Photos and videos are decrypted in memory only (videos are streamed). Only a smaller safety copy of a video passes briefly through the app's private cache.")
            B("Screenshots are blocked on vault screens and they are hidden in recent apps (FLAG_SECURE). There is no share or copy option inside the vault.")
            B("Wrong PINs add a growing wait (30 s, 1 min, 5 min, 15 min, 1 hour, 6 hours). Optional: erase the vault after a set number of wrong PINs (off by default).")
            B("Backup is off (allowBackup=false) and cloud/device transfer exclude everything. No component is exported except the launcher.")
            B("Auto-lock: when the app goes to the background or the screen turns off (after the time you choose).")
            H("Kya NAHI bachata (sach)")
            B("On a rooted phone, or if malware gets admin control while the vault is open, the key is in memory and can be read.")
            B("If you forget the PIN and lose the recovery key, the files are gone for good. Nobody can bring them back.")
            B("Someone looking at your screen or photographing it: this app cannot stop that.")
            B("The original is deleted from the gallery after the system confirmation. Secure wiping of old flash blocks cannot be guaranteed, so the Recycle bin is not used for this (a copy would stay there for 30 days).")
            B("EXIF inside a photo (location, camera) stays inside the encrypted file as it is (nothing is visible outside); we do not change it, so quality is not affected.")
            B("Root/debugger detection is only a warning, not a guarantee.")
            H("Face Orbit link")
            B("Face Orbit shares only people's names and photo ids behind a signature-level permission (com.sambhavjain.faceorbit.permission.READ_PEOPLE). Only an app signed with the same key can read it. Nothing goes online.")
            B("Status: ${FaceLink.orbitState}")
            Spacer(Modifier.height(16.dp))
            OutlinedButton({ OwnFaces.forget(ctx); Host.toast("Local face data removed") }) { Text("Remove this app's face data") }
        }
    }
}

/** One look for every pop-up: rounded, light, bold title, clear buttons. */
@Composable
fun Pop(onDismissRequest: () -> Unit, title: (@Composable () -> Unit)? = null, text: (@Composable () -> Unit)? = null, confirmButton: @Composable () -> Unit, dismissButton: (@Composable () -> Unit)? = null, icon: (@Composable () -> Unit)? = null) {
    AlertDialog(
        onDismissRequest = onDismissRequest,
        shape = androidx.compose.foundation.shape.RoundedCornerShape(28.dp),
        containerColor = Clay.card, tonalElevation = 0.dp,
        icon = icon, title = title?.let { t -> { ProvideTextStyle(MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold)) { t() } } },
        text = text, confirmButton = confirmButton, dismissButton = dismissButton,
        textContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}
