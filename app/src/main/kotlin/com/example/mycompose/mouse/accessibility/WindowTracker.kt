package com.example.mycompose.mouse.accessibility

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.InputMethod
import android.app.KeyguardManager
import android.graphics.Rect
import android.os.PowerManager
import android.text.InputType
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo

/**
 * Tracks the currently focused window, screen bounds, editable input focus, and
 * enforces Joyride-inspired navigation restrictions (blocking lockscreen, permission dialogs,
 * package installer, and password fields).
 */
class WindowTracker(private val service: AccessibilityService) {

    data class InputBinding(val windowId: Int, val packageName: String) {
        fun matches(id: Int, pkg: String?, inputType: Int): Boolean =
            windowId == id &&
                packageName.isNotBlank() &&
                packageName == pkg &&
                (inputType and InputType.TYPE_MASK_CLASS) == InputType.TYPE_CLASS_TEXT &&
                !isSensitiveInputType(inputType)
    }

    data class Target(
        val windowId: Int,
        val packageName: String,
        val keyboardWindowId: Int?,
        val editableNode: AccessibilityNodeInfo?,
        val imeBinding: InputBinding? = null,
    )

    var imeBinding: InputBinding? = null
        private set

    fun onStartInput(window: AccessibilityWindowInfo?, pkg: String?) {
        imeBinding = if (window != null && window.isActive && !pkg.isNullOrBlank()) {
            InputBinding(window.id, pkg)
        } else {
            null
        }
    }

    fun clearBinding() {
        imeBinding = null
    }

    fun currentScreenBounds(): Rect =
        service.getSystemService(WindowManager::class.java)!!.maximumWindowMetrics.bounds

    fun currentTarget(): Target? {
        val keyguard = service.getSystemService(KeyguardManager::class.java)
        val power = service.getSystemService(PowerManager::class.java)
        if (keyguard?.isKeyguardLocked == true || power?.isInteractive == false) {
            return null
        }

        val allWindows = service.windows ?: return null
        val focused = allWindows.firstOrNull { it.isFocused } ?: return null
        if (focused.displayId != 0) return null

        if (imeBinding?.windowId != focused.id) {
            imeBinding = null
        }

        var root = focused.root
        if (focused.type != AccessibilityWindowInfo.TYPE_APPLICATION && root == null) {
            return null
        }

        val binding = if (root == null) {
            val bound = imeBinding
            if (bound != null) {
                val ime = service.inputMethod ?: return null
                val info = ime.currentInputEditorInfo ?: return null
                if (!focused.isActive ||
                    !ime.currentInputStarted ||
                    ime.currentInputConnection == null ||
                    !bound.matches(focused.id, info.packageName, info.inputType)
                ) {
                    return null
                }
                bound
            } else {
                // Fullscreen games / custom surfaces may have focused TYPE_APPLICATION with root == null.
                val fallbackRoot = service.rootInActiveWindow
                if (fallbackRoot != null) {
                    root = fallbackRoot
                    null
                } else if (focused.isActive) {
                    val keyboardId = allWindows.firstOrNull { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }?.id
                    return Target(
                        windowId = focused.id,
                        packageName = "application",
                        keyboardWindowId = keyboardId,
                        editableNode = null,
                        imeBinding = null,
                    )
                } else {
                    return null
                }
            }
        } else {
            null
        }

        val pkg = root?.packageName?.toString() ?: binding?.packageName ?: return null
        if (pkg == service.packageName || !navigationAllowed(focused.type, pkg, root)) {
            return null
        }

        val focusedInput = root?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        if (focusedInput != null && (focusedInput.isPassword || isSensitiveInputType(focusedInput.inputType))) {
            return null
        }

        val keyboardId = allWindows.firstOrNull { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }?.id
        return Target(
            windowId = focused.id,
            packageName = pkg,
            keyboardWindowId = keyboardId,
            editableNode = focusedInput?.takeIf { it.isEditable },
            imeBinding = binding,
        )
    }

    companion object {
        private val systemPanelIds = listOf(
            "notification_stack_scroller",
            "qs_panel",
            "quick_settings_panel",
            "volume_panel_expand_view_contents",
        )

        fun isSensitiveInputType(inputType: Int): Boolean {
            val masked = inputType and (InputType.TYPE_MASK_CLASS or InputType.TYPE_MASK_VARIATION)
            return when (masked) {
                InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD,
                InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,
                InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD,
                InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD,
                -> true
                else -> false
            }
        }

        fun navigationAllowed(type: Int, pkg: String, root: AccessibilityNodeInfo?): Boolean {
            if (type != AccessibilityWindowInfo.TYPE_APPLICATION && type != AccessibilityWindowInfo.TYPE_SYSTEM) {
                return false
            }
            return when (pkg) {
                "com.android.systemui" -> root?.isNavigationPanel() == true
                "com.android.permissioncontroller",
                "com.google.android.permissioncontroller",
                "com.android.packageinstaller",
                "com.google.android.packageinstaller",
                -> false
                else -> type == AccessibilityWindowInfo.TYPE_APPLICATION
            }
        }

        private fun AccessibilityNodeInfo.isNavigationPanel(): Boolean {
            if (systemPanelIds.any {
                    findAccessibilityNodeInfosByViewId("com.android.systemui:id/$it").isNotEmpty()
                }
            ) {
                return true
            }

            val pending = ArrayDeque<AccessibilityNodeInfo>()
            pending.add(this)
            var remaining = 24
            while (pending.isNotEmpty()) {
                val node = pending.removeFirst()
                if (node.viewIdResourceName == "com.android.systemui:id/VolumePanel") return true
                for (i in 0 until minOf(node.childCount, remaining)) {
                    remaining--
                    node.getChild(i)?.let(pending::addLast)
                }
            }
            return false
        }
    }
}
