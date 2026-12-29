package com.example.mycompose.mouse.auth

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/**
 * Persists user-created custom workflows/routines, learned visual/stroke demonstrations,
 * and personal preferences locally so NexusNav can execute or mimic multi-step saved tasks
 * on tap or voice trigger.
 */
class RoutineStore(context: Context) {

    sealed class RecordedStep {
        data class Tap(val x: Int, val y: Int) : RecordedStep()
        data class Swipe(
            val fromX: Int,
            val fromY: Int,
            val toX: Int,
            val toY: Int,
            val durationMs: Long,
        ) : RecordedStep()
        data class DrawStrokes(
            val strokes: List<List<Pair<Int, Int>>>,
            val smooth: Boolean = true,
        ) : RecordedStep()
        data class TapElement(val label: String, val x: Int, val y: Int) : RecordedStep()
        data class TypeText(val text: String, val submit: Boolean = false) : RecordedStep()
        data class OpenApp(val appName: String) : RecordedStep()
        data class PressKey(val key: String) : RecordedStep()
        data class Wait(val durationMs: Long) : RecordedStep()
    }

    data class SavedRoutine(
        val id: String,
        val title: String,
        val instructions: String,
        val steps: List<RecordedStep> = emptyList(),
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

    fun findRoutineByName(query: String): SavedRoutine? {
        val q = query.trim().lowercase()
        if (q.isEmpty()) return null
        val routines = listRoutines()
        return routines.firstOrNull { it.id.equals(q, ignoreCase = true) }
            ?: routines.firstOrNull { it.title.trim().equals(q, ignoreCase = true) }
            ?: routines.firstOrNull { it.title.trim().lowercase().startsWith(q) }
            ?: routines.firstOrNull { it.title.trim().lowercase().contains(q) }
            ?: routines.firstOrNull { q.contains(it.title.trim().lowercase()) && it.title.trim().length >= 3 }
    }

    fun saveRoutine(
        title: String,
        instructions: String,
        existingId: String? = null,
        steps: List<RecordedStep> = emptyList(),
    ): SavedRoutine {
        val cleanTitle = title.trim().take(60)
        val cleanInstructions = instructions.trim().take(1000)
        val current = listRoutines().toMutableList()
        val id = existingId?.takeIf { it.isNotBlank() } ?: UUID.randomUUID().toString()
        val item = SavedRoutine(
            id = id,
            title = cleanTitle,
            instructions = cleanInstructions,
            steps = steps,
        )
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
                val obj = JSONObject()
                    .put("id", r.id)
                    .put("title", r.title)
                    .put("instructions", r.instructions)
                if (r.steps.isNotEmpty()) {
                    obj.put("steps", serializeSteps(r.steps))
                }
                arr.put(obj)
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
                    val steps = obj.optJSONArray("steps")?.let(::parseSteps).orEmpty()
                    list.add(SavedRoutine(id = id, title = title, instructions = instructions, steps = steps))
                }
            }
            return list
        }

        private fun serializeSteps(steps: List<RecordedStep>): JSONArray {
            val arr = JSONArray()
            for (step in steps) {
                val obj = when (step) {
                    is RecordedStep.Tap -> JSONObject()
                        .put("type", "tap")
                        .put("x", step.x)
                        .put("y", step.y)
                    is RecordedStep.Swipe -> JSONObject()
                        .put("type", "swipe")
                        .put("from_x", step.fromX)
                        .put("from_y", step.fromY)
                        .put("to_x", step.toX)
                        .put("to_y", step.toY)
                        .put("duration_ms", step.durationMs)
                    is RecordedStep.DrawStrokes -> {
                        val strokesArr = JSONArray()
                        for (stroke in step.strokes) {
                            val ptsArr = JSONArray()
                            for ((px, py) in stroke) {
                                ptsArr.put(JSONArray().put(px).put(py))
                            }
                            strokesArr.put(ptsArr)
                        }
                        JSONObject()
                            .put("type", "draw_strokes")
                            .put("smooth", step.smooth)
                            .put("strokes", strokesArr)
                    }
                    is RecordedStep.TapElement -> JSONObject()
                        .put("type", "tap_element")
                        .put("label", step.label)
                        .put("x", step.x)
                        .put("y", step.y)
                    is RecordedStep.TypeText -> JSONObject()
                        .put("type", "type_text")
                        .put("text", step.text)
                        .put("submit", step.submit)
                    is RecordedStep.OpenApp -> JSONObject()
                        .put("type", "open_app")
                        .put("app", step.appName)
                    is RecordedStep.PressKey -> JSONObject()
                        .put("type", "press_key")
                        .put("key", step.key)
                    is RecordedStep.Wait -> JSONObject()
                        .put("type", "wait")
                        .put("duration_ms", step.durationMs)
                }
                arr.put(obj)
            }
            return arr
        }

        private fun parseSteps(arr: JSONArray): List<RecordedStep> {
            val out = mutableListOf<RecordedStep>()
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val step: RecordedStep? = when (obj.optString("type")) {
                    "tap" -> RecordedStep.Tap(obj.optInt("x"), obj.optInt("y"))
                    "swipe" -> RecordedStep.Swipe(
                        fromX = obj.optInt("from_x"),
                        fromY = obj.optInt("from_y"),
                        toX = obj.optInt("to_x"),
                        toY = obj.optInt("to_y"),
                        durationMs = obj.optLong("duration_ms", 200L).coerceIn(40L, 2500L),
                    )
                    "draw_strokes" -> {
                        val rawStrokes = obj.optJSONArray("strokes") ?: continue
                        val parsedStrokes = mutableListOf<List<Pair<Int, Int>>>()
                        for (s in 0 until rawStrokes.length()) {
                            val rawPts = rawStrokes.optJSONArray(s) ?: continue
                            val pts = mutableListOf<Pair<Int, Int>>()
                            for (p in 0 until rawPts.length()) {
                                val pair = rawPts.optJSONArray(p) ?: continue
                                if (pair.length() >= 2) {
                                    pts.add(pair.optInt(0) to pair.optInt(1))
                                }
                            }
                            if (pts.size >= 2) parsedStrokes.add(pts)
                        }
                        if (parsedStrokes.isEmpty()) null
                        else RecordedStep.DrawStrokes(parsedStrokes, obj.optBoolean("smooth", true))
                    }
                    "tap_element" -> RecordedStep.TapElement(
                        label = obj.optString("label"),
                        x = obj.optInt("x"),
                        y = obj.optInt("y"),
                    )
                    "type_text" -> RecordedStep.TypeText(
                        text = obj.optString("text"),
                        submit = obj.optBoolean("submit", false),
                    )
                    "open_app" -> obj.optString("app").takeIf { it.isNotBlank() }?.let { RecordedStep.OpenApp(it) }
                    "press_key" -> obj.optString("key").takeIf { it.isNotBlank() }?.let { RecordedStep.PressKey(it) }
                    "wait" -> RecordedStep.Wait(obj.optLong("duration_ms", 250L).coerceIn(40L, 2500L))
                    else -> null
                }
                if (step != null) out.add(step)
            }
            return out
        }
    }
}
