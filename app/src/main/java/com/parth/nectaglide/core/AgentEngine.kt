package com.parth.nectaglide.core

import android.content.Context
import android.os.PowerManager
import android.speech.tts.TextToSpeech
import com.parth.nectaglide.ai.GeminiClient
import com.parth.nectaglide.ai.GeminiLiveClient
import com.parth.nectaglide.ai.ModelRouter
import com.parth.nectaglide.data.ActionLogger
import com.parth.nectaglide.data.AgentAction
import com.parth.nectaglide.data.AgentMode
import com.parth.nectaglide.data.AgentRunState
import com.parth.nectaglide.data.AgentUiState
import com.parth.nectaglide.data.ModelSpec
import com.parth.nectaglide.data.PendingConfirmation
import com.parth.nectaglide.data.QuotaTracker
import com.parth.nectaglide.data.SecurePrefs
import com.parth.nectaglide.data.UiElementNode
import com.parth.nectaglide.overlay.CursorOverlay
import com.parth.nectaglide.overlay.FloatingHud
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume

class AgentEngine private constructor(private val appContext: Context) {

    companion object {
        @Volatile
        private var INSTANCE: AgentEngine? = null

        fun getInstance(context: Context): AgentEngine {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: AgentEngine(context.applicationContext).also { INSTANCE = it }
            }
        }

