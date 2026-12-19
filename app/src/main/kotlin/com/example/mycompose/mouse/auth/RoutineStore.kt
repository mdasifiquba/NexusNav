package com.example.mycompose.mouse.auth

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/**
 * Persists user-created custom workflows/routines and personal preferences locally
 * so NexusNav can execute multi-step saved tasks on tap or voice trigger.
 */
class RoutineStore(context: Context) {

    data class SavedRoutine(
        val id: String,
        val title: String,
        val instructions: String,
    )

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun listRoutines(): List<SavedRoutine> {
        val raw = prefs.getString(KEY_ROUTINES, null)
        if (raw == null) {
            return defaultRoutines().also { saveAll(it) }
        }
        return parseRoutinesJson(raw)
    }

    fun saveRoutine(title: String, instructions: String, existingId: String? = null): SavedRoutine {
        val cleanTitle = title.trim().take(60)
        val cleanInstructions = instructions.trim().take(1000)
        val current = listRoutines().toMutableList()
        val id = existingId?.takeIf { it.isNotBlank() } ?: UUID.randomUUID().toString()
        val item = SavedRoutine(id = id, title = cleanTitle, instructions = cleanInstructions)
        val idx = current.indexOfFirst { it.id == id }
        if (idx >= 0) {
            current[idx] = item
        } else {
            current.add(0, item)
        }
        saveAll(current)
        return item
    }

    fun deleteRoutine(id: String) {
        val filtered = listRoutines().filterNot { it.id == id }
        saveAll(filtered)
    }

    fun getMemoryNotes(): String = prefs.getString(KEY_MEMORY_NOTES, "").orEmpty()

    fun saveMemoryNotes(notes: String) {
        prefs.edit().putString(KEY_MEMORY_NOTES, notes.trim().take(1500)).apply()
    }

    private fun saveAll(routines: List<SavedRoutine>) {
        prefs.edit().putString(KEY_ROUTINES, serializeRoutinesJson(routines)).apply()
    }

    companion object {
        private const val PREFS_NAME = "nexusnav_routines"
        private const val KEY_ROUTINES = "routines_json"
        private const val KEY_MEMORY_NOTES = "memory_notes"

        fun defaultRoutines(): List<SavedRoutine> = listOf(
            SavedRoutine(
                id = "preset_search",
                title = "Quick Web Lookup",
                instructions = "Ask what topic I want, search Google directly using google_search, open the top useful result, and summarize key points briefly.",
            ),
            SavedRoutine(
                id = "preset_read_screen",
                title = "Read & Summarize Screen",
                instructions = "Call read_screen_text on whatever app is open and explain or translate the key content clearly in my language.",
            ),
        )

        fun serializeRoutinesJson(routines: List<SavedRoutine>): String {
            val arr = JSONArray()
            for (r in routines) {
                arr.put(
                    JSONObject()
                        .put("id", r.id)
                        .put("title", r.title)
                        .put("instructions", r.instructions),
                )
            }
            return arr.toString()
        }

        fun parseRoutinesJson(raw: String): List<SavedRoutine> {
            val arr = runCatching { JSONArray(raw) }.getOrNull() ?: return emptyList()
            val list = mutableListOf<SavedRoutine>()
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val id = obj.optString("id")
                val title = obj.optString("title")
                val instructions = obj.optString("instructions")
                if (id.isNotBlank() && title.isNotBlank() && instructions.isNotBlank()) {
                    list.add(SavedRoutine(id = id, title = title, instructions = instructions))
                }
            }
            return list
        }
    }
}
