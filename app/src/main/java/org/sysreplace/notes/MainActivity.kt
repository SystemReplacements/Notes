package org.sysreplace.notes

import android.content.Intent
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
import androidx.compose.material.icons.filled.SelectAll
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
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.Share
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
import androidx.compose.ui.platform.LocalContext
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
        val shared = intent?.takeIf { it.action == Intent.ACTION_SEND }?.getStringExtra(Intent.EXTRA_TEXT)
        setContent { SRAppTheme { NotesApp(NoteStore(this), shared) } }
    }
}

private val CHANGELOG = listOf(
    Release("1.2.0", "Dec 2026", listOf("Settings: sort order, text size, delete confirmation, dates, theme and language", "Standard Android look with wallpaper colors")),
    Release("1.1.0", "Dec 2026", listOf("Simpler: just a list and an editor")),
    Release("1.0.0", "Dec 2026", listOf("First version")),
)

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
private fun NotesApp(store: NoteStore, sharedText: String?) {
    var notes by remember { mutableStateOf(store.load()) }
    var editingId by rememberSaveable { mutableStateOf<Long?>(null) }
    var query by rememberSaveable { mutableStateOf("") }
    var settings by rememberSaveable { mutableStateOf(false) }
    // Ids of selected notes; non-empty means selection mode (started by holding a note).
    var selected by rememberSaveable { mutableStateOf(listOf<Long>()) }
    var confirmDelete by remember { mutableStateOf(false) }
    val ctx = LocalContext.current

    if (settings) {
        SettingsScreen("Notes", CHANGELOG, onBack = { settings = false }) {
            SettingsSection("Notes") {
                PrefChoice("notes_sort", "edited", "Sort notes by",
                    listOf("edited" to "Last edited", "created" to "Date created", "title" to "Title"))
                PrefChoice("notes_text", "normal", "Text size", listOf("small" to "Small", "normal" to "Normal", "large" to "Large"))
                PrefSwitch("notes_dates", true, "Show dates in the list")
                PrefSwitch("notes_confirm_delete", true, "Ask before deleting")
            }
        }
        return
    }

    fun upsert(n: Note) {
        notes = (notes.filter { it.id != n.id } + n)
        store.save(notes)
    }
    fun delete(id: Long) { notes = notes.filter { it.id != id }; store.save(notes); editingId = null }

    // Text shared from another app becomes a new note.
    remember(sharedText) {
        if (sharedText != null) {
            val n = Note(System.currentTimeMillis(), "", sharedText, System.currentTimeMillis())
            upsert(n); editingId = n.id
        }
        true
    }

    val editing = notes.firstOrNull { it.id == editingId }
    if (editingId != null && editing != null) {
        Editor(editing, onSave = ::upsert, onDelete = { delete(editing.id) }, onBack = {
            if (editing.title.isBlank() && editing.body.isBlank()) delete(editing.id) else editingId = null
        })
        return
    }

    val selecting = selected.isNotEmpty()
    BackHandler(selecting) { selected = emptyList() }
    val chosen = notes.filter { it.id in selected }
    fun deleteChosen() { notes = notes.filter { it.id !in selected }; store.save(notes); selected = emptyList() }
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
                IconButton(onClick = { settings = true }) { Icon(Icons.Outlined.Settings, "Settings") }
            })
        },
        bottomBar = {
            if (selecting) BottomAppBar {
                val allPinned = chosen.isNotEmpty() && chosen.all { it.pinned }
                BarAction(Icons.Default.SelectAll, "Select all") { selected = notes.map { it.id } }
                BarAction(if (allPinned) Icons.Outlined.PushPin else Icons.Default.PushPin, if (allPinned) "Unpin" else "Pin") {
                    notes = notes.map { if (it.id in selected) it.copy(pinned = !allPinned) else it }; store.save(notes); selected = emptyList()
                }
                BarAction(Icons.Default.Share, "Share") {
                    val text = chosen.joinToString("\n\n———\n\n") { listOf(it.title, it.body).filter { t -> t.isNotBlank() }.joinToString("\n\n") }
                    ctx.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), null))
                }
                BarAction(Icons.Default.Delete, "Delete") {
                    if (SRSettings.bool("notes_confirm_delete", true)) confirmDelete = true else deleteChosen()
                }
            }
        },
        floatingActionButton = {
            if (!selecting) FloatingActionButton(onClick = {
                val n = Note(System.currentTimeMillis(), "", "", System.currentTimeMillis())
                upsert(n); editingId = n.id
            }) { Icon(Icons.Default.Add, "New note") }
        },
    ) { pad ->
        val shown = notes.filter { query.isBlank() || it.title.contains(query, true) || it.body.contains(query, true) }
            .sortedWith(when (SRSettings.string("notes_sort", "edited")) {
                "title" -> compareByDescending<Note> { it.pinned }.thenBy { it.title.ifBlank { it.body }.lowercase() }
                "created" -> compareByDescending<Note> { it.pinned }.thenByDescending { it.id }
                else -> compareByDescending<Note> { it.pinned }.thenByDescending { it.updated }
            })
        LazyColumn(Modifier.padding(pad).fillMaxSize()) {
            if (shown.isEmpty()) item {
                Text(if (notes.isEmpty()) "No notes yet. Tap + to write one." else "No matches.",
                    Modifier.padding(32.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            items(shown, key = { it.id }) { n ->
                val isSel = n.id in selected
                fun toggle() { selected = if (isSel) selected - n.id else selected + n.id }
                Card(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 5.dp).combinedClickable(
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
                        if (SRSettings.bool("notes_dates", true)) Text(DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(n.updated)),
                            style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 6.dp))
                    }
                    if (n.pinned) Icon(Icons.Default.PushPin, "Pinned", Modifier.padding(end = 14.dp).width(18.dp), tint = MaterialTheme.colorScheme.primary)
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
    val ctx = LocalContext.current
    var title by rememberSaveable(note.id) { mutableStateOf(note.title) }
    var body by rememberSaveable(note.id) { mutableStateOf(note.body) }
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
                IconButton(onClick = {
                    val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, listOf(title, body).filter { it.isNotBlank() }.joinToString("\n\n"))
                    ctx.startActivity(Intent.createChooser(send, null))
                }) { Icon(Icons.Default.Share, "Share") }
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
