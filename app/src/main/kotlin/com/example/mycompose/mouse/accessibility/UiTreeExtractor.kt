package com.example.mycompose.mouse.accessibility

import android.accessibilityservice.AccessibilityService
import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import com.example.mycompose.mouse.live.GeminiLiveProtocol

/**
 * Extracts a compact, indexed list of visible interactive UI elements with exact
 * normalized 0..1000 center coordinates so Gemini Live never has to guess pixels blindly.
 */
class UiTreeExtractor {

    data class ElementInfo(
        val index: Int,
        val role: String,
        val label: String,
        val normX: Int,
        val normY: Int,
        val clickable: Boolean,
        val editable: Boolean,
        val focused: Boolean,
        val bounds: Rect,
    )

    data class Snapshot(
        val focusedApp: String?,
        val elements: List<ElementInfo>,
    ) {
        fun findByIndex(index: Int): ElementInfo? = elements.firstOrNull { it.index == index }

        fun findBestMatch(query: String): ElementInfo? {
            val q = query.trim().lowercase()
            if (q.isEmpty()) return null
            return elements.firstOrNull { it.label.trim().equals(q, ignoreCase = true) }
                ?: elements.firstOrNull { it.label.trim().lowercase().startsWith(q) }
                ?: elements.firstOrNull { it.label.trim().lowercase().contains(q) }
        }

        fun toCompactSummary(maxItems: Int = MAX_SUMMARY_ITEMS): String {
            if (elements.isEmpty()) return "No interactive accessibility elements exposed in current window."
            return buildString {
                append("app=").append(focusedApp ?: "unknown").append('\n')
                for (el in elements.take(maxItems)) {
                    append('#').append(el.index)
                        .append(' ').append(el.role)
                    if (el.label.isNotBlank()) {
                        append(" \"").append(el.label).append('"')
                    }
                    append(" @(").append(el.normX).append(',').append(el.normY).append(')')
                    if (el.editable) append(" [editable]")
                    if (el.focused) append(" [focused]")
                    append('\n')
                }
            }.trimEnd()
        }
    }

    @Volatile
    var latestSnapshot: Snapshot = Snapshot(null, emptyList())
        private set

    fun capture(service: AccessibilityService, screenWidth: Int, screenHeight: Int): Snapshot {
        if (screenWidth <= 0 || screenHeight <= 0) {
            return Snapshot(null, emptyList()).also { latestSnapshot = it }
        }
        val allWindows = service.windows ?: emptyList()
        val activeWindow = allWindows.firstOrNull { it.isFocused }
            ?: allWindows.firstOrNull { it.type == AccessibilityWindowInfo.TYPE_APPLICATION && it.isActive }
        val root = activeWindow?.root ?: service.rootInActiveWindow
        val pkg = root?.packageName?.toString()

        if (root == null || pkg == service.packageName) {
            return Snapshot(pkg, emptyList()).also { latestSnapshot = it }
        }

        val collected = mutableListOf<ElementInfo>()
        val seenKeys = HashSet<String>()
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)

        var visited = 0
        var nextIndex = 1
        while (queue.isNotEmpty() && visited < MAX_NODES && collected.size < MAX_ELEMENTS) {
            val node = queue.removeFirst()
            visited++
            if (!node.isVisibleToUser) continue

            val rect = Rect()
            node.getBoundsInScreen(rect)
            val validBounds = rect.width() > 4 && rect.height() > 4 &&
                rect.right > 0 && rect.bottom > 0 &&
                rect.left < screenWidth && rect.top < screenHeight

            if (validBounds) {
                val rawText = node.text?.toString()?.trim().orEmpty()
                val rawDesc = node.contentDescription?.toString()?.trim().orEmpty()
                val rawHint = node.hintText?.toString()?.trim().orEmpty()
                val label = when {
                    rawText.isNotEmpty() -> rawText
                    rawDesc.isNotEmpty() -> rawDesc
                    rawHint.isNotEmpty() -> rawHint
                    else -> ""
                }.replace('\n', ' ').take(48)

                val interactive = node.isClickable || node.isEditable || node.isCheckable || node.isFocusable
                val useful = interactive || (label.isNotEmpty() && node.childCount == 0)

                if (useful && (interactive || label.isNotEmpty())) {
                    val cx = rect.centerX().coerceIn(0, screenWidth - 1)
                    val cy = rect.centerY().coerceIn(0, screenHeight - 1)
                    val normX = ((cx.toFloat() / (screenWidth - 1).coerceAtLeast(1)) * GeminiLiveProtocol.NORMALIZED_MAX)
                        .toInt().coerceIn(0, GeminiLiveProtocol.NORMALIZED_MAX)
                    val normY = ((cy.toFloat() / (screenHeight - 1).coerceAtLeast(1)) * GeminiLiveProtocol.NORMALIZED_MAX)
                        .toInt().coerceIn(0, GeminiLiveProtocol.NORMALIZED_MAX)

                    val dedupKey = "${normX / 15}_${normY / 15}_$label"
                    if (seenKeys.add(dedupKey)) {
                        val role = when {
                            node.isEditable -> "input"
                            node.isCheckable -> "toggle"
                            node.isClickable -> "btn"
                            else -> "txt"
                        }
                        collected.add(
                            ElementInfo(
                                index = nextIndex++,
                                role = role,
                                label = label,
                                normX = normX,
                                normY = normY,
                                clickable = node.isClickable,
                                editable = node.isEditable,
                                focused = node.isFocused,
                                bounds = rect,
                            ),
                        )
                    }
                }
            }

            for (i in 0 until node.childCount) {
                node.getChild(i)?.let(queue::addLast)
            }
        }

        return Snapshot(pkg, collected).also { latestSnapshot = it }
    }

    fun extractReadableText(service: AccessibilityService): String {
        val allWindows = service.windows ?: emptyList()
        val activeWindow = allWindows.firstOrNull { it.isFocused }
            ?: allWindows.firstOrNull { it.type == AccessibilityWindowInfo.TYPE_APPLICATION && it.isActive }
        val root = activeWindow?.root ?: service.rootInActiveWindow ?: return "No readable window active."
        if (root.packageName?.toString() == service.packageName) {
            return "NexusNav setup screen is active."
        }
        val lines = LinkedHashSet<String>()
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        var visited = 0
        while (queue.isNotEmpty() && visited < MAX_TEXT_NODES && lines.size < MAX_TEXT_LINES) {
            val node = queue.removeFirst()
            visited++
            if (!node.isVisibleToUser) continue
            val text = node.text?.toString()?.trim().orEmpty()
            val desc = node.contentDescription?.toString()?.trim().orEmpty()
            if (text.isNotEmpty()) lines.add(text.replace('\n', ' '))
            else if (desc.isNotEmpty()) lines.add(desc.replace('\n', ' '))
            for (i in 0 until node.childCount) {
                node.getChild(i)?.let(queue::addLast)
            }
        }
        return if (lines.isEmpty()) "No text found on screen." else lines.joinToString("\n").take(3500)
    }

    companion object {
        private const val MAX_NODES = 220
        private const val MAX_ELEMENTS = 45
        private const val MAX_SUMMARY_ITEMS = 40
        private const val MAX_TEXT_NODES = 320
        private const val MAX_TEXT_LINES = 80
    }
}
