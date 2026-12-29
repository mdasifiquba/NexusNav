package com.example.mycompose.mouse

import com.example.mycompose.mouse.auth.RoutineStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RoutineStoreTest {

    @Test
    fun serializeAndParseRoutinesRoundTrip() {
        val routines = listOf(
            RoutineStore.SavedRoutine("id1", "Morning Check", "Open Gmail and summarize unread emails"),
            RoutineStore.SavedRoutine("id2", "News Search", "Search Google for AI news"),
        )
        val json = RoutineStore.serializeRoutinesJson(routines)
        val parsed = RoutineStore.parseRoutinesJson(json)
        assertEquals(2, parsed.size)
        assertEquals("Morning Check", parsed[0].title)
        assertEquals("Open Gmail and summarize unread emails", parsed[0].instructions)
        assertEquals("id2", parsed[1].id)
    }

    @Test
    fun serializeAndParseRoutinesWithRecordedStepsRoundTrip() {
        val steps = listOf(
            RoutineStore.RecordedStep.OpenApp("Notes"),
            RoutineStore.RecordedStep.TapElement("New Drawing", 500, 820),
            RoutineStore.RecordedStep.DrawStrokes(
                strokes = listOf(listOf(200 to 300, 400 to 300, 400 to 500)),
                smooth = false,
            ),
            RoutineStore.RecordedStep.Wait(350L),
        )
        val routines = listOf(
            RoutineStore.SavedRoutine("demo1", "Box Mimic", "Open Notes -> Draw", steps = steps),
        )
        val json = RoutineStore.serializeRoutinesJson(routines)
        val parsed = RoutineStore.parseRoutinesJson(json)
        assertEquals(1, parsed.size)
        assertEquals(4, parsed[0].steps.size)
        assertEquals(RoutineStore.RecordedStep.OpenApp("Notes"), parsed[0].steps[0])
        assertEquals(RoutineStore.RecordedStep.TapElement("New Drawing", 500, 820), parsed[0].steps[1])
        assertTrue(parsed[0].steps[2] is RoutineStore.RecordedStep.DrawStrokes)
        val drawStep = parsed[0].steps[2] as RoutineStore.RecordedStep.DrawStrokes
        assertEquals(false, drawStep.smooth)
        assertEquals(listOf(200 to 300, 400 to 300, 400 to 500), drawStep.strokes[0])
        assertEquals(RoutineStore.RecordedStep.Wait(350L), parsed[0].steps[3])
    }

    @Test
    fun defaultRoutinesContainBuiltInPresets() {
        val defaults = RoutineStore.defaultRoutines()
        assertTrue(defaults.isNotEmpty())
        assertTrue(defaults.any { it.id == "preset_read_screen" })
    }
}
