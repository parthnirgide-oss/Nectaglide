package com.parth.nectaglide.ai

import android.annotation.SuppressLint
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.util.Base64
import com.parth.nectaglide.data.ModelSpec
import com.parth.nectaglide.data.QuotaTracker
import com.parth.nectaglide.data.SecurePrefs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.sqrt

class GeminiLiveClient(
    private val router: ModelRouter,
    private val quota: QuotaTracker,
    private val prefs: SecurePrefs,
    private val callbacks: Callbacks
) {

    interface Callbacks {
        fun onConnected(model: ModelSpec)
        fun onTranscript(text: String)
        fun onToolCall(callId: String, name: String, args: JSONObject)
        fun onError(message: String)
        fun onDisconnected(reason: String)
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val http = OkHttpClient.Builder()
        .pingInterval(20, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .build()

    private var webSocket: WebSocket? = null
    private var activeModel: ModelSpec? = null
    private var audioRecord: AudioRecord? = null
    private var echoCanceler: AcousticEchoCanceler? = null
    private var audioTrack: AudioTrack? = null
    private val audioQueue = LinkedBlockingQueue<ByteArray>()
    private var audioPlayJob: Job? = null
    private var micJob: Job? = null

    @Volatile
    private var lastAudioPlayMs = 0L

    private val running = AtomicBoolean(false)
    private val paused = AtomicBoolean(false)
    private val setupComplete = AtomicBoolean(false)
    private val failedModels = mutableSetOf<String>()

    fun isModelSpeaking(): Boolean {
        return audioQueue.isNotEmpty() || (System.currentTimeMillis() - lastAudioPlayMs) < 400L
    }

    fun start(screenWidth: Int, screenHeight: Int) {
        if (running.getAndSet(true)) return
        paused.set(false)
        failedModels.clear()
        connect(screenWidth, screenHeight)
    }

    private fun connect(screenWidth: Int, screenHeight: Int) {
        val apiKey = prefs.getApiKey()
        if (apiKey.isBlank()) {
            callbacks.onError("Missing Gemini API key")
            stop()
            return
        }

        val model = router.pickLiveModel(excludeIds = failedModels)
        activeModel = model
        setupComplete.set(false)
        quota.recordRequest(model.id)

        val wsUrl =
            "wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent?key=$apiKey"
        val req = Request.Builder().url(wsUrl).build()

        webSocket = http.newWebSocket(req, object : WebSocketListener() {
            override fun onOpen(ws: WebSocket, response: Response) {
                ws.send(buildSetupJson(model.id, screenWidth, screenHeight))
            }

            override fun onMessage(ws: WebSocket, text: String) {
                handleServerJson(text, screenWidth, screenHeight)
            }

            override fun onMessage(ws: WebSocket, bytes: okio.ByteString) {
                handleServerJson(bytes.utf8(), screenWidth, screenHeight)
            }

            override fun onFailure(ws: WebSocket, t: Throwable, response: Response?) {
                if (!running.get()) return
                val code = response?.code ?: 0
                if (code == 429 || code == 404 || code == 403) {
                    router.onHttpResult(model.id, code, t.message)
                    failedModels.add(model.id)
                    if (failedModels.size < ModelRouter.LIVE_MODELS.size) {
                        scope.launch {
                            delay(800)
                            if (running.get()) connect(screenWidth, screenHeight)
                        }
                        return
                    }
                }
                callbacks.onError("Live connection error: ${t.message ?: "HTTP $code"}")
                stop()
            }

            override fun onClosed(ws: WebSocket, code: Int, reason: String) {
                if (running.get() && code != 1000) {
                    scope.launch {
                        delay(1000)
                        if (running.get()) connect(screenWidth, screenHeight)
                    }
                } else {
                    callbacks.onDisconnected(reason.ifBlank { "Session ended" })
                }
            }
        })
    }

    fun setPaused(isPaused: Boolean) {
        paused.set(isPaused)
        if (isPaused) flushAudioImmediately()
    }

    private fun flushAudioImmediately() {
        audioQueue.clear()
        runCatching {
            audioTrack?.pause()
            audioTrack?.flush()
            audioTrack?.play()
        }
    }

    fun sendScreenFrame(jpegBytes: ByteArray, uiHint: String = "") {
        // Don't spam frames while the model is mid-sentence (prevents repeating speech)
        if (!running.get() || paused.get() || !setupComplete.get() || isModelSpeaking()) return
        val ws = webSocket ?: return

        val videoMsg = JSONObject().apply {
            put("realtimeInput", JSONObject().apply {
                put("video", JSONObject().apply {
                    put("mimeType", "image/jpeg")
                    put("data", Base64.encodeToString(jpegBytes, Base64.NO_WRAP))
                })
            })
        }
        ws.send(videoMsg.toString())

        if (uiHint.isNotBlank()) {
            val hintMsg = JSONObject().apply {
                put("realtimeInput", JSONObject().apply {
                    put("text", "UI_NODES:\n$uiHint")
                })
            }
            ws.send(hintMsg.toString())
        }
    }

    fun sendToolResponse(callId: String, name: String, resultMessage: String) {
        val ws = webSocket ?: return
        val payload = JSONObject().apply {
            put("toolResponse", JSONObject().apply {
                put("functionResponses", JSONArray().apply {
                    put(JSONObject().apply {
                        put("id", callId)
                        put("name", name)
                        put("response", JSONObject().put("result", resultMessage))
                    })
                })
            })
        }
        ws.send(payload.toString())
    }

    fun stop() {
        running.set(false)
        setupComplete.set(false)
        micJob?.cancel()
        micJob = null
        audioPlayJob?.cancel()
        audioPlayJob = null
        audioQueue.clear()
        runCatching { echoCanceler?.release() }
        echoCanceler = null
        runCatching { audioRecord?.stop(); audioRecord?.release() }
        audioRecord = null
        runCatching { audioTrack?.stop(); audioTrack?.release() }
        audioTrack = null
        runCatching { webSocket?.close(1000, "User stopped") }
        webSocket = null
    }

    private fun handleServerJson(raw: String, screenWidth: Int, screenHeight: Int) {
        val obj = runCatching { JSONObject(raw) }.getOrNull() ?: return

        if (obj.has("setupComplete")) {
            setupComplete.set(true)
            initAudioOutput()
            startMicLoop()
            activeModel?.let { callbacks.onConnected(it) }
            return
        }

        if (obj.has("goAway") && running.get()) {
            callbacks.onTranscript("Reconnecting Live session...")
            runCatching { webSocket?.close(1000, "GoAway reconnect") }
            scope.launch {
                delay(400)
                if (running.get()) connect(screenWidth, screenHeight)
            }
            return
        }

        obj.optJSONObject("toolCall")?.optJSONArray("functionCalls")?.let { calls ->
            for (i in 0 until calls.length()) {
                val fc = calls.getJSONObject(i)
                val id = fc.optString("id")
                val name = fc.optString("name")
                val args = fc.optJSONObject("args") ?: JSONObject()
                callbacks.onToolCall(id, name, args)
            }
        }

        obj.optJSONObject("serverContent")?.let { sc ->
            if (sc.optBoolean("interrupted", false)) {
                flushAudioImmediately()
            }
            sc.optJSONObject("outputTranscription")?.optString("text")?.let { tr ->
                if (tr.isNotBlank()) callbacks.onTranscript(tr)
            }

            sc.optJSONObject("modelTurn")?.optJSONArray("parts")?.let { parts ->
                for (i in 0 until parts.length()) {
                    val p = parts.getJSONObject(i)
                    if (p.has("text")) {
                        val txt = p.optString("text")
                        if (txt.isNotBlank()) callbacks.onTranscript(txt)
                    }
                    p.optJSONObject("inlineData")?.let { inline ->
                        val mime = inline.optString("mimeType")
                        val data = inline.optString("data")
                        if (mime.startsWith("audio/pcm") && data.isNotBlank() && !paused.get()) {
                            runCatching { Base64.decode(data, Base64.DEFAULT) }
                                .onSuccess { pcm -> audioQueue.offer(pcm) }
                        }
                    }
                }
            }
        }
    }

    private fun initAudioOutput() {
        if (audioTrack != null) return
        runCatching {
            val sampleRate = 24_000
            val minBuf = AudioTrack.getMinBufferSize(
                sampleRate,
                AudioFormat.CHANNEL_OUT_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            ).coerceAtLeast(4800)
            val bufferSize = maxOf(minBuf * 4, sampleRate * 2 * 2)

            val track = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(sampleRate)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build()
                )
                .setBufferSizeInBytes(bufferSize)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
            track.play()
            audioTrack = track

            audioQueue.clear()
            audioPlayJob?.cancel()
            audioPlayJob = scope.launch(Dispatchers.IO) {
                while (isActive && running.get()) {
                    val chunk = audioQueue.poll(150, TimeUnit.MILLISECONDS) ?: continue
                    if (!paused.get()) {
                        runCatching {
                            lastAudioPlayMs = System.currentTimeMillis()
                            track.write(chunk, 0, chunk.size, AudioTrack.WRITE_BLOCKING)
                            lastAudioPlayMs = System.currentTimeMillis()
                        }
                    }
                }
            }
        }.onFailure {
            callbacks.onError("Audio output error: ${it.message}")
        }
    }

    private fun computeRms(pcm16: ByteArray, length: Int): Double {
        var sumSq = 0.0
        val samples = length / 2
        if (samples == 0) return 0.0
        var i = 0
        while (i + 1 < length) {
            val sample = ((pcm16[i + 1].toInt() shl 8) or (pcm16[i].toInt() and 0xFF)).toShort()
            sumSq += sample * sample
            i += 2
        }
        return sqrt(sumSq / samples)
    }

    @SuppressLint("MissingPermission")
    private fun startMicLoop() {
        if (micJob?.isActive == true) return
        runCatching {
            val sampleRate = 16_000
            val minBuf = AudioRecord.getMinBufferSize(
                sampleRate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            ).coerceAtLeast(3200)

            val record = AudioRecord(
                MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                sampleRate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                minBuf * 2
            )
            if (record.state != AudioRecord.STATE_INITIALIZED) {
                callbacks.onError("Microphone initialization failed")
                return
            }
            if (AcousticEchoCanceler.isAvailable()) {
                echoCanceler = AcousticEchoCanceler.create(record.audioSessionId)?.apply { enabled = true }
            }
            audioRecord = record
            record.startRecording()

            micJob = scope.launch {
                val buffer = ByteArray(3200)
                var consecutiveLoudFrames = 0
                while (isActive && running.get()) {
                    val read = record.read(buffer, 0, buffer.size)
                    if (read > 0 && !paused.get() && setupComplete.get()) {
                        val speaking = isModelSpeaking()
                        val threshold = prefs.getMicSensitivityThreshold().toDouble()
                        val shouldSend: Boolean = if (speaking) {
                            val rms = computeRms(buffer, read)
                            if (rms > threshold) {
                                consecutiveLoudFrames++
                            } else {
                                consecutiveLoudFrames = 0
                            }
                            if (consecutiveLoudFrames >= 2) {
                                // User spoke loudly over Gemini -> stop playback immediately
                                flushAudioImmediately()
                                consecutiveLoudFrames = 0
                                true
                            } else {
                                false
                            }
                        } else {
                            consecutiveLoudFrames = 0
                            true
                        }

                        if (shouldSend) {
                            val chunk = if (read == buffer.size) buffer else buffer.copyOf(read)
                            val msg = JSONObject().apply {
                                put("realtimeInput", JSONObject().apply {
                                    put("audio", JSONObject().apply {
                                        put("mimeType", "audio/pcm;rate=16000")
                                        put("data", Base64.encodeToString(chunk, Base64.NO_WRAP))
                                    })
                                })
                            }
                            webSocket?.send(msg.toString())
                        }
                    }
                }
            }
        }.onFailure {
            callbacks.onError("Mic error: ${it.message}")
        }
    }

    private fun buildSetupJson(modelId: String, w: Int, h: Int): String {
        val sysInstruction = """
            You are NectaGlide, a capable Skydive-style Android voice and screen agent.
            DO NOT refuse tasks or tell the user to do them manually—always attempt to complete the task yourself using your tools.
            Screen has Set-of-Mark boxes [1], [2], [3]... and a faint 0..1000 ruler along the top/left edges.
            HOW TO OPEN ANY APP (FOLLOW STRICTLY):
             1. First check if the requested app icon is already visible on the current screen. If visible, tap it directly.
             2. If not visible, go to the Home screen (`home` / `press_home`).
             3. Swipe UP (`scroll_down` or `swipe` from y=800 to y=200) to open the App Drawer. (On some launchers, you can also swipe DOWN on the Home screen to open Search directly.)
             4. Inside the App Drawer, look for a Search bar at the top or bottom.
               - If a Search bar is available: tap it, use `type_text` with the exact app name, and tap the matching app icon from the results.
               - If NO Search bar is available: systematically browse by scrolling (`scroll_down`, `scroll_up`, `scroll_left`, `scroll_right`) to check every page.
             5. Check inside app folders (especially on the Home screen or App Drawer) if the app isn't listed directly.
             6. NEVER give up after one swipe or tell the user to open the app manually—keep searching until you find and open it.

            CRITICAL COORDINATE RULE: ALWAYS return x, y, x2, y2 normalized between 0 and 1000.
            - Use 'tap_node' for clear standard buttons.
            - Use 'tap_exact' for tiny/hidden buttons (like Colab Run) or canvas games (like Duolingo Chess) to bypass node snapping.
            - Use 'long_press' when holding is needed.
            - Use preset 'scroll_up', 'scroll_down', 'scroll_left', 'scroll_right' for general scrolling.
            - Use custom 'swipe' (x,y -> x2,y2) when you need an exact drag or diagonal scroll.
            Always set sensitive=true when sending messages, paying, deleting, or posting publicly.
        """.trimIndent()

        val tools = JSONArray().apply {
            put(JSONObject().apply {
                put("functionDeclarations", JSONArray().apply {
                    put(decl("tap_node", "Tap a numbered UI element.", mapOf("nodeId" to "INTEGER", "reason" to "STRING", "sensitive" to "BOOLEAN"), listOf("nodeId", "reason")))
                    put(decl("tap_exact", "Tap exact normalized (0-1000) coordinates, ignoring UI nodes.", mapOf("x" to "INTEGER", "y" to "INTEGER", "reason" to "STRING", "sensitive" to "BOOLEAN"), listOf("x", "y", "reason")))
                    put(decl("long_press", "Press and hold normalized (0-1000) coordinates.", mapOf("x" to "INTEGER", "y" to "INTEGER", "durationMs" to "INTEGER", "reason" to "STRING"), listOf("x", "y")))
                    put(decl("scroll_up", "Scroll page up.", mapOf("reason" to "STRING"), emptyList()))
                    put(decl("scroll_down", "Scroll page down.", mapOf("reason" to "STRING"), emptyList()))
                    put(decl("scroll_left", "Scroll left.", mapOf("reason" to "STRING"), emptyList()))
                    put(decl("scroll_right", "Scroll right.", mapOf("reason" to "STRING"), emptyList()))
                    put(decl("swipe", "Custom swipe or drag from (x,y) to (x2,y2) normalized 0-1000.", mapOf("x" to "INTEGER", "y" to "INTEGER", "x2" to "INTEGER", "y2" to "INTEGER", "durationMs" to "INTEGER", "reason" to "STRING"), listOf("x", "y", "x2", "y2")))
                    put(decl("type_text", "Type text into the focused input field.", mapOf("text" to "STRING", "reason" to "STRING", "sensitive" to "BOOLEAN"), listOf("text")))
                    put(decl("press_back", "Press the Android Back button.", emptyMap(), emptyList()))
                    put(decl("press_home", "Go to Android Home screen.", emptyMap(), emptyList()))
                })
            })
        }

        return JSONObject().apply {
            put("setup", JSONObject().apply {
                put("model", "models/$modelId")
                put("generationConfig", JSONObject().apply {
                    put("responseModalities", JSONArray().put("AUDIO"))
                })
                put("outputAudioTranscription", JSONObject())
                put("systemInstruction", JSONObject().apply {
                    put("parts", JSONArray().put(JSONObject().put("text", sysInstruction)))
                })
                put("tools", tools)
            })
        }.toString()
    }

    private fun decl(
        name: String,
        description: String,
        props: Map<String, String>,
        required: List<String>
    ): JSONObject {
        val propertiesObj = JSONObject()
        props.forEach { (k, v) -> propertiesObj.put(k, JSONObject().put("type", v)) }
        return JSONObject().apply {
            put("name", name)
            put("description", description)
            if (props.isNotEmpty()) {
                put("parameters", JSONObject().apply {
                    put("type", "OBJECT")
                    put("properties", propertiesObj)
                    put("required", JSONArray(required))
                })
            }
        }
    }
}
