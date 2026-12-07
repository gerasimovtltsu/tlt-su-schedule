package ru.tltsu.schedule.data.remote

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale

internal data class DirectoryEntry(val id: Int, val name: String, val type: String)
internal object DirectoryApi {
    private const val BASE = "https://its.tltsu.ru/api"
    private const val TTL = 86400000L
    private fun get(path: String): String {
        val c = URL(BASE + path).openConnection() as HttpURLConnection
        c.connectTimeout = 12000
        c.readTimeout = 15000
        c.setRequestProperty("Accept", "application/json")
        try {
            check(c.responseCode == 200) { "HTTP " + c.responseCode }
            return c.inputStream.bufferedReader().use { it.readText() }
        } finally { c.disconnect() }
    }
    fun parse(raw: String): List<DirectoryEntry> {
        val a = JSONArray(raw)
        return (0 until a.length()).mapNotNull { i ->
            val x = a.optJSONObject(i) ?: return@mapNotNull null
            val id = x.optInt("id")
            val name = x.optString("name")
            val type = x.optString("type")
            if (id > 0 && name.isNotBlank() && type in listOf("teacher","group","classroom"))
                DirectoryEntry(id, name, type) else null
        }.distinctBy { it.type to it.id }.sortedBy { it.name.lowercase(Locale.ROOT) }
    }
    fun cached(context: Context): List<DirectoryEntry> = runCatching {
        parse(context.getSharedPreferences("directory", Context.MODE_PRIVATE).getString("raw", "[]") ?: "[]")
    }.getOrDefault(emptyList())
    fun load(context: Context, force: Boolean = false): List<DirectoryEntry> {
        val prefs = context.getSharedPreferences("directory", Context.MODE_PRIVATE)
        val old = cached(context)
        val age = System.currentTimeMillis() - prefs.getLong("updated",0)
        if (!force && old.isNotEmpty() && age in 0 until TTL) return old
        val raw = get("/search?name=")
        val entries = parse(raw)
        check(entries.isNotEmpty()) { "Empty directory" }
        prefs.edit().putString("raw",raw).putLong("updated",System.currentTimeMillis()).apply()
        return entries
    }
    fun entryDetails(entry: DirectoryEntry): String = when (entry.type) {
        "teacher" -> teacherDepartment(entry.id)
        "group" -> JSONObject(get("/groups/${entry.id}")).let { x ->
            detail(x.optJSONObject("institute")?.optString("name"), x.optString("course"))
        }
        "classroom" -> JSONObject(get("/classrooms/${entry.id}")).let { x ->
            detail(x.optJSONObject("building")?.optString("name")?.let { "Корпус $it" }, x.optString("floor"))
        }
        else -> ""
    }
    private fun detail(vararg values: String?): String = values.filterNotNull().filter { it.isNotBlank() && it != "null" }.distinct().joinToString(" · ")
    fun teacherDepartment(id: Int): String {
        val d = JSONObject(get("/teachers/$id")).optJSONObject("department") ?: return ""
        return listOf(d.optJSONObject("institute")?.optString("name").orEmpty(), d.optString("name"))
            .filter { it.isNotBlank() && it != "null" }.distinct().joinToString(" · ")
    }
}
