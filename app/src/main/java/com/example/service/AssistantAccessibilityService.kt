package com.example.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Bitmap
import android.graphics.Path
import android.os.Build
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.example.config.Constants
import com.example.data.AssistantRuntimeHub
import com.example.data.LogLevel
import com.example.data.PendingWhatsAppReply
import com.example.data.ScreenSnapshot
import com.example.data.SecureConfigRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume

/**
 * Full-screen Accessibility automation agent for Assistant 89:
 * - Captures full multi-window UI hierarchies (WebViews, dialogs, scroll views) + API 30 screenshots
 * - Waits until target apps/screens finish loading before tapping
 * - Uses human-like typing (focus, clear/append, setText + verify + Clipboard paste)
 * - Fixes YouTube (Shorts & regular), WhatsApp (search, text, media, calls, Meta AI),
 *   Gemini app chat, Quick Settings toggles, File Manager search, Code Studio navigation, and Ludo taps
 */
class AssistantAccessibilityService : AccessibilityService() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val isDispatchingReply = AtomicBoolean(false)

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        AssistantRuntimeHub.updateAccessibilityStatus(true)
        refreshScreenSnapshot()
        AssistantRuntimeHub.addLog(
            LogLevel.INFO,
            "Accessibility Agent Connected",
            "Full multi-window UI vision, human-like typing, gestures, and multi-app automation active."
        )

        serviceScope.launch {
            AssistantRuntimeHub.pendingReply.collectLatest { pending ->
                if (pending != null) {
                    delay(250L)
                    tryDispatchPendingWhatsAppReply()
                }
            }
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        val pkg = event.packageName?.toString() ?: return

        if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            refreshScreenSnapshot()
        }

        if (pkg in Constants.WHATSAPP_PACKAGES && AssistantRuntimeHub.pendingReply.value != null) {
            tryDispatchPendingWhatsAppReply()
        }
    }

    override fun onInterrupt() {
        AssistantRuntimeHub.updateAccessibilityStatus(false)
    }

    override fun onDestroy() {
        super.onDestroy()
        if (instance === this) instance = null
        AssistantRuntimeHub.updateAccessibilityStatus(false)
        serviceScope.cancel()
    }

    // ------------------------------------------------------------------------
    // Full Screen Context & API 30+ Screenshot Capture
    // ------------------------------------------------------------------------

    fun refreshScreenSnapshot(): ScreenSnapshot {
        val snapshot = ScreenInspector.captureFullSnapshot(
            primaryRoot = rootInActiveWindow,
            windows = runCatching { windows }.getOrNull(),
            packageManager = packageManager
        )
        AssistantRuntimeHub.updateScreenSnapshot(snapshot)
        return snapshot
    }

    suspend fun captureAccessibilityScreenshotBitmap(): Bitmap? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        return suspendCancellableCoroutine { cont ->
            val dispatched = runCatching {
                takeScreenshot(
                    Display.DEFAULT_DISPLAY,
                    mainExecutor,
                    object : TakeScreenshotCallback {
                        override fun onSuccess(screenshot: ScreenshotResult) {
                            val bmp = runCatching {
                                Bitmap.wrapHardwareBuffer(screenshot.hardwareBuffer, screenshot.colorSpace)
                                    ?.copy(Bitmap.Config.ARGB_8888, false)
                            }.getOrNull()
                            runCatching { screenshot.hardwareBuffer.close() }
                            if (cont.isActive) cont.resume(bmp)
                        }

                        override fun onFailure(errorCode: Int) {
                            if (cont.isActive) cont.resume(null)
                        }
                    }
                )
            }
            if (dispatched.isFailure && cont.isActive) {
                cont.resume(null)
            }
        }
    }

    fun isYouTubeActive(): Boolean {
        return rootInActiveWindow?.packageName?.toString() == Constants.PACKAGE_YOUTUBE
    }

    suspend fun waitForPackageReady(
        expectedPackages: Set<String>,
        timeoutMs: Long = Constants.APP_LOAD_WAIT_TIMEOUT_MS
    ): Boolean {
        val start = System.currentTimeMillis()
        while (System.currentTimeMillis() - start < timeoutMs) {
            if (AssistantRuntimeHub.isAbortRequested()) return false
            val root = rootInActiveWindow
            val pkg = root?.packageName?.toString().orEmpty()
            if (pkg in expectedPackages && root != null && root.childCount > 0) {
                val snap = refreshScreenSnapshot()
                if (snap.elements.isNotEmpty() || snap.totalNodes >= 4) {
                    return true
                }
            }
            delay(Constants.UI_POLL_INTERVAL_MS)
        }
        refreshScreenSnapshot()
        return false
    }

    suspend fun waitForAnyEditableOrReady(timeoutMs: Long = 3_500L): Boolean {
        val start = System.currentTimeMillis()
        while (System.currentTimeMillis() - start < timeoutMs) {
            val root = rootInActiveWindow
            if (root != null && ScreenInspector.findEditableNode(root) != null) return true
            delay(180L)
        }
        return false
    }

    private suspend fun waitForNode(
        timeoutMs: Long = 4_200L,
        scrollAfterMs: Long = 1_400L,
        predicate: (AccessibilityNodeInfo) -> Boolean
    ): AccessibilityNodeInfo? {
        val start = System.currentTimeMillis()
        var scrollAttempts = 0
        while (System.currentTimeMillis() - start < timeoutMs) {
            if (AssistantRuntimeHub.isAbortRequested()) return null
            val root = rootInActiveWindow
            if (root != null) {
                val found = ScreenInspector.findNodeRecursive(root, predicate = predicate)
                if (found != null) return found
                val elapsed = System.currentTimeMillis() - start
                if (elapsed >= scrollAfterMs * (scrollAttempts + 1) && scrollAttempts < 2) {
                    scrollAttempts++
                    ScreenInspector.scrollMainListForward(root)
                }
            }
            delay(Constants.UI_POLL_INTERVAL_MS)
        }
        return null
    }

    // ------------------------------------------------------------------------
    // Smart Tap, Swipe & Global Navigation
    // ------------------------------------------------------------------------

    suspend fun smartTapNode(node: AccessibilityNodeInfo): Boolean {
        if (ScreenInspector.clickNodeOrParent(node)) {
            return true
        }
        val center = ScreenInspector.getNodeBoundsCenter(node) ?: return false
        return dispatchTapGesture(center.first, center.second)
    }

    suspend fun dispatchTapGesture(x: Float, y: Float): Boolean {
        if (x < 0f || y < 0f) return false
        val path = Path().apply { moveTo(x, y) }
        val stroke = GestureDescription.StrokeDescription(path, 0L, 85L)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        return suspendCancellableCoroutine { cont ->
            val dispatched = dispatchGesture(gesture, object : GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) {
                    if (cont.isActive) cont.resume(true)
                }

                override fun onCancelled(gestureDescription: GestureDescription?) {
                    if (cont.isActive) cont.resume(false)
                }
            }, null)
            if (!dispatched && cont.isActive) cont.resume(false)
        }
    }

    suspend fun dispatchNormalizedTap(xRatio: Float, yRatio: Float): Boolean {
        val dm = resources.displayMetrics
        val x = dm.widthPixels * xRatio.coerceIn(0.04f, 0.96f)
        val y = dm.heightPixels * yRatio.coerceIn(0.04f, 0.96f)
        return dispatchTapGesture(x, y)
    }

    suspend fun scrollScreen(direction: String): Boolean {
        val dir = direction.uppercase()
        val dm = resources.displayMetrics
        val w = dm.widthPixels.toFloat()
        val h = dm.heightPixels.toFloat()

        val root = rootInActiveWindow
        if (root != null) {
            if (dir == "DOWN" && ScreenInspector.scrollMainListForward(root)) return true
            if (dir == "UP" && ScreenInspector.scrollMainListBackward(root)) return true
        }

        val (sx, sy, ex, ey) = when (dir) {
            "UP" -> listOf(w * 0.5f, h * 0.30f, w * 0.5f, h * 0.78f)
            "LEFT" -> listOf(w * 0.82f, h * 0.5f, w * 0.18f, h * 0.5f)
            "RIGHT" -> listOf(w * 0.18f, h * 0.5f, w * 0.82f, h * 0.5f)
            else -> listOf(w * 0.5f, h * 0.76f, w * 0.5f, h * 0.25f)
        }
        return dispatchSwipeGesture(sx, sy, ex, ey, 340L)
    }

    suspend fun dispatchSwipeGesture(
        startX: Float,
        startY: Float,
        endX: Float,
        endY: Float,
        durationMs: Long = 320L
    ): Boolean {
        val path = Path().apply {
            moveTo(startX, startY)
            lineTo(endX, endY)
        }
        val stroke = GestureDescription.StrokeDescription(path, 0L, durationMs.coerceIn(100L, 1200L))
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        return suspendCancellableCoroutine { cont ->
            val dispatched = dispatchGesture(gesture, object : GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) {
                    if (cont.isActive) cont.resume(true)
                }

                override fun onCancelled(gestureDescription: GestureDescription?) {
                    if (cont.isActive) cont.resume(false)
                }
            }, null)
            if (!dispatched && cont.isActive) cont.resume(false)
        }
    }

    fun performGlobalNavigation(actionName: String): Boolean {
        val code = when (actionName.uppercase()) {
            "BACK" -> GLOBAL_ACTION_BACK
            "HOME" -> GLOBAL_ACTION_HOME
            "RECENTS" -> GLOBAL_ACTION_RECENTS
            "NOTIFICATIONS" -> GLOBAL_ACTION_NOTIFICATIONS
            "QUICK_SETTINGS" -> GLOBAL_ACTION_QUICK_SETTINGS
            else -> GLOBAL_ACTION_BACK
        }
        return performGlobalAction(code)
    }

    // ------------------------------------------------------------------------
    // Generic Element Tap & Human-Like Full Keyboard Typing
    // ------------------------------------------------------------------------

    suspend fun tapElementByLabel(label: String): Boolean {
        val clean = label.trim()
        if (clean.isBlank()) return false
        val tokens = clean.lowercase().split(" ").filter { it.length >= 2 }

        val target = waitForNode(timeoutMs = 3_800L, scrollAfterMs = 1_100L) { node ->
            if (!node.isVisibleToUser || node.isEditable) return@waitForNode false
            val text = node.text?.toString()?.trim().orEmpty()
            val desc = node.contentDescription?.toString()?.trim().orEmpty()
            val id = node.viewIdResourceName.orEmpty().lowercase()
            val matches = text.contains(clean, ignoreCase = true) ||
                desc.contains(clean, ignoreCase = true) ||
                (tokens.size >= 2 && tokens.all { t -> text.contains(t, true) || desc.contains(t, true) }) ||
                id.contains(clean.lowercase().replace(" ", "_"))
            matches && ScreenInspector.isClickableOrHasClickableParent(node)
        } ?: waitForNode(timeoutMs = 1_600L, scrollAfterMs = 1_200L) { node ->
            if (!node.isVisibleToUser) return@waitForNode false
            val text = node.text?.toString()?.trim().orEmpty()
            val desc = node.contentDescription?.toString()?.trim().orEmpty()
            text.contains(clean, ignoreCase = true) || desc.contains(clean, ignoreCase = true)
        }

        if (target == null) return false
        val tapped = smartTapNode(target)
        if (tapped) delay(520L)
        refreshScreenSnapshot()
        return tapped
    }

    suspend fun typeIntoFocusedOrMatchingField(
        textToType: String,
        hintFilter: String = "",
        append: Boolean = false,
        submitAfter: Boolean = false
    ): Boolean {
        val root = rootInActiveWindow ?: return false
        val field = if (hintFilter.isNotBlank()) {
            ScreenInspector.findNodeRecursive(root) { node ->
                node.isEditable && (
                    node.hintText?.toString()?.contains(hintFilter, ignoreCase = true) == true ||
                        node.text?.toString()?.contains(hintFilter, ignoreCase = true) == true ||
                        node.contentDescription?.toString()?.contains(hintFilter, ignoreCase = true) == true
                    )
            } ?: ScreenInspector.findEditableNode(root)
        } else {
            ScreenInspector.findEditableNode(root)
        } ?: return false

        smartTapNode(field)
        delay(220L)
        val ok = ScreenInspector.typeTextHumanLike(applicationContext, field, textToType, append = append)
        if (!ok) return false

        if (submitAfter) {
            delay(350L)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                if (field.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)) {
                    return true
                }
            }
            val sendBtn = findGenericSendButton(rootInActiveWindow ?: root)
            if (sendBtn != null) {
                smartTapNode(sendBtn)
            }
        }
        return true
    }

    private fun findGenericSendButton(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        return ScreenInspector.findNodeRecursive(root) { node ->
            if (!node.isVisibleToUser || !node.isEnabled) return@findNodeRecursive false
            val desc = node.contentDescription?.toString()?.trim().orEmpty().lowercase()
            val text = node.text?.toString()?.trim().orEmpty().lowercase()
            val id = node.viewIdResourceName.orEmpty().lowercase()
            ScreenInspector.isClickableOrHasClickableParent(node) && (
                desc == "send" || desc.contains("send message") || desc == "submit" ||
                    text == "send" || text == "ok" || text == "create" || text == "save" ||
                    id.contains("send") || id.contains("submit")
                )
        }
    }

    // ------------------------------------------------------------------------
    // Quick Settings & Device Toggle Automation
    // ------------------------------------------------------------------------

    suspend fun toggleQuickSettingTile(tileKeywords: List<String>): Boolean {
        performGlobalAction(GLOBAL_ACTION_QUICK_SETTINGS)
        delay(850L)

        // Attempt 1: Look on first Quick Settings page
        var tile = findQuickSettingsTile(tileKeywords)
        if (tile == null) {
            // Swipe horizontally to page 2 of Quick Settings tiles
            scrollScreen("LEFT")
            delay(650L)
            tile = findQuickSettingsTile(tileKeywords)
        }

        if (tile != null && smartTapNode(tile)) {
            delay(500L)
            performGlobalAction(GLOBAL_ACTION_BACK)
            return true
        }
        performGlobalAction(GLOBAL_ACTION_BACK)
        return false
    }

    private fun findQuickSettingsTile(keywords: List<String>): AccessibilityNodeInfo? {
        val root = rootInActiveWindow ?: return null
        return ScreenInspector.findNodeRecursive(root) { node ->
            if (!node.isVisibleToUser) return@findNodeRecursive false
            val label = node.text?.toString()?.lowercase().orEmpty()
            val desc = node.contentDescription?.toString()?.lowercase().orEmpty()
            val matches = keywords.any { kw -> label.contains(kw) || desc.contains(kw) }
            matches && ScreenInspector.isClickableOrHasClickableParent(node)
        }
    }

    suspend fun tapSettingsToggleSwitch(keywords: List<String>): Boolean {
        val target = waitForNode(timeoutMs = 3_200L, scrollAfterMs = 1_000L) { node ->
            if (!node.isVisibleToUser) return@waitForNode false
            val className = node.className?.toString().orEmpty()
            val text = node.text?.toString()?.lowercase().orEmpty()
            val desc = node.contentDescription?.toString()?.lowercase().orEmpty()
            val isSwitch = className.contains("Switch") || node.isCheckable
            val matchesText = keywords.any { text.contains(it) || desc.contains(it) }
            (isSwitch || matchesText) && ScreenInspector.isClickableOrHasClickableParent(node)
        } ?: return false
        return smartTapNode(target)
    }

    // ------------------------------------------------------------------------
    // Search In Active App
    // ------------------------------------------------------------------------

    suspend fun performSearchInActiveApp(query: String): Boolean {
        val root = rootInActiveWindow ?: return false
        val pkg = root.packageName?.toString().orEmpty()

        var editNode = findSearchEditText(root, pkg)
        if (editNode == null) {
            val searchButton = ScreenInspector.findNodeRecursive(root) { node ->
                if (!node.isVisibleToUser) return@findNodeRecursive false
                val id = node.viewIdResourceName.orEmpty().lowercase()
                val desc = node.contentDescription?.toString()?.trim().orEmpty().lowercase()
                val text = node.text?.toString()?.trim().orEmpty().lowercase()
                ScreenInspector.isClickableOrHasClickableParent(node) && (
                    id.contains("menu_item_search") ||
                        id.contains("menuitem_search") ||
                        id.contains("search_button") ||
                        id.contains("search_bar") ||
                        id.contains("action_search") ||
                        desc == "search" ||
                        desc.contains("search youtube") ||
                        desc.contains("ask meta ai") ||
                        desc.contains("खोजें") ||
                        text == "search" ||
                        text.contains("search youtube") ||
                        text.contains("ask meta ai")
                    )
            }

            if (searchButton != null) {
                smartTapNode(searchButton)
                waitForAnyEditableOrReady(timeoutMs = 2_400L)
                val refreshed = rootInActiveWindow ?: return false
                editNode = findSearchEditText(refreshed, pkg)
            }
        }

        val input = editNode ?: return false
        smartTapNode(input)
        delay(200L)
        if (!ScreenInspector.typeTextHumanLike(applicationContext, input, query)) return false
        delay(650L)

        if (pkg in Constants.WHATSAPP_PACKAGES) {
            delay(500L)
            return true
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            if (input.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)) {
                delay(950L)
                refreshScreenSnapshot()
                return true
            }
        }

        val afterTypeRoot = rootInActiveWindow ?: return true
        val suggestion = ScreenInspector.findNodeRecursive(afterTypeRoot) { node ->
            val id = node.viewIdResourceName.orEmpty().lowercase()
            val text = node.text?.toString()?.trim().orEmpty()
            !node.isEditable &&
                (id.contains("search_suggestion") || id.contains("text")) &&
                text.equals(query, ignoreCase = true)
        }
        if (suggestion != null && smartTapNode(suggestion)) {
            delay(950L)
            return true
        }

        val submitBtn = ScreenInspector.findNodeRecursive(afterTypeRoot) { node ->
            val desc = node.contentDescription?.toString()?.lowercase().orEmpty()
            val id = node.viewIdResourceName.orEmpty().lowercase()
            ScreenInspector.isClickableOrHasClickableParent(node) && (
                id.contains("search_go_btn") ||
                    desc == "search" ||
                    desc.contains("submit")
                )
        }
        return submitBtn?.let { smartTapNode(it) } ?: true
    }

    // ------------------------------------------------------------------------
    // YouTube Multi-Step Actions
    // ------------------------------------------------------------------------

    suspend fun tapChannelOrTextResult(query: String): Boolean {
        val cleanQuery = query.trim()
        if (cleanQuery.isBlank()) return false

        val match = waitForNode(timeoutMs = 4_500L, scrollAfterMs = 1_300L) { node ->
            if (!node.isVisibleToUser || node.isEditable) return@waitForNode false
            val text = node.text?.toString()?.trim().orEmpty()
            val desc = node.contentDescription?.toString()?.trim().orEmpty()
            val id = node.viewIdResourceName.orEmpty().lowercase()
            val matchesText = text.contains(cleanQuery, ignoreCase = true) ||
                desc.contains(cleanQuery, ignoreCase = true)
            matchesText && (id.contains("channel") || id.contains("title") || ScreenInspector.isClickableOrHasClickableParent(node))
        } ?: return false

        val tapped = smartTapNode(match)
        if (tapped) delay(1_100L)
        refreshScreenSnapshot()
        return tapped
    }

    suspend fun tapSubscribeButton(): Boolean {
        val root = rootInActiveWindow ?: return false
        val alreadySubscribed = ScreenInspector.findNodeRecursive(root) { node ->
            if (!node.isVisibleToUser) return@findNodeRecursive false
            val text = node.text?.toString()?.trim().orEmpty().lowercase()
            val desc = node.contentDescription?.toString()?.trim().orEmpty().lowercase()
            text == "subscribed" || desc.startsWith("subscribed to") || desc == "subscribed"
        }
        if (alreadySubscribed != null) return true

        val subscribeNode = waitForNode(timeoutMs = 3_800L, scrollAfterMs = 1_200L) { node ->
            if (!node.isVisibleToUser) return@waitForNode false
            val text = node.text?.toString()?.trim().orEmpty().lowercase()
            val desc = node.contentDescription?.toString()?.trim().orEmpty().lowercase()
            val id = node.viewIdResourceName.orEmpty().lowercase()
            (text == "subscribe" || text == "सदस्यता लें" ||
                desc == "subscribe" || desc.startsWith("subscribe to") ||
                (id.contains("subscribe_button") && !text.contains("subscribed"))) &&
                !text.contains("subscribed")
        } ?: return false

        val tapped = smartTapNode(subscribeNode)
        if (tapped) delay(600L)
        return tapped
    }

    suspend fun selectYouTubeVideo(mode: String): Boolean {
        val root = rootInActiveWindow ?: return false
        val normalized = mode.uppercase()

        if (normalized == "SHORT") {
            val shortsTab = ScreenInspector.findNodeRecursive(root) { node ->
                val text = node.text?.toString()?.trim().orEmpty()
                val desc = node.contentDescription?.toString()?.trim().orEmpty()
                node.isVisibleToUser && !node.isEditable &&
                    (text.equals("Shorts", ignoreCase = true) || desc.equals("Shorts", ignoreCase = true)) &&
                    ScreenInspector.isClickableOrHasClickableParent(node)
            }
            if (shortsTab != null) {
                smartTapNode(shortsTab)
                delay(1_100L)
            }

            val shortCard = waitForNode(timeoutMs = 4_000L, scrollAfterMs = 1_300L) { node ->
                if (!node.isVisibleToUser || node.isEditable) return@waitForNode false
                val desc = node.contentDescription?.toString().orEmpty()
                val text = node.text?.toString().orEmpty()
                val id = node.viewIdResourceName.orEmpty().lowercase()
                (id.contains("reel") ||
                    id.contains("shorts") ||
                    desc.contains("Shorts", ignoreCase = true) ||
                    desc.contains("short", ignoreCase = true) ||
                    text.contains("#shorts", ignoreCase = true)) &&
                    ScreenInspector.isClickableOrHasClickableParent(node)
            }
            if (shortCard != null && smartTapNode(shortCard)) {
                delay(1_400L)
                refreshScreenSnapshot()
                return true
            }
        } else if (normalized == "LONG") {
            val videosTab = ScreenInspector.findNodeRecursive(root) { node ->
                val text = node.text?.toString()?.trim().orEmpty()
                node.isVisibleToUser && !node.isEditable &&
                    text.equals("Videos", ignoreCase = true) &&
                    ScreenInspector.isClickableOrHasClickableParent(node)
            }
            if (videosTab != null) {
                smartTapNode(videosTab)
                delay(1_000L)
            }
        }

        val videoNode = waitForNode(timeoutMs = 4_200L, scrollAfterMs = 1_300L) { node ->
            if (!node.isVisibleToUser || node.isEditable) return@waitForNode false
            val desc = node.contentDescription?.toString().orEmpty()
            val text = node.text?.toString().orEmpty()
            val id = node.viewIdResourceName.orEmpty().lowercase()
            val looksLikeVideo = desc.contains("minutes", ignoreCase = true) ||
                desc.contains("seconds", ignoreCase = true) ||
                desc.contains("views", ignoreCase = true) ||
                Regex("""\b\d{1,2}:\d{2}\b""").containsMatchIn(text) ||
                id.contains("video_info") ||
                id.contains("thumbnail")

            if (normalized == "SHORT" && desc.contains("minutes", ignoreCase = true)) {
                false
            } else {
                looksLikeVideo && ScreenInspector.isClickableOrHasClickableParent(node)
            }
        } ?: return false

        val tapped = smartTapNode(videoNode)
        if (tapped) delay(1_500L)
        refreshScreenSnapshot()
        return tapped
    }

    suspend fun tapLikeButton(): Boolean {
        val likeNode = waitForNode(timeoutMs = 3_800L, scrollAfterMs = 1_200L) { node ->
            if (!node.isVisibleToUser) return@waitForNode false
            val id = node.viewIdResourceName.orEmpty().lowercase()
            val desc = node.contentDescription?.toString()?.trim().orEmpty().lowercase()
            val text = node.text?.toString()?.trim().orEmpty().lowercase()
            val isDislike = desc.contains("dislike") || id.contains("dislike")
            !isDislike && (
                id.contains("like_button") ||
                    id.contains("reel_like") ||
                    desc.contains("like this video") ||
                    desc.contains("i like this") ||
                    desc == "like" ||
                    desc.startsWith("like ") ||
                    text == "like"
                ) && ScreenInspector.isClickableOrHasClickableParent(node)
        } ?: return false

        val tapped = smartTapNode(likeNode)
        if (tapped) delay(500L)
        return tapped
    }

    suspend fun postYouTubeComment(commentText: String): Boolean {
        var root = rootInActiveWindow ?: return false
        var commentEdit = ScreenInspector.findEditableNode(root)

        if (commentEdit == null) {
            val commentsTrigger = waitForNode(timeoutMs = 4_200L, scrollAfterMs = 1_100L) { node ->
                if (!node.isVisibleToUser || node.isEditable) return@waitForNode false
                val text = node.text?.toString()?.trim().orEmpty().lowercase()
                val desc = node.contentDescription?.toString()?.trim().orEmpty().lowercase()
                val id = node.viewIdResourceName.orEmpty().lowercase()
                (text.contains("add a comment") ||
                    text == "comments" ||
                    text.startsWith("comments ") ||
                    desc.contains("add a comment") ||
                    desc.contains("view comments") ||
                    desc.contains("comments") ||
                    id.contains("comment_composer") ||
                    id.contains("comments_entry") ||
                    id.contains("reel_comment")) &&
                    ScreenInspector.isClickableOrHasClickableParent(node)
            } ?: return false

            smartTapNode(commentsTrigger)
            delay(950L)
            root = rootInActiveWindow ?: return false

            commentEdit = ScreenInspector.findEditableNode(root)
            if (commentEdit == null) {
                val addPrompt = waitForNode(timeoutMs = 2_400L, scrollAfterMs = 2_400L) { node ->
                    if (!node.isVisibleToUser) return@waitForNode false
                    val text = node.text?.toString()?.lowercase().orEmpty()
                    val desc = node.contentDescription?.toString()?.lowercase().orEmpty()
                    (text.contains("add a comment") || desc.contains("add a comment")) &&
                        ScreenInspector.isClickableOrHasClickableParent(node)
                }
                if (addPrompt != null) {
                    smartTapNode(addPrompt)
                    waitForAnyEditableOrReady(timeoutMs = 2_200L)
                    root = rootInActiveWindow ?: return false
                    commentEdit = ScreenInspector.findEditableNode(root)
                }
            }
        }

        val input = commentEdit ?: return false
        smartTapNode(input)
        delay(220L)
        if (!ScreenInspector.typeTextHumanLike(applicationContext, input, commentText)) return false
        delay(500L)

        val sendButton = waitForNode(timeoutMs = 2_600L, scrollAfterMs = 2_600L) { node ->
            if (!node.isVisibleToUser) return@waitForNode false
            val desc = node.contentDescription?.toString()?.trim().orEmpty().lowercase()
            val text = node.text?.toString()?.trim().orEmpty().lowercase()
            val id = node.viewIdResourceName.orEmpty().lowercase()
            node.isEnabled && ScreenInspector.isClickableOrHasClickableParent(node) && (
                desc == "send" ||
                    desc == "comment" ||
                    desc.contains("post comment") ||
                    text == "send" ||
                    id.contains("send_button") ||
                    id.contains("comment_send")
                )
        } ?: return false

        val tapped = smartTapNode(sendButton)
        if (tapped) delay(600L)
        return tapped
    }

    // ------------------------------------------------------------------------
    // WhatsApp, Meta AI & Gemini App Interactive Chat Helpers
    // ------------------------------------------------------------------------

    suspend fun openWhatsAppContactChat(contactName: String): Boolean {
        val cleanContact = contactName.trim()
        if (cleanContact.isBlank()) return false
        val contactTokens = cleanContact.lowercase().split(" ").filter { it.length >= 2 }

        val root = rootInActiveWindow ?: return false
        val pkg = root.packageName?.toString().orEmpty()
        if (pkg !in Constants.WHATSAPP_PACKAGES) return false

        val headerMatch = ScreenInspector.findNodeRecursive(root) { node ->
            val id = node.viewIdResourceName.orEmpty().lowercase()
            val text = node.text?.toString().orEmpty()
            (id.contains("conversation_contact_name") || id.contains("toolbar_title")) &&
                matchesContactName(text, cleanContact, contactTokens)
        }
        if (headerMatch != null) return true

        if (findWhatsAppInputNode(root, pkg) != null) {
            performGlobalAction(GLOBAL_ACTION_BACK)
            delay(650L)
        }

        val refreshedHome = rootInActiveWindow ?: root
        // Special shortcut for Meta AI FAB / row in WhatsApp
        if (cleanContact.equals("Meta AI", ignoreCase = true)) {
            val metaAiFab = ScreenInspector.findNodeRecursive(refreshedHome) { node ->
                val desc = node.contentDescription?.toString()?.lowercase().orEmpty()
                val text = node.text?.toString()?.lowercase().orEmpty()
                node.isVisibleToUser && (desc.contains("meta ai") || text == "meta ai") &&
                    ScreenInspector.isClickableOrHasClickableParent(node)
            }
            if (metaAiFab != null && smartTapNode(metaAiFab)) {
                if (waitForWhatsAppChatOpen(pkg)) return true
            }
        }

        val directRow = findMatchingWhatsAppRow(refreshedHome, cleanContact, contactTokens)
        if (directRow != null && smartTapNode(directRow)) {
            if (waitForWhatsAppChatOpen(pkg)) return true
        }

        if (!performSearchInActiveApp(cleanContact)) return false
        delay(950L)

        val contactRow = waitForNode(timeoutMs = 4_000L, scrollAfterMs = 1_500L) { node ->
            if (!node.isVisibleToUser || node.isEditable) return@waitForNode false
            val text = node.text?.toString().orEmpty()
            val id = node.viewIdResourceName.orEmpty().lowercase()
            val isRow = id.contains("contact_name") || id.contains("row") ||
                ScreenInspector.isClickableOrHasClickableParent(node)
            isRow && matchesContactName(text, cleanContact, contactTokens)
        } ?: return false

        if (!smartTapNode(contactRow)) return false
        return waitForWhatsAppChatOpen(pkg)
    }

    private fun findMatchingWhatsAppRow(
        root: AccessibilityNodeInfo,
        fullContact: String,
        tokens: List<String>
    ): AccessibilityNodeInfo? {
        return ScreenInspector.findNodeRecursive(root) { node ->
            if (!node.isVisibleToUser || node.isEditable) return@findNodeRecursive false
            val id = node.viewIdResourceName.orEmpty().lowercase()
            val text = node.text?.toString().orEmpty()
            (id.contains("conversations_row_contact_name") || id.contains("contact_name")) &&
                matchesContactName(text, fullContact, tokens)
        }
    }

    private fun matchesContactName(
        candidateText: String,
        fullContact: String,
        tokens: List<String>
    ): Boolean {
        val text = candidateText.trim()
        if (text.isBlank()) return false
        if (text.contains(fullContact, ignoreCase = true)) return true
        return tokens.isNotEmpty() && tokens.all { token -> text.contains(token, ignoreCase = true) }
    }

    private suspend fun waitForWhatsAppChatOpen(pkg: String): Boolean {
        val start = System.currentTimeMillis()
        while (System.currentTimeMillis() - start < 4_500L) {
            val root = rootInActiveWindow
            if (root != null && findWhatsAppInputNode(root, pkg) != null) {
                refreshScreenSnapshot()
                return true
            }
            delay(200L)
        }
        return false
    }

    suspend fun sendMessageInActiveAiOrWhatsAppChat(messageText: String): Boolean {
        val root = rootInActiveWindow ?: return false
        val pkg = root.packageName?.toString().orEmpty()
        val inputNode = if (pkg in Constants.WHATSAPP_PACKAGES) {
            findWhatsAppInputNode(root, pkg)
        } else {
            ScreenInspector.findEditableNode(root)
        } ?: return false

        smartTapNode(inputNode)
        delay(220L)
        if (!ScreenInspector.typeTextHumanLike(applicationContext, inputNode, messageText)) return false
        delay(360L)

        val refreshed = rootInActiveWindow ?: root
        val sendBtn = if (pkg in Constants.WHATSAPP_PACKAGES) {
            findWhatsAppSendButton(refreshed, pkg)
        } else {
            findGenericSendButton(refreshed)
        }
        if (sendBtn != null && sendBtn.isEnabled && smartTapNode(sendBtn)) {
            delay(400L)
            return true
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            return inputNode.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
        }
        return false
    }

    fun readLatestChatResponseOnScreen(ignoreSentText: String): String {
        val snap = refreshScreenSnapshot()
        val lines = snap.fullVisibleText.lines()
            .map { it.trim() }
            .filter {
                it.length >= 6 &&
                    !it.equals(ignoreSentText.trim(), ignoreCase = true) &&
                    !it.equals("Message", ignoreCase = true) &&
                    !it.equals("Ask Meta AI or Search", ignoreCase = true) &&
                    !it.equals("Ask Gemini", ignoreCase = true) &&
                    !it.matches(Regex("""^\d{1,2}:\d{2}\s*(?:am|pm)?$""", RegexOption.IGNORE_CASE))
            }
        return lines.lastOrNull().orEmpty()
    }

    suspend fun sendWhatsAppMessageToContact(contactName: String, messageText: String): Boolean {
        if (!openWhatsAppContactChat(contactName)) return false
        return sendMessageInActiveAiOrWhatsAppChat(messageText)
    }

    suspend fun sendWhatsAppMediaToContact(
        contactName: String,
        mediaType: String,
        caption: String
    ): Boolean {
        if (!openWhatsAppContactChat(contactName)) return false
        val chatRoot = rootInActiveWindow ?: return false

        val attachBtn = ScreenInspector.findNodeRecursive(chatRoot) { node ->
            val id = node.viewIdResourceName.orEmpty().lowercase()
            val desc = node.contentDescription?.toString()?.lowercase().orEmpty()
            node.isVisibleToUser && ScreenInspector.isClickableOrHasClickableParent(node) && (
                id.contains("input_attach_button") ||
                    desc == "attach" ||
                    desc.contains("attach")
                )
        } ?: return false

        if (!smartTapNode(attachBtn)) return false
        delay(750L)

        val galleryOption = waitForNode(timeoutMs = 3_000L, scrollAfterMs = 2_800L) { node ->
            val text = node.text?.toString()?.lowercase().orEmpty()
            val desc = node.contentDescription?.toString()?.lowercase().orEmpty()
            node.isVisibleToUser && (text == "gallery" || desc == "gallery" || text.contains("photos")) &&
                ScreenInspector.isClickableOrHasClickableParent(node)
        } ?: return false

        if (!smartTapNode(galleryOption)) return false
        delay(1_100L)

        if (mediaType.equals("VIDEO", ignoreCase = true)) {
            val videosTab = ScreenInspector.findNodeRecursive(rootInActiveWindow) { node ->
                val text = node.text?.toString()?.lowercase().orEmpty()
                node.isVisibleToUser && (text == "videos" || text == "video") &&
                    ScreenInspector.isClickableOrHasClickableParent(node)
            }
            if (videosTab != null) {
                smartTapNode(videosTab)
                delay(700L)
            }
        }

        val mediaItem = waitForNode(timeoutMs = 3_500L, scrollAfterMs = 3_000L) { node ->
            val id = node.viewIdResourceName.orEmpty().lowercase()
            val desc = node.contentDescription?.toString()?.lowercase().orEmpty()
            node.isVisibleToUser && ScreenInspector.isClickableOrHasClickableParent(node) && (
                id.contains("thumbnail") ||
                    id.contains("media") ||
                    desc.contains("photo") ||
                    desc.contains("video")
                )
        } ?: return false

        if (!smartTapNode(mediaItem)) return false
        delay(1_100L)

        val previewRoot = rootInActiveWindow ?: return false
        if (caption.isNotBlank()) {
            val captionEdit = ScreenInspector.findEditableNode(previewRoot)
            if (captionEdit != null) {
                ScreenInspector.typeTextHumanLike(applicationContext, captionEdit, caption)
                delay(250L)
            }
        }

        val sendMediaBtn = waitForNode(timeoutMs = 3_000L, scrollAfterMs = 2_800L) { node ->
            val id = node.viewIdResourceName.orEmpty().lowercase()
            val desc = node.contentDescription?.toString()?.lowercase().orEmpty()
            node.isVisibleToUser && node.isEnabled && ScreenInspector.isClickableOrHasClickableParent(node) && (
                id.contains("send") || desc == "send"
                )
        } ?: return false

        return smartTapNode(sendMediaBtn)
    }

    suspend fun triggerCallInActiveApp(contactName: String, isVideoCall: Boolean): Boolean {
        val root = rootInActiveWindow ?: return false
        val pkg = root.packageName?.toString().orEmpty()

        if (pkg in Constants.WHATSAPP_PACKAGES && contactName.isNotBlank()) {
            if (!openWhatsAppContactChat(contactName)) return false
            delay(400L)
        }

        val callNode = waitForNode(timeoutMs = 3_500L, scrollAfterMs = 3_200L) { node ->
            if (!node.isVisibleToUser) return@waitForNode false
            val id = node.viewIdResourceName.orEmpty().lowercase()
            val desc = node.contentDescription?.toString()?.lowercase().orEmpty()
            val text = node.text?.toString()?.lowercase().orEmpty()
            val matchesType = if (isVideoCall) {
                id.contains("video_call") || desc.contains("video call") || text.contains("video call")
            } else {
                id.contains("voice_call") || id.contains("audio_call") ||
                    desc.contains("voice call") || desc.contains("audio call") ||
                    desc == "call" || text == "call"
            }
            matchesType && ScreenInspector.isClickableOrHasClickableParent(node)
        } ?: return false

        if (!smartTapNode(callNode)) return false
        delay(750L)

        val confirmBtn = ScreenInspector.findNodeRecursive(rootInActiveWindow) { node ->
            val text = node.text?.toString()?.lowercase().orEmpty()
            node.isVisibleToUser && (text == "call" || text == "start call") &&
                ScreenInspector.isClickableOrHasClickableParent(node)
        }
        if (confirmBtn != null) {
            smartTapNode(confirmBtn)
        }
        return true
    }

    // ------------------------------------------------------------------------
    // WhatsApp Ongoing Auto-Reply Dispatch
    // ------------------------------------------------------------------------

    private fun tryDispatchPendingWhatsAppReply() {
        val pending = AssistantRuntimeHub.pendingReply.value ?: return
        val config = SecureConfigRepository.getInstance(applicationContext).currentConfig
        if (!config.autoReplyEnabled) {
            AssistantRuntimeHub.clearPendingReplies()
            return
        }

        if (System.currentTimeMillis() - pending.createdAtMs > 25_000L) {
            AssistantRuntimeHub.consumePendingReply(pending.id)
            return
        }

        val root = rootInActiveWindow ?: return
        val activePkg = root.packageName?.toString() ?: return
        if (activePkg !in Constants.WHATSAPP_PACKAGES) return
        if (!isDispatchingReply.compareAndSet(false, true)) return

        serviceScope.launch {
            try {
                executeReplyInWhatsAppChat(root, activePkg, pending)
            } finally {
                isDispatchingReply.set(false)
            }
        }
    }

    private suspend fun executeReplyInWhatsAppChat(
        root: AccessibilityNodeInfo,
        packageName: String,
        pending: PendingWhatsAppReply
    ) {
        val inputNode = findWhatsAppInputNode(root, packageName) ?: return
        if (!ScreenInspector.typeTextHumanLike(applicationContext, inputNode, pending.replyText)) {
            AssistantRuntimeHub.addLog(
                LogLevel.WARNING,
                "WhatsApp Input Busy",
                "Could not type reply for ${pending.chatTitle}."
            )
            return
        }

        delay(280L)
        if (!SecureConfigRepository.getInstance(applicationContext).currentConfig.autoReplyEnabled) {
            AssistantRuntimeHub.consumePendingReply(pending.id)
            return
        }

        val refreshedRoot = rootInActiveWindow ?: root
        val sendButton = findWhatsAppSendButton(refreshedRoot, packageName)
        if (sendButton != null && sendButton.isEnabled && smartTapNode(sendButton)) {
            AssistantRuntimeHub.consumePendingReply(pending.id)
            AssistantRuntimeHub.addLog(
                LogLevel.SUCCESS,
                "WhatsApp Sent (${pending.chatTitle})",
                pending.replyText.take(120)
            )
        } else {
            AssistantRuntimeHub.addLog(
                LogLevel.WARNING,
                "Send Button Missing",
                "Open the target WhatsApp chat to send reply."
            )
        }
    }

    private fun findSearchEditText(root: AccessibilityNodeInfo, pkg: String): AccessibilityNodeInfo? {
        val knownIds = listOf(
            "$pkg:id/search_edit_text",
            "$pkg:id/search_src_text",
            "$pkg:id/search_bar_text",
            "$pkg:id/url_bar"
        )
        for (id in knownIds) {
            val found = root.findAccessibilityNodeInfosByViewId(id)
            if (!found.isNullOrEmpty()) {
                return found.firstOrNull { it.isEditable } ?: found.first()
            }
        }
        return ScreenInspector.findEditableNode(root)
    }

    private fun findWhatsAppInputNode(root: AccessibilityNodeInfo, pkg: String): AccessibilityNodeInfo? {
        val byId = root.findAccessibilityNodeInfosByViewId("$pkg:id/entry")
        if (!byId.isNullOrEmpty()) {
            return byId.firstOrNull { it.isEditable } ?: byId.first()
        }
        return ScreenInspector.findEditableNode(root)
    }

    private fun findWhatsAppSendButton(root: AccessibilityNodeInfo, pkg: String): AccessibilityNodeInfo? {
        val byId = root.findAccessibilityNodeInfosByViewId("$pkg:id/send")
        if (!byId.isNullOrEmpty()) {
            return byId.firstOrNull { it.isClickable } ?: byId.first()
        }
        return ScreenInspector.findNodeRecursive(root) { node ->
            val desc = node.contentDescription?.toString()?.trim().orEmpty()
            ScreenInspector.isClickableOrHasClickableParent(node) && (
                desc.equals("Send", ignoreCase = true) ||
                    desc.equals("भेजें", ignoreCase = true)
                )
        }
    }

    companion object {
        @Volatile
        var instance: AssistantAccessibilityService? = null
            private set
    }
}
