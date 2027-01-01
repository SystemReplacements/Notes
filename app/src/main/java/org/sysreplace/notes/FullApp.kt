package org.sysreplace.notes

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import android.util.LruCache
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.FormatListBulleted
import androidx.compose.material.icons.automirrored.outlined.Redo
import androidx.compose.material.icons.automirrored.outlined.Undo
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.sysreplace.common.SRSettings
import java.io.File
import java.text.DateFormat
import java.util.Date

/*
 * The organized style: notebooks, tags, formatting, checklists, attached files and photos, templates and a
 * trash. Settings › Notes › Style switches back to the simple style, which works on the same notes.
 */

private const val DAY = 86_400_000L

private fun bodySize() = when (SRSettings.string("notes_text", "normal")) { "small" -> 15.sp; "large" -> 21.sp; else -> 17.sp }
private fun dateText(t: Long) = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(t))

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun FullNotes(store: NoteStore, onSettings: () -> Unit) {
    val ctx = LocalContext.current
    var notes by remember { mutableStateOf(store.load()) }
    var books by remember { mutableStateOf(store.notebooks()) }
    // What the list shows: "all", "b:<notebook id>", "t:<tag>" or "trash".
    var filter by rememberSaveable { mutableStateOf("all") }
    var editingId by rememberSaveable { mutableStateOf<Long?>(null) }
    // The note just made with + or a template: it opens ready to type.
    var freshId by rememberSaveable { mutableStateOf<Long?>(null) }
    // A note made with "Drawing" in the templates opens straight on the drawing.
    var drawFirst by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf<String?>(null) }
    var selected by rememberSaveable { mutableStateOf(listOf<Long>()) }
    var dialog by remember { mutableStateOf<String?>(null) }
    var manageBook by remember { mutableStateOf<Notebook?>(null) }
    var openTrashed by remember { mutableStateOf<Note?>(null) }
    val drawer = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()

    fun commit(n: List<Note> = notes, b: List<Notebook> = books) { notes = n; books = b; store.save(n, b) }
    fun upsert(n: Note) = commit(notes.filter { it.id != n.id } + n)
    fun deleteForever(ids: Collection<Long>) { commit(notes.filter { it.id !in ids }); store.dropFiles(ids) }
    fun trash(ids: Collection<Long>) = commit(notes.map { if (it.id in ids) it.copy(trashed = System.currentTimeMillis(), pinned = false) else it })

    // Notes in the trash for over 30 days go for good.
    LaunchedEffect(Unit) {
        val old = notes.filter { it.trashed != 0L && System.currentTimeMillis() - it.trashed > 30 * DAY }.map { it.id }
        if (old.isNotEmpty()) deleteForever(old)
    }

    fun newNote(title: String = "", body: String = "") {
        val book = filter.removePrefix("b:").toLongOrNull()?.takeIf { filter.startsWith("b:") } ?: 0L
        val tag = filter.removePrefix("t:").takeIf { filter.startsWith("t:") }
        val now = System.currentTimeMillis()
        val n = Note(now, title, body, now, order = (notes.minOfOrNull { it.order } ?: 0) - 1, notebook = book, tags = listOfNotNull(tag))
        upsert(n); freshId = n.id; editingId = n.id
    }

    val editing = notes.firstOrNull { it.id == editingId }
    if (editingId != null && editing != null) {
        NoteScreen(store, editing, books, notes.flatMap { it.tags }.distinct().sorted(), fresh = editing.id == freshId,
            startDrawing = drawFirst && editing.id == freshId,
            onSave = ::upsert,
            onNewBook = { name -> Notebook(System.currentTimeMillis(), name).also { commit(b = books + it) } },
            onTrash = { trash(listOf(editing.id)); editingId = null; Toast.makeText(ctx, "Moved to the trash", Toast.LENGTH_SHORT).show() },
            onBack = {
                val e = notes.firstOrNull { it.id == editingId }
                if (e != null && e.title.isBlank() && e.body.isBlank() && e.files.isEmpty()) deleteForever(listOf(e.id))
                editingId = null; freshId = null; drawFirst = false
            })
        return
    }

    val live = notes.filter { it.trashed == 0L }
    val tags = live.flatMap { it.tags }.groupingBy { it }.eachCount().toSortedMap(String.CASE_INSENSITIVE_ORDER)
    val inTrash = filter == "trash"
    val q = query.orEmpty().trim()
    val shown = (if (inTrash) notes.filter { it.trashed != 0L } else live)
        .filter { n ->
            when {
                filter.startsWith("b:") -> n.notebook == filter.removePrefix("b:").toLongOrNull()
                filter.startsWith("t:") -> filter.removePrefix("t:") in n.tags
                else -> true
            }
        }
        .filter { n -> q.isEmpty() || n.title.contains(q, true) || n.body.contains(q, true) || n.tags.any { it.contains(q, true) } || n.files.any { it.name.contains(q, true) } }
        .sortedWith(when (SRSettings.string("notes_sort", "edited")) {
            "title" -> compareByDescending<Note> { it.pinned }.thenBy { it.title.ifBlank { it.body }.lowercase() }
            "created" -> compareByDescending<Note> { it.pinned }.thenByDescending { it.id }
            "manual" -> compareByDescending<Note> { it.pinned }.thenBy { it.order }.thenByDescending { it.updated }
            else -> compareByDescending<Note> { it.pinned }.thenByDescending { it.updated }
        })
    val heading = when {
        inTrash -> "Trash"
        filter.startsWith("b:") -> books.firstOrNull { it.id == filter.removePrefix("b:").toLongOrNull() }?.name ?: "Notebook"
        filter.startsWith("t:") -> "#" + filter.removePrefix("t:")
        else -> "All notes"
    }
    // A notebook or tag that's gone (deleted, or its last note untagged) falls back to all notes.
    LaunchedEffect(filter, books, tags.keys) {
        if (filter.startsWith("b:") && books.none { it.id == filter.removePrefix("b:").toLongOrNull() }) filter = "all"
        if (filter.startsWith("t:") && filter.removePrefix("t:") !in tags) filter = "all"
    }

    val selecting = selected.isNotEmpty()
    BackHandler(drawer.isOpen) { scope.launch { drawer.close() } }
    BackHandler(!drawer.isOpen && (selecting || query != null || filter != "all")) {
        when { selecting -> selected = emptyList(); query != null -> query = null; else -> filter = "all" }
    }
    val chosen = notes.filter { it.id in selected }

    ModalNavigationDrawer(drawerState = drawer, drawerContent = {
        ModalDrawerSheet(Modifier.widthIn(max = 320.dp)) {
            Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 12.dp)) {
                Text("Notes", style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(start = 16.dp, top = 20.dp, bottom = 12.dp))
                fun go(f: String) { filter = f; selected = emptyList(); scope.launch { drawer.close() } }
                DrawerRow(Icons.Outlined.Description, "All notes", live.size, filter == "all") { go("all") }
                SectionLabel("Notebooks") { dialog = "newbook" }
                if (books.isEmpty()) Text("Group notes by subject, like Work or Recipes.", style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
                books.sortedBy { it.name.lowercase() }.forEach { b ->
                    DrawerRow(Icons.Outlined.Book, b.name, live.count { it.notebook == b.id }, filter == "b:${b.id}",
                        onMore = { manageBook = b }) { go("b:${b.id}") }
                }
                if (tags.isNotEmpty()) {
                    SectionLabel("Tags", null)
                    tags.forEach { (t, c) -> DrawerRow(Icons.Outlined.Tag, t, c, filter == "t:$t") { go("t:$t") } }
                }
                HorizontalDivider(Modifier.padding(vertical = 8.dp))
                DrawerRow(Icons.Outlined.Delete, "Trash", notes.count { it.trashed != 0L }, inTrash) { go("trash") }
                DrawerRow(Icons.Outlined.Settings, "Settings", null, false) { scope.launch { drawer.close() }; onSettings() }
                Spacer(Modifier.height(16.dp))
            }
        }
    }) {
        Scaffold(
            topBar = {
                when {
                    selecting -> TopAppBar(
                        title = { Text("${selected.size} selected") },
                        navigationIcon = { IconButton(onClick = { selected = emptyList() }) { Icon(Icons.Outlined.Close, "Cancel selection") } },
                        actions = {
                            if (selected.size < shown.size) IconButton(onClick = { selected = shown.map { it.id } }) { Icon(Icons.Outlined.DoneAll, "Select all") }
                            if (inTrash) {
                                IconButton(onClick = { commit(notes.map { if (it.id in selected) it.copy(trashed = 0) else it }); selected = emptyList() }) {
                                    Icon(Icons.Outlined.RestoreFromTrash, "Restore")
                                }
                                IconButton(onClick = { dialog = "forever" }) { Icon(Icons.Outlined.DeleteForever, "Delete for good") }
                            } else {
                                val allPinned = chosen.isNotEmpty() && chosen.all { it.pinned }
                                IconButton(onClick = { commit(notes.map { if (it.id in selected) it.copy(pinned = !allPinned) else it }); selected = emptyList() }) {
                                    Icon(if (allPinned) Icons.Outlined.PushPin else Icons.Filled.PushPin, if (allPinned) "Unpin" else "Pin")
                                }
                                IconButton(onClick = { dialog = "move" }) { Icon(Icons.Outlined.DriveFileMove, "Move to notebook") }
                                IconButton(onClick = { trash(selected); selected = emptyList() }) { Icon(Icons.Outlined.Delete, "Move to the trash") }
                            }
                        })
                    query != null -> TopAppBar(
                        navigationIcon = { IconButton(onClick = { query = null }) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "Close search") } },
                        title = {
                            val focus = remember { FocusRequester() }
                            LaunchedEffect(Unit) { focus.requestFocus() }
                            BasicTextField(query.orEmpty(), { query = it }, singleLine = true,
                                textStyle = MaterialTheme.typography.titleMedium.copy(color = MaterialTheme.colorScheme.onSurface),
                                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                                modifier = Modifier.fillMaxWidth().focusRequester(focus),
                                decorationBox = { inner ->
                                    if (query.isNullOrEmpty()) Text("Search $heading".let { if (heading == "All notes") "Search notes" else it },
                                        style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    inner()
                                })
                        },
                        actions = { if (!query.isNullOrEmpty()) IconButton(onClick = { query = "" }) { Icon(Icons.Outlined.Close, "Clear") } })
                    else -> TopAppBar(
                        title = { Text(heading, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        navigationIcon = { IconButton(onClick = { scope.launch { drawer.open() } }) { Icon(Icons.Outlined.Menu, "Notebooks and tags") } },
                        actions = {
                            IconButton(onClick = { query = "" }) { Icon(Icons.Outlined.Search, "Search") }
                            if (inTrash && shown.isNotEmpty()) IconButton(onClick = { dialog = "empty" }) { Icon(Icons.Outlined.DeleteSweep, "Empty the trash") }
                        })
                }
            },
            floatingActionButton = {
                if (!selecting && !inTrash) Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    SmallFloatingActionButton(onClick = { dialog = "template" }, containerColor = MaterialTheme.colorScheme.secondaryContainer) {
                        Icon(Icons.Outlined.Dashboard, "New note from a template")
                    }
                    FloatingActionButton(onClick = { newNote() }) { Icon(Icons.Outlined.Add, "New note") }
                }
            },
        ) { pad ->
            LazyColumn(Modifier.padding(pad).fillMaxSize(), contentPadding = PaddingValues(bottom = 150.dp)) {
                if (inTrash && shown.isNotEmpty()) item {
                    Text("Notes stay here for 30 days. Tap one to restore it.", style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp))
                }
                if (shown.isEmpty()) item {
                    Column(Modifier.fillMaxWidth().padding(48.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(if (inTrash) Icons.Outlined.Delete else if (q.isNotEmpty()) Icons.Outlined.SearchOff else Icons.Outlined.EditNote, null,
                            Modifier.size(56.dp), tint = MaterialTheme.colorScheme.outline)
                        Text(when { inTrash -> "The trash is empty."; q.isNotEmpty() -> "No matches."; live.isEmpty() -> "No notes yet. Tap + to write one."; else -> "Nothing here yet." },
                            Modifier.padding(top = 12.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                items(shown, key = { it.id }) { n ->
                    val isSel = n.id in selected
                    NoteCard(store, n, books, isSel, Modifier.combinedClickable(
                        onClick = {
                            when {
                                selecting -> selected = if (isSel) selected - n.id else selected + n.id
                                inTrash -> openTrashed = n
                                else -> editingId = n.id
                            }
                        },
                        onLongClick = { selected = if (isSel) selected - n.id else selected + n.id }))
                }
            }
        }
    }

    when (dialog) {
        "newbook" -> NameDialog("New notebook", "", "Create", onDone = { name ->
            dialog = null
            if (name != null) { val b = Notebook(System.currentTimeMillis(), name); commit(b = books + b); filter = "b:${b.id}" }
        })
        "move" -> BookPicker(books, chosen.map { it.notebook }.distinct().singleOrNull(), onNew = { name ->
            Notebook(System.currentTimeMillis(), name).also { commit(b = books + it) }
        }) { id ->
            dialog = null
            if (id != null) { commit(notes.map { if (it.id in selected) it.copy(notebook = id) else it }); selected = emptyList() }
        }
        "template" -> TemplatePicker(onDrawing = { dialog = null; drawFirst = true; newNote() }) { t -> dialog = null; if (t != null) newNote(t.first, t.second) }
        "forever" -> Confirm(if (chosen.size == 1) "Delete this note for good?" else "Delete ${chosen.size} notes for good?",
            "This can't be undone.", "Delete") { ok -> dialog = null; if (ok) { deleteForever(selected); selected = emptyList() } }
        "empty" -> Confirm("Empty the trash?", "${shown.size} notes will be deleted for good.", "Empty") { ok ->
            dialog = null; if (ok) deleteForever(notes.filter { it.trashed != 0L }.map { it.id })
        }
    }
    manageBook?.let { b ->
        var renaming by remember(b.id) { mutableStateOf(false) }
        var deleting by remember(b.id) { mutableStateOf(false) }
        when {
            renaming -> NameDialog("Rename notebook", b.name, "Rename") { name ->
                manageBook = null
                if (name != null) commit(b = books.map { if (it.id == b.id) it.copy(name = name) else it })
            }
            deleting -> Confirm("Delete \"${b.name}\"?", "Its notes stay in All notes, just without a notebook.", "Delete") { ok ->
                manageBook = null
                if (ok) commit(notes.map { if (it.notebook == b.id) it.copy(notebook = 0) else it }, books.filter { it.id != b.id })
            }
            else -> AlertDialog(onDismissRequest = { manageBook = null }, title = { Text(b.name) },
                text = {
                    Column {
                        ListRow(Icons.Outlined.Edit, "Rename") { renaming = true }
                        ListRow(Icons.Outlined.Delete, "Delete notebook") { deleting = true }
                    }
                },
                confirmButton = { TextButton(onClick = { manageBook = null }) { Text("Close") } })
        }
    }
    openTrashed?.let { n ->
        AlertDialog(onDismissRequest = { openTrashed = null },
            title = { Text(n.title.ifBlank { "Untitled" }) },
            text = { Text(plain(n.body).take(400).ifBlank { "(empty)" }, maxLines = 10, overflow = TextOverflow.Ellipsis) },
            confirmButton = { TextButton(onClick = { commit(notes.map { if (it.id == n.id) it.copy(trashed = 0) else it }); openTrashed = null }) { Text("Restore") } },
            dismissButton = { TextButton(onClick = { deleteForever(listOf(n.id)); openTrashed = null }) { Text("Delete for good", color = MaterialTheme.colorScheme.error) } })
    }
}

// ------------------------------------------------------------------------------------------- list

@Composable
private fun NoteCard(store: NoteStore, n: Note, books: List<Notebook>, selected: Boolean, modifier: Modifier) {
    val firstImage = n.files.firstOrNull { it.isImage }
    Card(modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
        colors = CardDefaults.cardColors(containerColor = if (selected) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainerLow)) {
        Row(Modifier.padding(14.dp)) {
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (n.pinned) Icon(Icons.Filled.PushPin, "Pinned", Modifier.size(15.dp).padding(end = 3.dp), tint = MaterialTheme.colorScheme.primary)
                    Text(n.title.ifBlank { plain(n.body).lineSequence().firstOrNull().orEmpty().ifBlank { "Untitled" } },
                        style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                val preview = plain(n.body).let { if (n.title.isBlank()) it.substringAfter('\n', "") else it }.replace('\n', ' ')
                if (preview.isNotBlank()) Text(preview, maxLines = 3, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 2.dp))
                // Small facts: when, which notebook, checklist progress, files, tags.
                Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    val small = MaterialTheme.typography.labelSmall
                    val faint = MaterialTheme.colorScheme.onSurfaceVariant
                    if (SRSettings.bool("notes_dates", true)) Text(DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(n.updated)), style = small, color = faint)
                    books.firstOrNull { it.id == n.notebook }?.let { Fact(Icons.Outlined.Book, it.name) }
                    checklist(n.body)?.let { (d, a) -> Fact(Icons.Outlined.CheckBox, "$d/$a") }
                    if (n.files.isNotEmpty()) Fact(Icons.Outlined.AttachFile, n.files.size.toString())
                }
                if (n.tags.isNotEmpty()) Text(n.tags.joinToString("  ") { "#$it" }, style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 4.dp))
            }
            if (firstImage != null) {
                val img = rememberImage(store.fileOf(n.id, firstImage), 240)
                Box(Modifier.padding(start = 12.dp).size(72.dp).clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.surfaceContainerHighest)) {
                    img?.let { Image(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
                }
            }
        }
    }
}

