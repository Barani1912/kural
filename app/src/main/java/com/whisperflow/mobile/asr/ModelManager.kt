package com.whisperflow.mobile.asr

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream

object ModelManager {
    enum class State {
        UNINITIALIZED,
        EXTRACTING,
        LOADING,
        READY,
        ERROR
    }

    private val _state = MutableStateFlow(State.UNINITIALIZED)
    val state: StateFlow<State> = _state.asStateFlow()

    private val _statusMessage = MutableStateFlow("Models not loaded yet")
    val statusMessage: StateFlow<String> = _statusMessage.asStateFlow()

    private val _languageMode = MutableStateFlow(TinyAsrEngine.LanguageMode.AUTO)
    val languageMode: StateFlow<TinyAsrEngine.LanguageMode> = _languageMode.asStateFlow()

    val engine = TinyAsrEngine()

    private const val EN_ASR_FILE = "en-ru-uk.tzf"
    private const val TA_ASR_FILE = "ta-te-kn-ml.tzf"
    private const val VAD_FILE = "silero_vad.onnx"
    private const val PARA_FILE = "tinypar.tpar"
    private const val LID_FILE = "tinylid.bin"

    fun setLanguageMode(mode: TinyAsrEngine.LanguageMode) {
        _languageMode.value = mode
    }

    fun cycleLanguageMode(): TinyAsrEngine.LanguageMode {
        val values = TinyAsrEngine.LanguageMode.entries
        val next = values[(values.indexOf(_languageMode.value) + 1) % values.size]
        _languageMode.value = next
        return next
    }

    suspend fun ensureLoaded(context: Context): Boolean = withContext(Dispatchers.IO) {
        if (engine.isLoaded) {
            _state.value = State.READY
            _statusMessage.value = "English + Tamil + Auto-Detect ready (100% offline)"
            return@withContext true
        }

        try {
            val modelDir = File(context.filesDir, "models").apply { mkdirs() }
            val enFile = File(modelDir, EN_ASR_FILE)
            val taFile = File(modelDir, TA_ASR_FILE)
            val vadFile = File(modelDir, VAD_FILE)
            val paraFile = File(modelDir, PARA_FILE)
            val lidFile = File(modelDir, LID_FILE)

            if (!enFile.exists() || !taFile.exists() || !vadFile.exists() || !lidFile.exists()) {
                _state.value = State.EXTRACTING
                _statusMessage.value = "Unpacking English, Tamil & Auto-Detect models..."
                if (!enFile.exists()) copyAsset(context, "models/$EN_ASR_FILE", enFile)
                if (!taFile.exists()) copyAsset(context, "models/$TA_ASR_FILE", taFile)
                if (!vadFile.exists()) copyAsset(context, "models/$VAD_FILE", vadFile)
                if (!lidFile.exists()) runCatching { copyAsset(context, "models/$LID_FILE", lidFile) }
                if (!paraFile.exists()) runCatching { copyAsset(context, "models/$PARA_FILE", paraFile) }
            }

            _state.value = State.LOADING
            _statusMessage.value = "Loading English + Tamil + TinyLID into memory..."
            val ok = engine.loadBilingual(
                enAsrPath = enFile.absolutePath,
                taAsrPath = taFile.absolutePath,
                vadPath = vadFile.absolutePath,
                paraPath = if (paraFile.exists()) paraFile.absolutePath else null,
                lidPath = if (lidFile.exists()) lidFile.absolutePath else null
            )

            if (ok) {
                _state.value = State.READY
                _statusMessage.value = "English + Tamil + Auto-Detect ready (100% offline)"
            } else {
                _state.value = State.ERROR
                _statusMessage.value = "Failed to initialize bilingual TinyASR engine"
            }
            ok
        } catch (t: Throwable) {
            _state.value = State.ERROR
            _statusMessage.value = "Error: ${t.localizedMessage ?: t.javaClass.simpleName}"
            false
        }
    }

    private fun copyAsset(context: Context, assetPath: String, outFile: File) {
        val tmp = File(outFile.parentFile, "${outFile.name}.tmp")
        context.assets.open(assetPath).use { rawIn ->
            FileOutputStream(tmp).use { out ->
                rawIn.copyTo(out, bufferSize = 64 * 1024)
                out.flush()
            }
        }
        if (outFile.exists()) outFile.delete()
        if (!tmp.renameTo(outFile)) {
            tmp.copyTo(outFile, overwrite = true)
            tmp.delete()
        }
    }
}
