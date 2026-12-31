package com.kural.mobile.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

object KuralStore {
    private const val PREFS_NAME = "kural_prefs"
    private const val KEY_HISTORY = "dictation_history"
    private const val KEY_DICTIONARY = "custom_dictionary"
    private const val KEY_AUTO_COPY = "auto_copy"
    private const val KEY_REMOVE_FILLERS = "remove_fillers"

    data class DictationEntry(
        val id: String,
        val text: String,
        val lang: String,
        val wordCount: Int,
        val durationSec: Int,
        val timestampMs: Long
    )

    data class DictionaryRule(
        val id: String,
        val trigger: String,
        val replacement: String
    )

    private val _history = MutableStateFlow<List<DictationEntry>>(emptyList())
    val history: StateFlow<List<DictationEntry>> = _history.asStateFlow()

    private val _dictionary = MutableStateFlow<List<DictionaryRule>>(emptyList())
    val dictionary: StateFlow<List<DictionaryRule>> = _dictionary.asStateFlow()

    private val _autoCopy = MutableStateFlow(true)
    val autoCopy: StateFlow<Boolean> = _autoCopy.asStateFlow()

    private val _removeFillers = MutableStateFlow(true)
    val removeFillers: StateFlow<Boolean> = _removeFillers.asStateFlow()

    private var initialized = false

    fun init(context: Context) {
        if (initialized) return
        initialized = true
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        _autoCopy.value = prefs.getBoolean(KEY_AUTO_COPY, true)
        _removeFillers.value = prefs.getBoolean(KEY_REMOVE_FILLERS, true)
        _history.value = loadHistory(prefs.getString(KEY_HISTORY, "[]") ?: "[]")
        _dictionary.value = loadDictionary(prefs.getString(KEY_DICTIONARY, "[]") ?: "[]")
    }

    fun setAutoCopy(context: Context, enabled: Boolean) {
        init(context)
        _autoCopy.value = enabled
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_AUTO_COPY, enabled).apply()
    }

    fun setRemoveFillers(context: Context, enabled: Boolean) {
        init(context)
        _removeFillers.value = enabled
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_REMOVE_FILLERS, enabled).apply()
    }

    fun applyPostProcessing(context: Context, rawText: String): String {
        init(context)
        var text = rawText.trim()
        if (text.isEmpty()) return ""

        if (_removeFillers.value) {
            text = text
                .replace(Regex("\\b(um|uh|erm|umm|uhh)\\b[,.]?\\s*", RegexOption.IGNORE_CASE), "")
                .replace(Regex("\\s{2,}"), " ")
                .trim()
        }

        for (rule in _dictionary.value) {
            if (rule.trigger.isNotBlank()) {
                val escaped = Regex.escape(rule.trigger.trim())
                text = text.replace(
                    Regex("\\b$escaped\\b", RegexOption.IGNORE_CASE),
                    Regex.escapeReplacement(rule.replacement)
                )
            }
        }

        if (text.isNotEmpty() && text[0].isLowerCase()) {
            text = text[0].uppercaseChar() + text.substring(1)
        }
        return text.trim()
    }

    fun addHistory(context: Context, text: String, lang: String?, durationSec: Int) {
        init(context)
        if (text.isBlank()) return
        val words = text.trim().split(Regex("\\s+")).count { it.isNotBlank() }
        val entry = DictationEntry(
            id = UUID.randomUUID().toString(),
            text = text.trim(),
            lang = (lang ?: "en").uppercase(),
            wordCount = words,
            durationSec = durationSec.coerceAtLeast(1),
            timestampMs = System.currentTimeMillis()
        )
        val updated = (listOf(entry) + _history.value).take(100)
        _history.value = updated
        saveHistory(context, updated)
    }

    fun deleteHistory(context: Context, id: String) {
        init(context)
        val updated = _history.value.filterNot { it.id == id }
        _history.value = updated
        saveHistory(context, updated)
    }

    fun clearHistory(context: Context) {
        init(context)
        _history.value = emptyList()
        saveHistory(context, emptyList())
    }

    fun addDictionaryRule(context: Context, trigger: String, replacement: String) {
        init(context)
        if (trigger.isBlank() || replacement.isBlank()) return
        val rule = DictionaryRule(
            id = UUID.randomUUID().toString(),
            trigger = trigger.trim(),
            replacement = replacement.trim()
        )
        val updated = listOf(rule) + _dictionary.value
        _dictionary.value = updated
        saveDictionary(context, updated)
    }

    fun deleteDictionaryRule(context: Context, id: String) {
        init(context)
        val updated = _dictionary.value.filterNot { it.id == id }
        _dictionary.value = updated
        saveDictionary(context, updated)
    }

    private fun saveHistory(context: Context, list: List<DictationEntry>) {
        val arr = JSONArray()
        for (item in list) {
            arr.put(JSONObject().apply {
                put("id", item.id)
                put("text", item.text)
                put("lang", item.lang)
                put("wordCount", item.wordCount)
                put("durationSec", item.durationSec)
                put("timestampMs", item.timestampMs)
            })
        }
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putString(KEY_HISTORY, arr.toString()).apply()
    }

    private fun loadHistory(json: String): List<DictationEntry> {
        val arr = runCatching { JSONArray(json) }.getOrNull() ?: return emptyList()
        val out = ArrayList<DictationEntry>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            out.add(
                DictationEntry(
                    id = o.optString("id", UUID.randomUUID().toString()),
                    text = o.optString("text", ""),
                    lang = o.optString("lang", "EN"),
                    wordCount = o.optInt("wordCount", 0),
                    durationSec = o.optInt("durationSec", 1),
                    timestampMs = o.optLong("timestampMs", System.currentTimeMillis())
                )
            )
        }
        return out
    }

    private fun saveDictionary(context: Context, list: List<DictionaryRule>) {
        val arr = JSONArray()
        for (item in list) {
            arr.put(JSONObject().apply {
                put("id", item.id)
                put("trigger", item.trigger)
                put("replacement", item.replacement)
            })
        }
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putString(KEY_DICTIONARY, arr.toString()).apply()
    }

    private fun loadDictionary(json: String): List<DictionaryRule> {
        val arr = runCatching { JSONArray(json) }.getOrNull() ?: return emptyList()
        val out = ArrayList<DictionaryRule>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            out.add(
                DictionaryRule(
                    id = o.optString("id", UUID.randomUUID().toString()),
                    trigger = o.optString("trigger", ""),
                    replacement = o.optString("replacement", "")
                )
            )
        }
        return out
    }
}
