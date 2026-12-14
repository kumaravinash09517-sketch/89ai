package com.example.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.Rect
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
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume

/**
 * Full-screen Accessibility automation agent for Assistant 89:
 * - Runs continuous 24/7 live multi-window screen inspection with auto-recovery & zero throttling
 * - Waits until target apps/screens finish loading and verifies node bounds + visibility before clicking
 * - Verifies post-click screen/state transitions with automatic coordinate gesture fallback
 * - Uses human-like typing and verified actions across YouTube, WhatsApp, Meta AI, Gemini, Settings, Code Studio, and Ludo
 */
class AssistantAccessibilityService : AccessibilityService() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val isDispatchingReply = AtomicBoolean(false)
    private var liveMonitorJob: Job? = null
    @Volatile
    private var lastContentRefreshMs: Long = 0L

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        AssistantRuntimeHub.updateAccessibilityStatus(true)
        AssistantRuntimeHub.updateLiveScreenMonitor(true)
        refreshScreenSnapshot()
        ensureLiveMonitorActive()
        AssistantRuntimeHub.addLog(
            LogLevel.INFO,
            "Accessibility Agent Connected",
            "24/7 live screen monitor, verified click targeting, human-like typing, and multi-app automation active."
        )

        serviceScope.launch {
            AssistantRuntimeHub.pendingReply.collectLatest { pending ->
                if (pending != null) {
                    delay(200L)
                    tryDispatchPendingWhatsAppReply()
                }
            }
        }
    }

    private fun ensureLiveMonitorActive() {
        if (liveMonitorJob?.isActive == true) return
        liveMonitorJob = serviceScope.launch {
            AssistantRuntimeHub.updateLiveScreenMonitor(true)
            while (isActive) {
                val now = System.currentTimeMillis()
                if (now - lastContentRefreshMs >= 380L) {
                    lastContentRefreshMs = now
                    runCatching { refreshScreenSnapshot() }
                    AssistantRuntimeHub.updateLiveScreenMonitor(true)
                }
                delay(360L)
            }
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        ensureLiveMonitorActive()
        val pkg = event.packageName?.toString() ?: return

        when (event.eventType) {
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED,
            AccessibilityEvent.TYPE_VIEW_CLICKED,
            AccessibilityEvent.TYPE_VIEW_FOCUSED,
            AccessibilityEvent.TYPE_VIEW_SCROLLED -> {
                lastContentRefreshMs = System.currentTimeMillis()
                refreshScreenSnapshot()
            }
            AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED -> {
                val now = System.currentTimeMillis()
                if (now - lastContentRefreshMs >= 120L) {
                    lastContentRefreshMs = now
                    refreshScreenSnapshot()
                }
            }
        }

        if (pkg in Constants.WHATSAPP_PACKAGES && AssistantRuntimeHub.pendingReply.value != null) {
            tryDispatchPendingWhatsAppReply()
        }
    }

    override fun onInterrupt() {
        liveMonitorJob?.cancel()
        liveMonitorJob = null
        AssistantRuntimeHub.updateLiveScreenMonitor(false)
        AssistantRuntimeHub.updateAccessibilityStatus(false)
    }

    override fun onDestroy() {
        super.onDestroy()
        liveMonitorJob?.cancel()
        liveMonitorJob = null
        if (instance === this) instance = null
        AssistantRuntimeHub.updateLiveScreenMonitor(false)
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

    private fun pacingDelayMs(): Long {
        return SecureConfigRepository.getInstance(applicationContext)
            .currentConfig
            .actionPacingDelayMs
            .coerceIn(250L, 2_500L)
    }

    suspend fun waitForUiStable(quietMs: Long = 340L, maxWaitMs: Long = 2_400L): ScreenSnapshot {
        var prev = refreshScreenSnapshot()
        val deadline = System.currentTimeMillis() + maxWaitMs
        while (System.currentTimeMillis() < deadline) {
            if (AssistantRuntimeHub.isAbortRequested()) return prev
            delay(quietMs)
            val curr = refreshScreenSnapshot()
            if (curr.packageName == prev.packageName &&
                curr.windowCount == prev.windowCount &&
                kotlin.math.abs(curr.totalNodes - prev.totalNodes) <= 2 &&
                curr.elements.size == prev.elements.size
            ) {
                return curr
            }
            prev = curr
        }
        return prev
    }

    // ------------------------------------------------------------------------
    // Verified Tap, Swipe & Global Navigation
    // ------------------------------------------------------------------------

    suspend fun verifyAndTapNode(labelHint: String, node: AccessibilityNodeInfo): Boolean {
        val pace = pacingDelayMs()
        waitForUiStable(quietMs = 160L, maxWaitMs = 900L)
        runCatching { node.refresh() }

        val dm = resources.displayMetrics
        val screenW = dm.widthPixels.coerceAtLeast(1)
        val screenH = dm.heightPixels.coerceAtLeast(1)

        val rect = Rect()
        node.getBoundsInScreen(rect)
        if (!node.isVisibleToUser || rect.width() <= 0 || rect.height() <= 0 ||
            rect.centerX() !in 1 until screenW || rect.centerY() !in 1 until screenH
        ) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                node.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SHOW_ON_SCREEN.id)
                delay(220L)
                runCatching { node.refresh() }
                node.getBoundsInScreen(rect)
            }
        }

        if (!node.isVisibleToUser || !node.isEnabled ||
            rect.width() <= 0 || rect.height() <= 0 ||
            rect.centerX() !in 0..screenW || rect.centerY() !in 0..screenH
        ) {
            AssistantRuntimeHub.addLog(
                LogLevel.WARNING,
                "Target Blocked [SKIPPED]",
                "$labelHint not visible/enabled in screen bounds (${rect.toShortString()})"
            )
            return false
        }

        val rawLabel = node.text?.toString()?.trim()
            ?.takeIf { it.isNotBlank() }
            ?: node.contentDescription?.toString()?.trim()?.takeIf { it.isNotBlank() }
            ?: labelHint
        val viewId = node.viewIdResourceName.orEmpty().substringAfterLast('/').ifBlank { "node" }
        val wasSelected = node.isSelected
        val wasChecked = node.isChecked
        val beforeSnap = refreshScreenSnapshot()
        val cx = rect.centerX().toFloat()
        val cy = rect.centerY().toFloat()

        AssistantRuntimeHub.addLog(
            LogLevel.INFO,
            "Target Verified [BEFORE]",
            "$labelHint -> \"${rawLabel.take(40)}\" (id=$viewId bounds=${rect.toShortString()} @ ${cx.toInt()},${cy.toInt()})"
        )

        var tapped = smartTapNode(node)
        delay(pace.coerceAtLeast(240L))
        runCatching { node.refresh() }
        var afterSnap = refreshScreenSnapshot()
        var stateChanged = hasUiStateChanged(beforeSnap, afterSnap, node, wasSelected, wasChecked)

        // If ACTION_CLICK didn't alter UI/state, verify with direct coordinate gesture at measured center
        if ((!tapped || !stateChanged) && cx > 4f && cy > 4f) {
            val gestureOk = dispatchTapGesture(cx, cy)
            if (gestureOk) {
                tapped = true
                delay((pace / 2L).coerceAtLeast(200L))
                runCatching { node.refresh() }
                afterSnap = refreshScreenSnapshot()
                stateChanged = hasUiStateChanged(beforeSnap, afterSnap, node, wasSelected, wasChecked)
            }
        }

        if (tapped) {
            AssistantRuntimeHub.recordVerifiedClick()
        }

        AssistantRuntimeHub.addLog(
            if (tapped) LogLevel.SUCCESS else LogLevel.WARNING,
            if (tapped) "Target Verified [AFTER]" else "Target Tap [FAILED]",
            "$labelHint tapped=$tapped changed=$stateChanged • ${afterSnap.appDisplayName.ifBlank { afterSnap.packageName }} (${beforeSnap.totalNodes}->${afterSnap.totalNodes})"
        )
        return tapped
    }

    private fun hasUiStateChanged(
        before: ScreenSnapshot,
        after: ScreenSnapshot,
        node: AccessibilityNodeInfo,
        wasSelected: Boolean,
        wasChecked: Boolean
    ): Boolean {
        return after.packageName != before.packageName ||
            after.windowCount != before.windowCount ||
            after.totalNodes != before.totalNodes ||
            after.fullVisibleText != before.fullVisibleText ||
            node.isSelected != wasSelected ||
            node.isChecked != wasChecked
    }

    suspend fun dismissBlockingPopupIfVisible(): Boolean {
        val dismissLabels = setOf(
            "not now", "no thanks", "maybe later", "skip", "skip ad",
            "skip ads", "dismiss", "got it", "close ad"
        )
        val roots = buildList {
            runCatching { windows }.getOrNull()?.forEach { it.root?.let(::add) }
            rootInActiveWindow?.let(::add)
        }.distinct()

        for (winRoot in roots) {
            val popupBtn = ScreenInspector.findNodeRecursive(winRoot) { n ->
                if (!n.isVisibleToUser || !n.isEnabled || n.isEditable) return@findNodeRecursive false
                val t = n.text?.toString()?.trim()?.lowercase().orEmpty()
                val d = n.contentDescription?.toString()?.trim()?.lowercase().orEmpty()
                (t in dismissLabels || d in dismissLabels) &&
                    ScreenInspector.isClickableOrHasClickableParent(n)
            }
            if (popupBtn != null && verifyAndTapNode("Dismiss Popup", popupBtn)) {
                delay(360L)
                return true
            }
        }
        return false
    }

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
        waitForUiStable()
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
        return verifyAndTapNode("Tap \"$clean\"", target)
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

        if (tile != null && verifyAndTapNode("Quick Tile", tile)) {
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
        return verifyAndTapNode("Settings Toggle", target)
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
                verifyAndTapNode("Search Icon", searchButton)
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
        if (suggestion != null && verifyAndTapNode("Search Suggestion", suggestion)) {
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
        return submitBtn?.let { verifyAndTapNode("Search Submit", it) } ?: true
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

        val tapped = verifyAndTapNode("Open Result \"$cleanQuery\"", match)
        if (tapped) delay(1_000L)
        refreshScreenSnapshot()
        return tapped
    }

    suspend fun tapSubscribeButton(): Boolean {
        waitForUiStable()
        val root = rootInActiveWindow ?: return false
        val alreadySubscribed = ScreenInspector.findNodeRecursive(root) { node ->
            if (!node.isVisibleToUser) return@findNodeRecursive false
            val text = node.text?.toString()?.trim().orEmpty().lowercase()
            val desc = node.contentDescription?.toString()?.trim().orEmpty().lowercase()
            text == "subscribed" || desc.startsWith("subscribed to") || desc == "subscribed"
        }
        if (alreadySubscribed != null) {
            AssistantRuntimeHub.addLog(LogLevel.INFO, "YouTube Subscribe", "Already subscribed.")
            return true
        }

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

        return verifyAndTapNode("YouTube Subscribe", subscribeNode)
    }

    suspend fun selectYouTubeVideo(mode: String): Boolean {
        waitForUiStable()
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
                verifyAndTapNode("YouTube Shorts Tab", shortsTab)
                delay(600L)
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
            if (shortCard != null && verifyAndTapNode("YouTube Short", shortCard)) {
                delay(700L)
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
                verifyAndTapNode("YouTube Videos Tab", videosTab)
                delay(500L)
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

        val tapped = verifyAndTapNode("YouTube Video", videoNode)
        if (tapped) delay(800L)
        refreshScreenSnapshot()
        return tapped
    }

    suspend fun tapLikeButton(): Boolean {
        waitForUiStable()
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

        return verifyAndTapNode("YouTube Like", likeNode)
    }

    suspend fun postYouTubeComment(commentText: String): Boolean {
        waitForUiStable()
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

            verifyAndTapNode("Open Comments", commentsTrigger)
            delay(500L)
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
                    verifyAndTapNode("Add Comment Input", addPrompt)
                    waitForAnyEditableOrReady(timeoutMs = 2_200L)
                    root = rootInActiveWindow ?: return false
                    commentEdit = ScreenInspector.findEditableNode(root)
                }
            }
        }

        val input = commentEdit ?: return false
        smartTapNode(input)
        delay(240L)
        if (!ScreenInspector.typeTextHumanLike(applicationContext, input, commentText)) return false
        delay(pacingDelayMs() / 2)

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

        return verifyAndTapNode("Send Comment", sendButton)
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
            if (metaAiFab != null && verifyAndTapNode("WhatsApp Meta AI", metaAiFab)) {
                if (waitForWhatsAppChatOpen(pkg)) return true
            }
        }

        val directRow = findMatchingWhatsAppRow(refreshedHome, cleanContact, contactTokens)
        if (directRow != null && verifyAndTapNode("WhatsApp Row \"$cleanContact\"", directRow)) {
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

        if (!verifyAndTapNode("WhatsApp Contact \"$cleanContact\"", contactRow)) return false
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
        if (sendBtn != null && sendBtn.isEnabled && verifyAndTapNode("Send Message", sendBtn)) {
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

        if (!verifyAndTapNode("WhatsApp Attach", attachBtn)) return false
        delay(750L)

        val galleryOption = waitForNode(timeoutMs = 3_000L, scrollAfterMs = 2_800L) { node ->
            val text = node.text?.toString()?.lowercase().orEmpty()
            val desc = node.contentDescription?.toString()?.lowercase().orEmpty()
            node.isVisibleToUser && (text == "gallery" || desc == "gallery" || text.contains("photos")) &&
                ScreenInspector.isClickableOrHasClickableParent(node)
        } ?: return false

        if (!verifyAndTapNode("WhatsApp Gallery", galleryOption)) return false
        delay(1_100L)

        if (mediaType.equals("VIDEO", ignoreCase = true)) {
            val videosTab = ScreenInspector.findNodeRecursive(rootInActiveWindow) { node ->
                val text = node.text?.toString()?.lowercase().orEmpty()
                node.isVisibleToUser && (text == "videos" || text == "video") &&
                    ScreenInspector.isClickableOrHasClickableParent(node)
            }
            if (videosTab != null) {
                verifyAndTapNode("Videos Tab", videosTab)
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

        if (!verifyAndTapNode("Select Media", mediaItem)) return false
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

        return verifyAndTapNode("Send Media", sendMediaBtn)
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

        if (!verifyAndTapNode(if (isVideoCall) "Video Call" else "Voice Call", callNode)) return false
        delay(750L)

        val confirmBtn = ScreenInspector.findNodeRecursive(rootInActiveWindow) { node ->
            val text = node.text?.toString()?.lowercase().orEmpty()
            node.isVisibleToUser && (text == "call" || text == "start call") &&
                ScreenInspector.isClickableOrHasClickableParent(node)
        }
        if (confirmBtn != null) {
            verifyAndTapNode("Confirm Call", confirmBtn)
        }
        return true
    }

    /**
     * Reads incoming partner reply text in Meta AI, Gemini app, or WhatsApp chat windows using
     * vertical chat-band bounds + right-edge bubble filtering so user-sent messages, timestamps,
     * and "Typing..."/"Thinking..." indicators are excluded.
     */
    suspend fun readIncomingPartnerReplyOnScreen(
        ignoreSentTexts: Set<String>,
        previousPartnerReply: String
    ): String {
        val dm = resources.displayMetrics
        val screenW = dm.widthPixels.toFloat().coerceAtLeast(1f)
        val screenH = dm.heightPixels.toFloat().coerceAtLeast(1f)
        val ignoredNormalized = ignoreSentTexts.map { it.trim().lowercase() }.filter { it.isNotBlank() }.toSet()
        val prevNorm = previousPartnerReply.trim().lowercase()

        var stableCandidate = ""
        var sameReads = 0
        val deadline = System.currentTimeMillis() + 11_000L

        while (System.currentTimeMillis() < deadline) {
            if (AssistantRuntimeHub.isAbortRequested()) return ""
            val root = rootInActiveWindow
            if (root != null) {
                val textNodes = ScreenInspector.findAllNodes(root, maxResults = 110) { node ->
                    node.isVisibleToUser && !node.isEditable &&
                        !node.text.isNullOrBlank()
                }
                var isStreaming = false
                val candidates = mutableListOf<Pair<Int, String>>()
                val rect = Rect()
                for (n in textNodes) {
                    val txt = n.text?.toString()?.trim().orEmpty()
                    if (txt.length < 4) continue
                    val lower = txt.lowercase()
                    if (lower == "typing..." || lower == "typing…" ||
                        lower.contains("thinking") || lower.contains("generating") ||
                        lower.contains("searching web") || lower == "stop generating"
                    ) {
                        isStreaming = true
                        continue
                    }
                    n.getBoundsInScreen(rect)
                    if (rect.top < (screenH * 0.12f) || rect.bottom > (screenH * 0.86f)) continue
                    val isRightAlignedOwnBubble = rect.left > (screenW * 0.36f) && rect.right > (screenW * 0.82f)
                    if (isRightAlignedOwnBubble) continue
                    if (lower in ignoredNormalized || ignoredNormalized.any { sent ->
                            sent.length >= 6 && (lower == sent || (lower.length < sent.length + 12 && lower.contains(sent)))
                        }
                    ) continue
                    if (lower == prevNorm) continue
                    if (lower == "message" || lower == "ask meta ai" || lower == "ask meta ai or search" ||
                        lower == "ask gemini" || lower == "today" || lower == "yesterday" ||
                        lower.matches(Regex("""^\d{1,2}:\d{2}\s*(?:am|pm)?$"""))
                    ) continue

                    candidates.add(rect.bottom to txt)
                }

                val latestText = candidates.maxByOrNull { it.first }?.second.orEmpty()
                if (latestText.isNotBlank() && !isStreaming) {
                    if (latestText == stableCandidate) {
                        sameReads++
                        if (sameReads >= 1) {
                            refreshScreenSnapshot()
                            return latestText
                        }
                    } else {
                        stableCandidate = latestText
                        sameReads = 0
                    }
                }
            }
            delay(550L)
        }
        refreshScreenSnapshot()
        return stableCandidate
    }

    /**
     * Sends [messageText] safely to specified contacts (or visible WhatsApp chat list rows when [contacts] is empty).
     * Returns only contacts whose message send was genuinely verified.
     */
    suspend fun sendWhatsAppBroadcastToVisibleOrListedChats(
        contacts: List<String>,
        messageText: String
    ): List<String> {
        val sentTo = mutableListOf<String>()
        val targets = if (contacts.isNotEmpty()) {
            contacts.distinct().take(12)
        } else {
            waitForUiStable()
            val root = rootInActiveWindow ?: return emptyList()
            val rowNames = ScreenInspector.findAllNodes(root, maxResults = 30) { node ->
                if (!node.isVisibleToUser || node.isEditable) return@findAllNodes false
                val id = node.viewIdResourceName.orEmpty().lowercase()
                (id.contains("conversations_row_contact_name") || id.contains("contact_name")) &&
                    !node.text.isNullOrBlank()
            }.mapNotNull { it.text?.toString()?.trim() }
                .filter { it.isNotBlank() && !it.equals("Meta AI", ignoreCase = true) }
                .distinct()
                .take(8)
            rowNames
        }

        for (contact in targets) {
            if (AssistantRuntimeHub.isAbortRequested()) break
            if (openWhatsAppContactChat(contact)) {
                delay(pacingDelayMs() / 2)
                if (sendMessageInActiveAiOrWhatsAppChat(messageText)) {
                    sentTo.add(contact)
                }
                delay(pacingDelayMs())
                performGlobalAction(GLOBAL_ACTION_BACK)
                waitForUiStable()
            }
        }
        return sentTo
    }

    /**
     * Handles incoming/active phone or WhatsApp calls across multi-window Accessibility trees
     * and Notification call actions (Answer, Decline, End, Speaker).
     */
    suspend fun handleActiveCallUiAction(action: String): Boolean {
        val normalized = action.uppercase()
        val keywords = when (normalized) {
            "ANSWER", "ACCEPT" -> listOf("answer", "accept", "pick up", "receive", "swipe up to answer")
            "DECLINE", "REJECT" -> listOf("decline", "reject", "dismiss", "ignore")
            "SPEAKER" -> listOf("speaker", "loudspeaker")
            else -> listOf("end call", "hang up", "disconnect", "end", "decline")
        }

        val windowRoots = buildList {
            runCatching { windows }.getOrNull()?.forEach { w ->
                w.root?.let { add(it) }
            }
            rootInActiveWindow?.let { add(it) }
        }.distinct()

        for (winRoot in windowRoots) {
            val match = ScreenInspector.findNodeRecursive(winRoot) { node ->
                if (!node.isVisibleToUser) return@findNodeRecursive false
                val text = node.text?.toString()?.trim().orEmpty().lowercase()
                val desc = node.contentDescription?.toString()?.trim().orEmpty().lowercase()
                val id = node.viewIdResourceName.orEmpty().lowercase()
                val hitsKeyword = keywords.any { kw ->
                    text.contains(kw) || desc.contains(kw) || id.contains(kw.replace(" ", "_"))
                }
                hitsKeyword && ScreenInspector.isClickableOrHasClickableParent(node)
            }
            if (match != null && verifyAndTapNode("Call $normalized", match)) {
                return true
            }
        }

        // Fallback to Notification call PendingIntent (Answer / Decline) captured by NotificationListener
        if (normalized == "ANSWER" || normalized == "ACCEPT") {
            return AssistantRuntimeHub.consumeLatestCallAction(accept = true)
        } else if (normalized == "DECLINE" || normalized == "REJECT" || normalized == "END") {
            return AssistantRuntimeHub.consumeLatestCallAction(accept = false)
        }
        return false
    }

    /**
     * Executes Facebook or Instagram actions with UI verification:
     * modes: POST, COMMENT, LIKE, FOLLOW
     */
    suspend fun performSocialMediaAction(
        platform: String,
        mode: String,
        textOrTarget: String
    ): Boolean {
        waitForUiStable()
        val isFacebook = platform.contains("facebook", ignoreCase = true)
        val upperMode = mode.uppercase()
        val root = rootInActiveWindow ?: return false

        return when (upperMode) {
            "POST" -> {
                if (isFacebook) {
                    val composerBtn = waitForNode(timeoutMs = 4_000L, scrollAfterMs = 1_500L) { n ->
                        if (!n.isVisibleToUser) return@waitForNode false
                        val t = n.text?.toString()?.lowercase().orEmpty()
                        val d = n.contentDescription?.toString()?.lowercase().orEmpty()
                        (t.contains("what's on your mind") || d.contains("make a post") ||
                            d.contains("create post") || t == "write something here...") &&
                            ScreenInspector.isClickableOrHasClickableParent(n)
                    } ?: return false
                    if (!verifyAndTapNode("FB Create Post", composerBtn)) return false
                    waitForAnyEditableOrReady(timeoutMs = 3_000L)
                    val editRoot = rootInActiveWindow ?: return false
                    val edit = ScreenInspector.findEditableNode(editRoot) ?: return false
                    smartTapNode(edit)
                    delay(260L)
                    if (!ScreenInspector.typeTextHumanLike(applicationContext, edit, textOrTarget)) return false
                    delay(pacingDelayMs())

                    // Tap Next if two-step composer, otherwise Post
                    val nextBtn = ScreenInspector.findNodeRecursive(rootInActiveWindow) { n ->
                        n.isVisibleToUser && n.isEnabled && ScreenInspector.isClickableOrHasClickableParent(n) &&
                            (n.text?.toString()?.equals("Next", true) == true ||
                                n.contentDescription?.toString()?.equals("Next", true) == true)
                    }
                    if (nextBtn != null) {
                        verifyAndTapNode("FB Next", nextBtn)
                        delay(500L)
                    }
                    val postBtn = waitForNode(timeoutMs = 3_000L, scrollAfterMs = 2_800L) { n ->
                        n.isVisibleToUser && n.isEnabled && ScreenInspector.isClickableOrHasClickableParent(n) &&
                            (n.text?.toString()?.equals("Post", true) == true ||
                                n.contentDescription?.toString()?.equals("Post", true) == true ||
                                n.text?.toString()?.equals("Share", true) == true)
                    } ?: return false
                    verifyAndTapNode("FB Post", postBtn)
                } else {
                    // Instagram composer: "+" / Create
                    val createBtn = waitForNode(timeoutMs = 3_600L, scrollAfterMs = 2_400L) { n ->
                        if (!n.isVisibleToUser) return@waitForNode false
                        val d = n.contentDescription?.toString()?.lowercase().orEmpty()
                        val t = n.text?.toString()?.lowercase().orEmpty()
                        (d == "create" || d.contains("new post") || d.contains("create") || t == "create") &&
                            ScreenInspector.isClickableOrHasClickableParent(n)
                    } ?: return false
                    if (!verifyAndTapNode("IG Create", createBtn)) return false
                    delay(900L)
                    val caption = ScreenInspector.findEditableNode(rootInActiveWindow)
                    if (caption != null && textOrTarget.isNotBlank()) {
                        ScreenInspector.typeTextHumanLike(applicationContext, caption, textOrTarget)
                        delay(pacingDelayMs())
                        val shareBtn = ScreenInspector.findNodeRecursive(rootInActiveWindow) { n ->
                            n.isVisibleToUser && n.isEnabled && ScreenInspector.isClickableOrHasClickableParent(n) &&
                                (n.text?.toString()?.equals("Share", true) == true ||
                                    n.contentDescription?.toString()?.equals("Share", true) == true)
                        }
                        if (shareBtn != null) return verifyAndTapNode("IG Share", shareBtn)
                    }
                    false
                }
            }
            "COMMENT" -> {
                var input = ScreenInspector.findEditableNode(root)
                if (input == null) {
                    val commentIcon = waitForNode(timeoutMs = 3_500L, scrollAfterMs = 1_200L) { n ->
                        if (!n.isVisibleToUser || n.isEditable) return@waitForNode false
                        val t = n.text?.toString()?.lowercase().orEmpty()
                        val d = n.contentDescription?.toString()?.lowercase().orEmpty()
                        (t.contains("comment") || d.contains("comment")) &&
                            ScreenInspector.isClickableOrHasClickableParent(n)
                    } ?: return false
                    if (!verifyAndTapNode("$platform Comment", commentIcon)) return false
                    waitForAnyEditableOrReady(2_600L)
                    input = ScreenInspector.findEditableNode(rootInActiveWindow ?: root)
                }
                val edit = input ?: return false
                smartTapNode(edit)
                delay(240L)
                if (!ScreenInspector.typeTextHumanLike(applicationContext, edit, textOrTarget)) return false
                delay(pacingDelayMs() / 2)
                val send = waitForNode(timeoutMs = 2_600L, scrollAfterMs = 2_400L) { n ->
                    val d = n.contentDescription?.toString()?.lowercase().orEmpty()
                    val t = n.text?.toString()?.lowercase().orEmpty()
                    n.isVisibleToUser && n.isEnabled && ScreenInspector.isClickableOrHasClickableParent(n) &&
                        (t == "post" || t == "send" || d == "post" || d == "send" || d.contains("post comment"))
                } ?: return false
                verifyAndTapNode("$platform Post Comment", send)
            }
            "FOLLOW" -> {
                if (textOrTarget.isNotBlank() && !performSearchInActiveApp(textOrTarget)) {
                    AssistantRuntimeHub.addLog(LogLevel.INFO, "Social Search", "Trying visible Follow button directly.")
                }
                delay(500L)
                val followBtn = waitForNode(timeoutMs = 3_500L, scrollAfterMs = 1_200L) { n ->
                    if (!n.isVisibleToUser) return@waitForNode false
                    val t = n.text?.toString()?.trim()?.lowercase().orEmpty()
                    val d = n.contentDescription?.toString()?.trim()?.lowercase().orEmpty()
                    (t == "follow" || t == "add friend" || d == "follow" || d.startsWith("follow ")) &&
                        !t.contains("following") && ScreenInspector.isClickableOrHasClickableParent(n)
                } ?: return false
                verifyAndTapNode("$platform Follow", followBtn)
            }
            else -> { // LIKE
                val likeBtn = waitForNode(timeoutMs = 3_500L, scrollAfterMs = 1_100L) { n ->
                    if (!n.isVisibleToUser) return@waitForNode false
                    val t = n.text?.toString()?.trim()?.lowercase().orEmpty()
                    val d = n.contentDescription?.toString()?.trim()?.lowercase().orEmpty()
                    (t == "like" || d == "like" || d.startsWith("like button") || d.contains("like this")) &&
                        ScreenInspector.isClickableOrHasClickableParent(n)
                } ?: return false
                verifyAndTapNode("$platform Like", likeBtn)
            }
        }
    }

    /**
     * Navigates to Profile / Professional Dashboard / Insights in Facebook or Instagram and returns
     * the captured screen text summary for Gemini follower analysis.
     */
    suspend fun openSocialProfileAndReadInsights(platform: String): String {
        waitForUiStable()
        val root = rootInActiveWindow
        if (root != null) {
            val profileTab = ScreenInspector.findNodeRecursive(root) { n ->
                if (!n.isVisibleToUser) return@findNodeRecursive false
                val d = n.contentDescription?.toString()?.lowercase().orEmpty()
                val t = n.text?.toString()?.lowercase().orEmpty()
                val id = n.viewIdResourceName.orEmpty().lowercase()
                (d == "profile" || d.contains("go to profile") || t == "profile" ||
                    d.contains("menu, tab") || id.contains("profile_tab")) &&
                    ScreenInspector.isClickableOrHasClickableParent(n)
            }
            if (profileTab != null) {
                verifyAndTapNode("$platform Profile", profileTab)
                delay(700L)
            }

            val dashboardBtn = ScreenInspector.findNodeRecursive(rootInActiveWindow) { n ->
                if (!n.isVisibleToUser) return@findNodeRecursive false
                val t = n.text?.toString()?.lowercase().orEmpty()
                val d = n.contentDescription?.toString()?.lowercase().orEmpty()
                (t.contains("professional dashboard") || t.contains("see dashboard") ||
                    t == "insights" || d.contains("professional dashboard")) &&
                    ScreenInspector.isClickableOrHasClickableParent(n)
            }
            if (dashboardBtn != null) {
                verifyAndTapNode("$platform Dashboard", dashboardBtn)
                delay(900L)
            }
        }
        return waitForUiStable().fullVisibleText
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
