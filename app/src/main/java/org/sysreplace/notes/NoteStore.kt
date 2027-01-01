package org.sysreplace.notes

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** A file kept with a note: [file] is its name in the note's own folder, [name] what the user sees. */
data class Attachment(val file: String, val name: String, val mime: String) {
    val isImage get() = mime.startsWith("image/")
}

/**
 * [order] is the position for "Sort by: manual" (smaller first); 0 for notes never moved.
 * [notebook] 0 = in no notebook. [trashed] when it went to the trash, 0 = not in the trash.
 * The simple style ignores notebooks, tags and files but keeps them, so switching styles loses nothing.
 */
data class Note(
    val id: Long, val title: String, val body: String, val updated: Long, val pinned: Boolean = false, val order: Long = 0,
    val notebook: Long = 0, val tags: List<String> = emptyList(), val files: List<Attachment> = emptyList(), val trashed: Long = 0,
)

data class Notebook(val id: Long, val name: String)

/**
 * Notes live in one JSON file in the app's private storage, kept out of cloud backups; attached files in
 * attachments/<note id>/. One store per process: a rotated or recreated screen keeps the same list and writer.
 */
class NoteStore private constructor(context: Context) {
    private val dir = context.filesDir
    // AtomicFile writes a new copy, syncs it to disk and only then replaces the old one, so a crash or a
    // dead battery mid-save leaves the previous notes, never a half-written file.
    private val file = AtomicFile(File(dir, "notes.json"))
    @Volatile private var cached: List<Note>? = null
    @Volatile private var books: List<Notebook> = emptyList()

    @Synchronized
    fun load(): List<Note> {
        cached?.let { return it }
        val base = file.baseFile
        if (!base.exists() && !File(base.path + ".new").exists() && !File(base.path + ".bak").exists()) return emptyList<Note>().also { cached = it }
        val text = runCatching { String(file.readFully()) }.getOrNull()?.trim()
        // Version 1 was a plain list of notes; now notes and notebooks sit in one object.
        val root = text?.let { t -> runCatching { if (t.startsWith("[")) JSONObject().put("notes", JSONArray(t)) else JSONObject(t) }.getOrNull() }
        val arr = root?.optJSONArray("notes")
        if (root == null || arr == null) {
            // Unreadable: keep a copy before anything is saved over it, so no note is lost for good.
            runCatching { base.copyTo(File(dir, "notes.json.bad"), overwrite = true) }
            return emptyList<Note>().also { cached = it }
        }
        // A damaged entry is skipped on its own; the rest still open.
        val list = (0 until arr.length()).mapNotNull { i -> runCatching { noteOf(arr.getJSONObject(i)) }.getOrNull() }
        if (list.size < arr.length()) runCatching { base.copyTo(File(dir, "notes.json.bad"), overwrite = true) }
        books = root.optJSONArray("notebooks")?.let { b ->
            (0 until b.length()).mapNotNull { i -> runCatching { b.getJSONObject(i).let { Notebook(it.getLong("id"), it.getString("name")) } }.getOrNull() }
        }.orEmpty()
        cached = list
        return list
    }

    fun notebooks(): List<Notebook> { load(); return books }

    private fun noteOf(o: JSONObject) = Note(
        o.getLong("id"), o.optString("title"), o.optString("body"), o.optLong("updated"), o.optBoolean("pinned"), o.optLong("order"),
        o.optLong("notebook"),
        o.optJSONArray("tags")?.let { t -> (0 until t.length()).map { t.getString(it) } }.orEmpty(),
        o.optJSONArray("files")?.let { f -> (0 until f.length()).map { f.getJSONObject(it).let { a -> Attachment(a.getString("file"), a.optString("name"), a.optString("mime")) } } }.orEmpty(),
        o.optLong("trashed"),
    )

    private fun json(n: Note) = JSONObject().put("id", n.id).put("title", n.title).put("body", n.body).put("updated", n.updated)
        .put("pinned", n.pinned).put("order", n.order).apply {
            if (n.notebook != 0L) put("notebook", n.notebook)
            if (n.tags.isNotEmpty()) put("tags", JSONArray(n.tags))
            if (n.files.isNotEmpty()) put("files", JSONArray(n.files.map { JSONObject().put("file", it.file).put("name", it.name).put("mime", it.mime) }))
            if (n.trashed != 0L) put("trashed", n.trashed)
        }

