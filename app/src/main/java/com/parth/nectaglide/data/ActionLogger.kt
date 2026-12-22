package com.parth.nectaglide.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

class ActionLogger(context: Context) {

    private val prefs = context.getSharedPreferences("nectaglide_logs", Context.MODE_PRIVATE)
    private val _logs = MutableStateFlow(loadLogs())
    val logsFlow: StateFlow<List<ActionLogEntry>> = _logs.asStateFlow()

    companion object {
        private const val MAX_ENTRIES = 120
        private const val KEY_LOGS = "entries_json"
    }

    @Synchronized
    fun log(
        mode: String,
        modelId: String,
        summary: String,
        detail: String = "",
        isError: Boolean = false
    ) {
        val entry = ActionLogEntry(
            timestampMs = System.currentTimeMillis(),
            mode = mode,
            modelId = modelId,
            summary = summary,
            detail = detail,
            isError = isError
        )
        val updated = (listOf(entry) + _logs.value).take(MAX_ENTRIES)
        _logs.value = updated
        saveLogs(updated)
    }

    @Synchronized
    fun clear() {
        _logs.value = emptyList()
        prefs.edit().remove(KEY_LOGS).apply()
    }

    private fun loadLogs(): List<ActionLogEntry> {
        val raw = prefs.getString(KEY_LOGS, null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    add(
                        ActionLogEntry(
                            timestampMs = o.optLong("t"),
                            mode = o.optString("m"),
                            modelId = o.optString("id"),
                            summary = o.optString("s"),
                            detail = o.optString("d"),
                            isError = o.optBoolean("e")
                        )
                    )
                }
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun saveLogs(entries: List<ActionLogEntry>) {
        val arr = JSONArray()
        entries.forEach { e ->
            arr.put(
                JSONObject().apply {
                    put("t", e.timestampMs)
                    put("m", e.mode)
                    put("id", e.modelId)
                    put("s", e.summary)
                    put("d", e.detail)
                    put("e", e.isError)
                }
            )
        }
        prefs.edit().putString(KEY_LOGS, arr.toString()).apply()
    }
}
