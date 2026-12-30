package com.whisperflow.mobile.service

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.inputmethodservice.InputMethodService
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.view.Gravity
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.whisperflow.mobile.asr.ModelManager
import com.whisperflow.mobile.asr.TinyAsrEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class WhisperFlowImeService : InputMethodService() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var statusText: TextView? = null
    private var micButton: Button? = null
    private var langButton: Button? = null
    private var recordingJob: Job? = null
    private var activeSession: TinyAsrEngine.BilingualSession? = null
    private var isRecording = false

    override fun onCreate() {
        super.onCreate()
        scope.launch {
            ModelManager.ensureLoaded(applicationContext)
        }
    }

    override fun onCreateInputView(): View {
        val density = resources.displayMetrics.density
        val pad = (16 * density).toInt()

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#0F121A"))
            setPadding(pad, pad, pad, pad)
        }

        val headerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val title = TextView(this).apply {
            text = "WhisperFlow Voice Keyboard"
            textSize = 14f
            setTextColor(Color.parseColor("#94A3B8"))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }

        val langBtn = Button(this).apply {
            text = ModelManager.languageMode.value.shortLabel
            textSize = 12f
            setTextColor(Color.WHITE)
            background = GradientDrawable().apply {
                cornerRadius = 12 * density
                setColor(Color.parseColor("#312E81"))
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                (36 * density).toInt()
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
            textSize = 12f
            setTextColor(Color.WHITE)
            background = GradientDrawable().apply {
                cornerRadius = 12 * density
                setColor(Color.parseColor("#1E293B"))
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                (36 * density).toInt()
            )
            setOnClickListener {
                val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
                imm.showInputMethodPicker()
            }
        }

        headerRow.addView(title)
        headerRow.addView(langBtn)
        headerRow.addView(switchKbBtn)

        val preview = TextView(this).apply {
            text = "Tap the mic below and speak (English / தமிழ்)"
            textSize = 15f
            setTextColor(Color.parseColor("#E2E8F0"))
            minLines = 2
            maxLines = 3
            setPadding(0, (12 * density).toInt(), 0, (14 * density).toInt())
        }
        statusText = preview

        val controlsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val backspaceBtn = Button(this).apply {
            text = "Del"
            textSize = 13f
            setTextColor(Color.WHITE)
            background = GradientDrawable().apply {
                cornerRadius = 14 * density
                setColor(Color.parseColor("#1E293B"))
            }
            layoutParams = LinearLayout.LayoutParams(
                (72 * density).toInt(),
                (52 * density).toInt()
            )
            setOnClickListener {
                currentInputConnection?.deleteSurroundingText(1, 0)
            }
        }

        val micBtn = Button(this).apply {
            text = "Tap to Speak"
            textSize = 15f
            setTextColor(Color.WHITE)
            background = GradientDrawable().apply {
                cornerRadius = 26 * density
                setColor(Color.parseColor("#4F46E5"))
            }
            layoutParams = LinearLayout.LayoutParams(
                0,
                (52 * density).toInt(),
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
                cornerRadius = 14 * density
                setColor(Color.parseColor("#1E293B"))
            }
            layoutParams = LinearLayout.LayoutParams(
                (72 * density).toInt(),
                (52 * density).toInt()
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
        root.addView(preview)
        root.addView(controlsRow)
        return root
    }

    override fun onStartInputView(info: android.view.inputmethod.EditorInfo?, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        langButton?.text = ModelManager.languageMode.value.shortLabel
    }

    private fun startDictation() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED
        ) {
            statusText?.text = "Grant Microphone permission in WhisperFlow app first."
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
        updateUi(recording = true, text = if (mode == TinyAsrEngine.LanguageMode.AUTO) "Listening (Auto EN/TA)..." else "Listening (${mode.shortLabel})...")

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
                        val chunk = if (read == chunkSamples) floatBuf else FloatArray(read)
                        for (i in 0 until read) chunk[i] = shortBuf[i] / 32768.0f
                        val snap = session.push(chunk)
                        val tag = snap.detectedLang?.uppercase()?.let { "[$it] " } ?: ""
                        withContext(Dispatchers.Main) {
                            if (isRecording) {
                                statusText?.text = tag + snap.fullText.ifBlank { "Listening..." }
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
        isRecording = false
        updateUi(recording = false, text = "Refining...")

        scope.launch {
            recordingJob?.join()
            recordingJob = null

            val (finalText, detectedLang) = withContext(Dispatchers.IO) {
                activeSession?.finish() ?: ("" to null)
            }
            activeSession = null

            if (finalText.isNotBlank()) {
                val ic = currentInputConnection
                if (ic != null) {
                    val before = ic.getTextBeforeCursor(1, 0)
                    val prefixSpace = if (!before.isNullOrEmpty() && !before.last().isWhitespace()) " " else ""
                    ic.commitText(prefixSpace + finalText, 1)
                }
                val tag = detectedLang?.uppercase()?.let { "[$it] " } ?: ""
                statusText?.text = tag + finalText
            } else {
                statusText?.text = "Tap the mic below and speak (English / தமிழ்)"
            }
        }
    }

    private fun updateUi(recording: Boolean, text: String) {
        statusText?.text = text
        micButton?.apply {
            this.text = if (recording) "Stop & Insert" else "Tap to Speak"
            (background as? GradientDrawable)?.setColor(
                Color.parseColor(if (recording) "#EF4444" else "#4F46E5")
            )
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        isRecording = false
        recordingJob?.cancel()
        activeSession?.close()
        scope.cancel()
    }
}
