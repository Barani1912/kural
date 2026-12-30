package com.whisperflow.mobile.asr

import org.json.JSONArray
import org.json.JSONObject

class TinyAsrEngine {
    companion object {
        init {
            System.loadLibrary("tinyasr_jni")
        }
    }

    enum class LanguageMode(val label: String, val shortLabel: String) {
        AUTO("Auto (EN / தமிழ்)", "AUTO"),
        ENGLISH("English", "EN"),
        TAMIL("Tamil (தமிழ்)", "TA")
    }

    private var enModelHandle: Long = 0L
    private var taModelHandle: Long = 0L
    private var lidHandle: Long = 0L

    val isLoaded: Boolean
        get() = enModelHandle != 0L && taModelHandle != 0L

    fun loadBilingual(
        enAsrPath: String,
        taAsrPath: String,
        vadPath: String,
        paraPath: String?,
        lidPath: String?
    ): Boolean {
        release()
        enModelHandle = nativeLoad(enAsrPath, vadPath, paraPath)
        taModelHandle = nativeLoad(taAsrPath, vadPath, paraPath)
        if (!lidPath.isNullOrBlank()) {
            lidHandle = nativeLidLoad(lidPath, vadPath)
        }
        return enModelHandle != 0L && taModelHandle != 0L
    }

    fun startBilingualSession(mode: LanguageMode): BilingualSession? {
        if (!isLoaded) return null
        return BilingualSession(mode)
    }

    fun release() {
        if (enModelHandle != 0L) {
            nativeFree(enModelHandle)
            enModelHandle = 0L
        }
        if (taModelHandle != 0L) {
            nativeFree(taModelHandle)
            taModelHandle = 0L
        }
        if (lidHandle != 0L) {
            nativeLidFree(lidHandle)
            lidHandle = 0L
        }
    }

    private fun openNativeSession(lang: String): StreamingSession? {
        val handle = if (lang == "ta") taModelHandle else enModelHandle
        if (handle == 0L) return null
        val s = nativeSessionNew(handle, lang)
        if (s == 0L) return null
        return StreamingSession(s)
    }

    private fun detectLanguage(pcm: FloatArray): String {
        if (lidHandle == 0L || pcm.isEmpty()) return ""
        return nativeLidDetect(lidHandle, pcm, "en,ta")
    }

    inner class BilingualSession(private val mode: LanguageMode) {
        private var activeSession: StreamingSession? = when (mode) {
            LanguageMode.ENGLISH -> openNativeSession("en")
            LanguageMode.TAMIL -> openNativeSession("ta")
            LanguageMode.AUTO -> null
        }
        var detectedLang: String? = when (mode) {
            LanguageMode.ENGLISH -> "en"
            LanguageMode.TAMIL -> "ta"
            LanguageMode.AUTO -> null
        }
            private set

        private val pendingAudio = ArrayList<Float>()
        private val minDetectSamples = 24000 // 1.5s @ 16 kHz
        private val maxDetectSamples = 40000 // 2.5s @ 16 kHz

        fun push(pcm: FloatArray): TranscriptSnapshot {
            val existing = activeSession
            if (existing != null) {
                return existing.push(pcm).copy(detectedLang = detectedLang)
            }

            // AUTO mode: buffer until we can detect EN vs TA
            for (sample in pcm) pendingAudio.add(sample)

            if (pendingAudio.size >= minDetectSamples) {
                val buf = pendingAudio.toFloatArray()
                val detected = detectLanguage(buf)
                val chosen = when {
                    detected == "ta" || detected == "en" -> detected
                    pendingAudio.size >= maxDetectSamples -> "en"
                    else -> ""
                }
                if (chosen.isNotEmpty()) {
                    detectedLang = chosen
                    val s = openNativeSession(chosen)
                    activeSession = s
                    pendingAudio.clear()
                    if (s != null) {
                        return s.push(buf).copy(detectedLang = chosen)
                    }
                }
            }

            return TranscriptSnapshot(committed = "", partial = "Detecting EN / TA...", detectedLang = null)
        }

        fun finish(): Pair<String, String?> {
            var existing = activeSession
            if (existing == null) {
                val buf = pendingAudio.toFloatArray()
                pendingAudio.clear()
                if (buf.isEmpty()) return "" to null
                val detected = detectLanguage(buf)
                val chosen = if (detected == "ta") "ta" else "en"
                detectedLang = chosen
                existing = openNativeSession(chosen)
                activeSession = existing
                existing?.push(buf)
            }
            val text = existing?.finish() ?: ""
            activeSession = null
            return text to detectedLang
        }

        fun close() {
            pendingAudio.clear()
            activeSession?.close()
            activeSession = null
        }
    }