@Composable
private fun Fact(icon: ImageVector, text: String) = Row(verticalAlignment = Alignment.CenterVertically) {
    Icon(icon, null, Modifier.size(13.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
    Text(text, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 3.dp).widthIn(max = 110.dp))
}

@Composable
private fun DrawerRow(icon: ImageVector, label: String, count: Int?, selected: Boolean, onMore: (() -> Unit)? = null, onClick: () -> Unit) {
    NavigationDrawerItem(
        icon = { Icon(icon, null) },
        label = { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        selected = selected, onClick = onClick,
        badge = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (count != null) Text(count.toString(), style = MaterialTheme.typography.labelMedium)
                if (onMore != null) IconButton(onClick = onMore, Modifier.size(36.dp)) { Icon(Icons.Outlined.MoreVert, "Rename or delete $label", Modifier.size(20.dp)) }
            }
        },
        modifier = Modifier.height(48.dp))
}

@Composable
private fun SectionLabel(text: String, onAdd: (() -> Unit)?) {
    Row(Modifier.fillMaxWidth().padding(start = 16.dp, top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(text, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
        if (onAdd != null) IconButton(onClick = onAdd) { Icon(Icons.Outlined.Add, "New notebook") }
    }
}

@Composable
private fun ListRow(icon: ImageVector, text: String, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).clickable(onClick = onClick).padding(vertical = 12.dp, horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null); Spacer(Modifier.width(16.dp)); Text(text)
    }
}

