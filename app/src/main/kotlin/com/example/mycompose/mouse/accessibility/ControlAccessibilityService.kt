package com.example.mycompose.mouse.accessibility

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.InputMethod
import android.content.Intent
import android.view.accessibility.AccessibilityEvent
import android.view.inputmethod.EditorInfo
import com.example.mycompose.mouse.auth.ApiKeyStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * AccessibilityService ("Mouse Controls") providing safe window tracking,
 * user-touch interruption detection, IME input support, and non-touchable overlays.
 */
class ControlAccessibilityService : AccessibilityService() {

    interface SessionBridge {
        fun onUserTouchInteraction()
        fun onUserTouchEnded() {}
        fun onUserViewClicked(packageName: String?, label: String?, bounds: android.graphics.Rect) {}
        fun onUserTextChanged(packageName: String?, text: String?) {}
        fun onAccessibilityObserved()
        fun onAccessibilityDisconnected()
    }

    lateinit var windowTracker: WindowTracker
        private set

    @Volatile
    var sessionBridge: SessionBridge? = null

    private var floatingLauncher: FloatingLauncherOverlay? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
        windowTracker = WindowTracker(this)
        instance = this
        connectedFlow.value = true
        floatingLauncher = FloatingLauncherOverlay(this, ApiKeyStore(this))
    }

    fun refreshFloatingLauncher() {
        floatingLauncher?.refresh()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent) {
        val bridge = sessionBridge ?: return
        when (event.eventType) {
            AccessibilityEvent.TYPE_TOUCH_INTERACTION_START -> {
                if (floatingLauncher?.isInteracting() == true) return
                bridge.onUserTouchInteraction()
                bridge.onAccessibilityObserved()
            }
            AccessibilityEvent.TYPE_TOUCH_INTERACTION_END -> {
                bridge.onUserTouchEnded()
            }
            AccessibilityEvent.TYPE_VIEW_CLICKED -> {
                val src = event.source
                val pkg = event.packageName?.toString()
                if (pkg != packageName) {
                    val rect = android.graphics.Rect()
                    src?.getBoundsInScreen(rect)
                    val label = src?.text?.toString()?.trim()?.takeIf { it.isNotEmpty() }
                        ?: src?.contentDescription?.toString()?.trim()?.takeIf { it.isNotEmpty() }
                        ?: event.text?.firstOrNull()?.toString()?.trim()?.takeIf { it.isNotEmpty() }
                    bridge.onUserViewClicked(pkg, label, rect)
                }
            }
            AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED -> {
                val pkg = event.packageName?.toString()
                if (pkg != packageName) {
                    val txt = event.text?.joinToString("")?.trim()
                    if (!txt.isNullOrEmpty()) {
                        bridge.onUserTextChanged(pkg, txt)
                    }
                }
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
        floatingLauncher?.close()
        floatingLauncher = null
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