    private val io = java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "notes-save").apply { isDaemon = true } }
    private val pending = java.util.concurrent.atomic.AtomicReference<Pair<List<Note>, List<Notebook>>?>(null)

    /**
     * Saves in the background (the editor saves on every keystroke). Writes run one at a time, and a
     * write that a newer list overtook is skipped, so only the latest list is written.
     */
    fun save(notes: List<Note>, notebooks: List<Notebook> = books) {
        cached = notes
        books = notebooks
        pending.set(notes to notebooks)
        io.execute {
            val (list, nb) = pending.getAndSet(null) ?: return@execute
            val root = JSONObject().put("v", 2).put("notes", JSONArray(list.map(::json)))
                .put("notebooks", JSONArray(nb.map { JSONObject().put("id", it.id).put("name", it.name) }))
            val out = runCatching { file.startWrite() }.getOrNull() ?: return@execute
            try {
                out.write(root.toString().toByteArray())
                file.finishWrite(out)
            } catch (e: Exception) {
                file.failWrite(out)
            }
        }
    }

    // ------------------------------------------------------------------------------------- attachments

    fun folder(noteId: Long) = File(dir, "attachments/$noteId")
    fun fileOf(noteId: Long, a: Attachment) = File(folder(noteId), a.file)

    /** Copies what [uri] points to into the note's folder. Call off the main thread. */
    fun attach(ctx: Context, noteId: Long, uri: Uri, fallbackName: String = "file"): Attachment? = runCatching {
        val cr = ctx.contentResolver
        val shown = runCatching {
            cr.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
        }.getOrNull()?.takeIf { it.isNotBlank() } ?: fallbackName
        val mime = cr.getType(uri) ?: android.webkit.MimeTypeMap.getSingleton()
            .getMimeTypeFromExtension(shown.substringAfterLast('.', "").lowercase()) ?: "application/octet-stream"
        val d = folder(noteId).apply { mkdirs() }
        // Stored as <time>/<cleaned name>: its own folder keeps two files of one name apart, and an app it is
        // opened in sees the real name. The shown name can contain anything, "/" and ".." included.
        val ext = shown.substringAfterLast('.', "").filter { it.isLetterOrDigit() }.take(8)
        var base = shown.substringBeforeLast('.').map { if (it.isISOControl() || it in "/\\:*?\"<>|") '_' else it }
            .joinToString("").trimStart('.', ' ').trimEnd().take(80)
        if (base.isEmpty()) base = "file"
        val sub = File(d, System.currentTimeMillis().toString()).apply { mkdirs() }
        val out = File(sub, base + (if (ext.isNotEmpty()) ".$ext" else ""))
        try {
            cr.openInputStream(uri)!!.use { input -> out.outputStream().use { input.copyTo(it) } }
        } catch (e: Exception) { sub.deleteRecursively(); throw e }
        Attachment("${sub.name}/${out.name}", shown, mime)
    }.getOrNull()

    fun detach(noteId: Long, a: Attachment) {
        val f = fileOf(noteId, a)
        // Its own <time> folder goes with it, a drawing's strokes included (files from before had no folder).
        val own = f.parentFile?.takeIf { it != folder(noteId) }
        if (own != null) own.deleteRecursively() else f.delete()
    }

    /** A drawing keeps its strokes next to its picture, so it can be changed later. */
    fun strokesOf(noteId: Long, a: Attachment) = File(fileOf(noteId, a).parentFile, "drawing.json")
    fun isDrawing(noteId: Long, a: Attachment) = a.file.endsWith("/drawing.png") && strokesOf(noteId, a).exists()

    /** A place for a new drawing in the note's folder: <time>/drawing.png. */
    fun newDrawing(noteId: Long, name: String): Attachment {
        val sub = File(folder(noteId), System.currentTimeMillis().toString()).apply { mkdirs() }
        return Attachment("${sub.name}/drawing.png", name, "image/png")
    }

    /** Removes the files of notes deleted for good. */
    fun dropFiles(noteIds: Collection<Long>) { io.execute { noteIds.forEach { folder(it).deleteRecursively() } } }

    companion object {
        @Volatile private var instance: NoteStore? = null
        fun get(context: Context): NoteStore =
            instance ?: synchronized(this) { instance ?: NoteStore(context.applicationContext).also { instance = it } }
    }
}
