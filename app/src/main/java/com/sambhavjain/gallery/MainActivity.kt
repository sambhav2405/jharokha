package com.sambhavjain.gallery

import android.Manifest
import android.content.ContentValues
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.provider.Settings
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import kotlinx.coroutines.launch

class MainActivity : androidx.fragment.app.FragmentActivity() {
    private var pendingDone: ((Boolean) -> Unit)? = null
    private var cameraUri: Uri? = null
    private var cameraDone: (() -> Unit)? = null

    private val request = registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { r ->
        val cb = pendingDone; pendingDone = null; cb?.invoke(r.resultCode == RESULT_OK)
    }
    private val camera = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val u = cameraUri; cameraUri = null
        if (u != null) {
            if (r.resultCode == RESULT_OK) contentResolver.update(u, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
            else contentResolver.delete(u, null, null)
        }
        MediaRepo.refresh(this)
    }

    fun openCamera(video: Boolean) {
        val coll = if (video) MediaStore.Video.Media.EXTERNAL_CONTENT_URI else MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        val stamp = java.text.SimpleDateFormat("yyyyMMdd_HHmmss", java.util.Locale.US).format(java.util.Date())
        val cv = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, (if (video) "VID_" else "IMG_") + stamp + (if (video) ".mp4" else ".jpg"))
            put(MediaStore.MediaColumns.MIME_TYPE, if (video) "video/mp4" else "image/jpeg")
            put(MediaStore.MediaColumns.RELATIVE_PATH, (if (video) "Movies/" else "DCIM/") + "Camera")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val u = contentResolver.insert(coll, cv) ?: return
        cameraUri = u
        val i = Intent(if (video) MediaStore.ACTION_VIDEO_CAPTURE else MediaStore.ACTION_IMAGE_CAPTURE).putExtra(MediaStore.EXTRA_OUTPUT, u).addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_READ_URI_PERMISSION)
        try { camera.launch(i) } catch (_: Throwable) { contentResolver.delete(u, null, null); Toast.makeText(this, "No camera app found", Toast.LENGTH_SHORT).show() }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(statusBarStyle = android.app.Activity.RESULT_OK.let { androidx.activity.SystemBarStyle.light(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT) }, navigationBarStyle = androidx.activity.SystemBarStyle.light(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT))
        Host.launcher = { sender, done -> pendingDone = done; request.launch(IntentSenderRequest.Builder(sender).build()) }
        Host.toast = { t -> Toast.makeText(this, t, Toast.LENGTH_SHORT).show() }
        if (android.os.Build.VERSION.SDK_INT >= 33) setRecentsScreenshotEnabled(false)
        setContent { GalleryTheme { Root(this) } }
    }

    override fun onResume() { super.onResume(); if (hasAccess()) { MediaRepo.refresh(this); kotlinx.coroutines.MainScope().launch { FaceLink.refresh(this@MainActivity) } } }
    override fun onDestroy() { Host.launcher = null; super.onDestroy() }

    fun hasAccess(): Boolean = if (android.os.Build.VERSION.SDK_INT >= 33)
        ContextCompat.checkSelfPermission(this, Manifest.permission.READ_MEDIA_IMAGES) == PackageManager.PERMISSION_GRANTED
    else ContextCompat.checkSelfPermission(this, Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Root(act: MainActivity) {
    var granted by remember { mutableStateOf(act.hasAccess()) }
    val perms = remember {
        (if (android.os.Build.VERSION.SDK_INT >= 33) arrayOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO) else arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)) +
            (if (android.os.Build.VERSION.SDK_INT >= 29) arrayOf(Manifest.permission.ACCESS_MEDIA_LOCATION) else emptyArray())
    }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { granted = act.hasAccess(); if (granted) MediaRepo.refresh(act) }
    if (!granted) {
        Column(Modifier.fillMaxSize().systemBarsPadding().padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
            EmptyState(Icons.Outlined.PhotoLibrary, "Jharokha", "Access is needed to show your photos and videos. Everything stays on your phone; nothing goes online.")
            Button({ ask.launch(perms) }) { Text("Allow access") }
            TextButton({ act.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${act.packageName}"))) }) { Text("Open app settings") }
        }
        return
    }
    val nav = remember { Nav() }
    var tabSaved by rememberSaveable { mutableIntStateOf(0) }
    val tab = if (Look.visible.any { it.id == tabSaved }) tabSaved else Look.visible.first().id
    val top = nav.stack.lastOrNull()
    BackHandler(top != null) { nav.pop() }
    val homeTab = Look.visible.first().id
    BackHandler(top == null && tab != homeTab) { tabSaved = homeTab }
    // leaving the private folder locks it, so the PIN / fingerprint is asked every time
    val inVault = nav.stack.any { it == Route.Vault || it == Route.VaultSettings }
    LaunchedEffect(inVault) { if (!inVault) { VaultSession.pendingImport = null; VaultSession.lock() } }
    val ctx = LocalContext.current

    Box(Modifier.fillMaxSize()) {
        // home (stays composed under any screen, so scroll positions survive)
        Scaffold(containerColor = MaterialTheme.colorScheme.background, bottomBar = {
            ClayNavBar(tab) { tabSaved = it }
        }) { pad ->
            Box(Modifier.padding(bottom = pad.calculateBottomPadding())) {
                androidx.compose.animation.Crossfade(tab, animationSpec = androidx.compose.animation.core.tween(220), label = "tab") { t -> when (t) {
                    0 -> Box(Modifier.statusBarsPadding()) { PhotosTab(nav) { act.openCamera(false) } }
                    1 -> Box(Modifier.statusBarsPadding()) { AlbumsTab(nav) }
                    2 -> Box(Modifier.statusBarsPadding()) { VideosTab(nav) }
                    3 -> Box(Modifier.statusBarsPadding()) { PeopleTab(nav) }
                    else -> MoreTab(nav)
                } }
            }
        }
        var lastDepth by remember { mutableIntStateOf(0) }
        val depth = nav.stack.size
        val forward = depth >= lastDepth
        SideEffect { lastDepth = depth }
        AnimatedContent(top, transitionSpec = {
            val t = androidx.compose.animation.core.tween<Float>(220, easing = androidx.compose.animation.core.FastOutSlowInEasing)
            (if (forward) (fadeIn(t) + androidx.compose.animation.scaleIn(t, initialScale = 0.9f)) togetherWith fadeOut(androidx.compose.animation.core.tween(180, delayMillis = 60))
            else fadeIn(androidx.compose.animation.core.tween(140)) togetherWith (fadeOut(t) + androidx.compose.animation.scaleOut(t, targetScale = 0.9f)))
                .also { it.targetContentZIndex = if (forward) 1f else -1f }
        }, label = "route") { r ->
            if (r != null) Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) { Screen(r, nav, act) }
        }
    }
}

