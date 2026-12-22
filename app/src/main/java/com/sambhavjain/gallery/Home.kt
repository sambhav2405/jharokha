package com.sambhavjain.gallery

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch

sealed interface Route {
    data class Viewer(val list: List<Media>, val start: Int) : Route
    data class Player(val m: Media) : Route
    data class Album(val name: String) : Route
    data class Picker(val title: String, val action: String, val onDone: (List<Media>) -> Unit, val source: List<Media>? = null) : Route
    data object Search : Route
    data object Trash : Route
    data object Organise : Route
    data object Junk : Route
    data object Similar : Route
    data object LargeVideos : Route
    data object Screenshots : Route
    data object Vault : Route
    data object VaultSettings : Route
    data object Look : Route
    data object Developer : Route
    data object Duplicates : Route
    data object About : Route
    data object Collage : Route
    data class Editor(val m: Media) : Route
    data class VideoEditor(val m: Media) : Route
    data class Person(val id: String) : Route
}

class Nav {
    val stack = mutableStateListOf<Route>()
    fun push(r: Route) { stack.add(r) }
    fun pop(): Boolean = if (stack.isNotEmpty()) { stack.removeAt(stack.lastIndex); true } else false
    fun replaceTop(r: Route) { if (stack.isNotEmpty()) stack[stack.lastIndex] = r else stack.add(r) }
}

// ------------------------------------------------------------------ a grid with selection, delete, album and vault actions
@Composable
fun MediaListScreen(items: List<Media>, nav: Nav, modifier: Modifier = Modifier, grouped: Boolean = true, empty: String = "Nothing here yet", header: (@Composable () -> Unit)? = null, contentPadding: PaddingValues = PaddingValues(0.dp)) {
    val ctx = LocalContext.current
    var sel by remember { mutableStateOf(emptySet<Long>()) }
    var del by remember { mutableStateOf(false) }
    var albumDlg by remember { mutableStateOf(false) }
    val selected = remember(sel, items) { items.filter { it.id in sel } }
    LaunchedEffect(items) { sel = sel.intersect(items.map { it.id }.toSet()) }
    BackHandlerCompat(sel.isNotEmpty()) { sel = emptySet() }
    Box(modifier.fillMaxSize()) {
        if (items.isEmpty()) EmptyState(Icons.Outlined.PhotoLibrary, empty) else
            MediaGrid(items, sel, { i, m -> if (sel.isNotEmpty()) sel = if (m.id in sel) sel - m.id else sel + m.id else nav.push(Route.Viewer(items, i)) },
                { m -> sel = sel + m.id }, grouped = grouped, header = header, contentPadding = contentPadding)
        if (sel.isNotEmpty()) Surface(Modifier.align(Alignment.TopCenter), shadowElevation = 4.dp) {
            Box(Modifier.statusBarsPadding()) {
                SelectionBar(selected, { sel = emptySet() }, { sel = items.map { it.id }.toSet() }, { del = true },
                    { VaultSession.pendingImport = selected; sel = emptySet(); nav.push(Route.Vault) }, { albumDlg = true })
            }
        }
    }
    if (del) DeleteDialog(selected, { del = false }) { if (it) sel = emptySet() }
    if (albumDlg) AlbumChooser(selected, { albumDlg = false }) { sel = emptySet() }
}

@Composable
fun BackHandlerCompat(enabled: Boolean, onBack: () -> Unit) = androidx.activity.compose.BackHandler(enabled, onBack)

