package com.example.mycompose.mouse.accessibility

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.accessibilityservice.GestureDescription.StrokeDescription
import android.app.SearchManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.graphics.Path
import android.graphics.PathMeasure
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.KeyEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.inputmethod.EditorInfo
import com.example.mycompose.mouse.auth.RoutineStore
import com.example.mycompose.mouse.live.GeminiLiveProtocol

/**
 * Executes validated Gemini Live tool calls sequentially while respecting [SafetyGuard]
 * and using [UiTreeExtractor] for exact element targeting, direct app launching, and reliable search.
 */
class GestureExecutor(
    private val service: AccessibilityService,
    private val tracker: WindowTracker,
    private val safetyGuard: SafetyGuard,
    private val overlayManager: OverlayManager,
    private val uiTreeExtractor: UiTreeExtractor,
) {
    private data class CachedApp(
        val label: String,
        val lowerLabel: String,
        val packageName: String,
    )

    @Volatile
    private var cachedApps: List<CachedApp>? = null

    @Volatile
    private var autoScrollActive = false
    private var autoScrollRunnable: Runnable? = null
    private var autoScrollToken = 0L
    private var autoScrollPackage: String? = null

    @Volatile
    private var executionToken = 0L

    private val main = Handler(Looper.getMainLooper())

    fun cancelOngoingExecution() {
        executionToken++
        stopAutoScroll()
    }

    fun installedAppLabels(): List<String> =
        (cachedApps ?: queryInstalledLauncherApps().also { cachedApps = it }).map { it.label }

    fun resolveAppLabelForPackage(packageName: String?): String? {
        if (packageName.isNullOrBlank()) return null
        val apps = cachedApps ?: queryInstalledLauncherApps().also { cachedApps = it }
        return apps.firstOrNull { it.packageName == packageName }?.label
    }

    fun executeStrokeSpecsAsync(
        specs: List<ShapeGenerator.StrokeSpec>,
        pauseBetweenMs: Long = 55L,
        expectedGen: Long? = null,
        onComplete: (ExecutionResult) -> Unit,
    ) {
        main.post {
            refreshTargetAndBounds()
            if (!safetyGuard.isGenerationValid(expectedGen)) {
                onComplete(ExecutionResult(false, "Rejected stale drawing strokes"))
            } else {
                executeStrokeSpecs(
                    specs = specs,
                    strokeDurationMs = null,
                    pauseBetweenMs = pauseBetweenMs,
                    expectedGen = expectedGen,
                    onComplete = onComplete,
                )
            }
        }
    }

    fun executeRecordedStepsAsync(
        steps: List<RoutineStore.RecordedStep>,
        onComplete: (ExecutionResult) -> Unit,
    ) {
        if (steps.isEmpty()) {
            onComplete(ExecutionResult(false, "No recorded steps to replay"))
            return
        }
        val token = executionToken
        fun runNext(idx: Int) {
            if (token != executionToken) {
                onComplete(ExecutionResult(false, "Mimic replay interrupted at step $idx"))
                return
            }
            if (idx >= steps.size) {
                onComplete(ExecutionResult(true, "Mimicked ${steps.size} step(s)"))
                return
            }
            val step = steps[idx]
            when (step) {
                is RoutineStore.RecordedStep.Wait -> {
                    main.postDelayed({ runNext(idx + 1) }, step.durationMs)
                }
                is RoutineStore.RecordedStep.DrawStrokes -> {
                    executeStrokeSpecsAsync(
                        specs = step.strokes.map { ShapeGenerator.StrokeSpec(it, step.smooth) },
                        pauseBetweenMs = 55L,
                        expectedGen = null,
                    ) { res ->
                        if (!res.success) onComplete(res) else runNext(idx + 1)
                    }
                }
                is RoutineStore.RecordedStep.Tap -> {
                    execute(GeminiLiveProtocol.ValidatedAction.Tap(step.x, step.y, null, fast = true)) { res ->
                        if (!res.success) onComplete(res) else runNext(idx + 1)
                    }
                }
                is RoutineStore.RecordedStep.TapElement -> {
                    val snapshot = uiTreeExtractor.capture(service, safetyGuard.screenWidth, safetyGuard.screenHeight)
                    val matched = snapshot.findBestMatch(step.label)
                    val tapAction = if (matched != null) {
                        GeminiLiveProtocol.ValidatedAction.Tap(matched.normX, matched.normY, null, fast = false)
                    } else {
                        GeminiLiveProtocol.ValidatedAction.Tap(step.x, step.y, null, fast = false)
                    }
                    execute(tapAction) { res ->
                        if (!res.success) onComplete(res) else main.postDelayed({ runNext(idx + 1) }, 180L)
                    }
                }
                is RoutineStore.RecordedStep.Swipe -> {
                    execute(
                        GeminiLiveProtocol.ValidatedAction.Swipe(
                            step.fromX,
                            step.fromY,
                            step.toX,
                            step.toY,
                            step.durationMs,
                            null,
                            fast = false,
                        ),
                    ) { res ->
                        if (!res.success) onComplete(res) else runNext(idx + 1)
                    }
                }
                is RoutineStore.RecordedStep.TypeText -> {
                    execute(GeminiLiveProtocol.ValidatedAction.TypeText(step.text, step.submit, null, null)) { res ->
                        if (!res.success) onComplete(res) else runNext(idx + 1)
                    }
                }
                is RoutineStore.RecordedStep.OpenApp -> {
                    execute(GeminiLiveProtocol.ValidatedAction.OpenApp(step.appName)) { res ->
                        if (!res.success) onComplete(res) else main.postDelayed({ runNext(idx + 1) }, 450L)
                    }
                }
                is RoutineStore.RecordedStep.PressKey -> {
                    execute(GeminiLiveProtocol.ValidatedAction.PressKey(step.key, null)) { res ->
                        if (!res.success) onComplete(res) else main.postDelayed({ runNext(idx + 1) }, 180L)
                    }
                }
            }
        }
        main.post {
            refreshTargetAndBounds()
            runNext(0)
        }
    }

    fun stopAutoScroll() {
        autoScrollActive = false
        autoScrollToken++
        main.post { stopAutoScrollInternal() }
    }

    private fun stopAutoScrollInternal() {
        autoScrollActive = false
        autoScrollToken++
        autoScrollPackage = null
        autoScrollRunnable?.let { main.removeCallbacks(it) }
        autoScrollRunnable = null
    }

    fun warmAppCache() {
        cachedApps = queryInstalledLauncherApps()
    }

    private fun queryInstalledLauncherApps(): List<CachedApp> {
        val pm = service.packageManager
        val launcherIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        return runCatching {
            pm.queryIntentActivities(launcherIntent, 0)
                .filter { it.activityInfo.packageName != service.packageName }
                .map { info ->
                    val label = info.loadLabel(pm).toString().trim()
                    CachedApp(
                        label = label,
                        lowerLabel = label.lowercase(),
                        packageName = info.activityInfo.packageName,
                    )
                }
        }.getOrDefault(emptyList())
    }

    data class ExecutionResult(
        val success: Boolean,
        val message: String,
    )

    fun captureUiSummary(maxItems: Int = 22): String {
        val snapshot = uiTreeExtractor.capture(service, safetyGuard.screenWidth, safetyGuard.screenHeight)
        return snapshot.toCompactSummary(maxItems = maxItems)
    }

    fun captureUiSnapshot(): UiTreeExtractor.Snapshot =
        uiTreeExtractor.capture(service, safetyGuard.screenWidth, safetyGuard.screenHeight)

    fun execute(
        action: GeminiLiveProtocol.ValidatedAction,
        onComplete: (ExecutionResult) -> Unit,
    ) {
        main.post {
            if (action !is GeminiLiveProtocol.ValidatedAction.StartAutoScroll) {
                stopAutoScrollInternal()
            }
            refreshTargetAndBounds()
            executeOnMain(action, onComplete)
        }
    }

    private fun refreshTargetAndBounds() {
        val bounds = tracker.currentScreenBounds()
        safetyGuard.updateScreenSize(bounds.width(), bounds.height())
        val target = tracker.currentTarget()
        safetyGuard.updateTarget(
            safe = target != null,
            windowId = target?.windowId ?: -1,
            packageName = target?.packageName,
        )
    }

    private fun executeOnMain(
        action: GeminiLiveProtocol.ValidatedAction,
        onComplete: (ExecutionResult) -> Unit,
    ) {
        when (action) {
            is GeminiLiveProtocol.ValidatedAction.ClearAnnotations -> {
                overlayManager.clearAnnotations()
                onComplete(ExecutionResult(true, "Cleared annotations"))
            }

            is GeminiLiveProtocol.ValidatedAction.DrawAnnotation -> {
                overlayManager.drawAnnotation(action)
                onComplete(ExecutionResult(true, "Annotation drawn"))
            }

            is GeminiLiveProtocol.ValidatedAction.EndSession -> {
                onComplete(ExecutionResult(true, action.reason))
            }

            is GeminiLiveProtocol.ValidatedAction.GetScreenElements -> {
                val snapshot = uiTreeExtractor.capture(service, safetyGuard.screenWidth, safetyGuard.screenHeight)
                onComplete(ExecutionResult(true, snapshot.toCompactSummary()))
            }

            is GeminiLiveProtocol.ValidatedAction.ReadScreenText -> {
                val text = uiTreeExtractor.extractReadableText(service)
                onComplete(ExecutionResult(true, text))
            }

            is GeminiLiveProtocol.ValidatedAction.FindAndTap -> {
                if (!safetyGuard.isGenerationValid(action.generation)) {
                    return onComplete(ExecutionResult(false, "Rejected stale find_and_tap"))
                }
                findAndTapWithScroll(
                    query = action.text,
                    remainingScrolls = action.maxScrolls,
                    expectedGen = safetyGuard.captureGeneration(),
                    onComplete = onComplete,
                )
            }

            is GeminiLiveProtocol.ValidatedAction.OpenApp -> {
                val snap = uiTreeExtractor.capture(service, safetyGuard.screenWidth, safetyGuard.screenHeight)
                val visibleIcon = snap.elements.firstOrNull {
                    it.clickable && it.label.trim().equals(action.appName.trim(), ignoreCase = true)
                } ?: snap.elements.firstOrNull {
                    it.clickable && it.label.trim().lowercase().startsWith(action.appName.trim().lowercase())
                }
                if (visibleIcon != null) {
                    val pt = SafetyGuard.mapNormalized(
                        visibleIcon.normX,
                        visibleIcon.normY,
                        safetyGuard.screenWidth,
                        safetyGuard.screenHeight,
                    )
                    if (pt != null) {
                        val dispatchedGen = safetyGuard.captureGeneration()
                        overlayManager.movePointerAndArrive(pt.x, pt.y, pressOnArrive = true, durationMs = 150L) {
                            if (safetyGuard.captureGeneration() != dispatchedGen) {
                                onComplete(ExecutionResult(false, "Interrupted by user or window change"))
                            } else {
                                dispatchStroke(StrokeDescription(pathAt(pt.x, pt.y), 0L, 45L), dispatchedGen) { tapRes ->
                                    if (tapRes.success) {
                                        onComplete(ExecutionResult(true, "Clicked '${visibleIcon.label}' (#${visibleIcon.index})"))
                                    } else {
                                        val ok = launchAppByName(action.appName)
                                        onComplete(
                                            ExecutionResult(
                                                success = ok,
                                                message = if (ok) "Launched ${action.appName}" else tapRes.message,
                                            ),
                                        )
                                    }
                                }
                            }
                        }
                        return
                    }
                }

                // App icon is not on the current screen: glide cursor gracefully to launch point first, then launch.
                val launchX = safetyGuard.screenWidth * 0.5f
                val launchY = safetyGuard.screenHeight * 0.52f
                overlayManager.movePointerAndArrive(launchX, launchY, pressOnArrive = true, durationMs = 110L) {
                    val ok = launchAppByName(action.appName)
                    onComplete(
                        ExecutionResult(
                            success = ok,
                            message = if (ok) "Launched ${action.appName}" else "Could not find installed app matching '${action.appName}'",
                        ),
                    )
                }
            }

            is GeminiLiveProtocol.ValidatedAction.GoogleSearch -> {
                val ok = launchGoogleSearch(action.query)
                onComplete(
                    ExecutionResult(
                        success = ok,
                        message = if (ok) "Opened Google search for '${action.query}'" else "Could not open Google search",
                    ),
                )
            }

            is GeminiLiveProtocol.ValidatedAction.TapElement -> {
                if (!safetyGuard.isGenerationValid(action.generation)) {
                    return onComplete(ExecutionResult(false, "Rejected stale tap_element (screen changed or touched)"))
                }
                val currentSnapshot = uiTreeExtractor.latestSnapshot.takeIf { it.elements.isNotEmpty() }
                    ?: uiTreeExtractor.capture(service, safetyGuard.screenWidth, safetyGuard.screenHeight)
                val element = currentSnapshot.findByIndex(action.index)
                    ?: return onComplete(ExecutionResult(false, "Element #${action.index} not found on current screen. Call get_screen_elements."))

                val pt = SafetyGuard.mapNormalized(
                    element.normX,
                    element.normY,
                    safetyGuard.screenWidth,
                    safetyGuard.screenHeight,
                ) ?: return onComplete(ExecutionResult(false, "Element #${action.index} coordinates out of bounds"))

                val dispatchedGen = safetyGuard.captureGeneration()
                val travelMs = if (action.fast) 0L else 140L
                val pressMs = if (action.fast) 30L else 45L
                overlayManager.movePointerAndArrive(pt.x, pt.y, pressOnArrive = true, durationMs = travelMs) {
                    if (safetyGuard.captureGeneration() != dispatchedGen ||
                        !safetyGuard.isGenerationValid(action.generation)
                    ) {
                        onComplete(ExecutionResult(false, "Rejected stale tap_element (screen changed or touched)"))
                    } else {
                        dispatchStroke(StrokeDescription(pathAt(pt.x, pt.y), 0L, pressMs), dispatchedGen) { res ->
                            if (!res.success && !res.message.contains("Interrupted", ignoreCase = true) &&
                                performAccessibilityClickAt(element.bounds)
                            ) {
                                onComplete(ExecutionResult(true, "Clicked #${element.index} via accessibility fallback"))
                            } else {
                                onComplete(res)
                            }
                        }
                    }
                }
            }

            is GeminiLiveProtocol.ValidatedAction.Tap -> {
                if (!safetyGuard.isGenerationValid(action.generation)) {
                    return onComplete(ExecutionResult(false, "Rejected stale tap (screen changed or touched)"))
                }
                val pt = SafetyGuard.mapNormalized(
                    action.x,
                    action.y,
                    safetyGuard.screenWidth,
                    safetyGuard.screenHeight,
                ) ?: return onComplete(ExecutionResult(false, "Tap coordinates out of bounds"))

                val dispatchedGen = safetyGuard.captureGeneration()
                val travelMs = if (action.fast) 0L else 140L
                val pressMs = if (action.fast) 30L else 45L
                overlayManager.movePointerAndArrive(pt.x, pt.y, pressOnArrive = true, durationMs = travelMs) {
                    if (safetyGuard.captureGeneration() != dispatchedGen ||
                        !safetyGuard.isGenerationValid(action.generation)
                    ) {
                        onComplete(ExecutionResult(false, "Rejected stale tap (screen changed or touched)"))
                    } else {
                        dispatchStroke(StrokeDescription(pathAt(pt.x, pt.y), 0L, pressMs), dispatchedGen, onComplete)
                    }
                }
            }

            is GeminiLiveProtocol.ValidatedAction.LongPress -> {
                if (!safetyGuard.isGenerationValid(action.generation)) {
                    return onComplete(ExecutionResult(false, "Rejected stale long_press"))
                }
                val pt = SafetyGuard.mapNormalized(
                    action.x,
                    action.y,
                    safetyGuard.screenWidth,
                    safetyGuard.screenHeight,
                ) ?: return onComplete(ExecutionResult(false, "Long-press coordinates out of bounds"))

                val dispatchedGen = safetyGuard.captureGeneration()
                overlayManager.movePointerAndArrive(pt.x, pt.y, pressOnArrive = true, durationMs = 140L) {
                    if (safetyGuard.captureGeneration() != dispatchedGen ||
                        !safetyGuard.isGenerationValid(action.generation)
                    ) {
                        onComplete(ExecutionResult(false, "Rejected stale long_press"))
                    } else {
                        dispatchStroke(
                            StrokeDescription(pathAt(pt.x, pt.y), 0L, action.durationMs),
                            dispatchedGen,
                            onComplete,
                        )
                    }
                }
            }

            is GeminiLiveProtocol.ValidatedAction.Swipe -> {
                if (!safetyGuard.isGenerationValid(action.generation)) {
                    return onComplete(ExecutionResult(false, "Rejected stale swipe"))
                }
                val start = SafetyGuard.mapNormalized(
                    action.fromX,
                    action.fromY,
                    safetyGuard.screenWidth,
                    safetyGuard.screenHeight,
                ) ?: return onComplete(ExecutionResult(false, "Swipe start out of bounds"))
                val end = SafetyGuard.mapNormalized(
                    action.toX,
                    action.toY,
                    safetyGuard.screenWidth,
                    safetyGuard.screenHeight,
                ) ?: return onComplete(ExecutionResult(false, "Swipe end out of bounds"))

                val path = Path().apply {
                    moveTo(start.x, start.y)
                    lineTo(end.x, end.y)
                }
                val dispatchedGen = safetyGuard.captureGeneration()
                val travelMs = if (action.fast) 0L else 110L
                overlayManager.movePointerAndArrive(start.x, start.y, pressOnArrive = false, durationMs = travelMs) {
                    if (safetyGuard.captureGeneration() != dispatchedGen ||
                        !safetyGuard.isGenerationValid(action.generation)
                    ) {
                        onComplete(ExecutionResult(false, "Rejected stale swipe"))
                    } else {
                        overlayManager.movePointerAndPulse(end.x, end.y, press = false, durationMs = action.durationMs)
                        dispatchStroke(StrokeDescription(path, 0L, action.durationMs), dispatchedGen, onComplete)
                    }
                }
            }

            is GeminiLiveProtocol.ValidatedAction.DrawStrokes -> {
                if (!safetyGuard.isGenerationValid(action.generation)) {
                    return onComplete(ExecutionResult(false, "Rejected stale draw_strokes"))
                }
                executeStrokeSpecs(
                    specs = action.strokes.map { ShapeGenerator.StrokeSpec(it, action.smooth) },
                    strokeDurationMs = action.strokeDurationMs,
                    pauseBetweenMs = action.pauseBetweenMs,
                    expectedGen = action.generation,
                    onComplete = onComplete,
                )
            }

            is GeminiLiveProtocol.ValidatedAction.DrawShape -> {
                if (!safetyGuard.isGenerationValid(action.generation)) {
                    return onComplete(ExecutionResult(false, "Rejected stale draw_shape"))
                }
                val generated = ShapeGenerator.generate(
                    rawShape = action.shape,
                    cx = action.cx,
                    cy = action.cy,
                    size = action.size,
                    screenWidth = safetyGuard.screenWidth,
                    screenHeight = safetyGuard.screenHeight,
                ) ?: return onComplete(ExecutionResult(false, "Unsupported shape '${action.shape}'"))
                executeStrokeSpecs(
                    specs = generated.strokes,
                    strokeDurationMs = null,
                    pauseBetweenMs = 65L,
                    expectedGen = action.generation,
                    onComplete = onComplete,
                )
            }

            is GeminiLiveProtocol.ValidatedAction.CopyVisibleDrawing,
            is GeminiLiveProtocol.ValidatedAction.TicTacToeMove,
            is GeminiLiveProtocol.ValidatedAction.StartTeaching,
            is GeminiLiveProtocol.ValidatedAction.FinishTeaching,
            is GeminiLiveProtocol.ValidatedAction.MimicTask,
            is GeminiLiveProtocol.ValidatedAction.ExecuteAutonomousGoal -> {
                onComplete(ExecutionResult(false, "Action must be handled by LiveSessionService"))
            }

            is GeminiLiveProtocol.ValidatedAction.BatchActions -> {
                if (!safetyGuard.isGenerationValid(action.generation)) {
                    return onComplete(ExecutionResult(false, "Rejected stale batch_actions"))
                }
                executeBatchActions(action, onComplete)
            }

            is GeminiLiveProtocol.ValidatedAction.WaitMs -> {
                val token = executionToken
                main.postDelayed({
                    if (token != executionToken) {
                        onComplete(ExecutionResult(false, "Wait cancelled by user"))
                    } else {
                        onComplete(ExecutionResult(true, "Waited ${action.durationMs}ms"))
                    }
                }, action.durationMs)
            }

            is GeminiLiveProtocol.ValidatedAction.WaitForUi -> {
                executeWaitForUi(action, onComplete)
            }

            is GeminiLiveProtocol.ValidatedAction.ReadClipboard -> {
                val cm = service.getSystemService(ClipboardManager::class.java)
                val clipText = cm?.primaryClip?.getItemAt(0)?.coerceToText(service)?.toString().orEmpty()
                onComplete(
                    ExecutionResult(
                        success = true,
                        message = if (clipText.isBlank()) "Clipboard is empty" else clipText.take(2000),
                    ),
                )
            }

            is GeminiLiveProtocol.ValidatedAction.SetClipboard -> {
                val cm = service.getSystemService(ClipboardManager::class.java)
                if (cm == null) {
                    onComplete(ExecutionResult(false, "Clipboard unavailable"))
                } else {
                    cm.setPrimaryClip(ClipData.newPlainText("NexusNav", action.text))
                    onComplete(ExecutionResult(true, "Copied ${action.text.length} char(s) to clipboard"))
                }
            }

            is GeminiLiveProtocol.ValidatedAction.Scroll -> {
                if (!safetyGuard.isGenerationValid(action.generation)) {
                    return onComplete(ExecutionResult(false, "Rejected stale scroll"))
                }
                val (fromX, fromY, toX, toY) = when (action.direction) {
                    "down" -> listOf(500, 740, 500, 280)
                    "up" -> listOf(500, 280, 500, 740)
                    "right" -> listOf(800, 500, 220, 500)
                    "left" -> listOf(220, 500, 800, 500)
                    else -> return onComplete(ExecutionResult(false, "Unsupported scroll direction"))
                }
                val start = SafetyGuard.mapNormalized(fromX, fromY, safetyGuard.screenWidth, safetyGuard.screenHeight)
                val end = SafetyGuard.mapNormalized(toX, toY, safetyGuard.screenWidth, safetyGuard.screenHeight)
                if (start == null || end == null) {
                    return onComplete(ExecutionResult(false, "Invalid screen bounds for scroll"))
                }
                val path = Path().apply {
                    moveTo(start.x, start.y)
                    lineTo(end.x, end.y)
                }
                val dispatchedGen = safetyGuard.captureGeneration()
                overlayManager.movePointerAndArrive(start.x, start.y, pressOnArrive = false, durationMs = 100L) {
                    if (safetyGuard.captureGeneration() != dispatchedGen ||
                        !safetyGuard.isGenerationValid(action.generation)
                    ) {
                        onComplete(ExecutionResult(false, "Rejected stale scroll"))
                    } else {
                        overlayManager.movePointerAndPulse(end.x, end.y, press = false, durationMs = 260L)
                        dispatchStroke(StrokeDescription(path, 0L, 260L), dispatchedGen, onComplete)
                    }
                }
            }

            is GeminiLiveProtocol.ValidatedAction.StartAutoScroll -> {
                val started = startAutoScroll(action.direction, action.speed)
                onComplete(
                    ExecutionResult(
                        success = started,
                        message = if (started) {
                            "Started continuous ${action.speed} scroll ${action.direction}"
                        } else {
                            "Could not start continuous scroll on this screen"
                        },
                    ),
                )
            }

            is GeminiLiveProtocol.ValidatedAction.StopAutoScroll -> {
                stopAutoScrollInternal()
                onComplete(ExecutionResult(true, "Stopped scrolling"))
            }

            is GeminiLiveProtocol.ValidatedAction.TypeText -> {
                if (!safetyGuard.isGenerationValid(action.generation)) {
                    return onComplete(ExecutionResult(false, "Rejected stale type_text"))
                }
                val elementIdx = action.elementIndex
                if (elementIdx != null) {
                    val snap = uiTreeExtractor.latestSnapshot.takeIf { it.elements.isNotEmpty() }
                        ?: uiTreeExtractor.capture(service, safetyGuard.screenWidth, safetyGuard.screenHeight)
                    val el = snap.findByIndex(elementIdx)
                    val pt = el?.let {
                        SafetyGuard.mapNormalized(it.normX, it.normY, safetyGuard.screenWidth, safetyGuard.screenHeight)
                    }
                    if (pt != null) {
                        val gen = safetyGuard.captureGeneration()
                        overlayManager.movePointerAndArrive(pt.x, pt.y, pressOnArrive = true, durationMs = 120L) {
                            if (safetyGuard.captureGeneration() != gen) {
                                onComplete(ExecutionResult(false, "Interrupted by user or window change"))
                            } else {
                                dispatchStroke(StrokeDescription(pathAt(pt.x, pt.y), 0L, 45L), gen) { tapRes ->
                                    if (!tapRes.success) {
                                        onComplete(tapRes)
                                    } else {
                                        main.postDelayed({
                                            refreshTargetAndBounds()
                                            performTypeAndSubmit(action.text, action.submit, onComplete)
                                        }, 200L)
                                    }
                                }
                            }
                        }
                        return
                    }
                }
                performTypeAndSubmit(action.text, action.submit, onComplete)
            }

            is GeminiLiveProtocol.ValidatedAction.PressKey -> {
                if (!safetyGuard.isGenerationValid(action.generation)) {
                    return onComplete(ExecutionResult(false, "Rejected stale press_key"))
                }
                val ok = pressKey(action.key)
                onComplete(
                    ExecutionResult(
                        success = ok,
                        message = if (ok) "Pressed ${action.key}" else "Failed to press ${action.key}",
                    ),
                )
            }
        }
    }

    private fun performTypeAndSubmit(
        text: String,
        submit: Boolean,
        onComplete: (ExecutionResult) -> Unit,
    ) {
        val target = tracker.currentTarget()
            ?: return onComplete(ExecutionResult(false, "No safe active window for text input"))
        val typed = typeText(target, text, replaceExisting = submit)
        if (!typed) {
            return onComplete(ExecutionResult(false, "No focused editable non-password field"))
        }
        if (!submit) {
            return onComplete(ExecutionResult(true, "Typed text"))
        }
        main.postDelayed({
            val submitted = pressKey("enter")
            onComplete(
                ExecutionResult(
                    success = true,
                    message = if (submitted) "Typed and submitted" else "Typed text (submit key unavailable)",
                ),
            )
        }, 120L)
    }

    private fun launchAppByName(rawQuery: String): Boolean {
        val query = rawQuery.trim().lowercase()
        val apps = cachedApps ?: queryInstalledLauncherApps().also { cachedApps = it }
        val match = apps.firstOrNull { it.lowerLabel == query }
            ?: apps.firstOrNull { it.lowerLabel.startsWith(query) }
            ?: apps.firstOrNull { it.lowerLabel.contains(query) }
            ?: apps.firstOrNull { it.packageName.lowercase().contains(query) }
            ?: return false

        val pm = service.packageManager
        val launch = pm.getLaunchIntentForPackage(match.packageName) ?: return false
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        return runCatching {
            service.startActivity(launch)
            true
        }.getOrDefault(false)
    }

    private fun launchGoogleSearch(query: String): Boolean {
        val url = "https://www.google.com/search?q=${Uri.encode(query)}"
        val browserIntent = Intent(Intent.ACTION_VIEW, Uri.parse(url))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (runCatching { service.startActivity(browserIntent); true }.getOrDefault(false)) {
            return true
        }
        val webSearchIntent = Intent(Intent.ACTION_WEB_SEARCH)
            .putExtra(SearchManager.QUERY, query)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return runCatching {
            service.startActivity(webSearchIntent)
            true
        }.getOrDefault(false)
    }

    private fun typeText(target: WindowTracker.Target, text: String, replaceExisting: Boolean): Boolean {
        val ime = service.inputMethod
        val info = ime?.currentInputEditorInfo
        val connection = if (info != null && ime.currentInputStarted) ime.currentInputConnection else null

        if (target.imeBinding != null) {
            if (connection == null || info == null) return false
            if (WindowTracker.isSensitiveInputType(info.inputType)) return false
            connection.commitText(text, 1, null)
            return true
        }

        val node = service.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: target.editableNode ?: return false
        if (!node.refresh() ||
            node.windowId != target.windowId ||
            !node.isEnabled ||
            !node.isEditable ||
            node.isPassword ||
            WindowTracker.isSensitiveInputType(node.inputType)
        ) {
            return false
        }

        if (!node.isFocused) {
            node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        }

        if (!replaceExisting && connection != null && info != null &&
            info.packageName == node.packageName?.toString() &&
            !WindowTracker.isSensitiveInputType(info.inputType)
        ) {
            connection.commitText(text, 1, null)
            return true
        }

        val updated = if (replaceExisting) {
            text
        } else {
            val existing = if (node.isShowingHintText) "" else node.text?.toString().orEmpty()
            val selStart = node.textSelectionStart
            val selEnd = node.textSelectionEnd
            if (selStart >= 0 && selEnd >= selStart && selEnd <= existing.length) {
                existing.replaceRange(selStart, selEnd, text)
            } else {
                existing + text
            }
        }

        val setOk = node.performAction(
            AccessibilityNodeInfo.ACTION_SET_TEXT,
            Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, updated)
            },
        )
        if (setOk) return true

        if (connection != null && info != null &&
            info.packageName == node.packageName?.toString() &&
            !WindowTracker.isSensitiveInputType(info.inputType)
        ) {
            connection.commitText(text, 1, null)
            return true
        }
        return false
    }

    private fun pressKey(key: String): Boolean {
        return when (key) {
            "back" -> service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
            "home" -> service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME)
            "recents" -> service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_RECENTS)
            "notifications" -> service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS)
            "split_screen" -> service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_TOGGLE_SPLIT_SCREEN)
            "switch_app" -> {
                val first = service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_RECENTS)
                if (first) {
                    main.postDelayed({
                        service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_RECENTS)
                    }, 180L)
                }
                first
            }
            "enter", "backspace" -> {
                val target = tracker.currentTarget() ?: return false
                val ime = service.inputMethod
                val info = ime?.currentInputEditorInfo
                val conn = if (ime != null && ime.currentInputStarted) ime.currentInputConnection else null
                if (conn != null && info != null && !WindowTracker.isSensitiveInputType(info.inputType) &&
                    (target.imeBinding != null || info.packageName == target.packageName)
                ) {
                    if (key == "enter") {
                        val action = info.imeOptions and EditorInfo.IME_MASK_ACTION
                        if (action in EditorInfo.IME_ACTION_GO..EditorInfo.IME_ACTION_PREVIOUS) {
                            conn.performEditorAction(action)
                            return true
                        }
                        sendKeyPress(conn, KeyEvent.KEYCODE_ENTER)
                    } else {
                        sendKeyPress(conn, KeyEvent.KEYCODE_DEL)
                    }
                    return true
                }

                if (key == "enter") {
                    val focusedNode = service.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: target.editableNode
                    if (focusedNode != null && !focusedNode.isPassword &&
                        !WindowTracker.isSensitiveInputType(focusedNode.inputType)
                    ) {
                        return focusedNode.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
                    }
                }
                false
            }
            else -> false
        }
    }

    private fun sendKeyPress(conn: android.accessibilityservice.InputMethod.AccessibilityInputConnection, keyCode: Int) {
        val now = SystemClock.uptimeMillis()
        conn.sendKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0, 0))
        conn.sendKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_UP, keyCode, 0, 0))
    }

    private fun dispatchStroke(
        stroke: StrokeDescription,
        dispatchedGeneration: Long,
        onComplete: (ExecutionResult) -> Unit,
    ) {
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        val callback = object : AccessibilityService.GestureResultCallback() {
            override fun onCompleted(gestureDescription: GestureDescription) {
                val stillValid = safetyGuard.captureGeneration() == dispatchedGeneration
                onComplete(
                    ExecutionResult(
                        success = stillValid,
                        message = if (stillValid) "Gesture completed" else "Interrupted by user or window change",
                    ),
                )
            }

            override fun onCancelled(gestureDescription: GestureDescription) {
                onComplete(ExecutionResult(false, "Gesture cancelled"))
            }
        }
        val accepted = try {
            service.dispatchGesture(gesture, callback, main)
        } catch (e: RuntimeException) {
            Log.w(TAG, "Gesture dispatch failed: ${e.javaClass.simpleName}")
            false
        }
        if (!accepted) {
            onComplete(ExecutionResult(false, "Accessibility gesture dispatch rejected"))
        }
    }

    private fun findAndTapWithScroll(
        query: String,
        remainingScrolls: Int,
        expectedGen: Long,
        onComplete: (ExecutionResult) -> Unit,
    ) {
        if (safetyGuard.captureGeneration() != expectedGen) {
            return onComplete(ExecutionResult(false, "Interrupted by user or window change"))
        }
        val snapshot = uiTreeExtractor.capture(service, safetyGuard.screenWidth, safetyGuard.screenHeight)
        val match = snapshot.findBestMatch(query)
        if (match != null) {
            val pt = SafetyGuard.mapNormalized(
                match.normX,
                match.normY,
                safetyGuard.screenWidth,
                safetyGuard.screenHeight,
            ) ?: return onComplete(ExecutionResult(false, "Matched element coordinates out of bounds"))
            overlayManager.movePointerAndArrive(pt.x, pt.y, pressOnArrive = true, durationMs = 140L) {
                if (safetyGuard.captureGeneration() != expectedGen) {
                    onComplete(ExecutionResult(false, "Interrupted by user or window change"))
                } else {
                    dispatchStroke(StrokeDescription(pathAt(pt.x, pt.y), 0L, 45L), expectedGen) { res ->
                        if (res.success) {
                            onComplete(ExecutionResult(true, "Tapped '${match.label}' (#${match.index})"))
                        } else if (!res.message.contains("Interrupted", ignoreCase = true) &&
                            performAccessibilityClickAt(match.bounds)
                        ) {
                            onComplete(ExecutionResult(true, "Clicked '${match.label}' (#${match.index}) via fallback"))
                        } else {
                            onComplete(res)
                        }
                    }
                }
            }
            return
        }

        if (remainingScrolls <= 0) {
            return onComplete(ExecutionResult(false, "Could not find visible item matching '$query'"))
        }

        val start = SafetyGuard.mapNormalized(500, 740, safetyGuard.screenWidth, safetyGuard.screenHeight)
        val end = SafetyGuard.mapNormalized(500, 280, safetyGuard.screenWidth, safetyGuard.screenHeight)
        if (start == null || end == null) {
            return onComplete(ExecutionResult(false, "Invalid screen bounds while scrolling for '$query'"))
        }
        val scrollPath = Path().apply {
            moveTo(start.x, start.y)
            lineTo(end.x, end.y)
        }
        overlayManager.movePointerAndArrive(start.x, start.y, pressOnArrive = false, durationMs = 95L) {
            if (safetyGuard.captureGeneration() != expectedGen) {
                onComplete(ExecutionResult(false, "Interrupted by user or window change"))
            } else {
                overlayManager.movePointerAndPulse(end.x, end.y, press = false, durationMs = 220L)
                dispatchStroke(StrokeDescription(scrollPath, 0L, 220L), expectedGen) { scrollRes ->
                    if (!scrollRes.success) {
                        onComplete(scrollRes)
                    } else {
                        main.postDelayed({
                            refreshTargetAndBounds()
                            val newGen = safetyGuard.captureGeneration()
                            findAndTapWithScroll(query, remainingScrolls - 1, newGen, onComplete)
                        }, 210L)
                    }
                }
            }
        }
    }

    private fun startAutoScroll(direction: String, speed: String): Boolean {
        val (fromX, fromY, toX, toY) = when (direction) {
            "down" -> when (speed) {
                "slow" -> listOf(500, 660, 500, 360)
                "fast" -> listOf(500, 770, 500, 230)
                else -> listOf(500, 710, 500, 310)
            }
            "up" -> when (speed) {
                "slow" -> listOf(500, 340, 500, 640)
                "fast" -> listOf(500, 230, 500, 770)
                else -> listOf(500, 300, 500, 700)
            }
            "right" -> listOf(780, 500, 240, 500)
            "left" -> listOf(240, 500, 780, 500)
            else -> return false
        }
        val swipeMs = when (speed) {
            "slow" -> 580L
            "fast" -> 250L
            else -> 400L
        }
        val pauseMs = when (speed) {
            "slow" -> 180L
            "fast" -> 90L
            else -> 140L
        }
        val start = SafetyGuard.mapNormalized(fromX, fromY, safetyGuard.screenWidth, safetyGuard.screenHeight)
            ?: return false
        val end = SafetyGuard.mapNormalized(toX, toY, safetyGuard.screenWidth, safetyGuard.screenHeight)
            ?: return false

        stopAutoScrollInternal()
        autoScrollActive = true
        val token = ++autoScrollToken
        autoScrollPackage = safetyGuard.focusedPackage

        fun scheduleStep(remainingSteps: Int) {
            if (!autoScrollActive || token != autoScrollToken || remainingSteps <= 0) {
                stopAutoScrollInternal()
                return
            }
            refreshTargetAndBounds()
            val curPkg = safetyGuard.focusedPackage
            if (autoScrollPackage != null && curPkg != null && curPkg != autoScrollPackage) {
                stopAutoScrollInternal()
                return
            }
            val stepPath = Path().apply {
                moveTo(start.x, start.y)
                lineTo(end.x, end.y)
            }
            overlayManager.movePointerAndArrive(start.x, start.y, pressOnArrive = false, durationMs = 90L) {
                if (!autoScrollActive || token != autoScrollToken) return@movePointerAndArrive
                overlayManager.movePointerAndPulse(end.x, end.y, press = false, durationMs = swipeMs)
                val gesture = GestureDescription.Builder()
                    .addStroke(StrokeDescription(stepPath, 0L, swipeMs))
                    .build()
                val cb = object : AccessibilityService.GestureResultCallback() {
                    override fun onCompleted(gestureDescription: GestureDescription) {
                        if (!autoScrollActive || token != autoScrollToken) return
                        val next = Runnable { scheduleStep(remainingSteps - 1) }
                        autoScrollRunnable = next
                        main.postDelayed(next, pauseMs)
                    }

                    override fun onCancelled(gestureDescription: GestureDescription) {
                        if (token == autoScrollToken) stopAutoScrollInternal()
                    }
                }
                val accepted = runCatching { service.dispatchGesture(gesture, cb, main) }.getOrDefault(false)
                if (!accepted && token == autoScrollToken) {
                    stopAutoScrollInternal()
                }
            }
        }

        scheduleStep(MAX_AUTO_SCROLL_STEPS)
        return true
    }

    private fun executeWaitForUi(
        action: GeminiLiveProtocol.ValidatedAction.WaitForUi,
        onComplete: (ExecutionResult) -> Unit,
    ) {
        val token = executionToken
        val deadline = SystemClock.elapsedRealtime() + action.timeoutMs
        val appearLower = action.appearText?.lowercase()
        val disappearLower = action.disappearText?.lowercase()

        fun poll() {
            if (token != executionToken) {
                return onComplete(ExecutionResult(false, "Wait cancelled by user"))
            }
            refreshTargetAndBounds()
            val snap = uiTreeExtractor.capture(service, safetyGuard.screenWidth, safetyGuard.screenHeight)
            val allText = (snap.elements.map { it.label } + uiTreeExtractor.extractReadableText(service))
                .joinToString("\n")
                .lowercase()

            val appearMet = appearLower == null || allText.contains(appearLower)
            val disappearMet = disappearLower == null || !allText.contains(disappearLower)
            if (appearMet && disappearMet) {
                return onComplete(ExecutionResult(true, "UI condition matched"))
            }
            if (SystemClock.elapsedRealtime() >= deadline) {
                return onComplete(ExecutionResult(false, "Timed out waiting for UI condition"))
            }
            main.postDelayed({ poll() }, 170L)
        }

        poll()
    }

    private fun executeStrokeSpecs(
        specs: List<ShapeGenerator.StrokeSpec>,
        strokeDurationMs: Long?,
        pauseBetweenMs: Long,
        expectedGen: Long?,
        onComplete: (ExecutionResult) -> Unit,
    ) {
        val w = safetyGuard.screenWidth
        val h = safetyGuard.screenHeight
        val mappedStrokes = specs.mapNotNull { spec ->
            val pts = spec.points.mapNotNull { (nx, ny) -> SafetyGuard.mapNormalized(nx, ny, w, h) }
            if (pts.size == spec.points.size && pts.isNotEmpty()) pts to spec.smooth else null
        }
        if (mappedStrokes.size != specs.size) {
            return onComplete(ExecutionResult(false, "Draw stroke coordinates out of bounds"))
        }

        val diagPx = kotlin.math.hypot(w.toFloat(), h.toFloat()).coerceAtLeast(1f)
        val dispatchedGen = safetyGuard.captureGeneration()
        val token = executionToken

        fun runStroke(index: Int) {
            if (token != executionToken ||
                safetyGuard.captureGeneration() != dispatchedGen ||
                !safetyGuard.isGenerationValid(expectedGen)
            ) {
                return onComplete(ExecutionResult(false, "Drawing interrupted after $index stroke(s)"))
            }
            if (index >= mappedStrokes.size) {
                return onComplete(ExecutionResult(true, "Drew ${mappedStrokes.size} stroke(s)"))
            }

            val (pts, smooth) = mappedStrokes[index]
            val path = buildStrokePath(pts, smooth)
            val strokeLen = PathMeasure(path, false).length
            val strokeDur = strokeDurationMs ?: ((strokeLen / diagPx) * 950L).toLong().coerceIn(160L, 1200L)
            val startPt = pts.first()
            val travelMs = if (index == 0) 60L else 0L

            overlayManager.movePointerAndArrive(startPt.x, startPt.y, pressOnArrive = false, durationMs = travelMs) {
                if (token != executionToken || safetyGuard.captureGeneration() != dispatchedGen) {
                    onComplete(ExecutionResult(false, "Drawing interrupted"))
                } else {
                    overlayManager.movePointerAlongPath(path, strokeDur)
                    dispatchStroke(StrokeDescription(path, 0L, strokeDur), dispatchedGen) { res ->
                        if (!res.success) {
                            onComplete(res)
                        } else if (index + 1 >= mappedStrokes.size) {
                            onComplete(ExecutionResult(true, "Drew ${mappedStrokes.size} stroke(s)"))
                        } else {
                            main.postDelayed({ runStroke(index + 1) }, pauseBetweenMs)
                        }
                    }
                }
            }
        }

        runStroke(0)
    }

    private fun buildStrokePath(pts: List<SafetyGuard.ScreenPoint>, smooth: Boolean): Path {
        val path = Path()
        val first = pts.first()
        path.moveTo(first.x, first.y)
        when {
            pts.size == 1 -> path.lineTo(first.x + 1f, first.y + 1f)
            pts.size == 2 || !smooth -> {
                for (i in 1 until pts.size) {
                    path.lineTo(pts[i].x, pts[i].y)
                }
            }
            else -> {
                // Catmull-Rom spline passes directly through every control point without shrinking corners.
                val subSteps = 4
                for (i in 0 until pts.size - 1) {
                    val p0 = pts[(i - 1).coerceAtLeast(0)]
                    val p1 = pts[i]
                    val p2 = pts[i + 1]
                    val p3 = pts[(i + 2).coerceAtMost(pts.size - 1)]
                    for (s in 1..subSteps) {
                        val t = s.toFloat() / subSteps
                        val t2 = t * t
                        val t3 = t2 * t
                        val x = 0.5f * (
                            (2f * p1.x) +
                                (-p0.x + p2.x) * t +
                                (2f * p0.x - 5f * p1.x + 4f * p2.x - p3.x) * t2 +
                                (-p0.x + 3f * p1.x - 3f * p2.x + p3.x) * t3
                            )
                        val y = 0.5f * (
                            (2f * p1.y) +
                                (-p0.y + p2.y) * t +
                                (2f * p0.y - 5f * p1.y + 4f * p2.y - p3.y) * t2 +
                                (-p0.y + 3f * p1.y - 3f * p2.y + p3.y) * t3
                            )
                        path.lineTo(x, y)
                    }
                }
            }
        }
        return path
    }

    private fun executeBatchActions(
        action: GeminiLiveProtocol.ValidatedAction.BatchActions,
        onComplete: (ExecutionResult) -> Unit,
    ) {
        val w = safetyGuard.screenWidth
        val h = safetyGuard.screenHeight
        val dispatchedGen = safetyGuard.captureGeneration()
        val token = executionToken

        fun runStep(index: Int) {
            if (token != executionToken ||
                safetyGuard.captureGeneration() != dispatchedGen ||
                !safetyGuard.isGenerationValid(action.generation)
            ) {
                return onComplete(ExecutionResult(false, "Batch interrupted at step $index"))
            }
            if (index >= action.steps.size) {
                return onComplete(ExecutionResult(true, "Completed ${action.steps.size} action(s)"))
            }
            when (val step = action.steps[index]) {
                is GeminiLiveProtocol.ValidatedAction.BatchStep.Wait -> {
                    main.postDelayed({ runStep(index + 1) }, step.durationMs)
                }
                is GeminiLiveProtocol.ValidatedAction.BatchStep.Tap -> {
                    val pt = SafetyGuard.mapNormalized(step.x, step.y, w, h)
                        ?: return onComplete(ExecutionResult(false, "Batch tap #$index out of bounds"))
                    overlayManager.movePointerAndArrive(pt.x, pt.y, pressOnArrive = true, durationMs = 0L) {
                        dispatchStroke(StrokeDescription(pathAt(pt.x, pt.y), 0L, 30L), dispatchedGen) { res ->
                            if (!res.success) onComplete(res) else runStep(index + 1)
                        }
                    }
                }
                is GeminiLiveProtocol.ValidatedAction.BatchStep.LongPress -> {
                    val pt = SafetyGuard.mapNormalized(step.x, step.y, w, h)
                        ?: return onComplete(ExecutionResult(false, "Batch long_press #$index out of bounds"))
                    overlayManager.movePointerAndArrive(pt.x, pt.y, pressOnArrive = true, durationMs = 0L) {
                        dispatchStroke(StrokeDescription(pathAt(pt.x, pt.y), 0L, step.durationMs), dispatchedGen) { res ->
                            if (!res.success) onComplete(res) else runStep(index + 1)
                        }
                    }
                }
                is GeminiLiveProtocol.ValidatedAction.BatchStep.Swipe -> {
                    val start = SafetyGuard.mapNormalized(step.fromX, step.fromY, w, h)
                        ?: return onComplete(ExecutionResult(false, "Batch swipe #$index start out of bounds"))
                    val end = SafetyGuard.mapNormalized(step.toX, step.toY, w, h)
                        ?: return onComplete(ExecutionResult(false, "Batch swipe #$index end out of bounds"))
                    val path = Path().apply {
                        moveTo(start.x, start.y)
                        lineTo(end.x, end.y)
                    }
                    overlayManager.movePointerAndArrive(start.x, start.y, pressOnArrive = false, durationMs = 0L) {
                        overlayManager.movePointerAndPulse(end.x, end.y, press = false, durationMs = step.durationMs)
                        dispatchStroke(StrokeDescription(path, 0L, step.durationMs), dispatchedGen) { res ->
                            if (!res.success) onComplete(res) else runStep(index + 1)
                        }
                    }
                }
            }
        }

        runStep(0)
    }

    private fun performAccessibilityClickAt(targetBounds: android.graphics.Rect): Boolean {
        val root = service.windows?.firstOrNull { it.isFocused }?.root ?: service.rootInActiveWindow ?: return false
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        var visited = 0
        var bestNode: AccessibilityNodeInfo? = null
        while (queue.isNotEmpty() && visited < 320) {
            val node = queue.removeFirst()
            visited++
            if (!node.isVisibleToUser) continue
            val r = android.graphics.Rect()
            node.getBoundsInScreen(r)
            if (node.isClickable && r == targetBounds) {
                bestNode = node
                break
            }
            if (node.isClickable && r.contains(targetBounds.centerX(), targetBounds.centerY())) {
                bestNode = node
            }
            for (i in 0 until node.childCount) {
                node.getChild(i)?.let(queue::addLast)
            }
        }
        return bestNode?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true
    }

    private fun pathAt(x: Float, y: Float) = Path().apply { moveTo(x, y) }

    companion object {
        private const val TAG = "MouseGestureExecutor"
        private const val MAX_AUTO_SCROLL_STEPS = 60
    }
}