@Composable
fun Screen(r: Route, nav: Nav, act: MainActivity) {
    val ctx = LocalContext.current
    when (r) {
        is Route.Viewer -> ViewerScreen(r.list, r.start, { nav.pop() }, { nav.push(Route.Editor(it)) }, { nav.push(Route.Player(it)) }, { VaultSession.pendingImport = listOf(it); nav.push(Route.Vault) })
        is Route.Player -> VideoPlayerScreen(r.m) { nav.pop() }
        is Route.Album -> AlbumScreen(r.name, nav)
        is Route.Picker -> PickerScreen(r, nav)
        Route.Search -> SearchScreen(nav)
        Route.Trash -> TrashScreen(nav)
        Route.Organise -> OrganiseScreen(nav)
        Route.Junk -> JunkScreen(nav)
        Route.Duplicates -> JunkScreen(nav, 4)
        Route.Similar -> SimilarScreen(nav)
        Route.LargeVideos -> LargeVideosScreen(nav)
        Route.Screenshots -> ScreenshotsScreen(nav)
        Route.Vault -> VaultRoot(nav)
        Route.VaultSettings -> VaultSettingsScreen(nav)
        Route.About -> AboutScreen(nav)
        Route.Look -> LookScreen(nav)
        Route.Developer -> DeveloperScreen(nav)
        Route.Collage -> CollageScreen(nav)
        is Route.Editor -> if (r.m.isVideo) VideoEditorScreen(r.m, nav) else PhotoEditorScreen(r.m, nav)
        is Route.VideoEditor -> VideoEditorScreen(r.m, nav)
        is Route.Person -> PersonScreen(r.id, nav)
    }
}
