package com.whisperflow.mobile.service

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import android.os.IBinder
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.whisperflow.mobile.MainActivity
import com.whisperflow.mobile.asr.ModelManager
import com.whisperflow.mobile.asr.TinyAsrEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs

class FloatingBubbleService : Service() {

    companion object {
        private const val CHANNEL_ID = "whisperflow_bubble_channel"
        private const val NOTIFICATION_ID = 1001
        private const val SAMPLE_RATE = 16000
        private const val CHUNK_SAMPLES = 1600 // 100ms at 16 kHz

        private val _isRunning = MutableStateFlow(false)
        val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()

        private val _isRecording = MutableStateFlow(false)
        val isRecording: StateFlow<Boolean> = _isRecording.asStateFlow()

        private val _liveTranscript = MutableStateFlow("")
        val liveTranscript: StateFlow<String> = _liveTranscript.asStateFlow()
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var windowManager: WindowManager
    private var bubbleContainer: LinearLayout? = null
    private var micBadge: TextView? = null
    private var langChip: TextView? = null
    private var transcriptPreview: TextView? = null
    private var layoutParams: WindowManager.LayoutParams? = null

    private var recordingJob: Job? = null
    private var activeSession: TinyAsrEngine.BilingualSession? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        _isRunning.value = true
        createNotificationChannel()
        startAsForeground()
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        createFloatingBubble()

        scope.launch {
            ModelManager.ensureLoaded(applicationContext)
        }
    }

    private fun startAsForeground() {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE
        )