// ------------------------------------------------------------------------------------------- note

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun NoteScreen(
    store: NoteStore, note: Note, books: List<Notebook>, allTags: List<String>, fresh: Boolean, startDrawing: Boolean,
    onSave: (Note) -> Unit, onNewBook: (String) -> Notebook, onTrash: () -> Unit, onBack: () -> Unit,
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    // Not saveable: a long pasted note would overflow Android's saved state. Every change is saved to the note anyway.
    var title by remember(note.id) { mutableStateOf(note.title) }
    var value by remember(note.id) {
        // A new note from a template starts on its first empty item; any other note at its end.
        val empty = if (fresh) Regex("(?m)^(\\[ ] |- |\\d+\\. )$").find(note.body) else null
        mutableStateOf(TextFieldValue(note.body, TextRange(empty?.range?.last?.plus(1) ?: note.body.length)))
    }
    // A new, empty note opens ready to type; an existing one opens to read, so ticking boxes doesn't pop up the keyboard.
    var editing by rememberSaveable(note.id) { mutableStateOf(fresh || note.body.isEmpty() && note.files.isEmpty()) }
    var menu by remember { mutableStateOf(false) }
    var picker by remember { mutableStateOf<String?>(null) }
    val undo = remember(note.id) { mutableStateListOf<TextFieldValue>() }
    val redo = remember(note.id) { mutableStateListOf<TextFieldValue>() }
    var lastSnap by remember(note.id) { mutableLongStateOf(0L) }
    val latest by rememberUpdatedState(note)

    fun save(n: Note) = onSave(n.copy(updated = System.currentTimeMillis()))
    fun setBody(v: TextFieldValue, record: Boolean = true) {
        if (v.text != value.text && record) {
            // Typing in one go makes one undo step; a pause starts the next.
            val now = System.currentTimeMillis()
            if (now - lastSnap > 1200 || undo.isEmpty()) { undo.add(value); if (undo.size > 60) undo.removeAt(0) }
            lastSnap = now; redo.clear()
        }
        val changed = v.text != value.text
        value = v
        if (changed) save(latest.copy(title = title, body = v.text))
    }

    val bodyFocus = remember { FocusRequester() }
    BackHandler { if (editing && note.body.isNotEmpty()) editing = false else onBack() }

    // Files and photos: copied into the note's own folder, so they stay even if the original is deleted.
    fun addFiles(uris: List<Uri>, fallback: String) {
        if (uris.isEmpty()) return
        scope.launch {
            val added = withContext(Dispatchers.IO) { uris.mapNotNull { store.attach(ctx, note.id, it, fallback) } }
            if (added.size < uris.size) Toast.makeText(ctx, "A file couldn't be added", Toast.LENGTH_SHORT).show()
            if (added.isNotEmpty()) save(latest.copy(files = latest.files + added))
        }
    }
    val pickFiles = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { addFiles(it, "file") }
    val photoFile = remember { File(ctx.cacheDir, "camera/photo.jpg") }
    val takePhoto = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        if (ok && photoFile.length() > 0) scope.launch {
            val a = withContext(Dispatchers.IO) {
                store.attach(ctx, note.id, Uri.fromFile(photoFile), "Photo ${DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date())}.jpg")
                    ?.copy(mime = "image/jpeg").also { photoFile.delete() }
            }
            if (a != null) save(latest.copy(files = latest.files + a))
        }
    }
    fun camera() {
        photoFile.parentFile?.mkdirs()
        val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", photoFile)
        try { takePhoto.launch(uri) } catch (e: ActivityNotFoundException) { Toast.makeText(ctx, "No camera app found", Toast.LENGTH_SHORT).show() }
    }

    // Drawings: "new", or the file of the drawing being changed; saveable, so turning the phone keeps it open.
    var drawing by rememberSaveable(note.id) { mutableStateOf(if (startDrawing) "new" else null) }
    fun saveDrawing(sketch: Sketch) {
        val target = drawing ?: return
        val existing = latest.files.firstOrNull { it.file == target }
        if (existing == null && sketch.strokes.isEmpty()) return
        val a = existing ?: store.newDrawing(note.id, "Drawing ${DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date())}.png")
        runCatching { Sketches.write(store.strokesOf(note.id, a), sketch) }
            .onFailure { Toast.makeText(ctx, "The drawing couldn't be saved", Toast.LENGTH_SHORT).show(); return }
        if (existing == null) { drawing = a.file; save(latest.copy(files = latest.files + a)) }
        val png = store.fileOf(note.id, a)
        val main = android.os.Handler(android.os.Looper.getMainLooper())
        // The picture is made in the background; the note is saved again after, so it shows the new one.
        Sketches.io.execute {
            runCatching { Sketches.writePng(png, sketch) }
            main.post { save(latest.copy()) }
        }
    }
    drawing?.let { target ->
        val initial = remember(note.id) { note.files.firstOrNull { it.file == target }?.let { Sketches.read(store.strokesOf(note.id, it)) } }
        DrawScreen(initial, onSave = ::saveDrawing, onClose = { drawing = null })
        return
    }

    Scaffold(topBar = {
        TopAppBar(
            title = {},
            navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "Back") } },
            actions = {
                if (editing) {
                    IconButton(onClick = { redo.add(value); setBody(undo.removeAt(undo.lastIndex), record = false) }, enabled = undo.isNotEmpty()) {
                        Icon(Icons.AutoMirrored.Outlined.Undo, "Undo")
                    }
                    IconButton(onClick = { undo.add(value); setBody(redo.removeAt(redo.lastIndex), record = false) }, enabled = redo.isNotEmpty()) {
                        Icon(Icons.AutoMirrored.Outlined.Redo, "Redo")
                    }
                    IconButton(onClick = { editing = false }) { Icon(Icons.Outlined.Check, "Done") }
                } else {
                    IconButton(onClick = { save(note.copy(pinned = !note.pinned)) }) {
                        Icon(if (note.pinned) Icons.Filled.PushPin else Icons.Outlined.PushPin, if (note.pinned) "Unpin" else "Pin")
                    }
                    IconButton(onClick = { editing = true }) { Icon(Icons.Outlined.Edit, "Edit") }
                }
                Box {
                    IconButton(onClick = { menu = true }) { Icon(Icons.Outlined.MoreVert, "More") }
                    DropdownMenu(menu, { menu = false }) {
                        DropdownMenuItem({ Text("Move to notebook") }, { menu = false; picker = "book" }, leadingIcon = { Icon(Icons.Outlined.DriveFileMove, null) })
                        DropdownMenuItem({ Text("Tags") }, { menu = false; picker = "tags" }, leadingIcon = { Icon(Icons.Outlined.Tag, null) })
                        DropdownMenuItem({ Text("Add files") }, { menu = false; pickFiles.launch(arrayOf("*/*")) }, leadingIcon = { Icon(Icons.Outlined.AttachFile, null) })
                        DropdownMenuItem({ Text("Take a photo") }, { menu = false; camera() }, leadingIcon = { Icon(Icons.Outlined.PhotoCamera, null) })
                        DropdownMenuItem({ Text("Add a drawing") }, { menu = false; drawing = "new" }, leadingIcon = { Icon(Icons.Outlined.Draw, null) })
                        DropdownMenuItem({ Text("Note info") }, { menu = false; picker = "info" }, leadingIcon = { Icon(Icons.Outlined.Info, null) })
                        DropdownMenuItem({ Text("Move to the trash") }, { menu = false; onTrash() }, leadingIcon = { Icon(Icons.Outlined.Delete, null) })
                    }
                }
            })
    }) { pad ->
        Column(Modifier.padding(pad).consumeWindowInsets(pad).fillMaxSize().imePadding()) {
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 20.dp)) {
                BasicTextField(title, { title = it; save(latest.copy(title = it)) }, singleLine = true,
                    textStyle = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSurface),
                    cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 8.dp),
                    decorationBox = { inner ->
                        if (title.isEmpty()) Text("Title", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.outline)
                        inner()
                    })
                // Notebook and tags, right under the title.
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(bottom = 12.dp)) {
                    Pill(Icons.Outlined.Book, books.firstOrNull { it.id == note.notebook }?.name ?: "No notebook") { picker = "book" }
                    note.tags.forEach { t -> Pill(null, "#$t") { picker = "tags" } }
                    Pill(Icons.Outlined.Add, if (note.tags.isEmpty()) "Tag" else "") { picker = "tags" }
                }
                val faint = MaterialTheme.colorScheme.outline
                val mark = MaterialTheme.colorScheme.tertiaryContainer
                if (editing) {
                    LaunchedEffect(Unit) { runCatching { bodyFocus.requestFocus() } }
                    val transform = remember(faint, mark) { MarkupTransformation(faint, mark) }
                    BasicTextField(value, { setBody(continueList(value, it)) },
                        textStyle = MaterialTheme.typography.bodyLarge.copy(fontSize = bodySize(), color = MaterialTheme.colorScheme.onSurface, lineHeight = bodySize() * 1.45f),
                        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary), visualTransformation = transform,
                        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                        modifier = Modifier.fillMaxWidth().heightIn(min = 240.dp).focusRequester(bodyFocus),
                        decorationBox = { inner ->
                            if (value.text.isEmpty()) Text("Start writing…", fontSize = bodySize(), color = faint)
                            inner()
                        })
                } else {
                    Reader(note.body, mark,
                        onToggle = { i -> val t = toggleTodo(value.text, i); setBody(value.copy(text = t)) },
                        onEditAt = { offset -> value = value.copy(selection = TextRange(offset.coerceIn(0, value.text.length))); editing = true })
                }
                if (note.files.isNotEmpty()) Attachments(store, note, editing, onDraw = { drawing = it.file }) { a ->
                    store.detach(note.id, a); save(latest.copy(files = latest.files - a))
                }
                Spacer(Modifier.height(80.dp))
            }
            if (editing) Toolbar(
                onInline = { setBody(value.toggleInline(it)) },
                onLine = { setBody(value.toggleLine(it)) },
                onRule = { setBody(value.insertRule()) },
                onFiles = { pickFiles.launch(arrayOf("*/*")) },
                onCamera = ::camera,
                onDraw = { drawing = "new" })
        }
    }

    when (picker) {
        "book" -> BookPicker(books, note.notebook, onNew = onNewBook) { id -> picker = null; if (id != null) save(note.copy(notebook = id)) }
        "tags" -> TagEditor(note.tags, allTags) { t -> picker = null; if (t != null) save(note.copy(tags = t)) }
        "info" -> AlertDialog(onDismissRequest = { picker = null }, title = { Text("Note info") },
            text = {
                val words = Regex("""\S+""").findAll(plain(value.text)).count()
                Text("Created: ${dateText(note.id)}\nEdited: ${dateText(note.updated)}\nWords: $words\nCharacters: ${value.text.length}\nFiles: ${note.files.size}")
            },
            confirmButton = { TextButton(onClick = { picker = null }) { Text("Close") } })
    }
}

