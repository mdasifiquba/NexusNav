package com.example.mycompose.mouse.accessibility

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.accessibilityservice.GestureDescription.StrokeDescription
import android.graphics.Path
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.KeyEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.inputmethod.EditorInfo
import com.example.mycompose.mouse.live.GeminiLiveProtocol

/**
 * Executes validated Gemini Live tool calls sequentially while respecting [SafetyGuard]
 * so user touch or app changes immediately prevent stale actions.
 */
class GestureExecutor(
    private val service: AccessibilityService,
    private val tracker: WindowTracker,
    private val safetyGuard: SafetyGuard,
    private val overlayManager: OverlayManager,
) {
    private val main = Handler(Looper.getMainLooper())

    data class ExecutionResult(
        val success: Boolean,
        val message: String,
    )

    fun execute(
        action: GeminiLiveProtocol.ValidatedAction,
        onComplete: (ExecutionResult) -> Unit,
    ) {
        main.post {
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
                overlayManager.movePointerAndPulse(pt.x, pt.y, press = true, durationMs = 100L)
                dispatchStroke(StrokeDescription(pathAt(pt.x, pt.y), 0L, 45L), dispatchedGen, onComplete)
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
                overlayManager.movePointerAndPulse(pt.x, pt.y, press = true, durationMs = 100L)
                dispatchStroke(
                    StrokeDescription(pathAt(pt.x, pt.y), 0L, action.durationMs),
                    dispatchedGen,
                    onComplete,
                )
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
                overlayManager.movePointerAndPulse(start.x, start.y, press = true, durationMs = 80L)
                overlayManager.movePointerAndPulse(end.x, end.y, press = false, durationMs = action.durationMs)
                dispatchStroke(StrokeDescription(path, 0L, action.durationMs), dispatchedGen, onComplete)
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
                overlayManager.movePointerAndPulse(start.x, start.y, press = false, durationMs = 80L)
                overlayManager.movePointerAndPulse(end.x, end.y, press = false, durationMs = 280L)
                dispatchStroke(StrokeDescription(path, 0L, 280L), dispatchedGen, onComplete)
            }

            is GeminiLiveProtocol.ValidatedAction.TypeText -> {
                if (!safetyGuard.isGenerationValid(action.generation)) {
                    return onComplete(ExecutionResult(false, "Rejected stale type_text"))
                }
                val target = tracker.currentTarget()
                    ?: return onComplete(ExecutionResult(false, "No safe active window for text input"))
                val ok = typeText(target, action.text)
                onComplete(
                    ExecutionResult(
                        success = ok,
                        message = if (ok) "Typed text" else "No focused editable non-password field",
                    ),
                )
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

    private fun typeText(target: WindowTracker.Target, text: String): Boolean {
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

        if (connection != null && info != null &&
            info.packageName == node.packageName?.toString() &&
            !WindowTracker.isSensitiveInputType(info.inputType)
        ) {
            connection.commitText(text, 1, null)
            return true
        }

        val existing = if (node.isShowingHintText) "" else node.text?.toString().orEmpty()
        val selStart = node.textSelectionStart
        val selEnd = node.textSelectionEnd
        val updated = if (selStart >= 0 && selEnd >= selStart && selEnd <= existing.length) {
            existing.replaceRange(selStart, selEnd, text)
        } else {
            existing + text
        }
        return node.performAction(
            AccessibilityNodeInfo.ACTION_SET_TEXT,
            Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, updated)
            },
        )
    }

    private fun pressKey(key: String): Boolean {
        return when (key) {
            "back" -> service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
            "home" -> service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME)
            "recents" -> service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_RECENTS)
            "notifications" -> service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS)
            "enter", "backspace" -> {
                val target = tracker.currentTarget() ?: return false
                val ime = service.inputMethod ?: return false
                val info = ime.currentInputEditorInfo ?: return false
                val conn = if (ime.currentInputStarted) ime.currentInputConnection else null
                if (conn == null || WindowTracker.isSensitiveInputType(info.inputType)) return false
                if (target.imeBinding == null && info.packageName != target.packageName) return false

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
                true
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

    private fun pathAt(x: Float, y: Float) = Path().apply { moveTo(x, y) }

    companion object {
        private const val TAG = "MouseGestureExecutor"
    }
}
