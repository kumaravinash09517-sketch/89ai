package com.example.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.app.NotificationCompat
import com.example.MainActivity
import com.example.R
import com.example.automation.MultiStepExecutor
import com.example.data.AssistantRuntimeHub
import com.example.data.LogLevel
import com.example.voice.VoiceCommandController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlin.math.abs

/**
 * Floating screen-aware assistant overlay service (bubble + expandable voice/text command panel).
 */
class OverlayService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var windowManager: WindowManager
    private lateinit var executor: MultiStepExecutor

    private var bubbleView: View? = null
    private var panelView: View? = null
    private var bubbleParams: WindowManager.LayoutParams? = null
    private var panelParams: WindowManager.LayoutParams? = null

    private var statusTextView: TextView? = null
    private var transcriptPreviewView: TextView? = null
    private var commandEditText: EditText? = null
    private var micButton: Button? = null

    private var voiceController: VoiceCommandController? = null
    private var isListening = false

    override fun onCreate() {
        super.onCreate()
        if (!Settings.canDrawOverlays(this)) {
            AssistantRuntimeHub.addLog(
                LogLevel.WARNING,
                "Overlay Permission Missing",
                "Grant Display Over Other Apps permission in Setup first."
            )
            stopSelf()
            return
        }

        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        executor = MultiStepExecutor.getInstance(this)
        startForegroundNotification()

        voiceController = VoiceCommandController(
            context = this,
            onListeningChanged = { listening ->
                isListening = listening
                micButton?.text = if (listening) "Done Speaking" else "Voice Mic"
                if (listening) {
                    AssistantRuntimeHub.setOverlayStatus("Listening… pause when finished")
                }
            },
            onPartialResult = { partial ->
                transcriptPreviewView?.visibility = View.VISIBLE
                transcriptPreviewView?.text = "Hearing: \"$partial\""
            },
            onFinalResult = { fullCommand ->
                transcriptPreviewView?.visibility = View.VISIBLE
                transcriptPreviewView?.text = "Captured: \"$fullCommand\""
                commandEditText?.setText(fullCommand)
                AssistantRuntimeHub.recordVoiceCommand(fullCommand)
                collapseToBubble()
                executor.executeCommand(fullCommand)
            },
            onError = { err ->
                AssistantRuntimeHub.setOverlayStatus(err)
                AssistantRuntimeHub.addLog(LogLevel.WARNING, "Overlay Voice", err)
            }
        )

        createFloatingViews()
        showBubble()

        AssistantRuntimeHub.updateOverlayRunning(true)
        AssistantRuntimeHub.addLog(
            LogLevel.SUCCESS,
            "Floating Overlay Active",
            "Spontic 89 bubble is now floating over apps."
        )

        serviceScope.launch {
            AssistantRuntimeHub.serviceStatus.collectLatest { status ->
                statusTextView?.text = status.overlayStatusText
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        return START_STICKY
    }

    override fun onDestroy() {
        super.onDestroy()
        voiceController?.release()
        runCatching { bubbleView?.let { windowManager.removeView(it) } }
        runCatching { panelView?.let { windowManager.removeView(it) } }
        bubbleView = null
        panelView = null
        AssistantRuntimeHub.updateOverlayRunning(false)
        serviceScope.cancel()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun startForegroundNotification() {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.overlay_channel_name),
                NotificationManager.IMPORTANCE_LOW
            )
            manager.createNotificationChannel(channel)
        }

        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val notification: Notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(getString(R.string.overlay_notification_title))
            .setContentText(getString(R.string.overlay_notification_text))
            .setContentIntent(openIntent)
            .setOngoing(true)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun createFloatingViews() {
        val density = resources.displayMetrics.density
        fun dp(value: Int): Int = (value * density).toInt()

        val overlayType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        // 1. Draggable Bubble View
        val bubble = TextView(this).apply {
            text = "89"
            setTextColor(Color.parseColor("#00E5C3"))
            textSize = 18f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            contentDescription = getString(R.string.cd_overlay_bubble)
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#0A101F"))
                setStroke(dp(2), Color.parseColor("#00E5C3"))
            }
            elevation = dp(8).toFloat()
        }

        val bParams = WindowManager.LayoutParams(
            dp(58),
            dp(58),
            overlayType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = dp(20)
            y = dp(180)
        }

        var initialX = 0
        var initialY = 0
        var initialTouchX = 0f
        var initialTouchY = 0f
        var moved = false

        bubble.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initialX = bParams.x
                    initialY = bParams.y
                    initialTouchX = event.rawX
                    initialTouchY = event.rawY
                    moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - initialTouchX).toInt()
                    val dy = (event.rawY - initialTouchY).toInt()
                    if (abs(dx) > dp(6) || abs(dy) > dp(6)) moved = true
                    bParams.x = initialX + dx
                    bParams.y = initialY + dy
                    runCatching { windowManager.updateViewLayout(bubble, bParams) }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved) expandToPanel()
                    true
                }
                else -> false
            }
        }

        bubbleView = bubble
        bubbleParams = bParams

        // 2. Expanded Assistant Panel View
        val panelRoot = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(14))
            background = GradientDrawable().apply {
                cornerRadius = dp(20).toFloat()
                setColor(Color.parseColor("#F50B1324"))
                setStroke(dp(1), Color.parseColor("#00E5C3"))
            }
            elevation = dp(12).toFloat()
        }

        val headerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val titleText = TextView(this).apply {
            text = "SPONTIC • ASSISTANT 89"
            setTextColor(Color.parseColor("#00E5C3"))
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }

        val minimizeBtn = Button(this).apply {
            text = "Minimize"
            textSize = 11f
            setTextColor(Color.WHITE)
            background = roundedBg("#1E293B", dp(10))
            setPadding(dp(10), dp(4), dp(10), dp(4))
            setOnClickListener { collapseToBubble() }
        }

        val closeBtn = Button(this).apply {
            text = "Close"
            textSize = 11f
            setTextColor(Color.parseColor("#FF4D6A"))
            background = roundedBg("#341420", dp(10))
            setPadding(dp(10), dp(4), dp(10), dp(4))
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { leftMargin = dp(6) }
            layoutParams = lp
            setOnClickListener { stopSelf() }
        }

        headerRow.addView(titleText)
        headerRow.addView(minimizeBtn)
        headerRow.addView(closeBtn)

        val liveStatus = TextView(this).apply {
            text = AssistantRuntimeHub.serviceStatus.value.overlayStatusText
            setTextColor(Color.parseColor("#E2E8F0"))
            textSize = 13f
            setPadding(0, dp(8), 0, dp(6))
        }
        statusTextView = liveStatus

        val partialPreview = TextView(this).apply {
            visibility = View.GONE
            setTextColor(Color.parseColor("#A5B4FC"))
            textSize = 12f
            setPadding(0, 0, 0, dp(6))
        }
        transcriptPreviewView = partialPreview

        val inputBox = EditText(this).apply {
            hint = "Type or speak full multi-step command…"
            setHintTextColor(Color.parseColor("#94A3B8"))
            setTextColor(Color.WHITE)
            textSize = 13f
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            minLines = 2
            maxLines = 4
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = roundedBg("#15203B", dp(12))
        }
        commandEditText = inputBox

        val actionRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(10) }
            layoutParams = lp
        }

        val micBtn = Button(this).apply {
            text = "Voice Mic"
            textSize = 12f
            setTextColor(Color.WHITE)
            background = roundedBg("#6C63FF", dp(12))
            layoutParams = LinearLayout.LayoutParams(0, dp(46), 1f)
            setOnClickListener {
                if (isListening) {
                    voiceController?.stopListening(deliverPartialIfAny = true)
                } else {
                    if (ServiceStatusHelper.isMicrophonePermissionGranted(this@OverlayService)) {
                        voiceController?.startListening()
                    } else {
                        AssistantRuntimeHub.setOverlayStatus("Grant Mic permission in Assistant 89 Setup")
                    }
                }
            }
        }
        micButton = micBtn

        val runBtn = Button(this).apply {
            text = "Run"
            textSize = 12f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#07131E"))
            background = roundedBg("#00E5C3", dp(12))
            layoutParams = LinearLayout.LayoutParams(0, dp(46), 0.9f).apply {
                leftMargin = dp(8)
            }
            setOnClickListener {
                val cmd = inputBox.text?.toString()?.trim().orEmpty()
                if (cmd.isNotBlank()) {
                    collapseToBubble()
                    executor.executeCommand(cmd)
                } else {
                    AssistantRuntimeHub.setOverlayStatus("Type or speak a command first")
                }
            }
        }

        val stopBtn = Button(this).apply {
            text = "Stop"
            textSize = 12f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            background = roundedBg("#FF4D6A", dp(12))
            layoutParams = LinearLayout.LayoutParams(0, dp(46), 0.75f).apply {
                leftMargin = dp(8)
            }
            setOnClickListener {
                voiceController?.stopListening(deliverPartialIfAny = false)
                executor.stopAll()
            }
        }

        actionRow.addView(micBtn)
        actionRow.addView(runBtn)
        actionRow.addView(stopBtn)

        panelRoot.addView(headerRow)
        panelRoot.addView(liveStatus)
        panelRoot.addView(partialPreview)
        panelRoot.addView(inputBox)
        panelRoot.addView(actionRow)

        val pParams = WindowManager.LayoutParams(
            (resources.displayMetrics.widthPixels * 0.90f).toInt(),
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayType,
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = dp(90)
        }

        panelView = panelRoot
        panelParams = pParams
    }

    private fun roundedBg(hex: String, radiusPx: Int): GradientDrawable {
        return GradientDrawable().apply {
            cornerRadius = radiusPx.toFloat()
            setColor(Color.parseColor(hex))
        }
    }

    private fun showBubble() {
        val bubble = bubbleView ?: return
        val params = bubbleParams ?: return
        if (bubble.parent == null) {
            runCatching { windowManager.addView(bubble, params) }
        }
    }

    private fun expandToPanel() {
        runCatching { bubbleView?.let { if (it.parent != null) windowManager.removeView(it) } }
        val panel = panelView ?: return
        val params = panelParams ?: return
        if (panel.parent == null) {
            runCatching { windowManager.addView(panel, params) }
        }
    }

    private fun collapseToBubble() {
        runCatching { panelView?.let { if (it.parent != null) windowManager.removeView(it) } }
        showBubble()
    }

    companion object {
        private const val CHANNEL_ID = "assistant89_overlay_channel"
        private const val NOTIFICATION_ID = 8901
        private const val ACTION_STOP = "com.example.action.STOP_OVERLAY"

        fun start(context: Context) {
            val intent = Intent(context, OverlayService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, OverlayService::class.java))
        }
    }
}
