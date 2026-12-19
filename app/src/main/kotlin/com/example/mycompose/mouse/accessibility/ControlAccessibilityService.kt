package com.example.mycompose.mouse.accessibility

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.InputMethod
import android.content.Intent
import android.view.accessibility.AccessibilityEvent
import android.view.inputmethod.EditorInfo
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * AccessibilityService ("Mouse Controls") providing safe window tracking,
 * user-touch interruption detection, IME input support, and non-touchable overlays.
 */
class ControlAccessibilityService : AccessibilityService() {

    interface SessionBridge {
        fun onUserTouchInteraction()
        fun onAccessibilityObserved()
        fun onAccessibilityDisconnected()
    }

    lateinit var windowTracker: WindowTracker
        private set

    @Volatile
    var sessionBridge: SessionBridge? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
        windowTracker = WindowTracker(this)
        instance = this
        connectedFlow.value = true
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent) {
        val bridge = sessionBridge ?: return
        when (event.eventType) {
            AccessibilityEvent.TYPE_TOUCH_INTERACTION_START -> {
                bridge.onUserTouchInteraction()
                bridge.onAccessibilityObserved()
            }
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED,
            AccessibilityEvent.TYPE_WINDOWS_CHANGED -> {
                bridge.onAccessibilityObserved()
            }
        }
    }

    override fun onCreateInputMethod(): InputMethod = object : InputMethod(this) {
        override fun onStartInput(attribute: EditorInfo, restarting: Boolean) {
            super.onStartInput(attribute, restarting)
            val focusedWindow = windows?.firstOrNull { it.isFocused }
            windowTracker.onStartInput(focusedWindow, attribute.packageName)
            sessionBridge?.onAccessibilityObserved()
        }

        override fun onFinishInput() {
            super.onFinishInput()
            windowTracker.clearBinding()
            sessionBridge?.onAccessibilityObserved()
        }
    }

    override fun onInterrupt() {
        sessionBridge?.onAccessibilityDisconnected()
    }

    override fun onUnbind(intent: Intent?): Boolean {
        windowTracker.clearBinding()
        sessionBridge?.onAccessibilityDisconnected()
        sessionBridge = null
        instance = null
        connectedFlow.value = false
        return super.onUnbind(intent)
    }

    companion object {
        @Volatile
        var instance: ControlAccessibilityService? = null
            private set

        private val connectedFlow = MutableStateFlow(false)
        val connected = connectedFlow.asStateFlow()
    }
}