@Composable
fun EmptyState(icon: ImageVector, text: String, sub: String? = null) {
    Column(Modifier.fillMaxSize().padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
        Box(Modifier.size(104.dp).clay(RoundedCornerShape(36.dp), Clay.card, 14.dp), contentAlignment = Alignment.Center) {
            Icon(icon, null, Modifier.size(44.dp), tint = MaterialTheme.colorScheme.primary)
        }
        Spacer(Modifier.height(18.dp))
        Text(text, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
        if (sub != null) { Spacer(Modifier.height(6.dp)); Text(sub, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center) }
    }
}

@Composable
fun AlbumChooser(items: List<Media>, onDismiss: () -> Unit, onDone: () -> Unit) {
    val ctx = LocalContext.current
    val all by MediaRepo.items.collectAsState()
    val albums = remember(all) { all.groupBy { it.bucket }.keys.sorted() }
    var chosen by remember { mutableStateOf<String?>(null) }
    var newName by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    val target = newName.trim().ifEmpty { chosen }
    Pop(onDismissRequest = onDismiss, title = { Text("Add to album") },
        text = {
            Column {
                OutlinedTextField(newName, { newName = it; chosen = null }, label = { Text("New album name") }, singleLine = true)
                Spacer(Modifier.height(8.dp))
                LazyColumn(Modifier.heightIn(max = 260.dp)) {
                    items(albums) { a -> Row(Modifier.fillMaxWidth().clickable { chosen = a; newName = "" }.padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(chosen == a && newName.isBlank(), { chosen = a; newName = "" }); Text(a) } }
                }
            }
        },
        confirmButton = {
            Row {
                TextButton({ val t = target ?: return@TextButton; scope.launch { val n = Ops.copyTo(ctx, items, t); Host.toast("$n copied to $t"); onDismiss(); onDone() } }, enabled = target != null) { Text("Copy") }
                TextButton({ val t = target ?: return@TextButton; Ops.moveTo(ctx, items, t) { ok -> if (ok) { Host.toast("Moved to $t"); onDone() } }; onDismiss() }, enabled = target != null) { Text("Move") }
            }
        }, dismissButton = { TextButton(onDismiss) { Text("Cancel") } })
}

// ------------------------------------------------------------------ tabs
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PhotosTab(nav: Nav, onCamera: () -> Unit) {
    val all by MediaRepo.items.collectAsState()
    var filter by remember { mutableIntStateOf(0) }
    val favs = Favs.ids
    val shown = remember(all, filter, favs) {
        when (filter) {
            1 -> { val t = System.currentTimeMillis() - 14L * 86_400_000; all.filter { it.taken >= t } }
            2 -> all.filter { it.id in favs }
            else -> all
        }
    }
    Column(Modifier.fillMaxSize()) {
        TopAppBar(title = { Text("Jharokha", fontWeight = FontWeight.ExtraBold, color = Clay.ink) }, actions = {
            IconButton({ nav.push(Route.Search) }) { Icon(Icons.Default.Search, "Search") }
            IconButton(onCamera) { Icon(Icons.Outlined.PhotoCamera, "Open camera") }
        }, colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent))
        Row(Modifier.padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("All", "Recent", "Favourites").forEachIndexed { i, en ->
                ClayChip(filter == i, { filter = i }, { Text(en) })
            }
        }
        Spacer(Modifier.height(6.dp))
        val loaded by MediaRepo.loaded.collectAsState()
        if (!loaded) Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
        else MediaListScreen(shown, nav, empty = if (filter == 2) "No favourites yet" else "No photos yet", modifier = Modifier.weight(1f))
    }
}