        private val SENSITIVE_KEYWORDS = listOf(
            "pay", "send", "delete", "remove", "purchase", "buy", "order",
            "transfer", "upi", "checkout", "confirm payment", "post", "publish"
        )
    }

    val prefs = SecurePrefs(appContext)
    val quota = QuotaTracker(appContext)
    val logger = ActionLogger(appContext)
    val router = ModelRouter(prefs, quota)
    val geminiClient = GeminiClient(router, quota, prefs)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val _uiState = MutableStateFlow(AgentUiState())
    val uiState: StateFlow<AgentUiState> = _uiState.asStateFlow()

    private val cursorOverlay = CursorOverlay(appContext)
    private val floatingHud = FloatingHud(
        context = appContext,
        onPauseToggle = { togglePause() },
        onEmergencyStop = { emergencyStop("Emergency Stop pressed") }
    )

    private val isPausedAtomic = AtomicBoolean(false)
    private var wakeLock: PowerManager.WakeLock? = null
    private var activeJob: Job? = null
    private var liveFrameJob: Job? = null
    private var liveClient: GeminiLiveClient? = null
    private var latestNodes: List<UiElementNode> = emptyList()
    private val sessionThumbHistory = mutableListOf<ByteArray>()
    private var lastTapX: Float? = null
    private var lastTapY: Float? = null
    private var tts: TextToSpeech? = null
    private var ttsReady = false

    init {
        initTts()

        ActionAccessibilityService.onEmergencyStopRequested = {
            if (_uiState.value.runState != AgentRunState.IDLE) {
                emergencyStop("Volume-Down double-press kill switch")
            }
        }

        ActionAccessibilityService.onForegroundPackageChanged = { pkg ->
            if (_uiState.value.runState == AgentRunState.RUNNING && isPackageBlocked(pkg)) {
                pauseForBlockedApp(pkg)
            }
        }
    }

    private fun acquireWakeLock() {
        runCatching {
            if (wakeLock == null) {
                val pm = appContext.getSystemService(Context.POWER_SERVICE) as PowerManager
                wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "NectaGlide::AgentWakeLock")
            }
            if (wakeLock?.isHeld == false) wakeLock?.acquire(30 * 60 * 1000L)
        }
    }

    private fun releaseWakeLock() {
        runCatching {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        }
    }

    private fun initTts() {
        runCatching {
            tts = TextToSpeech(appContext) { status ->
                if (status == TextToSpeech.SUCCESS) {
                    tts?.language = Locale.US
                    ttsReady = true
                }
            }
        }
    }

    private fun speak(message: String) {
        if (!prefs.isVoiceFeedbackEnabled() || !ttsReady || message.isBlank()) return
        runCatching {
            tts?.speak(message, TextToSpeech.QUEUE_FLUSH, null, "ng_${System.currentTimeMillis()}")
        }
    }

    fun syncVisualSettings() {
        cursorOverlay.cursorStyle = prefs.getCursorStyle()
        cursorOverlay.trailEnabled = prefs.isCursorTrailEnabled()
    }

    private fun normToPxX(v: Int?, sw: Int): Float = ((v ?: 500).coerceIn(0, 1000) * sw) / 1000f
    private fun normToPxY(v: Int?, sh: Int): Float = ((v ?: 500).coerceIn(0, 1000) * sh) / 1000f

    private fun isPackageBlocked(pkg: String): Boolean {
        if (pkg.isBlank() || pkg == appContext.packageName) return false
        return prefs.getBlocklist().contains(pkg)
    }

    private fun pauseForBlockedApp(pkg: String) {
        isPausedAtomic.set(true)
        liveClient?.setPaused(true)
        updateState {
            it.copy(
                runState = AgentRunState.PAUSED,
                blockedAppName = pkg,
                statusText = "Paused: Blocked app ($pkg)"
            )
        }
        logger.log(_uiState.value.activeMode.label, _uiState.value.activeModel, "Auto-paused on blocked app", pkg)
        speak("Paused for protected app")
    }

    private suspend fun captureCleanFrame(capture: ScreenCaptureService): android.graphics.Bitmap? {
        floatingHud.setTemporarilyHidden(true)
        delay(35L)
        val bmp = capture.captureLatestBitmap()
        floatingHud.setTemporarilyHidden(false)
        return bmp
    }

    // -------------------------------------------------------------------------
    // MODE 1: ONE-TIME PROMPT MODE
    // -------------------------------------------------------------------------
    fun startOneTimeTask(goal: String) {
        val cleanGoal = goal.trim()
        if (cleanGoal.isEmpty()) return
        if (!ensurePrerequisites(AgentMode.ONE_TIME)) return

        stopInternal()
        acquireWakeLock()
        isPausedAtomic.set(false)
        syncVisualSettings()
        floatingHud.show()
        cursorOverlay.show()

        updateState {
            AgentUiState(
                runState = AgentRunState.RUNNING,
                activeMode = AgentMode.ONE_TIME,
                activeModel = "Auto",
                statusText = "Planning: ${cleanGoal.take(28)}",
                stepCount = 0
            )
        }
        logger.log(AgentMode.ONE_TIME.label, "Auto", "Task started", cleanGoal)

        activeJob = scope.launch(Dispatchers.Default) {
            try {
                val history = mutableListOf<String>()
                var lastHash: Long? = null
                var unchangedCount = 0

                delay(650L)

                for (step in 1..25) {
                    if (!isActive) break
                    awaitIfPaused()

                    val pkg = ActionAccessibilityService.currentForegroundPackage
                    if (isPackageBlocked(pkg)) {
                        pauseForBlockedApp(pkg)
                        awaitIfPaused()
                    }

                    val access = ActionAccessibilityService.instance
                    val capture = ScreenCaptureService.instance
                    if (access == null || capture == null) {
                        finishWithError("Accessibility or Screen Capture stopped.")
                        return@launch
                    }

                    access.awaitUiSettle(quietMs = 150L, maxWaitMs = 900L)
                    val (sw, sh) = capture.getFullScreenDimensions()
                    val nodes = access.captureUiNodes(sw, sh)
                    latestNodes = nodes

                    val bmp = captureCleanFrame(capture)
                    var jpeg: ByteArray? = null
                    if (bmp != null) {
                        val hash = capture.computePerceptualHash(bmp)
                        if (lastHash != null) {
                            val changed = java.lang.Long.bitCount(lastHash xor hash) > 3
                            if (!changed) {
                                unchangedCount++
                                if (history.isNotEmpty()) history[history.lastIndex] += " -> [NO EFFECT: screen unchanged]"
                            } else {
                                unchangedCount = 0
                                if (history.isNotEmpty()) history[history.lastIndex] += " -> [SUCCESS: screen changed]"
                            }
                        }
                        lastHash = hash
                        jpeg = capture.encodeSetOfMarkJpeg(bmp, nodes, quality = 85, lastTapX = lastTapX, lastTapY = lastTapY)
                        val thumb = capture.encodeThumbnailJpeg(bmp, maxWidth = 420, quality = 45)
                        if (sessionThumbHistory.size >= 4) sessionThumbHistory.removeAt(0)
                        sessionThumbHistory.add(thumb)
                        bmp.recycle()
                    }

                    if (unchangedCount >= 4) {
                        isPausedAtomic.set(true)
                        updateState { it.copy(runState = AgentRunState.PAUSED, statusText = "Stuck loop — paused for your help") }
                        logger.log(AgentMode.ONE_TIME.label, _uiState.value.activeModel, "Stuck-loop protection triggered", isError = true)
                        speak("Screen didn't change. Pausing for your help.")
                        awaitIfPaused()
                        unchangedCount = 0
                    }

                    updateState { it.copy(stepCount = step, statusText = "Step $step: Thinking...") }

                    val result = geminiClient.decideNextAction(
                        goal = cleanGoal,
                        mode = AgentMode.ONE_TIME,
                        screenshotJpeg = jpeg,
                        previousThumbs = sessionThumbHistory.dropLast(1),
                        nodes = nodes,
                        history = history,
                        screenWidth = sw,
                        screenHeight = sh,
                        stuckAttempt = unchangedCount >= 2
                    )

                    // Hard pause check right after network call finishes
                    if (isPausedAtomic.get()) awaitIfPaused()

                    val (model, action) = result.getOrElse { err ->
                        finishWithError(err.message ?: "Gemini request failed")
                        return@launch
                    }

                    updateState { it.copy(activeModel = model.displayName, statusText = action.reason.ifBlank { action.type }) }
                    logger.log(
                        AgentMode.ONE_TIME.label,
                        model.id,
                        "Step $step: ${action.type}",
                        "${action.reason} (norm x=${action.x}, y=${action.y}, node=${action.nodeId})"
                    )

                    if (action.type == "done") {
                        speak(action.reason.ifBlank { "Task complete" })
                        updateState { it.copy(statusText = "Done: ${action.reason}") }
                        delay(1200L)
                        emergencyStop("Task completed")
                        return@launch
                    }

                    if (action.type == "ask_user") {
                        speak(action.reason.ifBlank { "Need your input" })
                        isPausedAtomic.set(true)
                        updateState { it.copy(runState = AgentRunState.PAUSED, statusText = "Needs you: ${action.reason}") }
                        awaitIfPaused()
                        continue
                    }

                    val targetNode = action.nodeId?.let { id -> nodes.firstOrNull { it.id == id } }
                    if (needsSensitiveConfirmation(action, targetNode)) {
                        val allowed = requestUserConfirmation(action, targetNode)
                        if (!allowed) {
                            emergencyStop("Cancelled sensitive action")
                            return@launch
                        }
                    }

                    val executedDesc = executeActionWithCursor(action, nodes, access, sw, sh)
                    history.add("Step $step: $executedDesc")
                }

                speak("Reached maximum steps")
                emergencyStop("Finished max steps")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                finishWithError("Task error: ${e.message ?: "Unexpected error"}")
            }
        }
    }

    // -------------------------------------------------------------------------
    // MODE 2: SKYDIVE INTERACTIVE MODE
    // -------------------------------------------------------------------------
    fun startSkydiveLive() {
        if (!ensurePrerequisites(AgentMode.SKYDIVE_LIVE)) return

        stopInternal()
        acquireWakeLock()
        isPausedAtomic.set(false)
        syncVisualSettings()
        floatingHud.show()
        cursorOverlay.show()

        val capture = ScreenCaptureService.instance ?: run {
            finishWithError("Screen Capture service is not active.")
            return
        }
        val (sw, sh) = capture.getFullScreenDimensions()

        updateState {
            AgentUiState(
                runState = AgentRunState.RUNNING,
                activeMode = AgentMode.SKYDIVE_LIVE,
                activeModel = "Connecting Live...",
                statusText = "Connecting Skydive voice..."
            )
        }

        val client = GeminiLiveClient(
            router = router,
            quota = quota,
            prefs = prefs,
            callbacks = object : GeminiLiveClient.Callbacks {
                override fun onConnected(model: ModelSpec) {
                    updateState { it.copy(activeModel = model.displayName, statusText = "Listening • Speak anytime") }
                    logger.log(AgentMode.SKYDIVE_LIVE.label, model.id, "Live session connected")
                }

                override fun onTranscript(text: String) {
                    updateState { it.copy(statusText = text.take(120)) }
                }

                override fun onToolCall(callId: String, name: String, args: JSONObject) {
                    if (isPausedAtomic.get()) {
                        liveClient?.sendToolResponse(callId, name, "Paused by user.")
                        return
                    }
                    scope.launch(Dispatchers.Default) {
                        try {
                            handleLiveToolCall(callId, name, args, sw, sh)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            logger.log(AgentMode.SKYDIVE_LIVE.label, _uiState.value.activeModel, "Tool error: $name", e.message.orEmpty(), isError = true)
                            liveClient?.sendToolResponse(callId, name, "Error: ${e.message}")
                        }
                    }
                }

                override fun onError(message: String) {
                    finishWithError(message)
                }

                override fun onDisconnected(reason: String) {
                    if (_uiState.value.runState != AgentRunState.IDLE) emergencyStop(reason)
                }
            }
        )
        liveClient = client
        runCatching { client.start(sw, sh) }.onFailure { err ->
            finishWithError("Failed to start Live client: ${err.message}")
            return
        }

        liveFrameJob = scope.launch(Dispatchers.Default) {
            var lastHash: Long? = null
            var ticksSinceSend = 0
            while (isActive && _uiState.value.runState != AgentRunState.IDLE) {
                delay(1400L)
                if (isPausedAtomic.get() || _uiState.value.runState != AgentRunState.RUNNING) continue
                if (client.isModelSpeaking()) continue

                try {
                    val pkg = ActionAccessibilityService.currentForegroundPackage
                    if (isPackageBlocked(pkg)) {
                        pauseForBlockedApp(pkg)
                        continue
                    }
                    val access = ActionAccessibilityService.instance ?: continue
                    val cap = ScreenCaptureService.instance ?: continue
                    val bmp = captureCleanFrame(cap) ?: continue

                    val hash = cap.computePerceptualHash(bmp)
                    val changed = lastHash == null || java.lang.Long.bitCount(lastHash!! xor hash) > 3
                    ticksSinceSend++

                    if (changed || ticksSinceSend >= 5) {
                        lastHash = hash
                        ticksSinceSend = 0
                        val nodes = access.captureUiNodes(sw, sh)
                        latestNodes = nodes
                        val jpeg = cap.encodeSetOfMarkJpeg(bmp, nodes, quality = 70, lastTapX = lastTapX, lastTapY = lastTapY)
                        val compactHint = nodes.take(35).joinToString("\n") {
                            val nx = ((it.centerX * 1000f) / sw).toInt().coerceIn(0, 1000)
                            val ny = ((it.centerY * 1000f) / sh).toInt().coerceIn(0, 1000)
                            "[${it.id}] ${it.label} ($nx,$ny)"
                        }
                        client.sendScreenFrame(jpeg, compactHint)
                    }
                    bmp.recycle()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    logger.log(AgentMode.SKYDIVE_LIVE.label, _uiState.value.activeModel, "Frame error", e.message.orEmpty(), isError = true)
                }
            }
        }
    }

    private suspend fun handleLiveToolCall(
        callId: String,
        name: String,
        args: JSONObject,
        sw: Int,
        sh: Int
    ) {
        val access = ActionAccessibilityService.instance ?: run {
            liveClient?.sendToolResponse(callId, name, "Accessibility service not running")
            return
        }
        if (isPausedAtomic.get()) {
            liveClient?.sendToolResponse(callId, name, "Paused by user.")
            return
        }

        val action = when (name) {
            "tap_node" -> AgentAction("tap_node", nodeId = args.optInt("nodeId"), reason = args.optString("reason", "Tapping"), sensitive = args.optBoolean("sensitive", false))
            "tap_xy" -> AgentAction("tap_xy", x = args.optInt("x"), y = args.optInt("y"), reason = args.optString("reason", "Tapping"), sensitive = args.optBoolean("sensitive", false))
            "tap_exact" -> AgentAction("tap_exact", x = args.optInt("x"), y = args.optInt("y"), reason = args.optString("reason", "Tapping exact"), sensitive = args.optBoolean("sensitive", false))
            "long_press" -> AgentAction("long_press", x = args.optInt("x"), y = args.optInt("y"), durationMs = args.optLong("durationMs", 650L), reason = args.optString("reason", "Holding"))
            "scroll_up" -> AgentAction("scroll_up", reason = args.optString("reason", "Scrolling up"))
            "scroll_down" -> AgentAction("scroll_down", reason = args.optString("reason", "Scrolling down"))
            "scroll_left" -> AgentAction("scroll_left", reason = args.optString("reason", "Scrolling left"))
            "scroll_right" -> AgentAction("scroll_right", reason = args.optString("reason", "Scrolling right"))
            "swipe" -> AgentAction("swipe", x = args.optInt("x"), y = args.optInt("y"), x2 = args.optInt("x2"), y2 = args.optInt("y2"), durationMs = args.optLong("durationMs", 520L), reason = args.optString("reason", "Swiping"))
            "type_text" -> AgentAction("type_text", text = args.optString("text"), reason = args.optString("reason", "Typing"), sensitive = args.optBoolean("sensitive", false))
            "press_back" -> AgentAction("back", reason = "Going back")
            "press_home" -> AgentAction("home", reason = "Going home")
            else -> AgentAction("wait", reason = name)
        }

        val targetNode = action.nodeId?.let { id -> latestNodes.firstOrNull { it.id == id } }
        if (needsSensitiveConfirmation(action, targetNode)) {
            val allowed = requestUserConfirmation(action, targetNode)
            if (!allowed) {
                liveClient?.sendToolResponse(callId, name, "User denied this sensitive action.")
                return
            }
        }

        val resultMsg = executeActionWithCursor(action, latestNodes, access, sw, sh)
        logger.log(AgentMode.SKYDIVE_LIVE.label, _uiState.value.activeModel, "Live tool: $name", resultMsg)
        liveClient?.sendToolResponse(callId, name, resultMsg)
    }

    // -------------------------------------------------------------------------
    // MODE 3: LEARN / GUIDE MODE
    // -------------------------------------------------------------------------
    fun startLearnGuide(goal: String) {
        val cleanGoal = goal.trim()
        if (cleanGoal.isEmpty()) return
        if (!ensurePrerequisites(AgentMode.LEARN_GUIDE)) return

        stopInternal()
        acquireWakeLock()
        isPausedAtomic.set(false)
        syncVisualSettings()
        floatingHud.show()
        cursorOverlay.show()

        updateState {
            AgentUiState(
                runState = AgentRunState.RUNNING,
                activeMode = AgentMode.LEARN_GUIDE,
                activeModel = "Auto",
                statusText = "Guide: ${cleanGoal.take(28)}",
                stepCount = 0
            )
        }
        logger.log(AgentMode.LEARN_GUIDE.label, "Auto", "Guide started", cleanGoal)

        activeJob = scope.launch(Dispatchers.Default) {
            try {
                val history = mutableListOf<String>()
                delay(600L)

                for (step in 1..20) {
                    if (!isActive) break
                    awaitIfPaused()

                    val access = ActionAccessibilityService.instance
                    val capture = ScreenCaptureService.instance
                    if (access == null || capture == null) {
                        finishWithError("Accessibility or Screen Capture stopped.")
                        return@launch
                    }

                    access.awaitUiSettle(quietMs = 150L, maxWaitMs = 900L)
                    val (sw, sh) = capture.getFullScreenDimensions()
                    val nodes = access.captureUiNodes(sw, sh)
                    val bmp = captureCleanFrame(capture)
                    val jpeg = bmp?.let {
                        val bytes = capture.encodeSetOfMarkJpeg(it, nodes, quality = 85)
                        it.recycle()
                        bytes
                    }

                    updateState { it.copy(stepCount = step, statusText = "Finding step $step...") }

                    val result = geminiClient.decideNextAction(
                        goal = cleanGoal,
                        mode = AgentMode.LEARN_GUIDE,
                        screenshotJpeg = jpeg,
                        nodes = nodes,
                        history = history,
                        screenWidth = sw,
                        screenHeight = sh,
                        stuckAttempt = false
                    )

                    if (isPausedAtomic.get()) awaitIfPaused()

                    val (model, action) = result.getOrElse { err ->
                        finishWithError(err.message ?: "Guide request failed")
                        return@launch
                    }

                    if (action.type == "done") {
                        cursorOverlay.clearGuideTarget()
                        speak("You did it! ${action.reason}")
                        updateState { it.copy(activeModel = model.displayName, statusText = "Completed!") }
                        delay(1400L)
                        emergencyStop("Guide finished")
                        return@launch
                    }

                    val targetNode = action.nodeId?.let { id -> nodes.firstOrNull { it.id == id } }
                    val tip = action.reason.ifBlank { targetNode?.label ?: "Tap highlighted area" }

                    when (action.type) {
                        "scroll_up" -> cursorOverlay.showGuideScroll(sw * 0.5f, sh * 0.35f, sw * 0.5f, sh * 0.72f, tip)
                        "scroll_down" -> cursorOverlay.showGuideScroll(sw * 0.5f, sh * 0.72f, sw * 0.5f, sh * 0.35f, tip)
                        "scroll_left" -> cursorOverlay.showGuideScroll(sw * 0.25f, sh * 0.5f, sw * 0.75f, sh * 0.5f, tip)
                        "scroll_right" -> cursorOverlay.showGuideScroll(sw * 0.75f, sh * 0.5f, sw * 0.25f, sh * 0.5f, tip)
                        "swipe" -> cursorOverlay.showGuideScroll(
                            normToPxX(action.x, sw), normToPxY(action.y, sh),
                            normToPxX(action.x2, sw), normToPxY(action.y2, sh), tip
                        )
                        else -> {
                            val gx = targetNode?.centerX?.toFloat() ?: normToPxX(action.x, sw)
                            val gy = targetNode?.centerY?.toFloat() ?: normToPxY(action.y, sh)
                            cursorOverlay.showGuideTarget(gx, gy, tip)
                        }
                    }

                    speak(tip)
                    updateState {
                        it.copy(
                            runState = AgentRunState.WAITING_USER,
                            activeModel = model.displayName,
                            statusText = "Your turn: $tip",
                            guideInstruction = tip
                        )
                    }
                    logger.log(AgentMode.LEARN_GUIDE.label, model.id, "Guided step $step: ${action.type}", "$tip (norm x=${action.x}, y=${action.y})")

                    // Strictly wait for actual USER TAP before advancing (no accidental clock/animation jumps)
                    val tapBaseline = ActionAccessibilityService.userTapCounter.get()
                    while (isActive) {
                        delay(300L)
                        if (isPausedAtomic.get()) {
                            awaitIfPaused()
                            continue
                        }
                        if (ActionAccessibilityService.userTapCounter.get() > tapBaseline) {
                            delay(550L)
                            break
                        }
                    }

                    cursorOverlay.clearGuideTarget()
                    updateState { it.copy(runState = AgentRunState.RUNNING, guideInstruction = null) }
                    history.add("User completed guide step $step: $tip")
                }

                emergencyStop("Guide session complete")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                finishWithError("Guide error: ${e.message ?: "Unexpected crash"}")
            }
        }
    }

    // -------------------------------------------------------------------------
    // SHARED EXECUTION & CONTROLS
    // -------------------------------------------------------------------------
    private suspend fun executeActionWithCursor(
        action: AgentAction,
        nodes: List<UiElementNode>,
        access: ActionAccessibilityService,
        sw: Int,
        sh: Int
    ): String {
        if (isPausedAtomic.get()) return "Paused before executing"

        val badge = action.reason.ifBlank { action.type }
        return when (action.type) {
            "tap_exact" -> {
                val x = normToPxX(action.x, sw)
                val y = normToPxY(action.y, sh)
                lastTapX = x; lastTapY = y
                cursorOverlay.glideAndClick(x, y, badge) {
                    if (!isPausedAtomic.get()) scope.launch { access.performTap(x, y) }
                }
                "Exact tapped (${x.toInt()},${y.toInt()})"
            }
            "tap_node" -> {
                val node = action.nodeId?.let { id -> nodes.firstOrNull { it.id == id } }
                val x = node?.centerX?.toFloat() ?: normToPxX(action.x, sw)
                val y = node?.centerY?.toFloat() ?: normToPxY(action.y, sh)
                lastTapX = x; lastTapY = y
                cursorOverlay.glideAndClick(x, y, badge) {
                    if (!isPausedAtomic.get()) scope.launch { access.performTap(x, y) }
                }
                "Tapped [${action.nodeId}] ${node?.label.orEmpty()} at (${x.toInt()},${y.toInt()})"
            }
            "tap_xy" -> {
                val x = normToPxX(action.x, sw)
                val y = normToPxY(action.y, sh)
                lastTapX = x; lastTapY = y
                cursorOverlay.glideAndClick(x, y, badge) {
                    if (!isPausedAtomic.get()) scope.launch { access.performTap(x, y) }
                }
                "Tapped (${x.toInt()},${y.toInt()})"
            }
            "long_press" -> {
                val x = normToPxX(action.x, sw)
                val y = normToPxY(action.y, sh)
                val dur = (action.durationMs ?: 650L).coerceIn(450L, 1800L)
                lastTapX = x; lastTapY = y
                cursorOverlay.glideLongPress(x, y, dur, badge) {
                    if (!isPausedAtomic.get()) scope.launch { access.performLongPress(x, y, dur) }
                }
                "Long pressed (${x.toInt()},${y.toInt()}) for ${dur}ms"
            }
            "scroll_up" -> {
                val x1 = sw * 0.5f; val y1 = sh * 0.35f; val x2 = sw * 0.5f; val y2 = sh * 0.72f
                cursorOverlay.glideSwipe(x1, y1, x2, y2, badge) {
                    if (!isPausedAtomic.get()) scope.launch { access.performSwipe(x1, y1, x2, y2, 420L) }
                }
                "Scrolled UP"
            }
            "scroll_down" -> {
                val x1 = sw * 0.5f; val y1 = sh * 0.72f; val x2 = sw * 0.5f; val y2 = sh * 0.35f
                cursorOverlay.glideSwipe(x1, y1, x2, y2, badge) {
                    if (!isPausedAtomic.get()) scope.launch { access.performSwipe(x1, y1, x2, y2, 420L) }
                }
                "Scrolled DOWN"
            }
            "scroll_left" -> {
                val x1 = sw * 0.25f; val y1 = sh * 0.5f; val x2 = sw * 0.75f; val y2 = sh * 0.5f
                cursorOverlay.glideSwipe(x1, y1, x2, y2, badge) {
                    if (!isPausedAtomic.get()) scope.launch { access.performSwipe(x1, y1, x2, y2, 420L) }
                }
                "Scrolled LEFT"
            }
            "scroll_right" -> {
                val x1 = sw * 0.75f; val y1 = sh * 0.5f; val x2 = sw * 0.25f; val y2 = sh * 0.5f
                cursorOverlay.glideSwipe(x1, y1, x2, y2, badge) {
                    if (!isPausedAtomic.get()) scope.launch { access.performSwipe(x1, y1, x2, y2, 420L) }
                }
                "Scrolled RIGHT"
            }
            "swipe" -> {
                val x1 = normToPxX(action.x, sw); val y1 = normToPxY(action.y, sh)
                val x2 = normToPxX(action.x2, sw); val y2 = normToPxY(action.y2, sh)
                val dur = (action.durationMs ?: 520L).coerceIn(180L, 1200L)
                lastTapX = x2; lastTapY = y2
                cursorOverlay.glideSwipe(x1, y1, x2, y2, badge) {
                    if (!isPausedAtomic.get()) scope.launch { access.performSwipe(x1, y1, x2, y2, dur) }
                }
                "Swiped (${x1.toInt()},${y1.toInt()}) -> (${x2.toInt()},${y2.toInt()})"
            }
            "type_text" -> {
                val txt = action.text.orEmpty()
                val node = action.nodeId?.let { id -> nodes.firstOrNull { it.id == id } }
                if (node != null) {
                    cursorOverlay.glideAndClick(node.centerX.toFloat(), node.centerY.toFloat(), "Typing...") {
                        if (!isPausedAtomic.get()) scope.launch { access.performTap(node.centerX.toFloat(), node.centerY.toFloat()) }
                    }
                    delay(350L)
                } else {
                    cursorOverlay.updateBadgeOnly("Typing: ${txt.take(18)}")
                }
                val ok = if (!isPausedAtomic.get()) access.performTypeText(txt) else false
                if (ok) "Typed \"$txt\"" else "Failed typing \"$txt\""
            }
            "back" -> {
                cursorOverlay.updateBadgeOnly("Back")
                access.performBack()
                "Pressed Back"
            }
            "home" -> {
                cursorOverlay.updateBadgeOnly("Home")
                access.performHome()
                "Pressed Home"
            }
            "recents" -> {
                cursorOverlay.updateBadgeOnly("Recents")
                access.performRecents()
                "Opened Recents"
            }
            else -> {
                cursorOverlay.updateBadgeOnly("Waiting...")
                delay(1000L)
                "Waited"
            }
        }
    }

    private fun needsSensitiveConfirmation(action: AgentAction, node: UiElementNode?): Boolean {
        if (!prefs.isSensitiveConfirmEnabled()) return false
        if (action.sensitive) return true
        val combined = "${action.reason} ${action.text.orEmpty()} ${node?.label.orEmpty()}".lowercase()
        return SENSITIVE_KEYWORDS.any { kw -> combined.contains(kw) }
    }

    private suspend fun requestUserConfirmation(
        action: AgentAction,
        node: UiElementNode?
    ): Boolean = suspendCancellableCoroutine { cont ->
        val desc = buildString {
            append("NectaGlide wants to perform a sensitive action:\n\n")
            append("Action: ${action.type.uppercase()}\n")
            if (node != null) append("Target: ${node.label}\n")
            if (!action.text.isNullOrBlank()) append("Text: \"${action.text}\"\n")
            if (action.reason.isNotBlank()) append("Reason: ${action.reason}")
        }
        val pending = PendingConfirmation(action, desc) { allowed ->
            updateState { it.copy(pendingConfirmation = null) }
            if (cont.isActive) cont.resume(allowed)
        }
        updateState { it.copy(pendingConfirmation = pending, statusText = "Confirm sensitive action...") }
        floatingHud.showConfirmation(pending)
    }

    private suspend fun awaitIfPaused() {
        while (isPausedAtomic.get() || _uiState.value.runState == AgentRunState.PAUSED) {
            delay(200L)
        }
    }

    fun togglePause() {
        val current = _uiState.value.runState
        if (current == AgentRunState.RUNNING || current == AgentRunState.WAITING_USER) {
            isPausedAtomic.set(true)
            liveClient?.setPaused(true)
            updateState { it.copy(runState = AgentRunState.PAUSED, statusText = "Paused") }
            logger.log(_uiState.value.activeMode.label, _uiState.value.activeModel, "Paused by user")
        } else if (current == AgentRunState.PAUSED) {
            isPausedAtomic.set(false)
            liveClient?.setPaused(false)
            updateState { it.copy(runState = AgentRunState.RUNNING, blockedAppName = null, statusText = "Resumed") }
            logger.log(_uiState.value.activeMode.label, _uiState.value.activeModel, "Resumed by user")
        }
    }

    fun emergencyStop(reason: String = "Stopped") {
        val prevMode = _uiState.value.activeMode.label
        val prevModel = _uiState.value.activeModel
        stopInternal()
        updateState {
            AgentUiState(
                runState = AgentRunState.IDLE,
                activeMode = it.activeMode,
                activeModel = "Auto",
                statusText = reason
            )
        }
        logger.log(prevMode, prevModel, "Session stopped", reason)
    }

    private fun stopInternal() {
        isPausedAtomic.set(false)
        sessionThumbHistory.clear()
        lastTapX = null
        lastTapY = null
        releaseWakeLock()
        activeJob?.cancel()
        activeJob = null
        liveFrameJob?.cancel()
        liveFrameJob = null
        liveClient?.stop()
        liveClient = null
        runCatching { tts?.stop() }
        floatingHud.dismissConfirmation()
        floatingHud.hide()
        cursorOverlay.clearGuideTarget()
        cursorOverlay.hide()
    }

    private fun finishWithError(msg: String) {
        val mode = _uiState.value.activeMode.label
        val model = _uiState.value.activeModel
        stopInternal()
        updateState { it.copy(runState = AgentRunState.ERROR, statusText = msg) }
        logger.log(mode, model, "Error", msg, isError = true)
    }

    private fun ensurePrerequisites(mode: AgentMode): Boolean {
        if (prefs.getApiKey().isBlank()) {
            finishWithError("Add your Gemini API key in Settings first.")
            return false
        }
        if (!ActionAccessibilityService.isConnectedFlow.value) {
            finishWithError("Enable NectaGlide Accessibility service first.")
            return false
        }
        if (!ScreenCaptureService.isRunningFlow.value) {
            finishWithError("Grant Screen Capture permission first.")
            return false
        }
        return true
    }

    private fun updateState(transform: (AgentUiState) -> AgentUiState) {
        _uiState.update(transform)
        floatingHud.update(_uiState.value)
    }
}
