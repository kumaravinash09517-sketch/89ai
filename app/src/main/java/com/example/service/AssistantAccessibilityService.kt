package com.example.service

import android.accessibilityservice.AccessibilityService
import android.os.Build
import android.os.Bundle
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.example.config.Constants
import com.example.data.AssistantRuntimeHub
import com.example.data.LogLevel
import com.example.data.PendingWhatsAppReply
import com.example.data.SecureConfigRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Full-screen UI automation agent for Assistant 89.
 * Handles YouTube multi-step flows (search, channel, subscribe, short/long video, like, comment),
 * WhatsApp messaging & ongoing auto-reply dispatch, and general app UI actions.
 */
class AssistantAccessibilityService : AccessibilityService() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val isDispatchingReply = AtomicBoolean(false)

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        AssistantRuntimeHub.updateAccessibilityStatus(true)
        AssistantRuntimeHub.addLog(
            LogLevel.INFO,
            "Accessibility Agent Connected",
            "Ready for hands-free YouTube, WhatsApp, and multi-app automation."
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

    fun isYouTubeActive(): Boolean {
        return rootInActiveWindow?.packageName?.toString() == Constants.PACKAGE_YOUTUBE
    }

    // ------------------------------------------------------------------------
    // General & YouTube Multi-Step Automation Actions
    // ------------------------------------------------------------------------

    suspend fun performSearchInActiveApp(query: String): Boolean {
        val root = rootInActiveWindow ?: return false
        val pkg = root.packageName?.toString().orEmpty()

        // Step A: Find an already-open search EditText
        var editNode = findSearchEditText(root, pkg)
        if (editNode == null) {
            // Step B: Click Search icon/button first
            val searchButton = findNodeRecursive(root) { node ->
                val id = node.viewIdResourceName.orEmpty().lowercase()
                val desc = node.contentDescription?.toString()?.trim().orEmpty().lowercase()
                val text = node.text?.toString()?.trim().orEmpty().lowercase()
                (node.isClickable || isParentClickable(node)) && (
                    id.contains("menu_item_search") ||
                        id.contains("menuitem_search") ||
                        id.contains("search_button") ||
                        desc == "search" ||
                        desc.contains("search youtube") ||
                        desc.contains("खोजें") ||
                        text == "search" ||
                        text.contains("search youtube")
                    )
            } ?: return false

            if (!clickNodeOrParent(searchButton)) return false
            delay(750L)

            val refreshed = rootInActiveWindow ?: return false
            editNode = findSearchEditText(refreshed, pkg) ?: return false
        }

        editNode.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        if (!setText(editNode, query)) return false
        delay(550L)

        // Submit via IME Enter (API 30+) or tap first suggestion / search submit icon
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            if (editNode.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)) {
                return true
            }
        }

        val afterTypeRoot = rootInActiveWindow ?: return true
        val suggestion = findNodeRecursive(afterTypeRoot) { node ->
            val id = node.viewIdResourceName.orEmpty().lowercase()
            val text = node.text?.toString()?.trim().orEmpty()
            (id.contains("search_suggestion") || id.contains("text")) &&
                text.equals(query, ignoreCase = true) &&
                !node.isEditable
        }
        if (suggestion != null && clickNodeOrParent(suggestion)) {
            return true
        }

        val submitBtn = findNodeRecursive(afterTypeRoot) { node ->
            val desc = node.contentDescription?.toString()?.lowercase().orEmpty()
            val id = node.viewIdResourceName.orEmpty().lowercase()
            node.isClickable && (
                id.contains("search_go_btn") ||
                    desc == "search" ||
                    desc.contains("submit")
                )
        }
        return submitBtn?.let { clickNodeOrParent(it) } ?: false
    }

    fun tapChannelOrTextResult(query: String): Boolean {
        val root = rootInActiveWindow ?: return false
        val cleanQuery = query.trim()
        if (cleanQuery.isBlank()) return false

        val match = findNodeRecursive(root) { node ->
            if (node.isEditable) return@findNodeRecursive false
            val text = node.text?.toString()?.trim().orEmpty()
            val desc = node.contentDescription?.toString()?.trim().orEmpty()
            val id = node.viewIdResourceName.orEmpty().lowercase()
            val matchesText = text.contains(cleanQuery, ignoreCase = true) ||
                desc.contains(cleanQuery, ignoreCase = true)
            matchesText && (id.contains("channel") || id.contains("title") || isClickableOrHasClickableParent(node))
        }
        if (match != null && clickNodeOrParent(match)) return true

        // Fallback: scroll once to bring result into view
        scrollMainListForward(root)
        return false
    }

    fun tapSubscribeButton(): Boolean {
        val root = rootInActiveWindow ?: return false

        // If already subscribed, succeed gracefully without unsubscribing
        val alreadySubscribed = findNodeRecursive(root) { node ->
            val text = node.text?.toString()?.trim().orEmpty().lowercase()
            val desc = node.contentDescription?.toString()?.trim().orEmpty().lowercase()
            text == "subscribed" || desc.startsWith("subscribed to") || desc == "subscribed"
        }
        if (alreadySubscribed != null) return true

        val subscribeNode = findNodeRecursive(root) { node ->
            val text = node.text?.toString()?.trim().orEmpty().lowercase()
            val desc = node.contentDescription?.toString()?.trim().orEmpty().lowercase()
            (text == "subscribe" || text == "सदस्यता लें" ||
                desc == "subscribe" || desc.startsWith("subscribe to")) &&
                !text.contains("subscribed")
        } ?: return false

        return clickNodeOrParent(subscribeNode)
    }

    suspend fun selectYouTubeVideo(mode: String): Boolean {
        val root = rootInActiveWindow ?: return false
        val normalized = mode.uppercase()

        if (normalized == "SHORT") {
            // 1. Tap Shorts tab chip on channel or search results if present
            val shortsTab = findNodeRecursive(root) { node ->
                val text = node.text?.toString()?.trim().orEmpty()
                val desc = node.contentDescription?.toString()?.trim().orEmpty()
                !node.isEditable && (text.equals("Shorts", ignoreCase = true) || desc.equals("Shorts", ignoreCase = true)) &&
                    isClickableOrHasClickableParent(node)
            }
            if (shortsTab != null) {
                clickNodeOrParent(shortsTab)
                delay(1000L)
            }

            val refreshed = rootInActiveWindow ?: root
            val shortCard = findNodeRecursive(refreshed) { node ->
                val desc = node.contentDescription?.toString().orEmpty()
                val text = node.text?.toString().orEmpty()
                val id = node.viewIdResourceName.orEmpty().lowercase()
                !node.isEditable && (
                    id.contains("reel") ||
                        id.contains("shorts") ||
                        desc.contains("Shorts", ignoreCase = true) ||
                        text.contains("#shorts", ignoreCase = true)
                    ) && isClickableOrHasClickableParent(node)
            }
            if (shortCard != null && clickNodeOrParent(shortCard)) return true
        } else if (normalized == "LONG") {
            val videosTab = findNodeRecursive(root) { node ->
                val text = node.text?.toString()?.trim().orEmpty()
                !node.isEditable && text.equals("Videos", ignoreCase = true) && isClickableOrHasClickableParent(node)
            }
            if (videosTab != null) {
                clickNodeOrParent(videosTab)
                delay(1000L)
            }
        }

        // General video card match (duration timestamp like "12:34" or video thumbnail/title)
        val refreshed = rootInActiveWindow ?: root
        val videoNode = findNodeRecursive(refreshed) { node ->
            if (node.isEditable) return@findNodeRecursive false
            val desc = node.contentDescription?.toString().orEmpty()
            val text = node.text?.toString().orEmpty()
            val id = node.viewIdResourceName.orEmpty().lowercase()
            val looksLikeLongVideo = desc.contains("minutes", ignoreCase = true) ||
                desc.contains("seconds", ignoreCase = true) ||
                Regex("""\b\d{1,2}:\d{2}\b""").containsMatchIn(text) ||
                id.contains("video_info") ||
                id.contains("thumbnail")

            if (normalized == "SHORT" && desc.contains("minutes", ignoreCase = true)) {
                false
            } else {
                looksLikeLongVideo && isClickableOrHasClickableParent(node)
            }
        }
        if (videoNode != null && clickNodeOrParent(videoNode)) return true

        scrollMainListForward(refreshed)
        return false
    }

    fun tapLikeButton(): Boolean {
        val root = rootInActiveWindow ?: return false
        val likeNode = findNodeRecursive(root) { node ->
            val id = node.viewIdResourceName.orEmpty().lowercase()
            val desc = node.contentDescription?.toString()?.trim().orEmpty().lowercase()
            val text = node.text?.toString()?.trim().orEmpty().lowercase()
            val isDislike = desc.contains("dislike") || id.contains("dislike")
            !isDislike && (
                id.contains("like_button") ||
                    desc.contains("like this video") ||
                    desc == "like" ||
                    text == "like"
                ) && isClickableOrHasClickableParent(node)
        } ?: return false

        return clickNodeOrParent(likeNode)
    }

    suspend fun postYouTubeComment(commentText: String): Boolean {
        var root = rootInActiveWindow ?: return false

        // Look for comment input box directly first
        var commentEdit = findEditableNode(root)
        if (commentEdit == null) {
            // Tap "Comments" section or "Add a comment..." button (Works on both Long videos & Shorts!)
            val commentsTrigger = findNodeRecursive(root) { node ->
                val text = node.text?.toString()?.trim().orEmpty().lowercase()
                val desc = node.contentDescription?.toString()?.trim().orEmpty().lowercase()
                val id = node.viewIdResourceName.orEmpty().lowercase()
                (text.contains("add a comment") ||
                    text.startsWith("comments") ||
                    desc.contains("add a comment") ||
                    desc.contains("comments") ||
                    id.contains("comment_composer") ||
                    id.contains("comments_entry")) && isClickableOrHasClickableParent(node)
            }

            if (commentsTrigger == null) {
                scrollMainListForward(root)
                return false
            }

            clickNodeOrParent(commentsTrigger)
            delay(950L)
            root = rootInActiveWindow ?: return false

            commentEdit = findEditableNode(root)
            if (commentEdit == null) {
                // Inside Comments bottom sheet, tap "Add a comment..." placeholder
                val addPrompt = findNodeRecursive(root) { node ->
                    val text = node.text?.toString()?.lowercase().orEmpty()
                    val desc = node.contentDescription?.toString()?.lowercase().orEmpty()
                    (text.contains("add a comment") || desc.contains("add a comment")) &&
                        isClickableOrHasClickableParent(node)
                }
                if (addPrompt != null) {
                    clickNodeOrParent(addPrompt)
                    delay(750L)
                    root = rootInActiveWindow ?: return false
                    commentEdit = findEditableNode(root)
                }
            }
        }

        val input = commentEdit ?: return false
        input.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        if (!setText(input, commentText)) return false
        delay(450L)

        val postRoot = rootInActiveWindow ?: root
        val sendButton = findNodeRecursive(postRoot) { node ->
            val desc = node.contentDescription?.toString()?.trim().orEmpty().lowercase()
            val id = node.viewIdResourceName.orEmpty().lowercase()
            node.isClickable && node.isEnabled && (
                desc == "send" ||
                    desc == "comment" ||
                    desc.contains("post comment") ||
                    id.contains("send_button")
                )
        } ?: return false

        return clickNodeOrParent(sendButton)
    }

    // ------------------------------------------------------------------------
    // WhatsApp Messaging & Auto-Reply Dispatch
    // ------------------------------------------------------------------------

    suspend fun sendWhatsAppMessageToContact(contactName: String, messageText: String): Boolean {
        val root = rootInActiveWindow ?: return false
        val pkg = root.packageName?.toString().orEmpty()
        if (pkg !in Constants.WHATSAPP_PACKAGES) return false

        // If already inside target chat, just enter & send
        val headerMatch = findNodeRecursive(root) { node ->
            val id = node.viewIdResourceName.orEmpty().lowercase()
            val text = node.text?.toString().orEmpty()
            id.contains("conversation_contact_name") && text.contains(contactName, ignoreCase = true)
        }

        if (headerMatch == null) {
            if (!performSearchInActiveApp(contactName)) return false
            delay(1000L)
            val searchRoot = rootInActiveWindow ?: return false
            val contactRow = findNodeRecursive(searchRoot) { node ->
                !node.isEditable &&
                    node.text?.toString()?.contains(contactName, ignoreCase = true) == true &&
                    isClickableOrHasClickableParent(node)
            } ?: return false
            if (!clickNodeOrParent(contactRow)) return false
            delay(900L)
        }

        val chatRoot = rootInActiveWindow ?: return false
        val inputNode = findWhatsAppInputNode(chatRoot, pkg) ?: return false
        if (!setText(inputNode, messageText)) return false
        delay(300L)

        val refreshed = rootInActiveWindow ?: chatRoot
        val sendBtn = findWhatsAppSendButton(refreshed, pkg) ?: return false
        return sendBtn.isEnabled && clickNodeOrParent(sendBtn)
    }

    private fun tryDispatchPendingWhatsAppReply() {
        val pending = AssistantRuntimeHub.pendingReply.value ?: return
        val config = SecureConfigRepository.getInstance(applicationContext).currentConfig
        if (!config.autoReplyEnabled) {
            AssistantRuntimeHub.clearPendingReplies()
            return
        }

        if (System.currentTimeMillis() - pending.createdAtMs > 20_000L) {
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
        if (!setText(inputNode, pending.replyText)) {
            AssistantRuntimeHub.addLog(
                LogLevel.WARNING,
                "WhatsApp Input Busy",
                "Could not type reply for ${pending.chatTitle}."
            )
            return
        }

        delay(260L)
        if (!SecureConfigRepository.getInstance(applicationContext).currentConfig.autoReplyEnabled) {
            AssistantRuntimeHub.consumePendingReply(pending.id)
            return
        }

        val refreshedRoot = rootInActiveWindow ?: root
        val sendButton = findWhatsAppSendButton(refreshedRoot, packageName)
        if (sendButton != null && sendButton.isEnabled && clickNodeOrParent(sendButton)) {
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

    // ------------------------------------------------------------------------
    // Node Search & Action Utilities
    // ------------------------------------------------------------------------

    private fun findSearchEditText(root: AccessibilityNodeInfo, pkg: String): AccessibilityNodeInfo? {
        val knownIds = listOf(
            "$pkg:id/search_edit_text",
            "$pkg:id/search_src_text",
            "$pkg:id/search_bar_text"
        )
        for (id in knownIds) {
            val found = root.findAccessibilityNodeInfosByViewId(id)
            if (!found.isNullOrEmpty()) {
                return found.firstOrNull { it.isEditable } ?: found.first()
            }
        }
        return findEditableNode(root)
    }

    private fun findWhatsAppInputNode(root: AccessibilityNodeInfo, pkg: String): AccessibilityNodeInfo? {
        val byId = root.findAccessibilityNodeInfosByViewId("$pkg:id/entry")
        if (!byId.isNullOrEmpty()) {
            return byId.firstOrNull { it.isEditable } ?: byId.first()
        }
        return findEditableNode(root)
    }

    private fun findWhatsAppSendButton(root: AccessibilityNodeInfo, pkg: String): AccessibilityNodeInfo? {
        val byId = root.findAccessibilityNodeInfosByViewId("$pkg:id/send")
        if (!byId.isNullOrEmpty()) {
            return byId.firstOrNull { it.isClickable } ?: byId.first()
        }
        return findNodeRecursive(root) { node ->
            val desc = node.contentDescription?.toString()?.trim().orEmpty()
            node.isClickable && (
                desc.equals("Send", ignoreCase = true) ||
                    desc.equals("भेजें", ignoreCase = true)
                )
        }
    }

    private fun findEditableNode(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        return findNodeRecursive(root) { node ->
            node.isEditable && node.className?.toString() == "android.widget.EditText"
        }
    }

    private fun setText(node: AccessibilityNodeInfo, text: String): Boolean {
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        return node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
    }

    private fun scrollMainListForward(root: AccessibilityNodeInfo): Boolean {
        val scrollable = findNodeRecursive(root) { it.isScrollable } ?: return false
        return scrollable.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
    }

    private fun isParentClickable(node: AccessibilityNodeInfo): Boolean {
        var current = node.parent
        var depth = 0
        while (current != null && depth < 4) {
            if (current.isClickable) return true
            current = current.parent
            depth++
        }
        return false
    }

    private fun isClickableOrHasClickableParent(node: AccessibilityNodeInfo): Boolean {
        return node.isClickable || isParentClickable(node)
    }

    private fun clickNodeOrParent(node: AccessibilityNodeInfo): Boolean {
        var current: AccessibilityNodeInfo? = node
        var depth = 0
        while (current != null && depth < 5) {
            if (current.isClickable) {
                return current.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            }
            current = current.parent
            depth++
        }
        return node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
    }

    private fun findNodeRecursive(
        node: AccessibilityNodeInfo?,
        predicate: (AccessibilityNodeInfo) -> Boolean
    ): AccessibilityNodeInfo? {
        if (node == null) return null
        if (predicate(node)) return node
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            val match = findNodeRecursive(child, predicate)
            if (match != null) return match
        }
        return null
    }

    companion object {
        @Volatile
        var instance: AssistantAccessibilityService? = null
            private set
    }
}
