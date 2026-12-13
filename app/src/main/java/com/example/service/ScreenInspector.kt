package com.example.service

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import com.example.data.ScreenElementInfo
import com.example.data.ScreenSnapshot

/**
 * Full-screen Accessibility inspector & Human-Like Text Input Engine:
 * - Traverses ALL interactive windows (active app, dialogs, popups, IME, WebViews, scrollables)
 * - Extracts complete readable text lines + interactive node bounds
 * - Types text reliably with focus -> clear/append -> ACTION_SET_TEXT -> verification -> Clipboard Paste fallback
 */
object ScreenInspector {

    fun captureFullSnapshot(
        primaryRoot: AccessibilityNodeInfo?,
        windows: List<AccessibilityWindowInfo>?,
        packageManager: PackageManager?,
        maxElements: Int = 140
    ): ScreenSnapshot {
        val windowRoots = buildList {
            if (!windows.isNullOrEmpty()) {
                windows.forEachIndexed { idx, win ->
                    val r = win.root
                    if (r != null && win.type != AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY) {
                        add(idx to r)
                    }
                }
            }
            if (isEmpty() && primaryRoot != null) {
                add(0 to primaryRoot)
            }
        }

        if (windowRoots.isEmpty()) {
            return ScreenSnapshot(summaryText = "No active foreground window detected.")
        }

        val activeRoot = primaryRoot ?: windowRoots.first().second
        val pkg = activeRoot.packageName?.toString().orEmpty()
        val appLabel = resolveAppLabel(pkg, packageManager)
        val elements = mutableListOf<ScreenElementInfo>()
        val textLines = LinkedHashSet<String>()
        var totalNodes = 0
        var hasScrollable = false

        fun walk(node: AccessibilityNodeInfo?, depth: Int, windowIdx: Int) {
            if (node == null || depth > 42 || totalNodes > 1600) return
            totalNodes++
            if (node.isScrollable) hasScrollable = true

            val rawText = node.text?.toString()?.trim().orEmpty()
            val rawDesc = node.contentDescription?.toString()?.trim().orEmpty()
            val hint = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                node.hintText?.toString()?.trim().orEmpty()
            } else {
                ""
            }
            val label = rawText.ifBlank { rawDesc }.ifBlank { hint }
            val viewId = node.viewIdResourceName.orEmpty().substringAfterLast('/')

            if (node.isVisibleToUser && label.isNotBlank()) {
                textLines.add(label.take(180))
            }

            val interesting = node.isVisibleToUser &&
                (label.isNotBlank() || node.isEditable || node.isClickable || node.isCheckable)

            if (interesting && elements.size < maxElements) {
                val rect = Rect()
                node.getBoundsInScreen(rect)
                if (rect.width() > 0 && rect.height() > 0) {
                    elements.add(
                        ScreenElementInfo(
                            label = label.ifBlank {
                                viewId.ifBlank { node.className?.toString()?.substringAfterLast('.') ?: "View" }
                            }.take(90),
                            viewId = viewId,
                            className = node.className?.toString()?.substringAfterLast('.').orEmpty(),
                            isClickable = isClickableOrHasClickableParent(node),
                            isEditable = node.isEditable,
                            isScrollable = node.isScrollable,
                            centerX = rect.centerX(),
                            centerY = rect.centerY(),
                            windowIndex = windowIdx
                        )
                    )
                }
            }

            for (i in 0 until node.childCount) {
                walk(node.getChild(i), depth + 1, windowIdx)
            }
        }

        windowRoots.forEach { (idx, winRoot) ->
            walk(winRoot, 0, idx)
        }

        val fullVisibleText = textLines.take(80).joinToString("\n")
        val summary = buildString {
            append("App: ").append(appLabel.ifBlank { pkg.ifBlank { "Unknown" } })
            if (pkg.isNotBlank()) append(" (").append(pkg).append(")")
            append(" • ").append(windowRoots.size).append(" window(s), ")
            append(elements.size).append(" UI items")
            if (elements.isNotEmpty()) {
                append("\nInteractive & Visible:\n")
                append(
                    elements.take(40).joinToString(" | ") { el ->
                        val kind = when {
                            el.isEditable -> "[Input]"
                            el.isClickable -> "[Tap]"
                            else -> ""
                        }
                        "$kind${el.label}"
                    }
                )
            }
        }

