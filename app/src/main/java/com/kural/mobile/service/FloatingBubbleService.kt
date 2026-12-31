package com.kural.mobile.service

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
import android.graphics.Typeface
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
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.kural.mobile.MainActivity
import com.kural.mobile.asr.ModelManager
import com.kural.mobile.asr.TinyAsrEngine
import com.kural.mobile.data.KuralStore
import com.kural.mobile.ui.AudioWaveformView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.sqrt

class FloatingBubbleService : Service() {

    companion object {
        private const val CHANNEL_ID = "kural_bubble_channel"
        private const val NOTIFICATION_ID = 1001
        private const val SAMPLE_RATE = 16000
        private const val CHUNK_SAMPLES = 1600 // 100ms @ 16 kHz

        private val _isRunning = MutableStateFlow(false)
        val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()

        private val _isRecording = MutableStateFlow(false)
        val isRecording: StateFlow<Boolean> = _isRecording.asStateFlow()
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var windowManager: WindowManager

    private var bubbleContainer: LinearLayout? = null
    private var micButton: FrameLayout? = null
    private var micIcon: ImageView? = null
    private var waveformView: AudioWaveformView? = null
    private var timerText: TextView? = null
    private var statusBadge: TextView? = null
    private var langChip: TextView? = null
    private var bubbleParams: WindowManager.LayoutParams? = null

    private var dismissContainer: FrameLayout? = null
    private var dismissCircle: FrameLayout? = null
    private var dismissIcon: TextView? = null
    private var dismissParams: WindowManager.LayoutParams? = null
    private var isOverDismissTarget = false

    private var recordingJob: Job? = null
    private var timerJob: Job? = null
    private var flashJob: Job? = null
    private var activeSession: TinyAsrEngine.BilingualSession? = null
    private var recordingStartMs: Long = 0L

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        _isRunning.value = true
        KuralStore.init(applicationContext)
        createNotificationChannel()
        startAsForeground()
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        createDismissOverlay()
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
            .setContentTitle("Kural Active")
            .setContentText("Tap the floating mic pill to dictate (EN / தமிழ்)")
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

    private fun createDismissOverlay() {
        val density = resources.displayMetrics.density
        val sizePx = (60 * density).toInt()

        val root = FrameLayout(this).apply {
            visibility = View.GONE
            alpha = 0f
        }

        val circle = FrameLayout(this).apply {
            layoutParams = FrameLayout.LayoutParams(sizePx, sizePx, Gravity.CENTER)
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#E6141824"))
                setStroke((1.5f * density).toInt(), Color.parseColor("#475569"))
            }
            elevation = 12 * density
        }

        val xText = TextView(this).apply {
            text = "✕"
            textSize = 22f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }

        circle.addView(xText)
        root.addView(circle)

        val params = WindowManager.LayoutParams(
            (84 * density).toInt(),
            (84 * density).toInt(),
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            else
                @Suppress("DEPRECATION")
                WindowManager.LayoutParams.TYPE_PHONE,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            y = (42 * density).toInt()
        }

        dismissContainer = root
        dismissCircle = circle
        dismissIcon = xText
        dismissParams = params
        windowManager.addView(root, params)
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun createFloatingBubble() {
        val density = resources.displayMetrics.density
        val padH = (10 * density).toInt()
        val padV = (8 * density).toInt()

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(padH, padV, padH, padV)
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 32 * density
                setColor(Color.parseColor("#F50B0D14"))
                setStroke((1.2f * density).toInt(), Color.parseColor("#2A3244"))
            }
            elevation = 14 * density
        }

