package org.sysreplace.notes

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** [order] is the position for "Sort by: manual" (smaller first); 0 for notes never moved. */
data class Note(val id: Long, val title: String, val body: String, val updated: Long, val pinned: Boolean = false, val order: Long = 0)

/** Notes live in one JSON file in the app's private storage. Nothing leaves the phone. */
class NoteStore(context: Context) {
    private val file = File(context.filesDir, "notes.json")

    fun load(): List<Note> = runCatching {
        val arr = JSONArray(file.readText())
        List(arr.length()) { i ->
            val o = arr.getJSONObject(i)
            Note(o.getLong("id"), o.optString("title"), o.optString("body"), o.getLong("updated"), o.optBoolean("pinned"), o.optLong("order"))
        }
    }.getOrDefault(emptyList())

    private val io = java.util.concurrent.Executors.newSingleThreadExecutor()
    private val pending = java.util.concurrent.atomic.AtomicReference<List<Note>?>(null)

    /**
     * Saves in the background (the editor saves on every keystroke). Writes run one at a time, and a
     * write that a newer list overtook is skipped, so only the latest list is written.
     */
    fun save(notes: List<Note>) {
        pending.set(notes)
        io.execute {
            val list = pending.getAndSet(null) ?: return@execute
            val arr = JSONArray()
            list.forEach {
                arr.put(JSONObject().put("id", it.id).put("title", it.title).put("body", it.body).put("updated", it.updated).put("pinned", it.pinned).put("order", it.order))
            }
            runCatching {
                val tmp = File(file.path + ".tmp")
                tmp.writeText(arr.toString())
                tmp.renameTo(file)
            }
        }
    }
}