        return ScreenSnapshot(
            packageName = pkg,
            appDisplayName = appLabel.ifBlank { pkg },
            capturedAtMs = System.currentTimeMillis(),
            totalNodes = totalNodes,
            windowCount = windowRoots.size,
            hasScrollableContainer = hasScrollable,
            elements = elements,
            fullVisibleText = fullVisibleText,
            summaryText = summary
        )
    }

    private fun resolveAppLabel(pkg: String, pm: PackageManager?): String {
        if (pkg.isBlank() || pm == null) return pkg
        return runCatching {
            val info = pm.getApplicationInfo(pkg, 0)
            pm.getApplicationLabel(info).toString()
        }.getOrDefault(pkg)
    }

    fun findNodeRecursive(
        node: AccessibilityNodeInfo?,
        depth: Int = 0,
        predicate: (AccessibilityNodeInfo) -> Boolean
    ): AccessibilityNodeInfo? {
        if (node == null || depth > 42) return null
        if (predicate(node)) return node
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            val match = findNodeRecursive(child, depth + 1, predicate)
            if (match != null) return match
        }
        return null
    }

    fun findAllNodes(
        node: AccessibilityNodeInfo?,
        maxResults: Int = 60,
        depth: Int = 0,
        out: MutableList<AccessibilityNodeInfo> = mutableListOf(),
        predicate: (AccessibilityNodeInfo) -> Boolean
    ): List<AccessibilityNodeInfo> {
        if (node == null || depth > 42 || out.size >= maxResults) return out
        if (predicate(node)) out.add(node)
        for (i in 0 until node.childCount) {
            if (out.size >= maxResults) break
            val child = node.getChild(i) ?: continue
            findAllNodes(child, maxResults, depth + 1, out, predicate)
        }
        return out
    }

    fun findEditableNode(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        return findNodeRecursive(root) { node ->
            node.isVisibleToUser && node.isEditable
        } ?: findNodeRecursive(root) { node ->
            node.isEditable && (
                node.className?.toString() == "android.widget.EditText" ||
                    node.className?.toString()?.contains("EditText", ignoreCase = true) == true
                )
        }
    }

    fun isParentClickable(node: AccessibilityNodeInfo): Boolean {
        var current = node.parent
        var depth = 0
        while (current != null && depth < 6) {
            if (current.isClickable) return true
            current = current.parent
            depth++
        }
        return false
    }

    fun isClickableOrHasClickableParent(node: AccessibilityNodeInfo): Boolean {
        return node.isClickable || isParentClickable(node)
    }

    fun clickNodeOrParent(node: AccessibilityNodeInfo): Boolean {
        var current: AccessibilityNodeInfo? = node
        var depth = 0
        while (current != null && depth < 6) {
            if (current.isClickable && current.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                return true
            }
            current = current.parent
            depth++
        }
        return node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
    }

    fun getNodeBoundsCenter(node: AccessibilityNodeInfo): Pair<Float, Float>? {
        val rect = Rect()
        node.getBoundsInScreen(rect)
        if (rect.width() <= 0 || rect.height() <= 0) return null
        return rect.centerX().toFloat() to rect.centerY().toFloat()
    }

    /**
     * Human-like reliable text input engine:
     * 1. Focuses & taps the target node
     * 2. Clears or appends text cleanly
     * 3. Uses ACTION_SET_TEXT and verifies text actually took effect
     * 4. Falls back to ClipboardManager + ACTION_PASTE for multi-line code, WebViews, or custom EditTexts
     */
    fun typeTextHumanLike(
        context: Context,
        node: AccessibilityNodeInfo,
        text: String,
        append: Boolean = false
    ): Boolean {
        val existing = node.text?.toString().orEmpty()
        val finalText = if (append && existing.isNotBlank()) "$existing$text" else text

        node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        node.performAction(AccessibilityNodeInfo.ACTION_CLICK)

        if (!append && existing.isNotEmpty()) {
            val selArgs = Bundle().apply {
                putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, 0)
                putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, existing.length)
            }
            node.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, selArgs)
        }

        val setArgs = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, finalText)
        }
        val setSucceeded = node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, setArgs)
        if (setSucceeded) {
            runCatching { node.refresh() }
            val currentAfter = node.text?.toString().orEmpty()
            val expectedSnippet = finalText.take(12)
            if (finalText.isEmpty() || currentAfter.contains(expectedSnippet)) {
                return true
            }
        }

        // Clipboard Paste Fallback (essential for multi-line code editors, WebViews, and Meta AI / Gemini boxes)
        return runCatching {
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                ?: return@runCatching setSucceeded
            cm.setPrimaryClip(ClipData.newPlainText("assistant89_input", finalText))
            node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
            if (!append) {
                val len = node.text?.length ?: 0
                if (len > 0) {
                    val selAll = Bundle().apply {
                        putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, 0)
                        putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, len)
                    }
                    node.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, selAll)
                }
            }
            node.performAction(AccessibilityNodeInfo.ACTION_PASTE) || setSucceeded
        }.getOrDefault(setSucceeded)
    }

    fun scrollMainListForward(root: AccessibilityNodeInfo): Boolean {
        val scrollable = findNodeRecursive(root) { it.isScrollable && it.isVisibleToUser }
            ?: findNodeRecursive(root) { it.isScrollable }
            ?: return false
        return scrollable.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
    }

    fun scrollMainListBackward(root: AccessibilityNodeInfo): Boolean {
        val scrollable = findNodeRecursive(root) { it.isScrollable && it.isVisibleToUser }
            ?: findNodeRecursive(root) { it.isScrollable }
            ?: return false
        return scrollable.performAction(AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD)
    }
}