        val notification: Notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("WhisperFlow Active")
            .setContentText("Tap the floating mic bubble to dictate (EN / தமிழ்)")
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentIntent(openIntent)
            .setOngoing(true)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun createFloatingBubble() {
        val density = resources.displayMetrics.density
        val padH = (12 * density).toInt()
        val padV = (9 * density).toInt()

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(padH, padV, padH, padV)
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 28 * density
                setColor(Color.parseColor("#EE14161F"))
                setStroke((1.5f * density).toInt(), Color.parseColor("#6366F1"))
            }
            elevation = 10 * density
        }

        val badge = TextView(this).apply {
            text = "MIC"
            textSize = 13f
            setTextColor(Color.WHITE)
            setPadding((10 * density).toInt(), (4 * density).toInt(), (10 * density).toInt(), (4 * density).toInt())
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 18 * density
                setColor(Color.parseColor("#4F46E5"))
            }
        }

        val chip = TextView(this).apply {
            text = ModelManager.languageMode.value.shortLabel
            textSize = 11f
            setTextColor(Color.parseColor("#C7D2FE"))
            setPadding((8 * density).toInt(), (4 * density).toInt(), (8 * density).toInt(), (4 * density).toInt())
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 14 * density
                setColor(Color.parseColor("#1E293B"))
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                setMargins((6 * density).toInt(), 0, 0, 0)
            }
            setOnClickListener {
                if (!_isRecording.value) {
                    val next = ModelManager.cycleLanguageMode()
                    text = next.shortLabel
                }
            }
        }

        val preview = TextView(this).apply {
            text = "Tap to speak"
            textSize = 13f
            setTextColor(Color.parseColor("#E2E8F0"))
            maxLines = 2
            maxWidth = (210 * density).toInt()
            setPadding((10 * density).toInt(), 0, (4 * density).toInt(), 0)
            visibility = View.GONE
        }

        container.addView(badge)
        container.addView(chip)
        container.addView(preview)

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            else
                @Suppress("DEPRECATION")
                WindowManager.LayoutParams.TYPE_PHONE,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = (24 * density).toInt()
            y = (280 * density).toInt()
        }

        var initialX = 0
        var initialY = 0
        var initialTouchX = 0f
        var initialTouchY = 0f
        var isClick = true

        container.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initialX = params.x
                    initialY = params.y
                    initialTouchX = event.rawX
                    initialTouchY = event.rawY
                    isClick = true
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - initialTouchX).toInt()
                    val dy = (event.rawY - initialTouchY).toInt()
                    if (abs(dx) > 10 || abs(dy) > 10) {
                        isClick = false
                        params.x = initialX + dx
                        params.y = initialY + dy
                        windowManager.updateViewLayout(container, params)
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (isClick) {
                        toggleDictation()
                    }
                    true
                }
                else -> false
            }
        }

        bubbleContainer = container
        micBadge = badge
        langChip = chip
        transcriptPreview = preview
        layoutParams = params

        windowManager.addView(container, params)
    }

    private fun toggleDictation() {
        if (_isRecording.value) {
            stopDictation()
        } else {
            startDictation()
        }
    }

    private fun startDictation() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED
        ) {
            Toast.makeText(this, "Microphone permission required", Toast.LENGTH_SHORT).show()
            return
        }

        if (!ModelManager.engine.isLoaded) {
            Toast.makeText(this, "TinyASR models still loading...", Toast.LENGTH_SHORT).show()
            scope.launch { ModelManager.ensureLoaded(applicationContext) }
            return
        }

        val mode = ModelManager.languageMode.value
        val session = ModelManager.engine.startBilingualSession(mode)
        if (session == null) {
            Toast.makeText(this, "Could not start TinyASR session", Toast.LENGTH_SHORT).show()
            return
        }

        activeSession = session
        _isRecording.value = true
        _liveTranscript.value = ""
        updateBubbleUi(
            recording = true,
            previewText = if (mode == TinyAsrEngine.LanguageMode.AUTO) "Listening (Auto EN/TA)..." else "Listening (${mode.shortLabel})..."
        )

        recordingJob = scope.launch(Dispatchers.IO) {
            val minBuf = AudioRecord.getMinBufferSize(
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            ).coerceAtLeast(CHUNK_SAMPLES * 4)

            @SuppressLint("MissingPermission")
            val recorder = AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                minBuf
            )

            if (recorder.state != AudioRecord.STATE_INITIALIZED) {
                withContext(Dispatchers.Main) {
                    Toast.makeText(this@FloatingBubbleService, "Mic init failed", Toast.LENGTH_SHORT).show()
                    _isRecording.value = false
                    updateBubbleUi(recording = false, previewText = "")
                }
                recorder.release()
                session.close()
                return@launch
            }

            val shortBuf = ShortArray(CHUNK_SAMPLES)
            val floatBuf = FloatArray(CHUNK_SAMPLES)
            recorder.startRecording()

            try {
                while (isActive && _isRecording.value) {
                    val read = recorder.read(shortBuf, 0, CHUNK_SAMPLES)
                    if (read > 0) {
                        val chunk = if (read == CHUNK_SAMPLES) floatBuf else FloatArray(read)
                        for (i in 0 until read) {
                            chunk[i] = shortBuf[i] / 32768.0f
                        }
                        val snap = session.push(chunk)
                        val tag = snap.detectedLang?.uppercase()?.let { "[$it] " } ?: ""
                        val text = tag + snap.fullText.ifBlank { "Listening..." }
                        _liveTranscript.value = snap.fullText
                        withContext(Dispatchers.Main) {
                            if (_isRecording.value) {
                                updateBubbleUi(recording = true, previewText = text)
                            }
                        }
                    }
                }
            } finally {
                runCatching { recorder.stop() }
                recorder.release()
            }
        }
    }

    private fun stopDictation() {
        _isRecording.value = false
        updateBubbleUi(recording = false, previewText = "Refining...")

        scope.launch {
            recordingJob?.join()
            recordingJob = null

            val (finalText, detectedLang) = withContext(Dispatchers.IO) {
                activeSession?.finish() ?: ("" to null)
            }
            activeSession = null
            _liveTranscript.value = finalText

            if (finalText.isNotBlank()) {
                val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                clipboard.setPrimaryClip(ClipData.newPlainText("WhisperFlow", finalText))
                val tag = detectedLang?.uppercase()?.let { "[$it] " } ?: ""
                Toast.makeText(
                    this@FloatingBubbleService,
                    "Copied $tag${finalText.take(40)}",
                    Toast.LENGTH_SHORT
                ).show()
            }
            updateBubbleUi(recording = false, previewText = "")
        }
    }

    private fun updateBubbleUi(recording: Boolean, previewText: String) {
        val density = resources.displayMetrics.density
        micBadge?.apply {
            text = if (recording) "STOP" else "MIC"
            (background as? GradientDrawable)?.setColor(
                Color.parseColor(if (recording) "#EF4444" else "#4F46E5")
            )
        }
        (bubbleContainer?.background as? GradientDrawable)?.setStroke(
            (1.5f * density).toInt(),
            Color.parseColor(if (recording) "#EF4444" else "#6366F1")
        )
        transcriptPreview?.apply {
            if (previewText.isBlank()) {
                visibility = View.GONE
                text = ""
            } else {
                visibility = View.VISIBLE
                text = previewText
            }
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "WhisperFlow Floating Mic",
                NotificationManager.IMPORTANCE_LOW
            )
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(channel)
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        _isRunning.value = false
        _isRecording.value = false
        recordingJob?.cancel()
        activeSession?.close()
        bubbleContainer?.let { runCatching { windowManager.removeView(it) } }
        scope.cancel()
    }
}