        // Crisp monochrome mic button (White circle -> Red stop circle when recording)
        val micBtnSize = (38 * density).toInt()
        val micBtn = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(micBtnSize, micBtnSize)
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.WHITE)
            }
        }

        val icon = ImageView(this).apply {
            setImageResource(android.R.drawable.ic_btn_speak_now)
            setColorFilter(Color.parseColor("#0B0D14"))
            val iconPad = (8 * density).toInt()
            setPadding(iconPad, iconPad, iconPad, iconPad)
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }
        micBtn.addView(icon)

        // Native recorder style equalizer bars (visible only while recording)
        val waveform = AudioWaveformView(this).apply {
            setBarColor(Color.WHITE)
            layoutParams = LinearLayout.LayoutParams(
                (86 * density).toInt(),
                (26 * density).toInt()
            ).apply {
                setMargins((10 * density).toInt(), 0, (4 * density).toInt(), 0)
            }
            visibility = View.GONE
        }

        // Recording timer (0:04)
        val timer = TextView(this).apply {
            text = "0:00"
            textSize = 12f
            typeface = Typeface.MONOSPACE
            setTextColor(Color.parseColor("#E2E8F0"))
            setPadding((4 * density).toInt(), 0, (6 * density).toInt(), 0)
            visibility = View.GONE
        }

        // Compact status badge ("Refining...", "Copied ✓")
        val status = TextView(this).apply {
            text = ""
            textSize = 12f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(Color.parseColor("#E2E8F0"))
            setPadding((10 * density).toInt(), 0, (6 * density).toInt(), 0)
            visibility = View.GONE
        }

        // Language mode pill (AUTO / EN / TA)
        val chip = TextView(this).apply {
            text = ModelManager.languageMode.value.shortLabel
            textSize = 11f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setTextColor(Color.parseColor("#CBD5E1"))
            setPadding((9 * density).toInt(), (5 * density).toInt(), (9 * density).toInt(), (5 * density).toInt())
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 16 * density
                setColor(Color.parseColor("#1A202E"))
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                setMargins((8 * density).toInt(), 0, 0, 0)
            }
            setOnClickListener {
                if (!_isRecording.value) {
                    val next = ModelManager.cycleLanguageMode()
                    text = next.shortLabel
                }
            }
        }

        container.addView(micBtn)
        container.addView(waveform)
        container.addView(timer)
        container.addView(status)
        container.addView(chip)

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
            y = (260 * density).toInt()
        }

        var initialX = 0
        var initialY = 0
        var initialTouchX = 0f
        var initialTouchY = 0f
        var isClick = true
        var isDragging = false

        val dragListener = View.OnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initialX = params.x
                    initialY = params.y
                    initialTouchX = event.rawX
                    initialTouchY = event.rawY
                    isClick = true
                    isDragging = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - initialTouchX).toInt()
                    val dy = (event.rawY - initialTouchY).toInt()
                    if (abs(dx) > 10 || abs(dy) > 10) {
                        isClick = false
                        if (!isDragging) {
                            isDragging = true
                            showDismissTarget(true)
                        }
                        params.x = initialX + dx
                        params.y = initialY + dy
                        windowManager.updateViewLayout(container, params)
                        updateDismissHoverState(event.rawX, event.rawY)
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (isDragging) {
                        val shouldClose = isOverDismissTarget
                        showDismissTarget(false)
                        if (shouldClose) {
                            stopSelf()
                            return@OnTouchListener true
                        }
                    } else if (isClick && event.action == MotionEvent.ACTION_UP) {
                        toggleDictation()
                    }
                    true
                }
                else -> false
            }
        }

        container.setOnTouchListener(dragListener)
        micBtn.setOnTouchListener(dragListener)

        bubbleContainer = container
        micButton = micBtn
        micIcon = icon
        waveformView = waveform
        timerText = timer
        statusBadge = status
        langChip = chip
        bubbleParams = params

        windowManager.addView(container, params)
    }

    private fun showDismissTarget(show: Boolean) {
        val target = dismissContainer ?: return
        isOverDismissTarget = false
        if (show) {
            target.visibility = View.VISIBLE
            target.animate().alpha(1f).setDuration(140).start()
            styleDismissCircle(hovered = false)
        } else {
            target.animate().alpha(0f).setDuration(120).withEndAction {
                target.visibility = View.GONE
            }.start()
        }
    }

    private fun updateDismissHoverState(rawX: Float, rawY: Float) {
        val dm = resources.displayMetrics
        val centerX = dm.widthPixels / 2f
        val centerY = dm.heightPixels - (72f * dm.density)
        val dist = sqrt((rawX - centerX) * (rawX - centerX) + (rawY - centerY) * (rawY - centerY))
        val hovered = dist < (76f * dm.density)
        if (hovered != isOverDismissTarget) {
            isOverDismissTarget = hovered
            styleDismissCircle(hovered)
        }
    }

    private fun styleDismissCircle(hovered: Boolean) {
        val density = resources.displayMetrics.density
        val circle = dismissCircle ?: return
        val bg = circle.background as? GradientDrawable ?: return
        if (hovered) {
            bg.setColor(Color.parseColor("#EF4444"))
            bg.setStroke((2f * density).toInt(), Color.WHITE)
            circle.animate().scaleX(1.18f).scaleY(1.18f).setDuration(100).start()
        } else {
            bg.setColor(Color.parseColor("#E6141824"))
            bg.setStroke((1.5f * density).toInt(), Color.parseColor("#475569"))
            circle.animate().scaleX(1.0f).scaleY(1.0f).setDuration(100).start()
        }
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
            Toast.makeText(this, "Kural models still loading...", Toast.LENGTH_SHORT).show()
            scope.launch { ModelManager.ensureLoaded(applicationContext) }
            return
        }

        val mode = ModelManager.languageMode.value
        val session = ModelManager.engine.startBilingualSession(mode)
        if (session == null) {
            Toast.makeText(this, "Could not start Kural session", Toast.LENGTH_SHORT).show()
            return
        }

        flashJob?.cancel()
        activeSession = session
        _isRecording.value = true
        recordingStartMs = System.currentTimeMillis()
        setRecordingUi(true)

        timerJob?.cancel()
        timerJob = scope.launch {
            while (isActive && _isRecording.value) {
                val sec = ((System.currentTimeMillis() - recordingStartMs) / 1000L).toInt()
                timerText?.text = String.format("%d:%02d", sec / 60, sec % 60)
                delay(250)
            }
        }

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
                    setRecordingUi(false)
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
                        var sumSq = 0.0
                        val chunk = if (read == CHUNK_SAMPLES) floatBuf else FloatArray(read)
                        for (i in 0 until read) {
                            val v = shortBuf[i] / 32768.0f
                            chunk[i] = v
                            sumSq += (v * v)
                        }
                        val rms = sqrt(sumSq / read).toFloat()
                        val normalized = (rms * 7.5f).coerceIn(0.08f, 1.0f)
                        waveformView?.pushAmplitude(normalized)
                        session.push(chunk)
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
        timerJob?.cancel()
        val durationSec = ((System.currentTimeMillis() - recordingStartMs) / 1000L).toInt().coerceAtLeast(1)

        setRecordingUi(false)
        statusBadge?.apply {
            text = "Refining..."
            visibility = View.VISIBLE
        }

        scope.launch {
            recordingJob?.join()
            recordingJob = null

            val (rawText, detectedLang) = withContext(Dispatchers.IO) {
                activeSession?.finish() ?: ("" to null)
            }
            activeSession = null

            val finalText = KuralStore.applyPostProcessing(applicationContext, rawText)
            if (finalText.isNotBlank()) {
                KuralStore.addHistory(applicationContext, finalText, detectedLang, durationSec)
                val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                clipboard.setPrimaryClip(ClipData.newPlainText("Kural", finalText))
                flashStatus("Copied ✓")
            } else {
                statusBadge?.visibility = View.GONE
            }
        }
    }

    private fun flashStatus(msg: String) {
        flashJob?.cancel()
        flashJob = scope.launch {
            statusBadge?.apply {
                text = msg
                visibility = View.VISIBLE
            }
            delay(1600)
            if (!_isRecording.value) {
                statusBadge?.visibility = View.GONE
            }
        }
    }

    private fun setRecordingUi(recording: Boolean) {
        val density = resources.displayMetrics.density
        (micButton?.background as? GradientDrawable)?.setColor(
            Color.parseColor(if (recording) "#EF4444" else "#FFFFFF")
        )
        micIcon?.setColorFilter(
            Color.parseColor(if (recording) "#FFFFFF" else "#0B0D14")
        )
        (bubbleContainer?.background as? GradientDrawable)?.setStroke(
            (1.2f * density).toInt(),
            Color.parseColor(if (recording) "#EF4444" else "#2A3244")
        )
        waveformView?.apply {
            setRecording(recording)
            visibility = if (recording) View.VISIBLE else View.GONE
        }
        timerText?.apply {
            if (recording) text = "0:00"
            visibility = if (recording) View.VISIBLE else View.GONE
        }
        if (recording) {
            statusBadge?.visibility = View.GONE
        }
        langChip?.text = ModelManager.languageMode.value.shortLabel
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Kural Floating Mic",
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
        timerJob?.cancel()
        flashJob?.cancel()
        recordingJob?.cancel()
        activeSession?.close()
        bubbleContainer?.let { runCatching { windowManager.removeView(it) } }
        dismissContainer?.let { runCatching { windowManager.removeView(it) } }
        scope.cancel()
    }
}
