package com.example.service

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Rect
import android.os.Bundle
import android.view.accessibility.AccessibilityNodeInfo
import com.example.data.ScreenElementInfo
import com.example.data.ScreenSnapshot

/**
 * Inspects the live Accessibility window hierarchy to build ScreenSnapshot context,
 * locate UI nodes reliably across apps, and apply text/click fallbacks.
 */
object ScreenInspector {

    fun captureSnapshot(
        root: AccessibilityNodeInfo?,
        packageManager: PackageManager?,
        maxElements: Int = 48
    ): ScreenSnapshot {
        if (root == null) {
            return ScreenSnapshot(summaryText = "No foreground window detected.")
        }
        val pkg = root.packageName?.toString().orEmpty()
        val appLabel = resolveAppLabel(pkg, packageManager)
        val elements = mutableListOf<ScreenElementInfo>()
        var totalNodes = 0
        var hasScrollable = false

        fun walk(node: AccessibilityNodeInfo?, depth: Int) {
            if (node == null || depth > 22 || totalNodes > 380) return
            totalNodes++
            if (node.isScrollable) hasScrollable = true

            val rawText = node.text?.toString()?.trim().orEmpty()
            val rawDesc = node.contentDescription?.toString()?.trim().orEmpty()
            val label = rawText.ifBlank { rawDesc }
            val viewId = node.viewIdResourceName.orEmpty().substringAfterLast('/')

            val interesting = (label.isNotBlank() || node.isEditable || node.isClickable) &&
                node.isVisibleToUser

            if (interesting && elements.size < maxElements) {
                val rect = Rect()
                node.getBoundsInScreen(rect)
                if (rect.width() > 0 && rect.height() > 0) {
                    elements.add(
                        ScreenElementInfo(
                            label = label.ifBlank { viewId.ifBlank { node.className?.toString()?.substringAfterLast('.') ?: "View" } }
                                .take(70),
                            viewId = viewId,
                            className = node.className?.toString()?.substringAfterLast('.').orEmpty(),
                            isClickable = isClickableOrHasClickableParent(node),
                            isEditable = node.isEditable,
                            isScrollable = node.isScrollable,
                            centerX = rect.centerX(),
                            centerY = rect.centerY()
                        )
                    )
                }
            }

            for (i in 0 until node.childCount) {
                walk(node.getChild(i), depth + 1)
            }
        }

        walk(root, 0)

        val summary = buildString {
            append("App: ").append(appLabel.ifBlank { pkg.ifBlank { "Unknown" } })
            if (pkg.isNotBlank()) append(" (").append(pkg).append(")")
            append(" • ").append(elements.size).append(" UI items")
            if (elements.isNotEmpty()) {
                append("\nVisible: ")
                append(
                    elements.take(18).joinToString(" | ") { el ->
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
            hasScrollableContainer = hasScrollable,
            elements = elements,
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
        if (node == null || depth > 26) return null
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
        maxResults: Int = 30,
        depth: Int = 0,
        out: MutableList<AccessibilityNodeInfo> = mutableListOf(),
        predicate: (AccessibilityNodeInfo) -> Boolean
    ): List<AccessibilityNodeInfo> {
        if (node == null || depth > 26 || out.size >= maxResults) return out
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
            node.isEditable && node.className?.toString() == "android.widget.EditText"
        }
    }

    fun isParentClickable(node: AccessibilityNodeInfo): Boolean {
        var current = node.parent
        var depth = 0
        while (current != null && depth < 5) {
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
        while (current != null && depth < 5) {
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

    fun setTextWithFallback(context: Context, node: AccessibilityNodeInfo, text: String): Boolean {
        node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        if (node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) {
            return true
        }
        // Fallback: Clipboard paste for custom editors (WhatsApp/YouTube/IG compose views)
        return runCatching {
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                ?: return@runCatching false
            cm.setPrimaryClip(ClipData.newPlainText("assistant89_input", text))
            node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
            node.performAction(AccessibilityNodeInfo.ACTION_PASTE)
        }.getOrDefault(false)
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