/** The note shown formatted: headings, lists, real tick boxes. Tapping text starts editing at that line. */
@Composable
private fun Reader(body: String, highlight: Color, onToggle: (Int) -> Unit, onEditAt: (Int) -> Unit) {
    val size = bodySize()
    if (body.isBlank()) {
        Text("Tap to write…", fontSize = size, color = MaterialTheme.colorScheme.outline,
            modifier = Modifier.fillMaxWidth().heightIn(min = 120.dp).clickable { onEditAt(body.length) })
        return
    }
    var offset = 0
    body.split('\n').forEachIndexed { i, raw ->
        val line = parseLine(raw)
        val end = offset + raw.length
        val edit = Modifier.fillMaxWidth().clickable(interactionSource = null, indication = null) { onEditAt(end) }
        val text = styled(line.text, highlight)
        val base = MaterialTheme.typography.bodyLarge.copy(fontSize = size, lineHeight = size * 1.45f)
        when (line.kind) {
            Kind.H1 -> Text(text, edit.padding(top = 10.dp, bottom = 2.dp), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
            Kind.H2 -> Text(text, edit.padding(top = 8.dp, bottom = 2.dp), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
            Kind.Bullet, Kind.Number -> Row(edit) {
                Text(if (line.kind == Kind.Bullet) "•" else line.mark.trim(), style = base, color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.widthIn(min = 22.dp).padding(end = 6.dp))
                Text(text, style = base)
            }
            Kind.Todo, Kind.Done -> Row(edit, verticalAlignment = Alignment.CenterVertically) {
                Checkbox(line.kind == Kind.Done, { onToggle(i) }, Modifier.size(36.dp))
                Spacer(Modifier.width(4.dp))
                Text(text, style = base, color = if (line.kind == Kind.Done) MaterialTheme.colorScheme.outline else Color.Unspecified,
                    textDecoration = if (line.kind == Kind.Done) TextDecoration.LineThrough else null)
            }
            Kind.Quote -> Row(edit.height(IntrinsicSize.Min).padding(vertical = 2.dp)) {
                Box(Modifier.width(3.dp).fillMaxHeight().background(MaterialTheme.colorScheme.primary, RoundedCornerShape(2.dp)))
                Text(text, style = base, fontStyle = FontStyle.Italic, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = 12.dp))
            }
            Kind.Rule -> HorizontalDivider(edit.padding(vertical = 12.dp))
            Kind.Text -> Text(text, edit.heightIn(min = 8.dp), style = base)
        }
        offset = end + 1
    }
}

/** The formatting buttons above the keyboard. */
@Composable
private fun Toolbar(onInline: (String) -> Unit, onLine: (Kind) -> Unit, onRule: () -> Unit, onFiles: () -> Unit, onCamera: () -> Unit, onDraw: () -> Unit) {
    Surface(color = MaterialTheme.colorScheme.surfaceContainer, tonalElevation = 2.dp) {
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).navigationBarsPadding().padding(horizontal = 4.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Tool(Icons.Outlined.CheckBox, "To-do") { onLine(Kind.Todo) }
            Tool(Icons.AutoMirrored.Outlined.FormatListBulleted, "Bullet list") { onLine(Kind.Bullet) }
            Tool(Icons.Outlined.FormatListNumbered, "Numbered list") { onLine(Kind.Number) }
            Tool(Icons.Outlined.Title, "Heading") { onLine(Kind.H1) }
            Tool(Icons.Outlined.TextFields, "Subheading") { onLine(Kind.H2) }
            Tool(Icons.Outlined.FormatBold, "Bold") { onInline("**") }
            Tool(Icons.Outlined.FormatItalic, "Italic") { onInline("*") }
            Tool(Icons.Outlined.FormatStrikethrough, "Cross out") { onInline("~~") }
            Tool(Icons.Outlined.BorderColor, "Highlight") { onInline("==") }
            Tool(Icons.Outlined.FormatQuote, "Quote") { onLine(Kind.Quote) }
            Tool(Icons.Outlined.HorizontalRule, "Dividing line", onRule)
            Tool(Icons.Outlined.AttachFile, "Add files", onFiles)
            Tool(Icons.Outlined.PhotoCamera, "Take a photo", onCamera)
            Tool(Icons.Outlined.Draw, "Draw", onDraw)
        }
    }
}

