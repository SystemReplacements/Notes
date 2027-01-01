package org.sysreplace.notes

import android.os.Bundle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.material.icons.outlined.Settings
import org.sysreplace.common.PrefChoice
import org.sysreplace.common.PrefSwitch
import org.sysreplace.common.Release
import org.sysreplace.common.SRActivity
import org.sysreplace.common.SRSettings
import org.sysreplace.common.SettingsScreen
import org.sysreplace.common.SettingsSection
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DoneAll
import androidx.compose.material.icons.filled.DragHandle
import androidx.compose.material3.BottomAppBar
import androidx.compose.material3.Checkbox
import androidx.compose.ui.Alignment
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.zIndex
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.sysreplace.common.SRAppTheme
import java.text.DateFormat
import java.util.Date

class MainActivity : SRActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val store = NoteStore.get(this)
        setContent { SRAppTheme { Root(store) } }
    }
}

/** Organized (notebooks, tags, formatting, files) or simple (the original one list); both use the same notes. */
@Composable
private fun Root(store: NoteStore) {
    var settings by rememberSaveable { mutableStateOf(false) }
    if (settings) {
        BackHandler { settings = false }
        SettingsScreen("Notes", CHANGELOG, onBack = { settings = false }, dataSummary = "Deletes all your notes, notebooks, files and settings") {
            SettingsSection("Notes", "Style, sorting, text size, dates") {
                PrefChoice("notes_style", "full", "Style", listOf(
                    "full" to "Organized: notebooks, tags, formatting, checklists, files",
                    "simple" to "Simple: the original one list of notes"))
                PrefChoice("notes_sort", "edited", "Sort notes by",
                    listOf("edited" to "Last edited", "created" to "Date created", "title" to "Title", "manual" to "Manual (drag to arrange, simple style)"))
                PrefChoice("notes_text", "normal", "Text size", listOf("small" to "Small", "normal" to "Normal", "large" to "Large"))
                PrefSwitch("notes_dates", true, "Show dates in the list")
                PrefSwitch("notes_confirm_delete", true, "Ask before deleting", "Simple style; the organized style moves notes to the trash instead")
            }
        }
        return
    }
    if (SRSettings.string("notes_style", "full") == "full") FullNotes(store) { settings = true }
    else NotesApp(store) { settings = true }
}

/** Empty until the first public release; entries start from then on. */
private val CHANGELOG = emptyList<Release>()

