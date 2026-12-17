package com.sambhavjain.gallery

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** One bottom-bar page. `id` is stable (saved tab state uses it); "More" can never be hidden because Settings live there. */
class TabDef(val id: Int, val label: String, val off: ImageVector, val on: ImageVector)

/** The user's choices for how the app looks. Stored in the normal settings file under new keys; defaults equal the old look. */
object Look {
    val all = listOf(
        TabDef(0, "Photos", Icons.Outlined.PhotoLibrary, Icons.Filled.PhotoLibrary), TabDef(1, "Albums", Icons.Outlined.Folder, Icons.Filled.Folder),
        TabDef(2, "Videos", Icons.Outlined.VideoLibrary, Icons.Filled.VideoLibrary), TabDef(3, "People", Icons.Outlined.Face, Icons.Filled.Face),
        TabDef(4, "More", Icons.Outlined.GridView, Icons.Filled.GridView))
    val accents = listOf(Color(0xFFF2674A), Color(0xFF5B3FD9), Color(0xFF18A999), Color(0xFFE0457B), Color(0xFF2F7DE1), Color(0xFFE8A91F))
    var order by mutableStateOf(listOf(0, 1, 2, 3, 4)); private set      // all tabs in the chosen order
    var hidden by mutableStateOf(emptySet<Int>()); private set
    var style by mutableIntStateOf(0); private set                       // 0 floating, 1 classic
    var labels by mutableIntStateOf(0); private set                      // 0 always, 1 only the open tab, 2 icons only
    var accentIx by mutableIntStateOf(0); private set
    var compact by mutableStateOf(false); private set

    val accent: Color get() = accents[accentIx.coerceIn(0, accents.size - 1)]
    val cellPad get() = if (compact) 1.dp else 3.dp
    val visible: List<TabDef> get() = order.filter { it !in hidden || it == 4 }.mapNotNull { id -> all.firstOrNull { it.id == id } }

    fun init() {
        val saved = Prefs.str("look_order")?.split(",")?.mapNotNull { it.toIntOrNull() }?.filter { it in 0..4 }?.distinct() ?: emptyList()
        order = saved + (0..4).filter { it !in saved }
        hidden = (Prefs.str("look_hidden") ?: "").split(",").mapNotNull { it.toIntOrNull() }.filter { it in 0..3 }.toSet()
        style = Prefs.int("look_style", 0); labels = Prefs.int("look_labels", 0); accentIx = Prefs.int("look_accent", 0); compact = Prefs.bool("look_compact", false)
    }
    private fun saveTabs() { Prefs.put("look_order", order.joinToString(",")); Prefs.put("look_hidden", hidden.joinToString(",")) }
    fun toggle(id: Int) { if (id == 4) return; if (id in hidden) hidden = hidden - id else if (visible.size > 2) hidden = hidden + id; saveTabs() }
    fun move(id: Int, by: Int) {
        val l = order.toMutableList(); val i = l.indexOf(id); val j = i + by
        if (i < 0 || j !in l.indices) return
        l.removeAt(i); l.add(j, id); order = l; saveTabs()
    }
    fun chooseStyle(v: Int) { style = v; Prefs.put("look_style", v) }
    fun chooseLabels(v: Int) { labels = v; Prefs.put("look_labels", v) }
    fun setAccent(v: Int) { accentIx = v; Prefs.put("look_accent", v) }
    fun chooseCompact(v: Boolean) { compact = v; Prefs.put("look_compact", v) }
    fun reset() { hidden = emptySet(); order = listOf(0, 1, 2, 3, 4); style = 0; labels = 0; accentIx = 0; compact = false; saveTabs()
        Prefs.put("look_style", 0); Prefs.put("look_labels", 0); Prefs.put("look_accent", 0); Prefs.put("look_compact", false) }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LookScreen(nav: Nav) {
    @Composable fun H(t: String) = Text(t, Modifier.padding(top = 18.dp, bottom = 6.dp), fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
    @Composable fun Pick(options: List<String>, sel: Int, set: (Int) -> Unit) =
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { options.forEachIndexed { i, o -> ClayChip(sel == i, { set(i) }, { Text(o) }) } }
    Scaffold(topBar = { TopAppBar(title = { Text("Look") }, navigationIcon = { IconButton({ nav.pop() }) { Icon(Icons.Default.ArrowBack, "Back") } },
        actions = { TextButton({ Look.reset() }) { Text("Reset") } }) }) { pad ->
        Column(Modifier.padding(pad).padding(horizontal = 16.dp).verticalScroll(rememberScrollState())) {
            H("Bottom bar")
            Look.order.forEachIndexed { i, id ->
                val t = Look.all.first { it.id == id }
                val shown = id == 4 || id !in Look.hidden
                Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(t.on, null, tint = if (shown) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline)
                    Text(t.label, Modifier.padding(start = 12.dp).weight(1f), color = if (shown) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.outline)
                    IconButton({ Look.move(id, -1) }, enabled = i > 0) { Icon(Icons.Default.KeyboardArrowUp, "Move ${t.label} up") }
                    IconButton({ Look.move(id, 1) }, enabled = i < Look.order.size - 1) { Icon(Icons.Default.KeyboardArrowDown, "Move ${t.label} down") }
                    Switch(shown, { Look.toggle(id) }, enabled = id != 4)
                }
            }
            H("Style"); Pick(listOf("Floating", "Classic"), Look.style) { Look.chooseStyle(it) }
            H("Labels"); Pick(listOf("Always", "Open tab", "Icons only"), Look.labels) { Look.chooseLabels(it) }
            H("Colour")
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Look.accents.forEachIndexed { i, c ->
                    Box(Modifier.size(38.dp).clip(CircleShape).background(c).clickable { Look.setAccent(i) }, contentAlignment = Alignment.Center) { if (i == Look.accentIx) Icon(Icons.Default.Check, "Selected", tint = Color.White) }
                }
            }
            H("Photo grid"); Pick(listOf("Comfortable", "Compact"), if (Look.compact) 1 else 0) { Look.chooseCompact(it == 1) }
            Spacer(Modifier.height(24.dp))
        }
    }
}
