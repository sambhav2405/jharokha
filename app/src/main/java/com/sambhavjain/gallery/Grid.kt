package com.sambhavjain.gallery

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import coil.size.Size
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

sealed class Entry {
    class Header(val day: Long, val label: String) : Entry()
    class Cell(val m: Media, val index: Int) : Entry()
}

fun buildEntries(items: List<Media>, grouped: Boolean): List<Entry> {
    if (!grouped) return items.mapIndexed { i, m -> Entry.Cell(m, i) }
    val out = ArrayList<Entry>(items.size + 64)
    var last = Long.MIN_VALUE
    items.forEachIndexed { i, m ->
        val d = Fmt.dayKey(m.taken)
        if (d != last) { out.add(Entry.Header(d, Fmt.dayLabel(d))); last = d }
        out.add(Entry.Cell(m, i))
    }
    return out
}

@Composable
fun Thumbnail(m: Media, px: Int, modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    val req = remember(m.uri, px) { ImageRequest.Builder(ctx).data(Thumb(m.uri)).size(Size(px, px)).build() }
    AsyncImage(req, m.name, modifier, contentScale = ContentScale.Crop)
}

/**
 * The main grid: date headers, pinch to change column count, long-press selection, fast scroller with date bubble.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun MediaGrid(
    items: List<Media>,
    selected: Set<Long>,
    onClick: (Int, Media) -> Unit,
    onLongClick: (Media) -> Unit,
    modifier: Modifier = Modifier,
    grouped: Boolean = true,
    cols: Int = Prefs.gridCols,
    contentPadding: PaddingValues = PaddingValues(0.dp),
    header: (@Composable () -> Unit)? = null,
) {
    val entries = remember(items, grouped) { buildEntries(items, grouped) }
    val state = rememberLazyGridState()
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    var widthPx by remember { mutableIntStateOf(0) }
    val cellPx = if (widthPx > 0) (widthPx / cols) else 360
    val favs = Favs.ids
    var zoomAcc by remember { mutableFloatStateOf(1f) }

    Box(modifier.onSizeChanged { widthPx = it.width }
        .pointerInput(Unit) {
            // watches for a two-finger pinch without blocking one-finger scrolling
            awaitPointerEventScope {
                while (true) {
                    val ev = awaitPointerEvent(PointerEventPass.Initial)
                    val pressed = ev.changes.filter { it.pressed }
                    if (pressed.size >= 2) {
                        val a = pressed[0]; val b = pressed[1]
                        val prev = (a.previousPosition - b.previousPosition).getDistance()
                        val now = (a.position - b.position).getDistance()
                        if (prev > 0f) zoomAcc *= now / prev
                        if (zoomAcc > 1.35f) { Prefs.gridCols = Prefs.gridCols - 1; zoomAcc = 1f }
                        else if (zoomAcc < 0.72f) { Prefs.gridCols = Prefs.gridCols + 1; zoomAcc = 1f }
                        ev.changes.forEach { it.consume() }
                    } else zoomAcc = 1f
                }
            }
        }
    ) {
        val hdrOff = if (header != null) 1 else 0
        fun hitIdx(p: Offset): Int? { for (i in state.layoutInfo.visibleItemsInfo) { if (p.x >= i.offset.x && p.x < i.offset.x + i.size.width && p.y >= i.offset.y && p.y < i.offset.y + i.size.height) { val k = i.index - hdrOff; return if (entries.getOrNull(k) is Entry.Cell) k else null } }; return null }
        val selecting = selected.isNotEmpty()
        val selectingState = rememberUpdatedState(selecting)
        val selectedState = rememberUpdatedState(selected)
        val haptic = androidx.compose.ui.platform.LocalHapticFeedback.current
        LazyVerticalGrid(
            columns = GridCells.Fixed(cols), state = state, contentPadding = contentPadding,
            horizontalArrangement = Arrangement.spacedBy(0.dp), verticalArrangement = Arrangement.spacedBy(0.dp),
            modifier = Modifier.fillMaxSize().selectGestures(entries, state, scope, { selectingState.value }, ::hitIdx, { k -> (entries[k] as Entry.Cell).let { onClick(it.index, it.m) } }, { k -> (entries.getOrNull(k) as? Entry.Cell)?.m?.let { m -> if (m.id !in selectedState.value) haptic.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress); onLongClick(m) } }),
        ) {
            if (header != null) item(span = { GridItemSpan(maxLineSpan) }, key = "hdr") { header() }
            items(entries.size, key = { i -> when (val e = entries[i]) { is Entry.Header -> "h${e.day}"; is Entry.Cell -> e.m.id } },
                span = { i -> if (entries[i] is Entry.Header) GridItemSpan(maxLineSpan) else GridItemSpan(1) },
                contentType = { i -> if (entries[i] is Entry.Header) 0 else 1 }) { i ->
                when (val e = entries[i]) {
                    is Entry.Header -> Text(e.label, Modifier.padding(start = 14.dp, top = 14.dp, bottom = 6.dp), fontWeight = FontWeight.SemiBold, fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurface)
                    is Entry.Cell -> Box(Modifier.animateItem()) { Cell(e.m, cellPx, e.m.id in selected, selected.isNotEmpty(), e.m.id in favs,
                        { onClick(e.index, e.m) }, { }) }
                }
            }
        }
        if (entries.size > 40) FastScroller(state, entries, Modifier.align(Alignment.CenterEnd))
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Cell(m: Media, px: Int, selected: Boolean, selecting: Boolean, fav: Boolean, onClick: () -> Unit, onLong: () -> Unit) {
    val desc = (if (m.isVideo) "Video " else "Photo ") + m.name + (if (selected) ", selected" else "")
    Box(Modifier.aspectRatio(1f).padding(Look.cellPad).clay(RoundedCornerShape(16.dp), Clay.card, 3.dp).clip(RoundedCornerShape(16.dp)).semantics { contentDescription = desc }) {
        val inset by androidx.compose.animation.core.animateDpAsState(if (selected) 9.dp else 0.dp, label = "sel")
        if (selected) Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.primaryContainer))
        Thumbnail(m, px, Modifier.fillMaxSize().padding(inset).clip(RoundedCornerShape(inset)))
        if (m.isVideo) Row(Modifier.align(Alignment.BottomEnd).padding(4.dp).background(Color(0x99000000), RoundedCornerShape(10.dp)).padding(horizontal = 6.dp, vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Default.PlayArrow, null, Modifier.size(12.dp), tint = Color.White)
            Text(Fmt.duration(m.duration), color = Color.White, fontSize = 11.sp)
        }
        if (fav) Icon(Icons.Default.Favorite, null, Modifier.align(Alignment.BottomStart).padding(5.dp).size(14.dp), tint = Color.White)
        if (selecting) Box(Modifier.align(Alignment.TopStart).padding(6.dp).size(22.dp).background(if (selected) MaterialTheme.colorScheme.primary else Color(0x66000000), CircleShape), contentAlignment = Alignment.Center) {
            if (selected) Icon(Icons.Default.Check, null, Modifier.size(16.dp), tint = Color.White)
        }
    }
}

@Composable
private fun FastScroller(state: LazyGridState, entries: List<Entry>, modifier: Modifier) {
    val scope = rememberCoroutineScope()
    var dragging by remember { mutableStateOf(false) }
    var trackH by remember { mutableIntStateOf(1) }
    val total = entries.size
    val first by remember { derivedStateOf { state.firstVisibleItemIndex } }
    val frac = (first.toFloat() / total.coerceAtLeast(1)).coerceIn(0f, 1f)
    val scrolling = state.isScrollInProgress
    var dragFrac by remember { mutableFloatStateOf(0f) }
    val shown = if (dragging) dragFrac else frac
    val idx = (shown * (total - 1)).toInt().coerceIn(0, total - 1)
    val label = remember(idx, entries) {
        var i = idx; var l = ""
        while (i >= 0) { val e = entries[i]; val m = (e as? Entry.Cell)?.m; if (m != null) { l = Fmt.month(m.taken); break }; if (e is Entry.Header) { l = Fmt.month(e.day); break }; i-- }
        l
    }
    if (!scrolling && !dragging) return
    Box(modifier.fillMaxHeight().width(36.dp).padding(vertical = 8.dp).onSizeChanged { trackH = it.height }
        .pointerInput(total) {
            detectVerticalDragGestures(
                onDragStart = { dragging = true; dragFrac = frac },
                onDragEnd = { dragging = false }, onDragCancel = { dragging = false },
            ) { change, _ ->
                dragFrac = (change.position.y / trackH).coerceIn(0f, 1f)
                scope.launch { state.scrollToItem((dragFrac * (total - 1)).toInt()) }
            }
        }) {
        val y = (shown * (trackH - 56)).roundToInt()
        Box(Modifier.offset { IntOffset(0, y) }.align(Alignment.TopEnd).padding(end = 4.dp).size(width = 8.dp, height = 56.dp).background(MaterialTheme.colorScheme.primary.copy(alpha = 0.8f), RoundedCornerShape(4.dp)))
        if (dragging) Surface(Modifier.offset { IntOffset(-200, y + 8) }.align(Alignment.TopEnd), shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.primaryContainer, shadowElevation = 4.dp) {
            Text(label, Modifier.padding(horizontal = 14.dp, vertical = 8.dp), color = MaterialTheme.colorScheme.onPrimaryContainer, fontWeight = FontWeight.SemiBold)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SelectionBar(
    selected: List<Media>, onClear: () -> Unit, onSelectAll: () -> Unit,
    onDelete: () -> Unit, onVault: () -> Unit, onAlbum: () -> Unit,
) {
    val ctx = LocalContext.current
    var menu by remember { mutableStateOf(false) }
    val allFav = selected.isNotEmpty() && selected.all { it.id in Favs.ids }
    TopAppBar(
        title = { Text("${selected.size} selected") },
        navigationIcon = { IconButton(onClear) { Icon(Icons.Default.Close, "Clear selection") } },
        actions = {
            IconButton({ Ops.share(ctx, selected) }) { Icon(Icons.Default.Share, "Share") }
            IconButton({ Favs.setAll(selected.map { it.id }, !allFav) }) { Icon(if (allFav) Icons.Default.FavoriteBorder else Icons.Default.Favorite, "Favourite") }
            IconButton(onDelete) { Icon(Icons.Default.Delete, "Delete") }
            Box {
                IconButton({ menu = true }) { Icon(Icons.Default.MoreVert, "More") }
                DropdownMenu(menu, { menu = false }) {
                    DropdownMenuItem({ Text("Select all") }, { menu = false; onSelectAll() })
                    DropdownMenuItem({ Text("Move to album / copy") }, { menu = false; onAlbum() })
                    DropdownMenuItem({ Text("Move to Private folder") }, { menu = false; onVault() }, leadingIcon = { Icon(Icons.Default.Lock, null) })
                }
            }
        },
    )
}

/**
 * One gesture handler for the grids: tap = open / toggle. Only press-and-hold selects; keep the finger down and slide to select many
 * (touching the top or bottom edge scrolls). A normal swipe always just scrolls.
 */
