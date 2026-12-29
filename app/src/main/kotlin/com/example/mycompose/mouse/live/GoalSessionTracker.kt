package com.example.mycompose.mouse.live

import com.example.mycompose.mouse.accessibility.UiTreeExtractor
import com.example.mycompose.mouse.auth.RoutineStore

/**
 * Tracks multi-step autonomous goal execution across Android apps:
 * detects screen-state transitions, catches stuck/no-op action loops,
 * surfaces recovery hints, and records successful steps for future replay.
 */
class GoalSessionTracker(val goal: String) {

    private var lastSignature: Int? = null
    private var unchangedStreak: Int = 0
    private val historyEntries = mutableListOf<String>()
    private val successfulSteps = mutableListOf<RoutineStore.RecordedStep>()

    fun observePreTurn(snapshot: UiTreeExtractor.Snapshot?): Boolean {
        val sig = snapshot?.stateSignature ?: return true
        val prev = lastSignature
        val changed = prev == null || prev != sig
        unchangedStreak = if (changed) 0 else (unchangedStreak + 1)
        lastSignature = sig
        return changed
    }

    fun recordOutcome(
        call: GeminiLiveProtocol.ToolCallRequest,
        action: GeminiLiveProtocol.ValidatedAction?,
        success: Boolean,
        message: String,
        postSnapshot: UiTreeExtractor.Snapshot?,
    ) {
        val changed = if (postSnapshot != null && lastSignature != null) {
            postSnapshot.stateSignature != lastSignature
        } else {
            true
        }
        val tag = if (success) {
            if (changed) "ok/changed" else "ok/same-screen"
        } else {
            "failed"
        }
        historyEntries.add("${call.name}($tag): ${message.take(120)}")
        if (historyEntries.size > 14) {
            historyEntries.removeAt(0)
        }
        if (success && action != null) {
            toRecordedStep(action)?.let { successfulSteps.add(it) }
        }
    }

    fun recentHistory(): List<String> = historyEntries.toList()

    fun learnedSteps(): List<RoutineStore.RecordedStep> = successfulSteps.toList()

    fun currentUnchangedStreak(): Int = unchangedStreak

    fun buildSteeringHint(snapshot: UiTreeExtractor.Snapshot?): String? {
        val hints = mutableListOf<String>()
        if (unchangedStreak >= 2) {
            hints.add(
                "STUCK RECOVERY: Screen did not change for $unchangedStreak steps. " +
                    "Do NOT repeat the same tap; try scroll(down/up), find_and_tap, a different element, or press_key(back).",
            )
        }
        if (snapshot != null && hasDialogPrompt(snapshot)) {
            hints.add("NOTE: A dialog/permission/popup button appears visible on screen.")
        }
        return hints.takeIf { it.isNotEmpty() }?.joinToString(" ")
    }

    private fun hasDialogPrompt(snapshot: UiTreeExtractor.Snapshot): Boolean {
        val dialogLabels = setOf("allow", "deny", "not now", "skip", "later", "cancel", "ok", "accept", "continue")
        return snapshot.elements.any { el ->
            el.clickable && el.label.trim().lowercase() in dialogLabels
        }
    }

    private fun toRecordedStep(action: GeminiLiveProtocol.ValidatedAction): RoutineStore.RecordedStep? =
        when (action) {
            is GeminiLiveProtocol.ValidatedAction.OpenApp -> RoutineStore.RecordedStep.OpenApp(action.appName)
            is GeminiLiveProtocol.ValidatedAction.Tap -> RoutineStore.RecordedStep.Tap(action.x, action.y)
            is GeminiLiveProtocol.ValidatedAction.Swipe -> RoutineStore.RecordedStep.Swipe(
                action.fromX, action.fromY, action.toX, action.toY, action.durationMs,
            )
            is GeminiLiveProtocol.ValidatedAction.TypeText -> RoutineStore.RecordedStep.TypeText(action.text, action.submit)
            is GeminiLiveProtocol.ValidatedAction.PressKey -> RoutineStore.RecordedStep.PressKey(action.key)
            is GeminiLiveProtocol.ValidatedAction.DrawStrokes -> RoutineStore.RecordedStep.DrawStrokes(action.strokes, action.smooth)
            else -> null
        }
}
