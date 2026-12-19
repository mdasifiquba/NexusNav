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
    fun defaultRoutinesContainBuiltInPresets() {
        val defaults = RoutineStore.defaultRoutines()
        assertTrue(defaults.isNotEmpty())
        assertTrue(defaults.any { it.id == "preset_read_screen" })
    }
}
