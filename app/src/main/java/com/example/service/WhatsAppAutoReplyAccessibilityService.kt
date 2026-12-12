package com.example.service

import android.accessibilityservice.AccessibilityService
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

class WhatsAppAutoReplyAccessibilityService : AccessibilityService() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val isDispatching = AtomicBoolean(false)

    override fun onServiceConnected() {
        super.onServiceConnected()
        AssistantRuntimeHub.updateAccessibilityStatus(true)
        AssistantRuntimeHub.addLog(
            LogLevel.INFO,
            "Accessibility Service Connected",
            "Ready to type and send WhatsApp replies when Auto-Reply is active."
        )

        serviceScope.launch {
            AssistantRuntimeHub.pendingReply.collectLatest { pending ->
                if (pending != null) {
                    delay(250L)
                    tryDispatchPendingReply()
                }
            }
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        val pkg = event.packageName?.toString() ?: return
        if (pkg !in Constants.WHATSAPP_PACKAGES) return
        if (AssistantRuntimeHub.pendingReply.value != null) {
            tryDispatchPendingReply()
        }
    }

    override fun onInterrupt() {
        AssistantRuntimeHub.updateAccessibilityStatus(false)
    }

    override fun onDestroy() {
        super.onDestroy()
        AssistantRuntimeHub.updateAccessibilityStatus(false)
        serviceScope.cancel()
    }

    private fun tryDispatchPendingReply() {
        val pending = AssistantRuntimeHub.pendingReply.value ?: return
        val config = SecureConfigRepository.getInstance(applicationContext).currentConfig
        if (!config.autoReplyEnabled) {
            AssistantRuntimeHub.clearPendingReplies()
            return
        }

        // Discard stale queued replies older than 20 seconds
        if (System.currentTimeMillis() - pending.createdAtMs > 20_000L) {
            AssistantRuntimeHub.consumePendingReply(pending.id)
            return
        }

        val root = rootInActiveWindow ?: return
        val activePkg = root.packageName?.toString() ?: return
        if (activePkg !in Constants.WHATSAPP_PACKAGES) return

        if (!isDispatching.compareAndSet(false, true)) return

        serviceScope.launch {
            try {
                executeReplyInChat(root, activePkg, pending)
            } finally {
                isDispatching.set(false)
            }
        }
    }

    private suspend fun executeReplyInChat(
        root: AccessibilityNodeInfo,
        packageName: String,
        pending: PendingWhatsAppReply
    ) {
        val inputNode = findMessageInputNode(root, packageName) ?: return

        val setTextArgs = Bundle().apply {
            putCharSequence(
                AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,
                pending.replyText
            )
        }
        val textApplied = inputNode.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, setTextArgs)
        if (!textApplied) {
            AssistantRuntimeHub.addLog(
                LogLevel.WARNING,
                "Input Box Busy",
                "Could not type reply into WhatsApp chat for ${pending.chatTitle}."
            )
            return
        }

        // Allow WhatsApp to swap the voice-note mic button for the Send button
        delay(260L)

        // Verify user did not press Stop during the short UI delay
        if (!SecureConfigRepository.getInstance(applicationContext).currentConfig.autoReplyEnabled) {
            AssistantRuntimeHub.consumePendingReply(pending.id)
            return
        }

        val refreshedRoot = rootInActiveWindow ?: root
        val sendButton = findSendButtonNode(refreshedRoot, packageName)
        if (sendButton != null && sendButton.isEnabled) {
            val clicked = sendButton.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            if (clicked) {
                AssistantRuntimeHub.consumePendingReply(pending.id)
                AssistantRuntimeHub.addLog(
                    LogLevel.SUCCESS,
                    "Sent to ${pending.chatTitle}",
                    pending.replyText.take(120)
                )
            } else {
                AssistantRuntimeHub.addLog(
                    LogLevel.WARNING,
                    "Send Click Rejected",
                    "WhatsApp Send button did not accept click."
                )
            }
        } else {
            AssistantRuntimeHub.addLog(
                LogLevel.WARNING,
                "Send Button Not Found",
                "Ensure the target WhatsApp chat is visible on screen."
            )
        }
    }

    private fun findMessageInputNode(
        root: AccessibilityNodeInfo,
        packageName: String
    ): AccessibilityNodeInfo? {
        val byId = root.findAccessibilityNodeInfosByViewId("$packageName:id/entry")
        if (!byId.isNullOrEmpty()) {
            return byId.firstOrNull { it.isEditable } ?: byId.first()
        }
        return findNodeRecursive(root) { node ->
            node.isEditable && node.className?.toString() == "android.widget.EditText"
        }
    }

    private fun findSendButtonNode(
        root: AccessibilityNodeInfo,
        packageName: String
    ): AccessibilityNodeInfo? {
        val byId = root.findAccessibilityNodeInfosByViewId("$packageName:id/send")
        if (!byId.isNullOrEmpty()) {
            return byId.firstOrNull { it.isClickable } ?: byId.first()
        }
        return findNodeRecursive(root) { node ->
            val desc = node.contentDescription?.toString()?.trim().orEmpty()
            node.isClickable && (
                desc.equals("Send", ignoreCase = true) ||
                    desc.equals("भेजें", ignoreCase = true) ||
                    desc.contains("send", ignoreCase = true)
                )
        }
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
}
