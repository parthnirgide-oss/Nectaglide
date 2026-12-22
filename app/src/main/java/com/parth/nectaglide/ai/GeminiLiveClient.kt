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
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Skydive-style continuous bidirectional audio + screen + tool-calling WebSocket client
 * using Google's BidiGenerateContent Live API (gemini-4-live / gemini-3.8-live / gemini-3-flash-live).
 */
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
    private var micJob: Job? = null

    private val running = AtomicBoolean(false)
    private val paused = AtomicBoolean(false)
    private val setupComplete = AtomicBoolean(false)
    private val failedModels = mutableSetOf<String>()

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
            "wss://[generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent?key=$apiKey](https://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent?key=$apiKey)"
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
                    // Attempt smooth auto-reconnect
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
    }

    fun sendScreenFrame(jpegBytes: ByteArray, uiHint: String = "") {
        if (!running.get() || paused.get() || !setupComplete.get()) return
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

        // Graceful reconnect before server drain (GoAway)
        if (obj.has("goAway") && running.get()) {
            callbacks.onTranscript("Reconnecting Live session...")
            runCatching { webSocket?.close(1000, "GoAway reconnect") }
            scope.launch {
                delay(400)
                if (running.get()) connect(screenWidth, screenHeight)
            }
            return
        }

        // Handle tool calls from Live model
        obj.optJSONObject("toolCall")?.optJSONArray("functionCalls")?.let { calls ->
            for (i in 0 until calls.length()) {
                val fc = calls.getJSONObject(i)
                val id = fc.optString("id")
                val name = fc.optString("name")
                val args = fc.optJSONObject("args") ?: JSONObject()
                callbacks.onToolCall(id, name, args)
            }
        }

        // Handle audio + text output from Live model
        obj.optJSONObject("serverContent")?.let { sc ->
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
                            val pcm = Base64.decode(data, Base64.DEFAULT)
                            audioTrack?.write(pcm, 0, pcm.size)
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

            audioTrack = AudioTrack.Builder()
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
                .setBufferSizeInBytes(minBuf * 2)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build().apply { play() }
        }.onFailure {
            callbacks.onError("Audio output error: ${it.message}")
        }
    }


    @SuppressLint("MissingPermission")
    private fun startMicLoop() {
        if (micJob?.isActive == true) return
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
            val buffer = ByteArray(3200) // ~100ms chunks at 16kHz 16-bit mono
            while (isActive && running.get()) {
                val read = record.read(buffer, 0, buffer.size)
                if (read > 0 && !paused.get() && setupComplete.get()) {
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

    private fun buildSetupJson(modelId: String, w: Int, h: Int): String {
        val sysInstruction = """
            You are NectaGlide, a fast, friendly Skydive-style Android voice and screen assistant.
            The user's phone screen is ${w}x${h} with numbered Set-of-Mark boxes [1], [2], [3]...
            Listen continuously, answer concisely in natural speech, and use your tools to control the phone when asked.
            Always set sensitive=true when sending messages, paying, deleting, or posting publicly.
        """.trimIndent()

        val tools = JSONArray().apply {
            put(JSONObject().apply {
                put("functionDeclarations", JSONArray().apply {
                    put(decl("tap_node", "Tap a numbered UI element from the screen.", mapOf(
                        "nodeId" to "INTEGER",
                        "reason" to "STRING",
                        "sensitive" to "BOOLEAN"
                    ), listOf("nodeId", "reason")))
                    put(decl("tap_xy", "Tap exact x,y screen coordinates.", mapOf(
                        "x" to "INTEGER",
                        "y" to "INTEGER",
                        "reason" to "STRING",
                        "sensitive" to "BOOLEAN"
                    ), listOf("x", "y", "reason")))
                    put(decl("swipe", "Swipe or scroll from (x,y) to (x2,y2).", mapOf(
                        "x" to "INTEGER", "y" to "INTEGER",
                        "x2" to "INTEGER", "y2" to "INTEGER",
                        "reason" to "STRING"
                    ), listOf("x", "y", "x2", "y2")))
                    put(decl("type_text", "Type text into the focused input field.", mapOf(
                        "text" to "STRING",
                        "reason" to "STRING",
                        "sensitive" to "BOOLEAN"
                    ), listOf("text")))
                    put(decl("press_back", "Press the Android Back button.", emptyMap(), emptyList()))
                    put(decl("press_home", "Go to Android Home screen.", emptyMap(), emptyList()))
                })
            })
        }

        val root = JSONObject().apply {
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
        }
        return root.toString()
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
