package org.sysreplace.notes

import android.content.Context
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** [order] is the position for "Sort by: manual" (smaller first); 0 for notes never moved. */
data class Note(val id: Long, val title: String, val body: String, val updated: Long, val pinned: Boolean = false, val order: Long = 0)

/**
 * Notes live in one JSON file in the app's private storage, kept out of cloud backups.
 * One store per process: a rotated or recreated screen keeps the same list and the same writer.
 */
class NoteStore private constructor(context: Context) {
    private val dir = context.filesDir
    // AtomicFile writes a new copy, syncs it to disk and only then replaces the old one, so a crash or a
    // dead battery mid-save leaves the previous notes, never a half-written file.
    private val file = AtomicFile(File(dir, "notes.json"))
    @Volatile private var cached: List<Note>? = null

    @Synchronized
    fun load(): List<Note> {
        cached?.let { return it }
        val base = file.baseFile
        if (!base.exists() && !File(base.path + ".new").exists() && !File(base.path + ".bak").exists()) return emptyList<Note>().also { cached = it }
        val text = runCatching { String(file.readFully()) }.getOrNull()
        val arr = text?.let { runCatching { JSONArray(it) }.getOrNull() }
        if (arr == null) {
            // Unreadable: keep a copy before anything is saved over it, so no note is lost for good.
            runCatching { base.copyTo(File(dir, "notes.json.bad"), overwrite = true) }
            return emptyList<Note>().also { cached = it }
        }
        // A damaged entry is skipped on its own; the rest still open.
        val list = (0 until arr.length()).mapNotNull { i ->
            runCatching {
                val o = arr.getJSONObject(i)
                Note(o.getLong("id"), o.optString("title"), o.optString("body"), o.optLong("updated"), o.optBoolean("pinned"), o.optLong("order"))
            }.getOrNull()
        }
        if (list.size < arr.length()) runCatching { base.copyTo(File(dir, "notes.json.bad"), overwrite = true) }
        cached = list
        return list
    }

    private val io = java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "notes-save").apply { isDaemon = true } }
    private val pending = java.util.concurrent.atomic.AtomicReference<List<Note>?>(null)

    /**
     * Saves in the background (the editor saves on every keystroke). Writes run one at a time, and a
     * write that a newer list overtook is skipped, so only the latest list is written.
     */
    fun save(notes: List<Note>) {
        cached = notes
        pending.set(notes)
        io.execute {
            val list = pending.getAndSet(null) ?: return@execute
            val arr = JSONArray()
            list.forEach {
                arr.put(JSONObject().put("id", it.id).put("title", it.title).put("body", it.body).put("updated", it.updated).put("pinned", it.pinned).put("order", it.order))
            }
            val out = runCatching { file.startWrite() }.getOrNull() ?: return@execute
            try {
                out.write(arr.toString().toByteArray())
                file.finishWrite(out)
            } catch (e: Exception) {
                file.failWrite(out)
            }
        }
    }

    companion object {
        @Volatile private var instance: NoteStore? = null
        fun get(context: Context): NoteStore =
            instance ?: synchronized(this) { instance ?: NoteStore(context.applicationContext).also { instance = it } }
    }
}