fun Modifier.selectGestures(key: Any?, state: LazyGridState, scope: kotlinx.coroutines.CoroutineScope, selecting: () -> Boolean, hit: (Offset) -> Int?, onTap: (Int) -> Unit, onSelect: (Int) -> Unit): Modifier = this.pointerInput(key) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        val start = hit(down.position)
        val flinging = state.isScrollInProgress
        val slop = viewConfiguration.touchSlop
        val res = withTimeoutOrNull(1000L) {   // hold for one full second
            var r = ""
            while (r.isEmpty()) {
                val ev = awaitPointerEvent(PointerEventPass.Initial)
                if (ev.changes.count { it.pressed } > 1) { r = "multi"; break }
                val c = ev.changes.firstOrNull { it.id == down.id }
                if (c == null) { r = "cancel"; break }
                if (c.changedToUp()) r = "up" else if ((c.position - down.position).getDistance() > slop) r = "move"
            }
            r
        }
        val drag = when {
            res == null && !flinging -> {
                // a slow frame can run the timer out although the finger already left: look at the next event before selecting
                val next = withTimeoutOrNull(40L) { awaitPointerEvent(PointerEventPass.Initial) }
                val c = next?.changes?.firstOrNull { it.id == down.id }
                when {
                    c != null && c.changedToUp() -> { if (start != null) onTap(start); false }
                    c != null && (c.position - down.position).getDistance() > slop -> false
                    else -> { if (start != null) onSelect(start); true }
                }
            }
            // once selecting, a slide over the photos selects them all
            res == "move" && selecting() && !flinging -> { if (start != null) onSelect(start); true }
            res == "up" -> { if (start != null && !flinging) onTap(start); false }
            else -> false
        }
        if (!drag) return@awaitEachGesture
        var last = start
        while (true) {
            val ev = awaitPointerEvent(PointerEventPass.Initial)
            val c = ev.changes.firstOrNull { it.id == down.id } ?: break
            if (!c.pressed) break
            c.consume()
            val now = hit(c.position)
            if (now != null && now != last) { val from = last ?: now; for (k in minOf(from, now)..maxOf(from, now)) onSelect(k); last = now }
            if (c.position.y < 150f) scope.launch { state.scrollBy(-45f) } else if (c.position.y > size.height - 150f) scope.launch { state.scrollBy(45f) }
        }
    }
}
