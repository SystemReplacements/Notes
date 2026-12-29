package org.sysreplace.notes

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

data class Note(val id: Long, val title: String, val body: String, val updated: Long, val pinned: Boolean = false)

/** Notes live in one JSON file in the app's private storage. Nothing leaves the phone. */
class NoteStore(context: Context) {
    private val file = File(context.filesDir, "notes.json")

    fun load(): List<Note> = runCatching {
        val arr = JSONArray(file.readText())
        List(arr.length()) { i ->
            val o = arr.getJSONObject(i)
            Note(o.getLong("id"), o.optString("title"), o.optString("body"), o.getLong("updated"), o.optBoolean("pinned"))
        }
    }.getOrDefault(emptyList())

    fun save(notes: List<Note>) {
        val arr = JSONArray()
        notes.forEach {
            arr.put(JSONObject().put("id", it.id).put("title", it.title).put("body", it.body).put("updated", it.updated).put("pinned", it.pinned))
        }
        val tmp = File(file.path + ".tmp")
        tmp.writeText(arr.toString())
        tmp.renameTo(file)
    }
}
