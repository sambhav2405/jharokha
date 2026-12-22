package com.sambhavjain.gallery

import android.app.Activity
import android.content.Context
import android.os.SystemClock
import android.view.WindowManager
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import coil.compose.AsyncImage
import kotlinx.coroutines.*
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec

/** Hide/unhide jobs keep running even if the screen that started them is closed. */
private val vaultJobs = MainScope()

/** Blocks screenshots and hides the screen in recents while a vault screen is shown. */
@Composable
fun SecureScreen(content: @Composable () -> Unit) {
    val ctx = LocalContext.current
    DisposableEffect(Unit) {
        val w = (ctx as Activity).window
        w.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        onDispose { w.clearFlags(WindowManager.LayoutParams.FLAG_SECURE) }
    }
    content()
}

@Composable
fun VaultRoot(nav: Nav) {
    SecureScreen {
        val ctx = LocalContext.current
        var exists by remember { mutableStateOf(VaultCrypto.exists(ctx)) }
        when {
            !exists -> VaultSetup(nav) { exists = true }
            !VaultSession.unlocked -> VaultUnlock(nav)
            else -> VaultHome(nav)
        }
    }
}

// ------------------------------------------------------------------ PIN pad (own keypad: the keyboard app never sees the PIN)
@Composable
fun PinPad(pin: String, maxLen: Int, onChange: (String) -> Unit, onOk: () -> Unit, enabled: Boolean = true, bioButton: (() -> Unit)? = null) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Row(Modifier.height(28.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            repeat(pin.length.coerceAtLeast(6)) { i -> Box(Modifier.size(14.dp).clip(CircleShape).background(if (i < pin.length) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant)) }
        }
        Spacer(Modifier.height(20.dp))
        val keys = listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "bio", "0", "del")
        for (row in keys.chunked(3)) Row(horizontalArrangement = Arrangement.spacedBy(18.dp), modifier = Modifier.padding(vertical = 7.dp)) {
            for (k in row) {
                Box(Modifier.size(70.dp).then(if (k == "bio" && bioButton == null) Modifier else Modifier.clay(CircleShape, Clay.card, 8.dp)).clip(CircleShape)
                    .clickable(enabled = enabled && !(k == "bio" && bioButton == null)) {
                        when (k) { "del" -> onChange(pin.dropLast(1)); "bio" -> bioButton?.invoke(); else -> if (pin.length < maxLen) onChange(pin + k) }
                    }, contentAlignment = Alignment.Center) {
                    when (k) {
                        "del" -> Icon(Icons.Default.Backspace, "Delete digit")
                        "bio" -> if (bioButton != null) Icon(Icons.Default.Fingerprint, "Use fingerprint")
                        else -> Text(k, fontSize = 26.sp, fontWeight = FontWeight.Medium)
                    }
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        ClayButton(onOk, Modifier.width(220.dp), enabled = enabled && pin.length >= 6) { Text("OK") }
    }
}

@Composable
fun VaultSetup(nav: Nav, onCreated: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var step by remember { mutableIntStateOf(0) }
    var first by remember { mutableStateOf("") }
    var pin by remember { mutableStateOf("") }
    var err by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var recovery by remember { mutableStateOf<String?>(null) }
    var saved by remember { mutableStateOf(false) }
    val warns = remember { VaultCrypto.environmentWarnings(ctx) }
    Column(Modifier.fillMaxSize().systemBarsPadding().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Row(Modifier.fillMaxWidth()) { IconButton({ nav.pop() }) { Icon(Icons.Default.ArrowBack, "Back") } }
        Icon(Icons.Default.Lock, null, Modifier.size(48.dp), tint = MaterialTheme.colorScheme.primary)
        Text("Private folder", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        warns.forEach { Text("⚠ $it", color = MaterialTheme.colorScheme.error, fontSize = 12.sp, textAlign = TextAlign.Center) }
        Spacer(Modifier.height(10.dp))
        if (recovery == null) {
            RestoreSafetyItem { onCreated() }
            Text(if (step == 0) "Create a new PIN (6 to 12 digits)" else "Enter the PIN again", textAlign = TextAlign.Center)
            Text(err ?: "If you forget the PIN, the files cannot be recovered. A recovery key comes next.", fontSize = 12.sp, color = if (err != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
            Spacer(Modifier.height(16.dp))
            if (busy) CircularProgressIndicator() else PinPad(pin, 12, { pin = it }, {
                if (step == 0) { first = pin; pin = ""; step = 1; err = null }
                else if (pin != first) { err = "PINs do not match. Try again."; pin = ""; first = ""; step = 0 }
                else { busy = true; scope.launch {
                    val rec = withContext(Dispatchers.Default) { val mk = VaultCrypto.create(ctx, pin.toCharArray()); val r = VaultCrypto.newRecovery(ctx, mk); VaultSession.unlock(ctx, mk); r }
                    recovery = rec; busy = false
                } }
            })
        } else {
            Text("Recovery key", style = MaterialTheme.typography.titleMedium)
            Text("This is shown only once. Write it on paper and keep it safe. If you forget your PIN, this is the only thing that can save your files.", textAlign = TextAlign.Center, fontSize = 13.sp)
            Spacer(Modifier.height(14.dp))
            Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceVariant) { Text(recovery!!.chunked(10).joinToString("\n"), Modifier.padding(18.dp), fontSize = 18.sp, fontWeight = FontWeight.Bold, fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace, textAlign = TextAlign.Center) }
            Row(Modifier.padding(top = 14.dp), verticalAlignment = Alignment.CenterVertically) { Checkbox(saved, { saved = it }); Text("I have written the key down") }
            Button({ recovery = null; onCreated() }, enabled = saved) { Text("Done") }
        }
    }
}

@Composable
fun VaultUnlock(nav: Nav) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var pin by remember { mutableStateOf("") }
    var msg by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var waitMs by remember { mutableLongStateOf(VaultCrypto.waitLeft(ctx)) }
    var recov by remember { mutableStateOf(false) }
    val bio = VaultCrypto.mainHasBio(ctx)
    LaunchedEffect(waitMs > 0) { while (waitMs > 0) { delay(500); waitMs = VaultCrypto.waitLeft(ctx) } }
    val wipeAfter = Prefs.int("vault_wipe_after", 0)

    fun finish(mk: ByteArray) { VaultCrypto.registerOk(ctx); VaultSession.unlock(ctx, mk) }
    fun failed() {
        val f = VaultCrypto.failCount(ctx)
        if (wipeAfter in 1..f) { VaultStore.wipeAll(ctx); msg = "Too many wrong PINs: vault erased."; return }
        waitMs = VaultCrypto.waitLeft(ctx)
        msg = "Wrong PIN ($f)" + if (wipeAfter > 0) " · vault is erased after $wipeAfter wrong PINs" else ""
    }
    fun strictPrompt(p: CharArray) {
        val act = ctx as? FragmentActivity ?: return
        val c = try { VaultCrypto.strictDecryptCipher(ctx) } catch (e: android.security.keystore.KeyPermanentlyInvalidatedException) { msg = "Fingerprints changed. Use the recovery key."; return } catch (_: Throwable) { null }
        if (c == null) { msg = "Fingerprint key unavailable. Use the recovery key."; return }
        BiometricPrompt(act, ContextCompat.getMainExecutor(ctx), object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(r: BiometricPrompt.AuthenticationResult) {
                busy = true
                scope.launch {
                    val mk = withContext(Dispatchers.Default) { VaultCrypto.unlockStrict(ctx, p, r.cryptoObject!!.cipher!!) }
                    p.fill('0'); busy = false
                    if (mk != null) finish(mk) else failed()
                }
            }
        }).authenticate(BiometricPrompt.PromptInfo.Builder().setTitle("Confirm it is you").setSubtitle("Fingerprint + PIN are both required").setNegativeButtonText("Cancel")
            .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG).build(), BiometricPrompt.CryptoObject(c))
    }
    fun tryPin() {
        if (waitMs > 0 || busy) return
        busy = true
        val p = pin.toCharArray(); pin = ""
        scope.launch {
            val mk = withContext(Dispatchers.Default) { VaultCrypto.unlockAny(ctx, p) }
            busy = false
            if (mk != null) { p.fill('0'); finish(mk); return@launch }
            // count the try before any fingerprint prompt, so cancelling it gives no free guesses
            VaultCrypto.registerFail(ctx)
            val strict = VaultCrypto.strictSlot(ctx)
            if (strict != null && VaultCrypto.waitLeft(ctx) == 0L) { VaultCrypto.slot = strict; msg = null; strictPrompt(p) } else { p.fill('0'); failed() }
        }
    }
    fun bioUnlock() {
        val act = ctx as? FragmentActivity ?: return
        try {
            VaultCrypto.slot = "v1"
            val h = VaultCrypto.readHeader(ctx)?.wrapBio ?: return
            val key = VaultCrypto.bioKey(false) ?: return
            val n = h[0].toInt()
            val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, h, 1, n)) }
            val prompt = BiometricPrompt(act, ContextCompat.getMainExecutor(ctx), object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(r: BiometricPrompt.AuthenticationResult) {
                    try { finish(r.cryptoObject!!.cipher!!.doFinal(h, 1 + n, h.size - 1 - n)) } catch (_: Throwable) { msg = "Fingerprint failed, use your PIN" }
                }
            })
            prompt.authenticate(BiometricPrompt.PromptInfo.Builder().setTitle("Private folder").setNegativeButtonText("Use PIN")
                .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG).build(), BiometricPrompt.CryptoObject(c))
        } catch (e: android.security.keystore.KeyPermanentlyInvalidatedException) {
            VaultCrypto.setBioWrap(ctx, null); msg = "Fingerprints changed, unlock with your PIN"
        } catch (_: Throwable) { msg = "Fingerprint not available, use your PIN" }
    }
    LaunchedEffect(Unit) { if (bio && waitMs == 0L) bioUnlock() }

    Column(Modifier.fillMaxSize().systemBarsPadding().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Row(Modifier.fillMaxWidth()) { IconButton({ nav.pop() }) { Icon(Icons.Default.ArrowBack, "Back") } }
        Spacer(Modifier.height(16.dp))
        Icon(Icons.Default.Lock, null, Modifier.size(44.dp), tint = MaterialTheme.colorScheme.primary)
        Text("Private folder", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        VaultCrypto.environmentWarnings(ctx).forEach { Text("⚠ $it", color = MaterialTheme.colorScheme.error, fontSize = 12.sp, textAlign = TextAlign.Center) }
        Spacer(Modifier.height(6.dp))
        val m = if (waitMs > 0) "Too many wrong tries. Wait ${(waitMs / 1000) + 1} s." else msg ?: "Enter PIN"
        Text(m, color = if (msg != null || waitMs > 0) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
        Spacer(Modifier.height(18.dp))
        if (busy) CircularProgressIndicator() else if (!recov) {
            PinPad(pin, 12, { pin = it }, { tryPin() }, enabled = waitMs == 0L, bioButton = if (bio) ({ bioUnlock() }) else null)
            if (VaultCrypto.anyRecovery(ctx)) TextButton({ recov = true }) { Text("Unlock with recovery key") }
        } else {
            var key by remember { mutableStateOf("") }
            OutlinedTextField(key, { key = it }, label = { Text("Recovery key") }, singleLine = true)
            Button({ busy = true; scope.launch {
                val mk = withContext(Dispatchers.Default) { VaultCrypto.unlockWithRecovery(ctx, key) }
                busy = false
                if (mk != null) { finish(mk); pendingResetPin = true } else msg = "Wrong key"
            } }, Modifier.padding(top = 10.dp)) { Text("Unlock") }
            TextButton({ recov = false }) { Text("Back to PIN") }
        }
    }
}
var pendingResetPin by mutableStateOf(false)

// ------------------------------------------------------------------ vault contents
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VaultHome(nav: Nav) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val items = VaultSession.items
    var sel by remember { mutableStateOf(emptySet<String>()) }
    var view by remember { mutableStateOf<Int?>(null) }
    var videoItem by remember { mutableStateOf<VItem?>(null) }
    var confirmRemove by remember { mutableStateOf(false) }
    var manageAsk by remember { mutableStateOf(android.os.Build.VERSION.SDK_INT >= 31 && !android.provider.MediaStore.canManageMedia(ctx) && !Prefs.bool("manage_skip", false)) }
    var safetyAsk by remember { mutableStateOf(items.isNotEmpty() && SafetyCopy.folder(ctx) == null && !Prefs.bool("safety_no_" + VaultCrypto.slot, false)) }
    LaunchedEffect(VaultSession.items) { if (SafetyCopy.folder(ctx) != null && VaultSession.unlocked) { val ok = withContext(Dispatchers.IO) { SafetyCopy.sync(ctx) }; if (!ok) Host.toast("Safety copy could not be updated") } }
    var restoreAsk by remember { mutableStateOf(false) }
    var shareAsk by remember { mutableStateOf(false) }
    val gs = androidx.compose.foundation.lazy.grid.rememberLazyGridState()
    var resetPin by remember { mutableStateOf(pendingResetPin) }

    var extras by remember { mutableStateOf<List<String>?>(null) }
    fun findCopies() {
        if (VaultSession.job != null) return
        val mk = VaultSession.key()?.copyOf() ?: return
        VaultSession.job = "Checking …"
        vaultJobs.launch {
            try { extras = withContext(Dispatchers.IO) { VaultStore.duplicates(ctx, mk) { i, n -> VaultSession.job = "Checking $i / $n …" } }; if (extras?.isEmpty() == true) Host.toast("No same copies found") }
            finally { mk.fill(0); VaultSession.job = null }
        }
    }
    fun doImport(list: List<Media>) {
        if (list.isEmpty()) return
        if (VaultSession.job != null) { Host.toast("Please wait, still working"); return }
        val mk = VaultSession.key()?.copyOf() ?: return      // own copy: auto-lock must not break a job half way
        VaultSession.job = "Encrypting 1 / ${list.size} …"
        vaultJobs.launch {
            val done = ArrayList<Media>()
            val slot = VaultCrypto.slot
            try {
                withContext(Dispatchers.IO) {
                    for ((i, m) in list.withIndex()) {
                        if (VaultCrypto.slot != slot) break
                        VaultSession.job = "Encrypting ${i + 1} / ${list.size} …"
                        if (VaultStore.importOne(ctx, m, mk) != null) done.add(m)
                    }
                }
            } finally { mk.fill(0); VaultSession.job = null }
            VaultSession.refresh(ctx)
            Host.toast("${done.size} of ${list.size} moved to Private folder")
            if (done.isNotEmpty()) { Hidden.add(ctx, done.map { it.id }); Ops.deleteForever(ctx, done) { ok -> Host.toast(if (ok) "Originals deleted from the phone" else "Originals are hidden but still on the phone. Delete them from the Private folder screen.") } }
        }
    }
    LaunchedEffect(Unit) {
        val hid = Hidden.ids(ctx)
        if (hid.isNotEmpty()) { val left = withContext(Dispatchers.IO) { MediaRepo.query(ctx, false, true).filter { it.id in hid } }; if (left.isNotEmpty()) Ops.deleteForever(ctx, left) { } }
    }
    LaunchedEffect(Unit) { VaultSession.pendingImport?.let { VaultSession.pendingImport = null; doImport(it) } }
    BackHandlerCompat(view != null || videoItem != null || sel.isNotEmpty()) { if (videoItem != null) videoItem = null else if (view != null) view = null else sel = emptySet() }

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            TopAppBar(title = { Text(if (sel.isEmpty()) "Private folder" else "${sel.size} selected") },
                navigationIcon = { IconButton({ nav.pop() }) { Icon(Icons.Default.ArrowBack, "Back") } },
                actions = {
                    if (sel.isNotEmpty()) {
                        IconButton({ shareAsk = true }) { Icon(Icons.Default.Share, "Share") }
                        IconButton({ sel = items.map { it.id }.toSet() }) { Icon(Icons.Default.SelectAll, "Select all") }
                        IconButton({ restoreAsk = true }) { Icon(Icons.Default.Restore, "Unhide") }
                        IconButton({ confirmRemove = true }) { Icon(Icons.Default.DeleteForever, "Delete from vault") }
                    } else {
                        IconButton({ nav.push(Route.Picker("Add to vault", "Encrypt", { picked -> nav.pop(); VaultSession.pendingImport = picked })) }) { Icon(Icons.Default.Add, "Add files") }
                        IconButton({ findCopies() }) { Icon(Icons.Default.ContentCopy, "Remove same copies") }
                        IconButton({ VaultSession.lock() }) { Icon(Icons.Default.LockOpen, "Lock now") }
                        IconButton({ nav.push(Route.VaultSettings) }) { Icon(Icons.Default.Settings, "Vault settings") }
                    }
                })
            VaultCrypto.environmentWarnings(ctx).forEach { Text("⚠ $it", Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.error, fontSize = 12.sp) }
            val rootView = androidx.compose.ui.platform.LocalView.current
            val busyText = SafetyCopy.status
            val working = busyText != null || VaultSession.job != null
            DisposableEffect(working) { rootView.keepScreenOn = working; onDispose { rootView.keepScreenOn = false } }
            busyText?.let { LinearProgressIndicator(Modifier.fillMaxWidth()); Text(it, Modifier.padding(horizontal = 16.dp, vertical = 4.dp), fontSize = 12.sp) }
            if (items.isEmpty()) EmptyState(Icons.Default.Lock, "Your private folder is empty", "Select photos or videos and choose Move to Private folder, or tap +.")
            else LazyVerticalGrid(GridCells.Fixed(3), state = gs, horizontalArrangement = Arrangement.spacedBy(2.dp), verticalArrangement = Arrangement.spacedBy(2.dp), modifier = Modifier.selectGestures(items, gs, scope, { sel.isNotEmpty() }, { p -> gs.layoutInfo.visibleItemsInfo.firstOrNull { i -> p.x >= i.offset.x && p.x < i.offset.x + i.size.width && p.y >= i.offset.y && p.y < i.offset.y + i.size.height }?.index?.takeIf { it < items.size } }, { k -> val vi = items[k]; if (sel.isNotEmpty()) sel = if (vi.id in sel) sel - vi.id else sel + vi.id else if (vi.video) videoItem = vi else view = k }, { k -> sel = sel + items[k].id })) {
                items(items.size, key = { items[it].id }) { i ->
                    val v = items[i]
                    Box(Modifier.aspectRatio(1f)) {
                        AsyncImage(VaultThumb(v.id), "Private item", Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                        if (v.video) Icon(Icons.Default.PlayCircle, null, Modifier.align(Alignment.Center).size(34.dp), tint = Color.White)
                        Box(Modifier.align(Alignment.TopStart).padding(6.dp).size(22.dp).clip(CircleShape).background(if (v.id in sel) MaterialTheme.colorScheme.primary else Color(0x55000000)).clickable { sel = if (v.id in sel) sel - v.id else sel + v.id }, contentAlignment = Alignment.Center) { if (v.id in sel) Icon(Icons.Default.Check, null, Modifier.size(16.dp), tint = Color.White) }
                    }
                }
            }
        }
        VaultSession.job?.let { t -> Surface(Modifier.align(Alignment.Center), shape = RoundedCornerShape(20.dp), tonalElevation = 8.dp, shadowElevation = 8.dp) {
            Column(Modifier.padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) { CircularProgressIndicator(); Spacer(Modifier.height(10.dp)); Text(t) } } }
        view?.let { i -> VaultImagePager(items.filter { !it.video }.let { imgs -> imgs }, items[i].id) { view = null } }
        videoItem?.let { VaultVideoScreen(it) { videoItem = null } }
    }
    if (manageAsk) Pop({ manageAsk = false }, title = { Text("Allow media management") }, text = { Text("So files you move to the vault disappear from the phone without a pop-up every time, allow Jharokha under Media management apps. Tap Open settings, then turn the switch on.") },
        confirmButton = { TextButton({ manageAsk = false; ctx.startActivity(android.content.Intent(android.provider.Settings.ACTION_REQUEST_MANAGE_MEDIA, android.net.Uri.parse("package:" + ctx.packageName))) }) { Text("Open settings") } },
        dismissButton = { TextButton({ manageAsk = false; Prefs.put("manage_skip", true) }) { Text("Not now") } })
    if (restoreAsk) {
        var newFolder by remember { mutableStateOf(false) }
        var name by remember { mutableStateOf("Unhidden " + java.text.SimpleDateFormat("d MMM yyyy", java.util.Locale.US).format(java.util.Date())) }
        var today by remember { mutableStateOf(true) }
        fun go(folder: String?, stamp: Boolean) {
            restoreAsk = false
            val chosen = items.filter { it.id in sel }; sel = emptySet()
            if (VaultSession.job != null) { Host.toast("Please wait, still working"); return }
            val mk = VaultSession.key()?.copyOf() ?: return
            VaultSession.job = "Unhiding 1 / ${chosen.size} …"
            vaultJobs.launch {
                var n = 0
                val slot = VaultCrypto.slot
                try {
                    withContext(Dispatchers.IO) {
                        for ((i, v) in chosen.withIndex()) {
                            if (VaultCrypto.slot != slot) break
                            VaultSession.job = "Unhiding ${i + 1} / ${chosen.size} …"
                            if (VaultStore.restore(ctx, mk, v, folder, stamp)) n++
                        }
                    }
                } finally { mk.fill(0); VaultSession.job = null }
                VaultSession.refresh(ctx); MediaRepo.refresh(ctx)
                Host.toast(if (n == chosen.size) "$n moved back to the gallery" else "$n of ${chosen.size} moved back. The rest are still safe in the private folder.")
            }
        }
        ModalBottomSheet({ restoreAsk = false }, containerColor = Clay.cream, shape = RoundedCornerShape(topStart = 36.dp, topEnd = 36.dp)) {
            Column(Modifier.padding(horizontal = 20.dp).padding(bottom = 20.dp).navigationBarsPadding(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Unhide ${sel.size} file(s)", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                if (!newFolder) {
                    ClayButton({ go(null, false) }, Modifier.fillMaxWidth()) { Text("Back to original folder") }
                    ClayButton({ newFolder = true }, Modifier.fillMaxWidth(), color = Clay.mint) { Text("Into a new folder") }
                    Text("Files keep their original size and quality. If the original folder cannot be written to, they go to \"Jharokha Restored\".", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                } else {
                    OutlinedTextField(name, { name = it.replace("/", "") }, label = { Text("Folder name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    Row(verticalAlignment = Alignment.CenterVertically) { RadioButton(today, { today = true }); Text("Use today\u0027s date", Modifier.clickable { today = true }) }
                    Row(verticalAlignment = Alignment.CenterVertically) { RadioButton(!today, { today = false }); Text("Keep the original date", Modifier.clickable { today = false }) }
                    ClayButton({ go(name.trim(), today) }, Modifier.fillMaxWidth(), enabled = name.isNotBlank()) { Text("Unhide") }
                }
            }
        }
    }
    if (safetyAsk) Pop({ safetyAsk = false }, title = { Text("Keep a safety copy?") }, text = { Text("An encrypted copy of this folder is kept in Documents/SambhavSafe, so it survives even if the app is uninstalled. Only your RECOVERY KEY opens it, not the PIN. If you do not have it written down, make a new one in Settings.\n\nAnyone can see that the folder exists (not what is inside) and could delete it.") },
        confirmButton = { TextButton({ safetyAsk = false; scope.launch { val ok = withContext(Dispatchers.IO) { SafetyCopy.enable(ctx); SafetyCopy.sync(ctx) }; Host.toast(if (ok) "Safety copy is on" else "Safety copy failed") } }) { Text("Turn on") } },
        dismissButton = { TextButton({ safetyAsk = false; Prefs.put("safety_no_" + VaultCrypto.slot, true) }) { Text("Not now") } })
    if (shareAsk) Pop({ shareAsk = false }, title = { Text("Share from the vault?") }, text = { Text("The ${sel.size} selected file(s) are decrypted in memory and sent to the app you choose. That app will have a normal copy; the vault copy stays encrypted.") },
        confirmButton = { TextButton({ shareAsk = false; VaultShareProvider.share(ctx, items.filter { it.id in sel }); sel = emptySet() }) { Text("Continue") } }, dismissButton = { TextButton({ shareAsk = false }) { Text("Cancel") } })
    if (confirmRemove) Pop({ confirmRemove = false }, title = { Text("Delete from vault?") }, text = { Text("${sel.size} files will be deleted forever. This cannot be undone.") },
        confirmButton = { TextButton({ confirmRemove = false; val ids = sel; sel = emptySet(); scope.launch(Dispatchers.IO) { VaultStore.remove(ctx, VaultSession.key()!!, ids); withContext(Dispatchers.Main) { VaultSession.refresh(ctx) } } }) { Text("Delete") } },
        dismissButton = { TextButton({ confirmRemove = false }) { Text("Cancel") } })
    extras?.takeIf { it.isNotEmpty() }?.let { ids -> Pop({ extras = null }, title = { Text("Delete ${ids.size} extra copies?") }, text = { Text("One copy of every file stays. This cannot be undone.") },
        confirmButton = { TextButton({ extras = null; scope.launch { withContext(Dispatchers.IO) { VaultSession.key()?.let { VaultStore.remove(ctx, it, ids) } }; VaultSession.refresh(ctx); Host.toast("${ids.size} extra copies removed") } }) { Text("Delete") } },
        dismissButton = { TextButton({ extras = null }) { Text("Cancel") } }) }
    if (resetPin) { pendingResetPin = false; ChangePinDialog(ctx, requireOld = false) { resetPin = false } }
}

@Composable
fun VaultImagePager(imgs: List<VItem>, startId: String, onClose: () -> Unit) {
    val ctx = LocalContext.current
    val start = imgs.indexOfFirst { it.id == startId }.coerceAtLeast(0)
    val pager = androidx.compose.foundation.pager.rememberPagerState(start) { imgs.size }
    var zoomed by remember { mutableStateOf(false) }
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        androidx.compose.foundation.pager.HorizontalPager(pager, Modifier.fillMaxSize(), userScrollEnabled = !zoomed) { p ->
            val bmp by produceState<android.graphics.Bitmap?>(null, imgs[p].id) { value = withContext(Dispatchers.IO) { VaultSession.key()?.let { VaultStore.readImage(ctx, it, imgs[p].id, 2048) } } }
            if (bmp != null) ZoomableImage(bmp!!, "Private photo", { z -> if (p == pager.currentPage) zoomed = z }) {} else Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
        }
        IconButton(onClose, Modifier.statusBarsPadding().padding(4.dp)) { Icon(Icons.Default.ArrowBack, "Back", tint = Color.White) }
    }
}

@Composable
fun ChangePinDialog(ctx: Context, requireOld: Boolean, onDone: () -> Unit) {
    var old by remember { mutableStateOf("") }
    var n1 by remember { mutableStateOf("") }
    var n2 by remember { mutableStateOf("") }
    var err by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    Pop({ onDone() }, title = { Text("Change PIN") }, text = {
        Column {
            if (requireOld) OutlinedTextField(old, { old = it.filter(Char::isDigit) }, label = { Text("Current PIN") }, singleLine = true, visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(), keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.NumberPassword))
            OutlinedTextField(n1, { n1 = it.filter(Char::isDigit) }, label = { Text("New PIN (6-12 digits)") }, singleLine = true, visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(), keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.NumberPassword))
            OutlinedTextField(n2, { n2 = it.filter(Char::isDigit) }, label = { Text("Repeat new PIN") }, singleLine = true, visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(), keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.NumberPassword))
            err?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        }
    }, confirmButton = { TextButton({
        if (n1.length !in 6..12 || n1 != n2) { err = "PIN must be 6–12 digits and match both times"; return@TextButton }
        busy = true
        scope.launch {
            val ok = withContext(Dispatchers.Default) {
                val mk = VaultSession.key() ?: return@withContext false
                if (requireOld && VaultCrypto.unlockWithPin(ctx, old.toCharArray()) == null) return@withContext false
                VaultCrypto.changePin(ctx, mk, n1.toCharArray()); true
            }
            busy = false
            if (ok) { Host.toast("PIN changed"); onDone() } else err = "Current PIN is wrong"
        }
    }, enabled = !busy) { Text("Save") } }, dismissButton = { TextButton({ onDone() }) { Text("Cancel") } })
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VaultSettingsScreen(nav: Nav) {
    SecureScreen {
        val ctx = LocalContext.current
        val scope = rememberCoroutineScope()
        if (!VaultSession.unlocked) { LaunchedEffect(Unit) { nav.pop() }; return@SecureScreen }
        var pin by remember { mutableStateOf(false) }
        var timeout by remember { mutableIntStateOf(Prefs.int("vault_timeout", 30)) }
        var wipe by remember { mutableIntStateOf(Prefs.int("vault_wipe_after", 0)) }
        var bio by remember { mutableStateOf(VaultCrypto.hasBio(ctx)) }
        var newRec by remember { mutableStateOf<String?>(null) }
        var eraseAsk by remember { mutableStateOf(false) }
        val canBio = remember { BiometricManager.from(ctx).canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG) == BiometricManager.BIOMETRIC_SUCCESS }
        Column(Modifier.fillMaxSize().systemBarsPadding().padding(16.dp).verticalScroll(androidx.compose.foundation.rememberScrollState())) {
            Row(verticalAlignment = Alignment.CenterVertically) { IconButton({ nav.pop() }) { Icon(Icons.Default.ArrowBack, "Back") }; Text("Vault settings", style = MaterialTheme.typography.titleLarge) }
            var strict by remember { mutableStateOf(VaultCrypto.isStrict(ctx)) }
            var strictAsk by remember { mutableStateOf(false) }
            if (VaultCrypto.isMain()) ListItem({ Text("Maximum security: fingerprint + PIN") }, supportingContent = { Text("Both needed every time. Even if the phone's software is hacked, PIN guesses cannot be tested without your real finger. If you ever add a new fingerprint, only the recovery key opens the vault.") },
                trailingContent = { Switch(strict, { strictAsk = true }, enabled = canBio) })
            if (strictAsk) {
                var sp by remember { mutableStateOf("") }
                Pop({ strictAsk = false }, title = { Text(if (strict) "Turn off maximum security" else "Turn on maximum security") },
                    text = { OutlinedTextField(sp, { sp = it.filter(Char::isDigit) }, label = { Text("Enter your PIN") }, singleLine = true, visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(), keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.NumberPassword)) },
                    confirmButton = { TextButton({
                        val pinChars = sp.toCharArray(); strictAsk = false
                        scope.launch {
                            val mk = VaultSession.key() ?: return@launch
                            if (strict) { withContext(Dispatchers.Default) { VaultCrypto.disableStrict(ctx, mk, pinChars) }; strict = false; bio = false; Host.toast("Maximum security off"); return@launch }
                            val okPin = withContext(Dispatchers.Default) { VaultCrypto.unlockWithPin(ctx, pinChars) }
                            if (okPin == null) { Host.toast("Wrong PIN"); return@launch }
                            okPin.fill(0)
                            try {
                                VaultCrypto.setBioWrap(ctx, null); VaultCrypto.deleteBioKey()
                                val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, VaultCrypto.bioKey(true)!!) }
                                BiometricPrompt(ctx as FragmentActivity, ContextCompat.getMainExecutor(ctx), object : BiometricPrompt.AuthenticationCallback() {
                                    override fun onAuthenticationSucceeded(r: BiometricPrompt.AuthenticationResult) { scope.launch { withContext(Dispatchers.Default) { VaultCrypto.enableStrict(ctx, mk, pinChars, r.cryptoObject!!.cipher!!) }; strict = true; bio = false; Host.toast("Maximum security on") } }
                                }).authenticate(BiometricPrompt.PromptInfo.Builder().setTitle("Turn on maximum security").setNegativeButtonText("Cancel").setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG).build(), BiometricPrompt.CryptoObject(c))
                            } catch (_: Throwable) { Host.toast("Could not turn it on") }
                        }
                    }) { Text("Continue") } }, dismissButton = { TextButton({ strictAsk = false }) { Text("Cancel") } })
            }
            ListItem({ Text("Change PIN") }, Modifier.clickable { if (VaultCrypto.isStrict(ctx)) Host.toast("Turn off maximum security first") else pin = true }, supportingContent = { Text("Files are not re-encrypted, only the key is re-wrapped") })
            if (VaultCrypto.isMain()) ListItem({ Text("Fingerprint unlock") }, supportingContent = { Text(if (canBio) "Hardware key, fingerprint needed every time" else "No fingerprint set up on this phone") }, trailingContent = {
                Switch(bio, { on ->
                    val act = ctx as FragmentActivity
                    if (!on) { VaultCrypto.setBioWrap(ctx, null); bio = false }
                    else try {
                        val key = VaultCrypto.bioKey(true)!!
                        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key) }
                        BiometricPrompt(act, ContextCompat.getMainExecutor(ctx), object : BiometricPrompt.AuthenticationCallback() {
                            override fun onAuthenticationSucceeded(r: BiometricPrompt.AuthenticationResult) {
                                try {
                                    val cc = r.cryptoObject!!.cipher!!
                                    val ct = cc.doFinal(VaultSession.key()!!)
                                    VaultCrypto.setBioWrap(ctx, byteArrayOf(cc.iv.size.toByte()) + cc.iv + ct); bio = true
                                } catch (_: Throwable) { Host.toast("Could not turn on fingerprint") }
                            }
                        }).authenticate(BiometricPrompt.PromptInfo.Builder().setTitle("Turn on fingerprint").setNegativeButtonText("Cancel").setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG).build(), BiometricPrompt.CryptoObject(c))
                    } catch (_: Throwable) { Host.toast("Could not set up fingerprint") }
                }, enabled = canBio && !VaultCrypto.isStrict(ctx))
            })
            Text("Auto-lock", Modifier.padding(16.dp, 12.dp, 16.dp, 0.dp), fontWeight = FontWeight.SemiBold)
            Row(Modifier.padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                for ((s, l) in listOf(0 to "Instantly", 30 to "30 s", 60 to "1 min", 300 to "5 min")) ClayChip(timeout == s, { timeout = s; Prefs.put("vault_timeout", s) }, { Text(l) })
            }
            Text("Wipe vault after wrong PINs", Modifier.padding(16.dp, 12.dp, 16.dp, 0.dp), fontWeight = FontWeight.SemiBold)
            Row(Modifier.padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                for ((s, l) in listOf(0 to "Off", 10 to "10", 15 to "15", 20 to "20")) ClayChip(wipe == s, { wipe = s; Prefs.put("vault_wipe_after", s) }, { Text(l) })
            }
            Text("Leaving this off is safer. When on, everything is erased forever after that many wrong PINs.", Modifier.padding(16.dp, 4.dp), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            var addAsk by remember { mutableStateOf(false) }
            var addedKey by remember { mutableStateOf<String?>(null) }
            ListItem({ Text("Create another private folder") }, Modifier.clickable { addAsk = true }, supportingContent = { Text("With its own PIN. The app never shows how many folders exist: the PIN you type decides which one opens.") })
            if (addAsk) {
                var a by remember { mutableStateOf("") }
                var b by remember { mutableStateOf("") }
                var err by remember { mutableStateOf<String?>(null) }
                var working by remember { mutableStateOf(false) }
                Pop({ addAsk = false }, title = { Text("New private folder") }, text = { Column {
                    for ((label, value, set) in listOf(Triple("New PIN (6-12 digits)", a, { s: String -> a = s }), Triple("Repeat PIN", b, { s: String -> b = s }))) OutlinedTextField(value, { set(it.filter(Char::isDigit)) }, label = { Text(label) }, singleLine = true, visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(), keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.NumberPassword))
                    err?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                } }, confirmButton = { TextButton({
                    if (a.length !in 6..12 || a != b) { err = "PIN must be 6-12 digits and match both times"; return@TextButton }
                    working = true
                    scope.launch {
                        val rec = withContext(Dispatchers.Default) {
                            if (VaultCrypto.pinInUse(ctx, a.toCharArray())) null else {
                                val keep = VaultCrypto.slot
                                try { val mk = VaultCrypto.create(ctx, a.toCharArray()); VaultCrypto.newRecovery(ctx, mk).also { mk.fill(0) } } finally { VaultCrypto.slot = keep }
                            }
                        }
                        working = false
                        if (rec == null) err = "Choose a different PIN" else { addAsk = false; addedKey = rec }
                    }
                }, enabled = !working) { Text("Create") } }, dismissButton = { TextButton({ addAsk = false }) { Text("Cancel") } })
            }
            addedKey?.let { k -> Pop({ }, title = { Text("Recovery key of the new folder") }, text = { Text("Shown only once. Write it on paper:\n\n" + k.chunked(10).joinToString("\n") + "\n\nTo open the new folder, go back and enter its PIN.", fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace) }, confirmButton = { TextButton({ addedKey = null }) { Text("I have written it down") } }) }
            var safety by remember { mutableStateOf(SafetyCopy.folder(ctx) != null) }
            ListItem({ Text("Safety copy (survives uninstall)") }, supportingContent = { Text(if (safety) "On: " + SafetyCopy.folder(ctx) + " (uses " + Fmt.size(SafetyCopy.sizeOnDisk(ctx)) + " extra). Opens only with the recovery key." else "Encrypted copy in Documents, opens only with the recovery key") },
                trailingContent = { Switch(safety, { on -> safety = on; scope.launch { val ok = withContext(Dispatchers.IO) { if (on) { SafetyCopy.enable(ctx); SafetyCopy.sync(ctx) } else { SafetyCopy.disable(ctx); true } }; if (!ok) Host.toast("Safety copy failed") } }) })
            if (safety) {
                var small by remember { mutableStateOf(SafetyCopy.compress) }
                ListItem({ Text("Smaller safety copy") }, supportingContent = { Text("Photos up to 3072 px, videos 720p, to save space. The vault itself keeps your full originals. Videos take time; keep the vault open.") },
                    trailingContent = { Switch(small, { small = it; SafetyCopy.compress = it; scope.launch(Dispatchers.IO) { SafetyCopy.sync(ctx) } }) })
                SafetyCopy.status?.let { Text(it, Modifier.padding(horizontal = 16.dp), fontSize = 12.sp, color = MaterialTheme.colorScheme.primary) }
            }
            RestoreSafetyItem { }
            var expAsk by remember { mutableStateOf(false) }
            ListItem({ Text("Export encrypted backup") }, Modifier.clickable { expAsk = true }, supportingContent = { Text("For emergencies: copy the still-encrypted vault to Downloads so a computer can open it with your recovery key") })
            if (expAsk) Pop({ expAsk = false }, title = { Text("Export encrypted backup?") }, text = { Text("The files stay encrypted. Only someone with BOTH this backup and your recovery key can open them. Keep the folder private and delete it when you are done. Use tools/vault-decrypt.js on your computer to open it.") },
                confirmButton = { TextButton({ expAsk = false; scope.launch { val n = withContext(Dispatchers.IO) { try { VaultStore.exportBackup(ctx) } catch (_: Throwable) { -1 } }; Host.toast(if (n > 0) "Exported $n files to Downloads/SambhavVaultBackup" else "Export failed") } }) { Text("Export") } }, dismissButton = { TextButton({ expAsk = false }) { Text("Cancel") } })
            ListItem({ Text("New recovery key") }, Modifier.clickable { scope.launch { newRec = withContext(Dispatchers.Default) { VaultCrypto.newRecovery(ctx, VaultSession.key()!!).also { SafetyCopy.sync(ctx) } } } }, supportingContent = { Text("The old key stops working") })
            ListItem({ Text("Erase whole vault", color = MaterialTheme.colorScheme.error) }, Modifier.clickable { eraseAsk = true })
            Text("Key storage: ${VaultCrypto.hardwareLevel()}", Modifier.padding(16.dp), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (pin) ChangePinDialog(ctx, true) { pin = false }
        newRec?.let { rk -> Pop({ newRec = null }, title = { Text("New recovery key") }, text = { Text("Shown only once. Write it on paper:\n\n" + rk.chunked(10).joinToString("\n"), fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace) }, confirmButton = { TextButton({ newRec = null }) { Text("I have written it down") } }) }
        if (eraseAsk) Pop({ eraseAsk = false }, title = { Text("Erase the whole vault?") }, text = { Text("All encrypted files will be deleted forever. They cannot be brought back.") },
            confirmButton = { TextButton({ eraseAsk = false; SafetyCopy.disable(ctx); VaultStore.wipeCurrent(ctx); nav.pop(); nav.pop() }) { Text("Erase") } }, dismissButton = { TextButton({ eraseAsk = false }) { Text("Cancel") } })
    }
}

@Composable
fun RestoreSafetyItem(onDone: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val pick = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.OpenDocumentTree()) { tree ->
        if (tree != null) scope.launch {
            val ok = withContext(Dispatchers.IO) { SafetyCopy.importFrom(ctx, tree) }
            Host.toast(if (ok) "Restored. Open it with its recovery key." else "That folder is not a safety copy")
            if (ok) onDone()
        }
    }
    TextButton({ pick.launch(null) }) { Text("Restore from a safety copy") }
}