@Composable
private fun Tool(icon: ImageVector, label: String, onClick: () -> Unit) = IconButton(onClick = onClick) { Icon(icon, label) }

@Composable
private fun Pill(icon: ImageVector?, text: String, onClick: () -> Unit) {
    Row(Modifier.clip(CircleShape).background(MaterialTheme.colorScheme.surfaceContainerHigh).clickable(onClick = onClick)
        .padding(horizontal = if (text.isEmpty()) 7.dp else 12.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        if (icon != null) Icon(icon, if (text.isEmpty()) "Add a tag" else null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        if (text.isNotEmpty()) Text(text, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = if (icon != null) 6.dp else 0.dp).widthIn(max = 200.dp), maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** Photos shown large, other files as rows; tapping opens them in a viewer app. */
@Composable
private fun Attachments(store: NoteStore, note: Note, editing: Boolean, onDraw: (Attachment) -> Unit, onRemove: (Attachment) -> Unit) {
    val ctx = LocalContext.current
    var removing by remember { mutableStateOf<Attachment?>(null) }
    Column(Modifier.padding(top = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        note.files.forEach { a ->
            val f = store.fileOf(note.id, a)
            Box {
                if (a.isImage) {
                    val img = rememberImage(f, 1280)
                    // A drawing opens to be changed; a photo in a viewer app.
                    val sketch = remember(a.file) { store.isDrawing(note.id, a) }
                    // The whole picture, however tall: a tall one is narrower rather than cut off.
                    Box(Modifier.fillMaxWidth().heightIn(min = 120.dp).clip(RoundedCornerShape(14.dp))
                        .background(MaterialTheme.colorScheme.surfaceContainerHigh).clickable { if (sketch) onDraw(a) else open(ctx, f, a) },
                        contentAlignment = Alignment.Center) {
                        img?.let { Image(it, a.name, Modifier.fillMaxWidth().heightIn(max = 560.dp), contentScale = ContentScale.Fit) }
                        if (sketch) Icon(Icons.Outlined.Draw, "Change the drawing", Modifier.align(Alignment.BottomEnd).padding(8.dp)
                            .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.85f), CircleShape).padding(8.dp).size(18.dp))
                    }
                } else {
                    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(MaterialTheme.colorScheme.surfaceContainerHigh)
                        .clickable { open(ctx, f, a) }.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(when {
                            a.mime == "application/pdf" -> Icons.Outlined.PictureAsPdf
                            a.mime.startsWith("audio/") -> Icons.Outlined.AudioFile
                            a.mime.startsWith("video/") -> Icons.Outlined.VideoFile
                            else -> Icons.Outlined.InsertDriveFile
                        }, null, tint = MaterialTheme.colorScheme.primary)
                        Column(Modifier.padding(start = 12.dp).weight(1f)) {
                            Text(a.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(android.text.format.Formatter.formatShortFileSize(ctx, f.length()), style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        if (editing) Spacer(Modifier.width(40.dp))
                    }
                }
                if (editing) IconButton(onClick = { removing = a }, Modifier.align(Alignment.TopEnd).padding(4.dp).size(36.dp)
                    .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.85f), CircleShape)) { Icon(Icons.Outlined.Close, "Remove ${a.name}", Modifier.size(18.dp)) }
            }
        }
    }
    removing?.let { a -> Confirm("Remove \"${a.name}\"?", "It's deleted from this note.", "Remove") { ok -> removing = null; if (ok) onRemove(a) } }
}

private fun open(ctx: Context, f: File, a: Attachment) {
    val uri = runCatching { FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", f) }.getOrNull() ?: return
    try {
        ctx.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, a.mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
    } catch (e: ActivityNotFoundException) {
        Toast.makeText(ctx, "No app can open this file", Toast.LENGTH_SHORT).show()
    }
}

// ---------------------------------------------------------------------------------------- dialogs

@Composable
private fun NameDialog(title: String, initial: String, action: String, onDone: (String?) -> Unit) {
    var name by remember { mutableStateOf(initial) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    AlertDialog(onDismissRequest = { onDone(null) }, title = { Text(title) },
        text = {
            OutlinedTextField(name, { name = it.take(60) }, singleLine = true, label = { Text("Name") },
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words), modifier = Modifier.focusRequester(focus))
        },
        confirmButton = { TextButton(onClick = { onDone(name.trim()) }, enabled = name.isNotBlank()) { Text(action) } },
        dismissButton = { TextButton(onClick = { onDone(null) }) { Text("Cancel") } })
}

@Composable
internal fun Confirm(title: String, text: String, action: String, onDone: (Boolean) -> Unit) = AlertDialog(
    onDismissRequest = { onDone(false) }, title = { Text(title) }, text = { Text(text) },
    confirmButton = { TextButton(onClick = { onDone(true) }) { Text(action, color = MaterialTheme.colorScheme.error) } },
    dismissButton = { TextButton(onClick = { onDone(false) }) { Text("Cancel") } })

/** Picks a notebook (0 = none) or makes a new one. Null = cancelled. */
@Composable
private fun BookPicker(books: List<Notebook>, current: Long?, onNew: (String) -> Notebook, onDone: (Long?) -> Unit) {
    var naming by remember { mutableStateOf(false) }
    if (naming) { NameDialog("New notebook", "", "Create") { name -> naming = false; if (name != null) onDone(onNew(name).id) }; return }
    AlertDialog(onDismissRequest = { onDone(null) }, title = { Text("Move to notebook") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                (listOf(Notebook(0, "No notebook")) + books.sortedBy { it.name.lowercase() }).forEach { b ->
                    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).clickable { onDone(b.id) }.padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(b.id == current, { onDone(b.id) })
                        Text(b.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                ListRow(Icons.Outlined.Add, "New notebook") { naming = true }
            }
        },
        confirmButton = { TextButton(onClick = { onDone(null) }) { Text("Cancel") } })
}

/** Adds and removes a note's tags; tags used on other notes are offered as you type. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TagEditor(current: List<String>, all: List<String>, onDone: (List<String>?) -> Unit) {
    var tags by remember { mutableStateOf(current) }
    var input by remember { mutableStateOf("") }
    fun add(t: String) {
        val clean = t.trim().removePrefix("#").replace(Regex("""\s+"""), "-").take(40)
        if (clean.isNotEmpty() && tags.none { it.equals(clean, true) }) tags = tags + clean
        input = ""
    }
    AlertDialog(onDismissRequest = { onDone(null) }, title = { Text("Tags") },
        text = {
            Column {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    tags.forEach { t -> InputChip(true, { tags = tags - t }, { Text("#$t") }, trailingIcon = { Icon(Icons.Outlined.Close, "Remove $t", Modifier.size(16.dp)) }) }
                }
                OutlinedTextField(input, { if (it.endsWith(",") || it.endsWith(" ")) add(it.dropLast(1)) else input = it }, singleLine = true,
                    label = { Text("Add a tag") }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                    keyboardOptions = KeyboardOptions(imeAction = androidx.compose.ui.text.input.ImeAction.Done),
                    keyboardActions = androidx.compose.foundation.text.KeyboardActions(onDone = { add(input) }),
                    trailingIcon = { if (input.isNotBlank()) IconButton(onClick = { add(input) }) { Icon(Icons.Outlined.Add, "Add") } })
                val offer = all.filter { s -> tags.none { it.equals(s, true) } && (input.isBlank() || s.contains(input.trim().removePrefix("#"), true)) }.take(12)
                if (offer.isNotEmpty()) FlowRow(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    offer.forEach { s -> SuggestionChip({ add(s) }, { Text("#$s") }) }
                }
            }
        },
        confirmButton = { TextButton(onClick = { if (input.isNotBlank()) add(input); onDone(tags) }) { Text("Done") } },
        dismissButton = { TextButton(onClick = { onDone(null) }) { Text("Cancel") } })
}

/** Ready-made layouts for a new note: title and text. */
private fun templates(): List<Triple<ImageVector, String, Pair<String, String>>> {
    val today = DateFormat.getDateInstance(DateFormat.LONG).format(Date())
    return listOf(
        Triple(Icons.Outlined.Checklist, "To-do list", "To do" to "[ ] \n"),
        Triple(Icons.Outlined.Groups, "Meeting", "Meeting – $today" to "**People:** \n**Place:** \n\n## Topics\n- \n\n## Notes\n\n\n## Next steps\n[ ] "),
        Triple(Icons.Outlined.ShoppingCart, "Shopping list", "Shopping" to "[ ] "),
        Triple(Icons.Outlined.AutoStories, "Journal", today to "## Today\n\n\n## Something good\n- \n\n## Tomorrow\n[ ] "),
        Triple(Icons.Outlined.Flag, "Project", "New project" to "**Goal:** \n**Due:** \n\n## Steps\n[ ] \n\n## Ideas\n- \n\n## Links and files\n"),
        Triple(Icons.Outlined.CalendarMonth, "Week plan", "Week of $today" to
            listOf("Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Weekend").joinToString("\n\n") { "## $it\n[ ] " }),
        Triple(Icons.Outlined.Restaurant, "Recipe", "Recipe" to "**Serves:** \n**Time:** \n\n## Ingredients\n- \n\n## Steps\n1. "),
    )
}

@Composable
private fun TemplatePicker(onDrawing: () -> Unit, onDone: (Pair<String, String>?) -> Unit) {
    AlertDialog(onDismissRequest = { onDone(null) }, title = { Text("New from a template") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                ListRow(Icons.Outlined.Draw, "Drawing") { onDrawing() }
                templates().forEach { (icon, name, content) -> ListRow(icon, name) { onDone(content) } }
            }
        },
        confirmButton = { TextButton(onClick = { onDone(null) }) { Text("Cancel") } })
}

// ----------------------------------------------------------------------------------------- images

/** Pictures shrunk to the size shown, upright, decoded off the main thread and kept for reuse. */
private object Images {
    private val cache = object : LruCache<String, ImageBitmap>(24 * 1024 * 1024) {
        override fun sizeOf(key: String, value: ImageBitmap) = value.width * value.height * 4
    }

    fun load(f: File, maxPx: Int): ImageBitmap? {
        val key = "${f.path}|$maxPx|${f.lastModified()}"
        cache.get(key)?.let { return it }
        return runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(f.path, bounds)
            var sample = 1
            while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxPx) sample *= 2
            var b = BitmapFactory.decodeFile(f.path, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return null
            val turn = when (ExifInterface(f.path).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
                ExifInterface.ORIENTATION_ROTATE_90 -> 90f; ExifInterface.ORIENTATION_ROTATE_180 -> 180f; ExifInterface.ORIENTATION_ROTATE_270 -> 270f; else -> 0f
            }
            if (turn != 0f) b = Bitmap.createBitmap(b, 0, 0, b.width, b.height, Matrix().apply { postRotate(turn) }, true)
            b.asImageBitmap().also { cache.put(key, it) }
        }.getOrNull()
    }
}

@Composable
private fun rememberImage(f: File, maxPx: Int): ImageBitmap? {
    // Keyed on the file's time too: a changed drawing shows its new picture.
    val img by produceState<ImageBitmap?>(null, f.path, maxPx, f.lastModified()) { value = withContext(Dispatchers.IO) { Images.load(f, maxPx) } }
    return img
}
