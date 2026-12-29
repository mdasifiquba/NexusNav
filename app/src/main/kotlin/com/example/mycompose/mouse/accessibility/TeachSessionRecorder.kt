package com.example.mycompose.mouse.accessibility

import com.example.mycompose.mouse.auth.RoutineStore
import com.example.mycompose.mouse.live.GeminiLiveProtocol

/**
 * Records user demonstrations (both direct finger strokes from Teach Pad / See & Trace
 * and UI navigation steps observed via Accessibility events) into replayable
 * [RoutineStore.RecordedStep] sequences so NexusNav can mimic and repeat taught tasks.
 */
class TeachSessionRecorder(
    private val clockMs: () -> Long = { System.currentTimeMillis() },
) {
    @Volatile
    var isRecording: Boolean = false
        private set

    @Volatile
    var currentTitle: String = "Learned Task"
        private set

    private var startedAtMs: Long = 0L
    private var lastEventAtMs: Long = 0L
    private var lastPackage: String? = null
    private val steps = mutableListOf<RoutineStore.RecordedStep>()

    @Synchronized
    fun start(title: String? = null) {
        steps.clear()
        isRecording = true
        currentTitle = title?.trim()?.takeIf { it.isNotEmpty() }?.take(60) ?: "Learned Task"
        val now = clockMs()
        startedAtMs = now
        lastEventAtMs = now
        lastPackage = null
    }

    @Synchronized
    fun recordAppSwitch(packageName: String?, appLabel: String?) {
        if (!isRecording || packageName.isNullOrBlank()) return
        if (packageName == lastPackage) return
        lastPackage = packageName
        val label = appLabel?.trim()?.takeIf { it.isNotEmpty() } ?: packageName
        appendWaitIfNeeded()
        steps.add(RoutineStore.RecordedStep.OpenApp(label))
    }

    @Synchronized
    fun recordUiTap(label: String?, normX: Int, normY: Int) {
        if (!isRecording) return
        if (normX !in 0..GeminiLiveProtocol.NORMALIZED_MAX || normY !in 0..GeminiLiveProtocol.NORMALIZED_MAX) return
        appendWaitIfNeeded()
        val cleanLabel = label?.trim().orEmpty().take(60)
        if (cleanLabel.isNotEmpty()) {
            steps.add(RoutineStore.RecordedStep.TapElement(cleanLabel, normX, normY))
        } else {
            steps.add(RoutineStore.RecordedStep.Tap(normX, normY))
        }
    }

    @Synchronized
    fun recordTextTyped(text: String, submit: Boolean = false) {
        if (!isRecording || text.isBlank()) return
        appendWaitIfNeeded()
        steps.add(RoutineStore.RecordedStep.TypeText(text.take(400), submit))
    }

    @Synchronized
    fun recordStrokes(strokes: List<List<Pair<Int, Int>>>, smooth: Boolean = true) {
        if (!isRecording || strokes.isEmpty()) return
        val filtered = strokes.mapNotNull { stroke ->
            val clean = stroke.filter { (x, y) ->
                x in 0..GeminiLiveProtocol.NORMALIZED_MAX && y in 0..GeminiLiveProtocol.NORMALIZED_MAX
            }
            clean.takeIf { it.size >= 2 }
        }
        if (filtered.isEmpty()) return
        appendWaitIfNeeded(maxWaitMs = 600L)
        steps.add(RoutineStore.RecordedStep.DrawStrokes(filtered, smooth))
    }

    @Synchronized
    fun recordSwipe(fromX: Int, fromY: Int, toX: Int, toY: Int, durationMs: Long) {
        if (!isRecording) return
        appendWaitIfNeeded()
        steps.add(
            RoutineStore.RecordedStep.Swipe(
                fromX = fromX.coerceIn(0, GeminiLiveProtocol.NORMALIZED_MAX),
                fromY = fromY.coerceIn(0, GeminiLiveProtocol.NORMALIZED_MAX),
                toX = toX.coerceIn(0, GeminiLiveProtocol.NORMALIZED_MAX),
                toY = toY.coerceIn(0, GeminiLiveProtocol.NORMALIZED_MAX),
                durationMs = durationMs.coerceIn(40L, 2500L),
            ),
        )
    }

    @Synchronized
    fun stepCount(): Int = steps.size

    @Synchronized
    fun finish(overrideTitle: String? = null): Pair<String, List<RoutineStore.RecordedStep>> {
        isRecording = false
        val finalTitle = overrideTitle?.trim()?.takeIf { it.isNotEmpty() }?.take(60) ?: currentTitle
        val snapshot = compactSteps(steps)
        steps.clear()
        return finalTitle to snapshot
    }

    @Synchronized
    fun cancel() {
        isRecording = false
        steps.clear()
    }

    private fun appendWaitIfNeeded(maxWaitMs: Long = 1200L) {
        val now = clockMs()
        val delta = now - lastEventAtMs
        lastEventAtMs = now
        if (steps.isNotEmpty() && delta >= 350L) {
            steps.add(RoutineStore.RecordedStep.Wait(delta.coerceIn(200L, maxWaitMs)))
        }
    }

    companion object {
        fun summarizeSteps(steps: List<RoutineStore.RecordedStep>): String {
            if (steps.isEmpty()) return "Recorded demonstration (no steps)."
            return steps.take(10).joinToString(" -> ") { step ->
                when (step) {
                    is RoutineStore.RecordedStep.OpenApp -> "Open ${step.appName}"
                    is RoutineStore.RecordedStep.TapElement -> "Tap '${step.label}'"
                    is RoutineStore.RecordedStep.Tap -> "Tap (${step.x},${step.y})"
                    is RoutineStore.RecordedStep.Swipe -> "Swipe (${step.fromX},${step.fromY})->(${step.toX},${step.toY})"
                    is RoutineStore.RecordedStep.DrawStrokes -> "Draw ${step.strokes.size} stroke(s)"
                    is RoutineStore.RecordedStep.TypeText -> "Type '${step.text.take(24)}'"
                    is RoutineStore.RecordedStep.PressKey -> "Press ${step.key}"
                    is RoutineStore.RecordedStep.Wait -> "Wait ${step.durationMs}ms"
                }
            }
        }

        private fun compactSteps(raw: List<RoutineStore.RecordedStep>): List<RoutineStore.RecordedStep> {
            val out = mutableListOf<RoutineStore.RecordedStep>()
            for (step in raw) {
                if (step is RoutineStore.RecordedStep.Wait && out.lastOrNull() is RoutineStore.RecordedStep.Wait) {
                    continue
                }
                // Merge consecutive DrawStrokes into a single DrawStrokes batch when smooth flags match
                val prev = out.lastOrNull()
                if (step is RoutineStore.RecordedStep.DrawStrokes &&
                    prev is RoutineStore.RecordedStep.DrawStrokes &&
                    prev.smooth == step.smooth &&
                    prev.strokes.size + step.strokes.size <= 52
                ) {
                    out[out.lastIndex] = prev.copy(strokes = prev.strokes + step.strokes)
                } else {
                    out.add(step)
                }
            }
            // Drop trailing Wait
            while (out.lastOrNull() is RoutineStore.RecordedStep.Wait) {
                out.removeAt(out.lastIndex)
            }
            return out
        }
    }
}