private val DATE: DateFormat = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT)

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
private fun NotesApp(store: NoteStore, onSettings: () -> Unit) {
    var notes by remember { mutableStateOf(store.load()) }
    var editingId by rememberSaveable { mutableStateOf<Long?>(null) }
    var query by rememberSaveable { mutableStateOf("") }
    // Ids of selected notes; non-empty means selection mode (started by holding a note).
    var selected by rememberSaveable { mutableStateOf(listOf<Long>()) }
    var confirmDelete by remember { mutableStateOf(false) }

    fun upsert(n: Note) {
        notes = (notes.filter { it.id != n.id } + n)
        store.save(notes)
    }
    fun delete(id: Long) { notes = notes.filter { it.id != id }; store.save(notes); store.dropFiles(listOf(id)); editingId = null }

    val editing = notes.firstOrNull { it.id == editingId }
    if (editingId != null && editing != null) {
        Editor(editing, onSave = ::upsert, onDelete = { delete(editing.id) }, onBack = {
            if (editing.title.isBlank() && editing.body.isBlank() && editing.files.isEmpty()) delete(editing.id) else editingId = null
        })
        return
    }

    val selecting = selected.isNotEmpty()
    BackHandler(selecting) { selected = emptyList() }
    val chosen = notes.filter { it.id in selected }
    fun deleteChosen() { notes = notes.filter { it.id !in selected }; store.save(notes); store.dropFiles(selected); selected = emptyList() }
    // Notes in the organized style's trash stay out of this list.
    val visible = notes.filter { it.trashed == 0L }
    if (confirmDelete) AlertDialog(
        onDismissRequest = { confirmDelete = false },
        title = { Text(if (chosen.size == 1) "Delete this note?" else "Delete ${chosen.size} notes?") },
        confirmButton = { TextButton(onClick = { confirmDelete = false; deleteChosen() }) { Text("Delete") } },
        dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Cancel") } },
    )

    Scaffold(
        topBar = {
            if (selecting) TopAppBar(
                title = { Text("${selected.size} selected") },
                navigationIcon = { IconButton(onClick = { selected = emptyList() }) { Icon(Icons.Default.Close, "Cancel selection") } },
            ) else TopAppBar(title = { Text("Notes") }, actions = {
                IconButton(onClick = onSettings) { Icon(Icons.Outlined.Settings, "Settings") }
            })
        },
        bottomBar = {
            if (selecting) BottomAppBar {
                val allPinned = chosen.isNotEmpty() && chosen.all { it.pinned }
                if (selected.size < visible.size) BarAction(Icons.Default.DoneAll, "Select all") { selected = visible.map { it.id } }
                BarAction(if (allPinned) Icons.Outlined.PushPin else Icons.Default.PushPin, if (allPinned) "Unpin" else "Pin") {
                    notes = notes.map { if (it.id in selected) it.copy(pinned = !allPinned) else it }; store.save(notes); selected = emptyList()
                }
                BarAction(Icons.Default.Delete, "Delete") {
                    if (SRSettings.bool("notes_confirm_delete", true)) confirmDelete = true else deleteChosen()
                }
            }
        },
        floatingActionButton = {
            if (!selecting) FloatingActionButton(onClick = {
                val n = Note(System.currentTimeMillis(), "", "", System.currentTimeMillis(), order = (notes.minOfOrNull { it.order } ?: 0) - 1)
                upsert(n); editingId = n.id
            }) { Icon(Icons.Default.Add, "New note") }
        },
    ) { pad ->
        val shown = visible.filter { query.isBlank() || it.title.contains(query, true) || it.body.contains(query, true) }
            .sortedWith(when (SRSettings.string("notes_sort", "edited")) {
                "title" -> compareByDescending<Note> { it.pinned }.thenBy { it.title.ifBlank { it.body }.lowercase() }
                "created" -> compareByDescending<Note> { it.pinned }.thenByDescending { it.id }
                "manual" -> compareByDescending<Note> { it.pinned }.thenBy { it.order }.thenByDescending { it.updated }
                else -> compareByDescending<Note> { it.pinned }.thenByDescending { it.updated }
            })
        val manual = SRSettings.string("notes_sort", "edited") == "manual" && query.isBlank() && !selecting
        // Manual order: drag a note by its handle; it swaps places with the note it passes.
        val listState = rememberLazyListState()
        var dragId by remember { mutableStateOf<Long?>(null) }
        var dragOffset by remember { mutableFloatStateOf(0f) }
        var order by remember { mutableStateOf<List<Long>?>(null) }
        val list = order?.let { ids -> ids.mapNotNull { id -> shown.firstOrNull { it.id == id } } } ?: shown
        fun dragBy(dy: Float) {
            val ids = (order ?: shown.map { it.id }).toMutableList()
            val id = dragId ?: return
            dragOffset += dy
            val info = listState.layoutInfo.visibleItemsInfo
            val me = info.firstOrNull { it.key == id } ?: return
            val center = me.offset + me.size / 2 + dragOffset
            val other = info.firstOrNull { it.key != id && it.key is Long && center.toInt() in it.offset until it.offset + it.size } ?: return
            val a = ids.indexOf(id); val b = ids.indexOf(other.key as Long)
            val pa = notes.first { it.id == id }.pinned; val pb = notes.first { it.id == other.key }.pinned
            if (a < 0 || b < 0 || pa != pb) return
            ids.removeAt(a); ids.add(b, id); order = ids
            dragOffset -= (other.offset - me.offset)
        }
        fun dropDrag() {
            order?.let { ids -> notes = notes.map { n -> val i = ids.indexOf(n.id); if (i >= 0) n.copy(order = i.toLong()) else n }; store.save(notes) }
            dragId = null; dragOffset = 0f; order = null
        }
        LazyColumn(Modifier.padding(pad).fillMaxSize(), state = listState) {
            if (shown.isEmpty()) item {
                Text(if (visible.isEmpty()) "No notes yet." else "No matches.",
                    Modifier.padding(32.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            items(list, key = { it.id }) { n ->
                val isSel = n.id in selected
                fun toggle() { selected = if (isSel) selected - n.id else selected + n.id }
                val dragging = dragId == n.id
                Card(
                    Modifier.fillMaxWidth().zIndex(if (dragging) 1f else 0f).graphicsLayer { if (dragging) translationY = dragOffset }
                        .padding(horizontal = 16.dp, vertical = 5.dp).combinedClickable(
                        onClick = { if (selecting) toggle() else editingId = n.id },
                        onLongClick = { toggle() },
                    ),
                    colors = if (isSel) CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer) else CardDefaults.cardColors(),
                ) {
                  Row(verticalAlignment = Alignment.CenterVertically) {
                    if (selecting) Checkbox(isSel, { toggle() }, Modifier.padding(start = 4.dp))
                    Column(Modifier.padding(14.dp).weight(1f)) {
                        Row {
                            Text(n.title.ifBlank { n.body.lineSequence().firstOrNull().orEmpty().ifBlank { "Untitled" } },
                                fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                        }
                        if (n.body.isNotBlank()) Text(n.body, maxLines = 3, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                        if (SRSettings.bool("notes_dates", true)) Text(DATE.format(Date(n.updated)),
                            style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 6.dp))
                    }
                    if (n.pinned) Icon(Icons.Default.PushPin, "Pinned", Modifier.padding(end = 14.dp).width(18.dp), tint = MaterialTheme.colorScheme.primary)
                    if (manual) Icon(Icons.Default.DragHandle, "Drag to move", tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(end = 12.dp).pointerInput(n.id) {
                            detectDragGestures(onDragStart = { dragId = n.id; dragOffset = 0f }, onDragEnd = { dropDrag() }, onDragCancel = { dropDrag() }) { c, d -> c.consume(); dragBy(d.y) }
                        })
                  }
                }
            }
        }
    }
}

/** One labelled button of the selection bar at the bottom. */
@Composable
private fun androidx.compose.foundation.layout.RowScope.BarAction(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, onClick: () -> Unit) {
    Column(Modifier.weight(1f).clickable(onClick = onClick).padding(vertical = 6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Icon(icon, null)
        Text(label, style = MaterialTheme.typography.labelMedium)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Editor(note: Note, onSave: (Note) -> Unit, onDelete: () -> Unit, onBack: () -> Unit) {
    // Not saveable: a long pasted note would overflow Android's saved state. Every keystroke is saved to the note anyway.
    var title by remember(note.id) { mutableStateOf(note.title) }
    var body by remember(note.id) { mutableStateOf(note.body) }
    var confirm by remember { mutableStateOf(false) }
    fun save(pinned: Boolean = note.pinned) {
        if (title != note.title || body != note.body || pinned != note.pinned) onSave(note.copy(title = title, body = body, pinned = pinned, updated = System.currentTimeMillis()))
    }
    BackHandler { save(); onBack() }
    val tf = TextFieldDefaults.colors(
        focusedContainerColor = Color.Transparent, unfocusedContainerColor = Color.Transparent,
        focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent,
    )
    Scaffold(topBar = {
        TopAppBar(
            title = {},
            navigationIcon = { IconButton(onClick = { save(); onBack() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
            actions = {
                IconButton(onClick = { if (SRSettings.bool("notes_confirm_delete", true)) confirm = true else onDelete() }) { Icon(Icons.Default.Delete, "Delete") }
            },
        )
    }) { pad ->
        Column(Modifier.padding(pad).fillMaxSize().imePadding()) {
            TextField(title, { title = it; save() }, placeholder = { Text("Title") }, singleLine = true, colors = tf,
                textStyle = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences), modifier = Modifier.fillMaxWidth())
            TextField(body, { body = it; save() }, placeholder = { Text("Note") }, colors = tf,
                textStyle = MaterialTheme.typography.bodyLarge.copy(fontSize = when (SRSettings.string("notes_text", "normal")) { "small" -> 15.sp; "large" -> 21.sp; else -> 17.sp }),
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences), modifier = Modifier.fillMaxSize())
        }
    }
    if (confirm) AlertDialog(
        onDismissRequest = { confirm = false },
        title = { Text("Delete note?") },
        confirmButton = { TextButton(onClick = { confirm = false; onDelete() }) { Text("Delete", color = MaterialTheme.colorScheme.error) } },
        dismissButton = { TextButton(onClick = { confirm = false }) { Text("Cancel") } },
    )
}
