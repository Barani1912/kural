package com.kural.mobile.service

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.inputmethodservice.InputMethodService
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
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
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.sqrt

class KuralImeService : InputMethodService() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var statusText: TextView? = null
    private var waveformView: AudioWaveformView? = null
    private var timerText: TextView? = null
    private var micButton: Button? = null
    private var langButton: Button? = null
    private var recordingJob: Job? = null
    private var timerJob: Job? = null
    private var activeSession: TinyAsrEngine.BilingualSession? = null
    private var isRecording = false
    private var recordingStartMs = 0L

    override fun onCreate() {
        super.onCreate()
        KuralStore.init(applicationContext)
        scope.launch {
            ModelManager.ensureLoaded(applicationContext)
        }
    }

    override fun onCreateInputView(): View {
        val density = resources.displayMetrics.density
        val pad = (16 * density).toInt()

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#080A0F"))
            setPadding(pad, pad, pad, pad)
        }

        val headerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val title = TextView(this).apply {
            text = "Kural Voice Keyboard"
            textSize = 13f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setTextColor(Color.parseColor("#CBD5E1"))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }

        val langBtn = Button(this).apply {
            text = ModelManager.languageMode.value.shortLabel
            textSize = 11f
            setTextColor(Color.WHITE)
            background = GradientDrawable().apply {
                cornerRadius = 14 * density
                setColor(Color.parseColor("#1A202E"))
                setStroke((1 * density).toInt(), Color.parseColor("#334155"))
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                (34 * density).toInt()
            ).apply {
                setMargins(0, 0, (8 * density).toInt(), 0)
            }
            setOnClickListener {
                if (!isRecording) {
                    val next = ModelManager.cycleLanguageMode()
                    text = next.shortLabel
                }
            }
        }
        langButton = langBtn

        val switchKbBtn = Button(this).apply {
            text = "Switch KB"
            textSize = 11f
            setTextColor(Color.parseColor("#CBD5E1"))
            background = GradientDrawable().apply {
                cornerRadius = 14 * density
                setColor(Color.parseColor("#141824"))
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                (34 * density).toInt()
            )
            setOnClickListener {
                val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
                imm.showInputMethodPicker()
            }
        }

        headerRow.addView(title)
        headerRow.addView(langBtn)
        headerRow.addView(switchKbBtn)

        // Center area: status hint when idle, live equalizer waveform + timer when recording
        val centerBox = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding((14 * density).toInt(), (14 * density).toInt(), (14 * density).toInt(), (14 * density).toInt())
            background = GradientDrawable().apply {
                cornerRadius = 16 * density
                setColor(Color.parseColor("#111520"))
                setStroke((1 * density).toInt(), Color.parseColor("#1F2636"))
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                (64 * density).toInt()
            ).apply {
                setMargins(0, (12 * density).toInt(), 0, (14 * density).toInt())
            }
        }

        val preview = TextView(this).apply {
            text = "Tap Speak below to dictate (English / தமிழ்)"
            textSize = 14f
            setTextColor(Color.parseColor("#94A3B8"))
            gravity = Gravity.CENTER
            maxLines = 2
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        statusText = preview

        val waveform = AudioWaveformView(this).apply {
            setBarColor(Color.WHITE)
            layoutParams = LinearLayout.LayoutParams(0, (34 * density).toInt(), 1f)
            visibility = View.GONE
        }
        waveformView = waveform

        val timer = TextView(this).apply {
            text = "0:00"
            textSize = 13f
            typeface = Typeface.MONOSPACE
            setTextColor(Color.WHITE)
            setPadding((12 * density).toInt(), 0, 0, 0)
            visibility = View.GONE
        }
        timerText = timer

        centerBox.addView(preview)
        centerBox.addView(waveform)
        centerBox.addView(timer)

        val controlsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val backspaceBtn = Button(this).apply {
            text = "Del"
            textSize = 13f
            setTextColor(Color.WHITE)
            background = GradientDrawable().apply {
                cornerRadius = 16 * density
                setColor(Color.parseColor("#141824"))
            }
            layoutParams = LinearLayout.LayoutParams(
                (72 * density).toInt(),
                (50 * density).toInt()
            )
            setOnClickListener {
                currentInputConnection?.deleteSurroundingText(1, 0)
            }
        }

        val micBtn = Button(this).apply {
            text = "Tap to Speak"
            textSize = 15f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setTextColor(Color.parseColor("#080A0F"))
            background = GradientDrawable().apply {
                cornerRadius = 25 * density
                setColor(Color.WHITE)
            }
            layoutParams = LinearLayout.LayoutParams(
                0,
                (50 * density).toInt(),
                1f
            ).apply {
                setMargins((10 * density).toInt(), 0, (10 * density).toInt(), 0)
            }
            setOnClickListener {
                if (isRecording) stopDictation() else startDictation()
            }
        }
        micButton = micBtn

        val enterBtn = Button(this).apply {
            text = "Send"
            textSize = 13f
            setTextColor(Color.WHITE)
            background = GradientDrawable().apply {
                cornerRadius = 16 * density
                setColor(Color.parseColor("#141824"))
            }
            layoutParams = LinearLayout.LayoutParams(
                (72 * density).toInt(),
                (50 * density).toInt()
            )
            setOnClickListener {
                currentInputConnection?.sendKeyEvent(
                    android.view.KeyEvent(
                        android.view.KeyEvent.ACTION_DOWN,
                        android.view.KeyEvent.KEYCODE_ENTER
                    )
                )
            }
        }

        controlsRow.addView(backspaceBtn)
        controlsRow.addView(micBtn)
        controlsRow.addView(enterBtn)

        root.addView(headerRow)
        root.addView(centerBox)
        root.addView(controlsRow)
        return root
    }

    override fun onStartInputView(info: EditorInfo?, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        langButton?.text = ModelManager.languageMode.value.shortLabel
    }

    private fun startDictation() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED
        ) {
            statusText?.text = "Grant Microphone permission in Kural app first."
            return
        }

        if (!ModelManager.engine.isLoaded) {
            statusText?.text = "Loading English & Tamil models..."
            scope.launch { ModelManager.ensureLoaded(applicationContext) }
            return
        }

        val mode = ModelManager.languageMode.value
        val session = ModelManager.engine.startBilingualSession(mode) ?: return
        activeSession = session
        isRecording = true
        recordingStartMs = System.currentTimeMillis()
        setRecordingUi(true)

        timerJob?.cancel()
        timerJob = scope.launch {
            while (isActive && isRecording) {
                val sec = ((System.currentTimeMillis() - recordingStartMs) / 1000L).toInt()
                timerText?.text = String.format("%d:%02d", sec / 60, sec % 60)
                delay(250)
            }
        }

        recordingJob = scope.launch(Dispatchers.IO) {
            val chunkSamples = 1600
            val minBuf = AudioRecord.getMinBufferSize(
                16000,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            ).coerceAtLeast(chunkSamples * 4)

            @SuppressLint("MissingPermission")
            val recorder = AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                16000,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                minBuf
            )

            val shortBuf = ShortArray(chunkSamples)
            val floatBuf = FloatArray(chunkSamples)
            recorder.startRecording()

            try {
                while (isActive && isRecording) {
                    val read = recorder.read(shortBuf, 0, chunkSamples)
                    if (read > 0) {
                        var sumSq = 0.0
                        val chunk = if (read == chunkSamples) floatBuf else FloatArray(read)
                        for (i in 0 until read) {
                            val v = shortBuf[i] / 32768.0f
                            chunk[i] = v
                            sumSq += (v * v)
                        }
                        val rms = sqrt(sumSq / read).toFloat()
                        waveformView?.pushAmplitude((rms * 7.5f).coerceIn(0.08f, 1.0f))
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
        isRecording = false
        timerJob?.cancel()
        val durationSec = ((System.currentTimeMillis() - recordingStartMs) / 1000L).toInt().coerceAtLeast(1)
        setRecordingUi(false, statusMsg = "Refining...")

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
                val ic = currentInputConnection
                if (ic != null) {
                    val before = ic.getTextBeforeCursor(1, 0)
                    val prefixSpace = if (!before.isNullOrEmpty() && !before.last().isWhitespace()) " " else ""
                    ic.commitText(prefixSpace + finalText, 1)
                }
                val tag = detectedLang?.uppercase()?.let { "[$it] " } ?: ""
                statusText?.text = "Inserted $tag✓"
            } else {
                statusText?.text = "Tap Speak below to dictate (English / தமிழ்)"
            }
        }
    }

    private fun setRecordingUi(recording: Boolean, statusMsg: String = "") {
        waveformView?.apply {
            setRecording(recording)
            visibility = if (recording) View.VISIBLE else View.GONE
        }
        timerText?.apply {
            if (recording) text = "0:00"
            visibility = if (recording) View.VISIBLE else View.GONE
        }
        statusText?.apply {
            visibility = if (recording) View.GONE else View.VISIBLE
            if (!recording && statusMsg.isNotEmpty()) text = statusMsg
        }
        micButton?.apply {
            text = if (recording) "Stop & Insert" else "Tap to Speak"
            setTextColor(Color.parseColor(if (recording) "#FFFFFF" else "#080A0F"))
            (background as? GradientDrawable)?.setColor(
                Color.parseColor(if (recording) "#EF4444" else "#FFFFFF")
            )
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        isRecording = false
        timerJob?.cancel()
        recordingJob?.cancel()
        activeSession?.close()
        scope.cancel()
    }
}