@Composable
fun VideosTab(nav: Nav) {
    val all by MediaRepo.items.collectAsState()
    val vids = remember(all) { all.filter { it.isVideo } }
    var sortBySize by remember { mutableStateOf(false) }
    val shown = remember(vids, sortBySize) { if (sortBySize) vids.sortedByDescending { it.size } else vids }
    Column(Modifier.fillMaxSize()) {
        @OptIn(ExperimentalMaterial3Api::class)
        TopAppBar(title = { Text("Videos", fontWeight = FontWeight.Bold) }, actions = {
            ClayChip(sortBySize, { sortBySize = !sortBySize }, { Text("Largest first") }, Modifier.padding(end = 8.dp))
        }, colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent))
        MediaListScreen(shown, nav, grouped = !sortBySize, empty = "No videos", modifier = Modifier.weight(1f))
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AlbumsTab(nav: Nav) {
    val all by MediaRepo.items.collectAsState()
    val favs = Favs.ids
    val groups = remember(all) { all.groupBy { it.bucket }.entries.sortedByDescending { it.value.size } }
    var create by remember { mutableStateOf(false) }
    var name by remember { mutableStateOf("") }
    Scaffold(containerColor = Color.Transparent, topBar = { TopAppBar(title = { Text("Albums", fontWeight = FontWeight.Bold) }, colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent)) },
        floatingActionButton = { ExtendedFloatingActionButton(onClick = { create = true }, icon = { Icon(Icons.Default.Add, null) }, text = { Text("New album") }) }) { pad ->
        LazyVerticalGrid(GridCells.Fixed(2), Modifier.padding(pad), contentPadding = PaddingValues(12.dp, 4.dp, 12.dp, 90.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            val fav = all.filter { it.id in favs }
            if (fav.isNotEmpty()) item { AlbumCard("Favourites", fav.size, fav.first()) { nav.push(Route.Album("★ Favourites")) } }
            items(groups, key = { it.key }) { (n, list) -> AlbumCard(n, list.size, list.first()) { nav.push(Route.Album(n)) } }
        }
    }
    if (create) Pop({ create = false }, title = { Text("Create album") }, text = { OutlinedTextField(name, { name = it }, label = { Text("Album name") }, singleLine = true) },
        confirmButton = { TextButton({
            val n = name.trim(); create = false; name = ""
            if (n.isNotEmpty()) nav.push(Route.Picker("Add photos to \"$n\"", "Next", { picked -> nav.pop(); nav.push(Route.Album("\u0000new:$n")); NewAlbum.pending = picked }))
        }, enabled = name.isNotBlank()) { Text("Choose photos") } },
        dismissButton = { TextButton({ create = false }) { Text("Cancel") } })
}
object NewAlbum { var pending: List<Media> = emptyList() }

@Composable
private fun AlbumCard(name: String, count: Int, cover: Media, onClick: () -> Unit) {
    Column(Modifier.clickable(onClick = onClick)) {
        Box(Modifier.fillMaxWidth().clay(RoundedCornerShape(26.dp), Clay.card, 10.dp).padding(5.dp)) { Thumbnail(cover, 480, Modifier.fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(21.dp))) }
        Text(name, Modifier.padding(top = 6.dp, start = 4.dp), maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.Medium)
        Text("$count", Modifier.padding(start = 4.dp), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AlbumScreen(name: String, nav: Nav) {
    val all by MediaRepo.items.collectAsState()
    val ctx = LocalContext.current
    val isNew = name.startsWith("\u0000new:")
    val title = if (isNew) name.removePrefix("\u0000new:") else name
    LaunchedEffect(Unit) {
        if (isNew) {
            val pend = NewAlbum.pending; NewAlbum.pending = emptyList()
            Ops.moveTo(ctx, pend, title) { }
            nav.replaceTop(Route.Album(title))
        }
    }
    val items = remember(all, title) { if (title == "★ Favourites") all.filter { it.id in Favs.ids } else all.filter { it.bucket == title } }
    Column(Modifier.fillMaxSize()) {
        TopAppBar(title = { Text(title) }, navigationIcon = { IconButton({ nav.pop() }) { Icon(Icons.Default.ArrowBack, "Back") } }, colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent))
        MediaListScreen(items, nav, modifier = Modifier.weight(1f))
    }
}

// ------------------------------------------------------------------ choose photos (used by "create album", collage, cleaning, vault import)
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PickerScreen(r: Route.Picker, nav: Nav) {
    val all by MediaRepo.items.collectAsState()
    val src = r.source ?: all
    var sel by remember { mutableStateOf(emptySet<Long>()) }
    Scaffold(topBar = { TopAppBar(title = { Text("${r.title} (${sel.size})", maxLines = 1, overflow = TextOverflow.Ellipsis) }, navigationIcon = { IconButton({ nav.pop() }) { Icon(Icons.Default.ArrowBack, "Back") } },
        actions = { TextButton({ r.onDone(src.filter { it.id in sel }) }, enabled = sel.isNotEmpty()) { Text(r.action) } }) }) { pad ->
        MediaGrid(src, sel, { _, m -> sel = if (m.id in sel) sel - m.id else sel + m.id }, { m -> sel = sel + m.id }, Modifier.padding(pad))
    }
}

// ------------------------------------------------------------------ search
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SearchScreen(nav: Nav) {
    val all by MediaRepo.items.collectAsState()
    var q by remember { mutableStateOf("") }
    val fmtDay = remember { java.text.SimpleDateFormat("yyyy MMMM MMM d EEEE EEE", java.util.Locale.ENGLISH) }
    val index = remember(all) { all.map { m -> (m.name + " " + m.bucket + " " + fmtDay.format(java.util.Date(m.taken)) + (if (m.isVideo) " video" else " photo") + (if (m.isScreenshot) " screenshot" else "")).lowercase() } }
    val people = remember { FaceLink.people() }
    val tokens = q.trim().lowercase().split(' ').filter { it.isNotEmpty() }
    val peopleHits = if (tokens.isEmpty()) emptyList() else people.filter { p -> tokens.all { p.name.lowercase().contains(it) } }
    val albumHits = if (tokens.isEmpty()) emptyList() else all.map { it.bucket }.distinct().filter { b -> tokens.all { b.lowercase().contains(it) } }
    val shown = remember(q, all) {
        if (tokens.isEmpty()) emptyList() else {
            val faceIds = people.filter { p -> tokens.all { p.name.lowercase().contains(it) } }.flatMap { it.mediaIds }.toSet()
            all.filterIndexed { i, m -> m.id in faceIds || tokens.all { index[i].contains(it) } }
        }
    }
    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        Row(Modifier.padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton({ nav.pop() }) { Icon(Icons.Default.ArrowBack, "Back") }
            OutlinedTextField(q, { q = it }, Modifier.weight(1f), placeholder = { Text("Name, album, date (e.g. 2024 march), person") }, singleLine = true, shape = RoundedCornerShape(28.dp),
                trailingIcon = { if (q.isNotEmpty()) IconButton({ q = "" }) { Icon(Icons.Default.Close, "Clear") } })
        }
        if (peopleHits.isNotEmpty() || albumHits.isNotEmpty()) LazyRow(Modifier.padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(peopleHits) { p -> AssistChip({ nav.push(Route.Person(p.id)) }, { Text(p.name) }, leadingIcon = { Icon(Icons.Default.Face, null) }) }
            items(albumHits) { a -> AssistChip({ nav.push(Route.Album(a)) }, { Text(a) }, leadingIcon = { Icon(Icons.Default.Folder, null) }) }
        }
        if (tokens.isEmpty()) EmptyState(Icons.Default.Search, "Search", "File name, album, date or a person's name (from Face Orbit)")
        else MediaListScreen(shown, nav, grouped = false, empty = "No results")
    }
}

// ------------------------------------------------------------------ recycle bin
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TrashScreen(nav: Nav) {
    val ctx = LocalContext.current
    var items by remember { mutableStateOf<List<Media>?>(null) }
    var sel by remember { mutableStateOf(emptySet<Long>()) }
    var confirmAll by remember { mutableStateOf(false) }
    var confirmSel by remember { mutableStateOf(false) }
    suspend fun load() { items = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { MediaRepo.query(ctx, true) } }
    LaunchedEffect(Unit) { load() }
    val scope = rememberCoroutineScope()
    val list = items.orEmpty()
    val chosen = list.filter { it.id in sel }
    Scaffold(topBar = { TopAppBar(title = { Text(if (sel.isEmpty()) "Recycle bin" else "${sel.size} selected") }, navigationIcon = { IconButton({ nav.pop() }) { Icon(Icons.Default.ArrowBack, "Back") } },
        actions = {
            if (sel.isNotEmpty()) {
                IconButton({ Ops.trash(ctx, chosen, false) { ok -> if (ok) { sel = emptySet(); scope.launch { load() } } } }) { Icon(Icons.Default.RestoreFromTrash, "Restore") }
                IconButton({ confirmSel = true }) { Icon(Icons.Default.DeleteForever, "Delete permanently") }
            } else if (list.isNotEmpty()) TextButton({ confirmAll = true }) { Text("Empty") }
        }) }) { pad ->
        Column(Modifier.padding(pad)) {
            Text("Deleted items stay here for 30 days, then Android removes them automatically.", Modifier.padding(16.dp, 4.dp), fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (!Ops.hasBin) EmptyState(Icons.Outlined.Delete, "Recycle bin needs Android 11 or newer")
            else if (items == null) Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            else if (list.isEmpty()) EmptyState(Icons.Outlined.Delete, "Recycle bin is empty", "Nothing deleted recently")
            else MediaGrid(list, sel, { _, m -> sel = if (m.id in sel) sel - m.id else sel + m.id }, { m -> sel = sel + m.id }, grouped = false)
        }
    }
    if (confirmAll) Pop({ confirmAll = false }, title = { Text("Empty Recycle bin?") }, text = { Text("${list.size} items (${Fmt.size(list.sumOf { it.size })}) will be deleted permanently. This cannot be undone.") },
        confirmButton = { TextButton({ confirmAll = false; Ops.deleteForever(ctx, list) { ok -> if (ok) scope.launch { load() } } }) { Text("Delete all") } }, dismissButton = { TextButton({ confirmAll = false }) { Text("Cancel") } })
    if (confirmSel) Pop({ confirmSel = false }, title = { Text("Delete permanently?") }, text = { Text("${chosen.size} items will be deleted forever.") },
        confirmButton = { TextButton({ confirmSel = false; Ops.deleteForever(ctx, chosen) { ok -> if (ok) { sel = emptySet(); scope.launch { load() } } } }) { Text("Delete") } }, dismissButton = { TextButton({ confirmSel = false }) { Text("Cancel") } })
}

// ------------------------------------------------------------------ "More": tools
@Composable
fun MoreTab(nav: Nav) {
    @Composable fun Tile(icon: ImageVector, title: String, sub: String, onClick: () -> Unit) {
        Box(Modifier.fillMaxWidth().clay(RoundedCornerShape(28.dp), Clay.card, 10.dp).clickable(onClick = onClick)) {
            Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(46.dp).clay(RoundedCornerShape(16.dp), Clay.coralLight, 6.dp), contentAlignment = Alignment.Center) { Icon(icon, null, tint = Color.White) }
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) { Text(title, fontWeight = FontWeight.SemiBold); Text(sub, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                Icon(Icons.Default.ChevronRight, null)
            }
        }
    }
    LazyColumn(Modifier.fillMaxSize().statusBarsPadding(), contentPadding = PaddingValues(16.dp, 12.dp, 16.dp, 24.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item { Text("Tools", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold) }
        item { Tile(Icons.Default.CleaningServices, "Quick organise", "All clean-up suggestions in one place") { nav.push(Route.Organise) } }
        item { Tile(Icons.Default.DeleteSweep, "Remove junk", "Screenshots, blurry, dark, forwards, duplicates") { nav.push(Route.Junk) } }
        item { Tile(Icons.Default.ContentCopy, "Same copies", "Identical photos and videos, keep one") { nav.push(Route.Duplicates) } }
        item { Tile(Icons.Default.Compare, "Similar photos", "Near-identical photos, keep the best") { nav.push(Route.Similar) } }
        item { Tile(Icons.Default.VideoLibrary, "Large videos", "Biggest videos, free up space") { nav.push(Route.LargeVideos) } }
        item { Tile(Icons.Default.Screenshot, "Screenshots", "All screenshots in one place") { nav.push(Route.Screenshots) } }
        item { Tile(Icons.Outlined.Delete, "Recycle bin", "Restore or delete for good") { nav.push(Route.Trash) } }
        item { Tile(Icons.Default.GridView, "Collage", "Combine several photos into one") { nav.push(Route.Collage) } }
        item { Tile(Icons.Default.Palette, "Look", "Bottom bar, colour, grid") { nav.push(Route.Look) } }
        item { Tile(Icons.Default.Security, "Settings & security", "About, privacy, what is protected") { nav.push(Route.About) } }
        item { Tile(Icons.Default.Lock, "Private folder", "Locked and encrypted") { nav.push(Route.Vault) } }
    }
}