    inner class StreamingSession(private var sessionHandle: Long) {
        private val committedWords = mutableListOf<WordToken>()
        private var partialWords = listOf<WordToken>()

        fun push(pcm: FloatArray): TranscriptSnapshot {
            if (sessionHandle == 0L) return snapshot()
            val json = nativeSessionPush(sessionHandle, pcm)
            applyEvents(json)
            return snapshot()
        }

        fun finish(): String {
            if (sessionHandle == 0L) return currentText()
            val json = nativeSessionFinish(sessionHandle)
            applyEvents(json)
            partialWords = emptyList()
            val result = currentText().trim()
            close()
            return result
        }

        fun close() {
            if (sessionHandle != 0L) {
                nativeSessionFree(sessionHandle)
                sessionHandle = 0L
            }
        }

        private fun applyEvents(jsonStr: String) {
            if (jsonStr.isBlank()) return
            val events = runCatching { JSONArray(jsonStr) }.getOrNull() ?: return
            for (i in 0 until events.length()) {
                val ev = events.optJSONObject(i) ?: continue
                when (ev.optString("type")) {
                    "commit" -> {
                        val words = parseWords(ev.optJSONArray("words"))
                        committedWords.addAll(words)
                        partialWords = emptyList()
                    }
                    "replace" -> {
                        val words = parseWords(ev.optJSONArray("words"))
                        committedWords.clear()
                        committedWords.addAll(words)
                        partialWords = emptyList()
                    }
                    "partial" -> {
                        val open = parseWords(ev.optJSONArray("open"))
                        val tail = parseWords(ev.optJSONArray("tail"))
                        partialWords = open + tail
                    }
                }
            }
        }

        private fun parseWords(arr: JSONArray?): List<WordToken> {
            if (arr == null) return emptyList()
            val out = ArrayList<WordToken>(arr.length())
            for (i in 0 until arr.length()) {
                val obj: JSONObject = arr.optJSONObject(i) ?: continue
                val text = obj.optString("text", "")
                val join = obj.optBoolean("join", false)
                if (text.isNotEmpty()) {
                    out.add(WordToken(text, join))
                }
            }
            return out
        }

        private fun formatWords(words: List<WordToken>): String {
            if (words.isEmpty()) return ""
            val sb = StringBuilder()
            for (w in words) {
                val isNewline = w.text == "\n" || w.text == "\n\n"
                if (sb.isNotEmpty() && !w.join && !isNewline && !sb.endsWith("\n")) {
                    sb.append(' ')
                }
                sb.append(w.text)
            }
            return sb.toString()
        }

        private fun currentText(): String = formatWords(committedWords)

        private fun snapshot(): TranscriptSnapshot {
            return TranscriptSnapshot(
                committed = formatWords(committedWords),
                partial = formatWords(partialWords),
                detectedLang = null
            )
        }
    }

    data class WordToken(val text: String, val join: Boolean)
    data class TranscriptSnapshot(
        val committed: String,
        val partial: String,
        val detectedLang: String? = null
    ) {
        val fullText: String
            get() = when {
                committed.isBlank() -> partial
                partial.isBlank() -> committed
                else -> "$committed $partial"
            }
    }

    private external fun nativeLoad(asrPath: String, vadPath: String, paraPath: String?): Long
    private external fun nativeFree(modelHandle: Long)
    private external fun nativeSessionNew(modelHandle: Long, lang: String): Long
    private external fun nativeSessionPush(sessionHandle: Long, pcm: FloatArray): String
    private external fun nativeSessionFinish(sessionHandle: Long): String
    private external fun nativeSessionFree(sessionHandle: Long)
    private external fun nativeLidLoad(lidPath: String, vadPath: String): Long
    private external fun nativeLidDetect(lidHandle: Long, pcm: FloatArray, candidates: String): String
    private external fun nativeLidFree(lidHandle: Long)
}
