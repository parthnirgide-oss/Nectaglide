package com.parth.nectaglide.ai

import android.util.Base64
import com.parth.nectaglide.data.AgentAction
import com.parth.nectaglide.data.AgentMode
import com.parth.nectaglide.data.ModelSpec
import com.parth.nectaglide.data.QuotaTracker
import com.parth.nectaglide.data.SecurePrefs
import com.parth.nectaglide.data.UiElementNode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

class GeminiClient(
    private val router: ModelRouter,
    private val quota: QuotaTracker,
    private val prefs: SecurePrefs
) {

    private val http = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .writeTimeout(25, TimeUnit.SECONDS)
        .build()

    private val jsonMedia = "application/json; charset=utf-8".toMediaType()

    suspend fun testApiKey(apiKey: String): Result<String> = withContext(Dispatchers.IO) {
        val cleaned = apiKey.trim()
        if (cleaned.isEmpty()) return@withContext Result.failure(IllegalArgumentException("API key is empty"))

        val testModels = listOf("gemini-3.5-flash-lite", "gemini-3.1-flash-lite", "gemini-2.5-flash-lite")
        var lastError = "Connection failed"

        for (modelId in testModels) {
            try {
                val payload = JSONObject().apply {
                    put("contents", JSONArray().apply {
                        put(JSONObject().apply {
                            put("role", "user")
                            put("parts", JSONArray().apply {
                                put(JSONObject().put("text", "Reply with only: OK"))
                            })
                        })
                    })
                }
                val url = "https://generativelanguage.googleapis.com/v1beta/models/$modelId:generateContent?key=$cleaned"
                val req = Request.Builder()
                    .url(url)
                    .post(payload.toString().toRequestBody(jsonMedia))
                    .build()

                http.newCall(req).execute().use { resp ->
                    val body = resp.body?.string().orEmpty()
                    if (resp.isSuccessful) {
                        return@withContext Result.success("Key valid! Active model: $modelId")
                    } else {
                        lastError = "HTTP ${resp.code}: ${extractApiError(body)}"
                        if (resp.code == 400 || resp.code == 401 || resp.code == 403) {
                            return@withContext Result.failure(RuntimeException(lastError))
                        }
                    }
                }
            } catch (e: Exception) {
                lastError = e.message ?: "Network error"
            }
        }
        Result.failure(RuntimeException(lastError))
    }

    suspend fun decideNextAction(
        goal: String,
        mode: AgentMode,
        screenshotJpeg: ByteArray?,
        previousThumbs: List<ByteArray> = emptyList(),
        nodes: List<UiElementNode>,
        history: List<String>,
        screenWidth: Int,
        screenHeight: Int,
        stuckAttempt: Boolean
    ): Result<Pair<ModelSpec, AgentAction>> = withContext(Dispatchers.IO) {
        val apiKey = prefs.getApiKey()
        if (apiKey.isBlank()) {
            return@withContext Result.failure(IllegalStateException("Missing Gemini API key. Add it in Settings."))
        }

        val triedIds = mutableSetOf<String>()
        var lastErr = "All models failed"

        repeat(4) { attempt ->
            val model = router.pickRestModel(
                preferStronger = stuckAttempt && attempt == 0,
                excludeIds = triedIds
            )
            triedIds.add(model.id)

            try {
                val payload = buildActionPayload(
                    model = model,
                    goal = goal,
                    mode = mode,
                    screenshotJpeg = screenshotJpeg,
                    previousThumbs = previousThumbs,
                    nodes = nodes,
                    history = history,
                    screenWidth = screenWidth,
                    screenHeight = screenHeight,
                    stuckAttempt = stuckAttempt
                )

                val url = "https://generativelanguage.googleapis.com/v1beta/models/${model.id}:generateContent?key=$apiKey"
                val req = Request.Builder()
                    .url(url)
                    .post(payload.toString().toRequestBody(jsonMedia))
                    .build()

                quota.recordRequest(model.id)

                http.newCall(req).execute().use { resp ->
                    val bodyStr = resp.body?.string().orEmpty()
                    if (resp.isSuccessful) {
                        val text = extractCandidateText(bodyStr)
                        val action = parseAgentAction(text)
                        return@withContext Result.success(model to action)
                    } else {
                        router.onHttpResult(model.id, resp.code, bodyStr)
                        lastErr = "${model.displayName} (HTTP ${resp.code}): ${extractApiError(bodyStr)}"
                        if (resp.code == 401) {
                            return@withContext Result.failure(RuntimeException(lastErr))
                        }
                    }
                }
            } catch (e: Exception) {
                lastErr = "${model.displayName}: ${e.message}"
            }
        }

        Result.failure(RuntimeException(lastErr))
    }

    private fun buildActionPayload(
        model: ModelSpec,
        goal: String,
        mode: AgentMode,
        screenshotJpeg: ByteArray?,
        previousThumbs: List<ByteArray>,
        nodes: List<UiElementNode>,
        history: List<String>,
        screenWidth: Int,
        screenHeight: Int,
        stuckAttempt: Boolean
    ): JSONObject {
        val isGemma = model.id.startsWith("gemma")
        val modeNote = if (mode == AgentMode.LEARN_GUIDE) {
            "You are in LEARN/GUIDE MODE. Point the user to the single next button or scroll direction with a short instruction in 'reason'."
        } else {
            "You are in AUTONOMOUS EXECUTION MODE. Complete the ENTIRE goal yourself—do NOT stop halfway or tell the user to do it."
        }

        val systemText = """
            You are NectaGlide, an expert Android GUI agent.
            $modeNote
            CRITICAL RULES:
            - The screenshot has a faint 0..1000 coordinate ruler along the top & left edges, and a small red crosshair showing your LAST TAP.
            - ALWAYS return x, y, x2, y2 normalized between 0 and 1000 (0,0 = top-left; 1000,1000 = bottom-right).
            - Use 'tap_node' for clear standard buttons with Set-of-Mark boxes [1], [2], [3]...
            - Use 'tap_exact' when clicking tiny/hidden web buttons (like Colab Run) or custom canvas apps/games (like Duolingo Chess) so node snapping is bypassed.
            - Use 'long_press' to press-and-hold (optional durationMs).
            - For general scrolling, use preset 'scroll_up', 'scroll_down', 'scroll_left', or 'scroll_right'.
            - For exact/custom drags (like moving a chess piece or diagonal scroll), use 'swipe' with (x, y) -> (x2, y2).
            - For chess (Duolingo Chess): prefer two-step 'tap_exact' (tap piece center -> next turn tap destination square center) or slow 'swipe' (durationMs: 550).
            Set "sensitive": true only when sending a message/email, paying money, purchasing, deleting data, or posting publicly.
            HOW TO OPEN ANY APP (FOLLOW STRICTLY):
             1. First check if the requested app icon is already visible on the current screen. If visible, tap it directly.
             2. If not visible, go to the Home screen (`home` / `press_home`).
             3. Swipe UP (`scroll_down` or `swipe` from y=800 to y=200) to open the App Drawer. (On some launchers, you can also swipe DOWN on the Home screen to open Search directly.)
             4. Inside the App Drawer, look for a Search bar at the top or bottom.
               - If a Search bar is available: tap it, use `type_text` with the exact app name, and tap the matching app icon from the results.
               - If NO Search bar is available: systematically browse by scrolling (`scroll_down`, `scroll_up`, `scroll_left`, `scroll_right`) to check every page.
             5. Check inside app folders (especially on the Home screen or App Drawer) if the app isn't listed directly.
             6. NEVER give up after one swipe or tell the user to open the app manually—keep searching until you find and open it.

            Return ONLY valid JSON:
            {
              "type": "tap_node" | "tap_xy" | "tap_exact" | "long_press" | "swipe" | "scroll_up" | "scroll_down" | "scroll_left" | "scroll_right" | "type_text" | "back" | "home" | "recents" | "wait" | "done" | "ask_user",
              "nodeId": number or null,
              "x": number (0-1000) or null,
              "y": number (0-1000) or null,
              "x2": number (0-1000) or null,
              "y2": number (0-1000) or null,
              "durationMs": number or null,
              "text": string or null,
              "reason": "short 3-8 word explanation shown on cursor badge",
              "sensitive": boolean
            }
        """.trimIndent()

        val maxNodes = if (isGemma) 35 else 65
        val nodeSummary = buildString {
            nodes.take(maxNodes).forEach { n ->
                val nx = ((n.centerX * 1000f) / screenWidth).toInt().coerceIn(0, 1000)
                val ny = ((n.centerY * 1000f) / screenHeight).toInt().coerceIn(0, 1000)
                val flags = buildString {
                    if (n.editable) append(" EDIT")
                    if (n.clickable) append(" CLK")
                }
                append("[${n.id}] \"${n.label}\"$flags ($nx,$ny)\n")
            }
        }

        val historyText = if (history.isEmpty()) "None yet." else history.takeLast(25).joinToString("\n")
        val stuckWarning = if (stuckAttempt) {
            "\nWARNING: The screen did NOT change after the last action! Adjust coordinates, use 'tap_exact', 'long_press', or 'scroll_down'/'back'."
        } else ""

        val userPrompt = """
            GOAL (THIS SESSION ONLY): $goal
            FULL STEP HISTORY:
            $historyText$stuckWarning
            
            UI ELEMENTS (normalized 0..1000):
            $nodeSummary
            
            Decide the single next JSON action.
        """.trimIndent()

        val parts = JSONArray()
        // Attach up to 2 older compact thumbnails for visual continuity on Gemini models
        if (!isGemma && previousThumbs.isNotEmpty()) {
            previousThumbs.takeLast(2).forEachIndexed { idx, thumb ->
                parts.put(JSONObject().put("text", "Earlier frame #${idx + 1} (for context):"))
                parts.put(JSONObject().apply {
                    put("inlineData", JSONObject().apply {
                        put("mimeType", "image/jpeg")
                        put("data", Base64.encodeToString(thumb, Base64.NO_WRAP))
                    })
                })
            }
        }
        if (screenshotJpeg != null && (!isGemma || screenshotJpeg.size < 95_000)) {
            parts.put(JSONObject().put("text", "CURRENT SCREEN (act on this one):"))
            parts.put(JSONObject().apply {
                put("inlineData", JSONObject().apply {
                    put("mimeType", "image/jpeg")
                    put("data", Base64.encodeToString(screenshotJpeg, Base64.NO_WRAP))
                })
            })
        }
        parts.put(JSONObject().put("text", userPrompt))

        return JSONObject().apply {
            if (!isGemma) {
                put("systemInstruction", JSONObject().apply {
                    put("parts", JSONArray().put(JSONObject().put("text", systemText)))
                })
                put("generationConfig", JSONObject().apply {
                    put("responseMimeType", "application/json")
                })
            } else {
                parts.put(JSONObject().put("text", "\nRULES:\n$systemText"))
            }
            put("contents", JSONArray().apply {
                put(JSONObject().apply {
                    put("role", "user")
                    put("parts", parts)
                })
            })
        }
    }

    private fun extractCandidateText(bodyStr: String): String {
        val root = JSONObject(bodyStr)
        val candidates = root.optJSONArray("candidates") ?: return "{}"
        if (candidates.length() == 0) return "{}"
        val content = candidates.getJSONObject(0).optJSONObject("content") ?: return "{}"
        val parts = content.optJSONArray("parts") ?: return "{}"
        val sb = StringBuilder()
        for (i in 0 until parts.length()) {
            val part = parts.getJSONObject(i)
            if (part.has("text")) sb.append(part.getString("text"))
        }
        return sb.toString()
    }

    private fun parseAgentAction(rawText: String): AgentAction {
        val cleaned = rawText
            .trim()
            .removePrefix("```json")
            .removePrefix("```")
            .removeSuffix("```")
            .trim()

        val start = cleaned.indexOf('{')
        val end = cleaned.lastIndexOf('}')
        val jsonSlice = if (start >= 0 && end > start) cleaned.substring(start, end + 1) else cleaned
        val obj = JSONObject(jsonSlice)

        return AgentAction(
            type = obj.optString("type", "wait").lowercase(),
            nodeId = if (obj.isNull("nodeId")) null else obj.optInt("nodeId"),
            x = if (obj.isNull("x")) null else obj.optInt("x"),
            y = if (obj.isNull("y")) null else obj.optInt("y"),
            x2 = if (obj.isNull("x2")) null else obj.optInt("x2"),
            y2 = if (obj.isNull("y2")) null else obj.optInt("y2"),
            durationMs = if (obj.isNull("durationMs")) null else obj.optLong("durationMs"),
            text = if (obj.isNull("text")) null else obj.optString("text"),
            reason = obj.optString("reason", "Acting..."),
            sensitive = obj.optBoolean("sensitive", false)
        )
    }

    private fun extractApiError(body: String): String {
        return try {
            JSONObject(body).optJSONObject("error")?.optString("message") ?: body.take(140)
        } catch (_: Exception) {
            body.take(140)
        }
    }
}
