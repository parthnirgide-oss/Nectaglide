package com.parth.nectaglide.core

import android.content.Context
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

    private var activeJob: Job? = null
    private var liveFrameJob: Job? = null
    private var liveClient: GeminiLiveClient? = null
    private var latestNodes: List<UiElementNode> = emptyList()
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
    // MODE 1: ONE-TIME PROMPT MODE (Autonomous with Fancy Cursor)
    // -------------------------------------------------------------------------
    fun startOneTimeTask(goal: String) {
        val cleanGoal = goal.trim()
        if (cleanGoal.isEmpty()) return
        if (!ensurePrerequisites(AgentMode.ONE_TIME)) return

        stopInternal()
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

                delay(700L)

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
                                if (history.isNotEmpty()) {
                                    history[history.lastIndex] += " -> [NO EFFECT: screen unchanged]"
                                }
                            } else {
                                unchangedCount = 0
                                if (history.isNotEmpty()) {
                                    history[history.lastIndex] += " -> [SUCCESS: screen changed]"
                                }
                            }
                        }
                        lastHash = hash
                        jpeg = capture.encodeSetOfMarkJpeg(bmp, nodes)
                        bmp.recycle()
                    }

                    if (unchangedCount >= 4) {
                        updateState {
                            it.copy(
                                runState = AgentRunState.PAUSED,
                                statusText = "Stuck loop — paused for your help"
                            )
                        }
                        logger.log(AgentMode.ONE_TIME.label, _uiState.value.activeModel, "Stuck-loop protection triggered", isError = true)
                        speak("Screen didn't change. Pausing for your help.")
                        awaitIfPaused()
                        unchangedCount = 0
                    }

                    updateState {
                        it.copy(stepCount = step, statusText = "Step $step: Thinking...")
                    }

                    val result = geminiClient.decideNextAction(
                        goal = cleanGoal,
                        mode = AgentMode.ONE_TIME,
                        screenshotJpeg = jpeg,
                        nodes = nodes,
                        history = history,
                        screenWidth = sw,
                        screenHeight = sh,
                        stuckAttempt = unchangedCount >= 2
                    )

                    val (model, action) = result.getOrElse { err ->
                        finishWithError(err.message ?: "Gemini request failed")
                        return@launch
                    }

                    updateState {
                        it.copy(
                            activeModel = model.displayName,
                            statusText = action.reason.ifBlank { action.type }
                        )
                    }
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
                        updateState {
                            it.copy(
                                runState = AgentRunState.PAUSED,
                                statusText = "Needs you: ${action.reason}"
                            )
                        }
                        awaitIfPaused()
                        continue
                    }

                    val targetNode = action.nodeId?.let { id -> nodes.firstOrNull { it.id == id } }
                    if (needsSensitiveConfirmation(action, targetNode)) {
                        val allowed = requestUserConfirmation(action, targetNode)
                        if (!allowed) {
                            logger.log(AgentMode.ONE_TIME.label, model.id, "User cancelled sensitive action", action.reason)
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
    // MODE 2: SKYDIVE INTERACTIVE MODE (Continuous Voice + Screen + Cursor)
    // -------------------------------------------------------------------------
    fun startSkydiveLive() {
        if (!ensurePrerequisites(AgentMode.SKYDIVE_LIVE)) return

        stopInternal()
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
                    updateState {
                        it.copy(
                            activeModel = model.displayName,
                            statusText = "Listening • Speak anytime"
                        )
                    }
                    logger.log(AgentMode.SKYDIVE_LIVE.label, model.id, "Live session connected")
                }

                override fun onTranscript(text: String) {
                    updateState { it.copy(statusText = text.take(44)) }
                }

                override fun onToolCall(callId: String, name: String, args: JSONObject) {
                    scope.launch(Dispatchers.Default) {
                        try {
                            handleLiveToolCall(callId, name, args, sw, sh)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            logger.log(
                                AgentMode.SKYDIVE_LIVE.label,
                                _uiState.value.activeModel,
                                "Tool error: $name",
                                e.message.orEmpty(),
                                isError = true
                            )
                            liveClient?.sendToolResponse(callId, name, "Error: ${e.message}")
                        }
                    }
                }

                override fun onError(message: String) {
                    finishWithError(message)
                }

                override fun onDisconnected(reason: String) {
                    if (_uiState.value.runState != AgentRunState.IDLE) {
                        emergencyStop(reason)
                    }
                }
            }
        )
        liveClient = client
        runCatching {
            client.start(sw, sh)
        }.onFailure { err ->
            finishWithError("Failed to start Live client: ${err.message}")
            return
        }

        liveFrameJob = scope.launch(Dispatchers.Default) {
            var lastHash: Long? = null
            var ticksSinceSend = 0
            while (isActive && _uiState.value.runState != AgentRunState.IDLE) {
                delay(1500L)
                if (_uiState.value.runState != AgentRunState.RUNNING) continue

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

                    if (changed || ticksSinceSend >= 4) {
                        lastHash = hash
                        ticksSinceSend = 0
                        val nodes = access.captureUiNodes(sw, sh)
                        latestNodes = nodes
                        val jpeg = cap.encodeSetOfMarkJpeg(bmp, nodes, quality = 65)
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
                    logger.log(
                        AgentMode.SKYDIVE_LIVE.label,
                        _uiState.value.activeModel,
                        "Frame error",
                        e.message.orEmpty(),
                        isError = true
                    )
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
        val access = ActionAccessibilityService.instance
        if (access == null) {
            liveClient?.sendToolResponse(callId, name, "Accessibility service not running")
            return
        }

        val pkg = ActionAccessibilityService.currentForegroundPackage
        if (isPackageBlocked(pkg)) {
            pauseForBlockedApp(pkg)
            liveClient?.sendToolResponse(callId, name, "Blocked: protected app $pkg is open")
            return
        }

        val action = when (name) {
            "tap_node" -> AgentAction(
                type = "tap_node",
                nodeId = args.optInt("nodeId"),
                reason = args.optString("reason", "Tapping"),
                sensitive = args.optBoolean("sensitive", false)
            )
            "tap_xy" -> AgentAction(
                type = "tap_xy",
                x = args.optInt("x"),
                y = args.optInt("y"),
                reason = args.optString("reason", "Tapping"),
                sensitive = args.optBoolean("sensitive", false)
            )
            "swipe" -> AgentAction(
                type = "swipe",
                x = args.optInt("x"),
                y = args.optInt("y"),
                x2 = args.optInt("x2"),
                y2 = args.optInt("y2"),
                reason = args.optString("reason", "Swiping")
            )
            "type_text" -> AgentAction(
                type = "type_text",
                text = args.optString("text"),
                reason = args.optString("reason", "Typing"),
                sensitive = args.optBoolean("sensitive", false)
            )
            "press_back" -> AgentAction(type = "back", reason = "Going back")
            "press_home" -> AgentAction(type = "home", reason = "Going home")
            else -> AgentAction(type = "wait", reason = name)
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
    // MODE 3: LEARN / GUIDE MODE (Pointer Halo — User Taps Themselves)
    // -------------------------------------------------------------------------
    fun startLearnGuide(goal: String) {
        val cleanGoal = goal.trim()
        if (cleanGoal.isEmpty()) return
        if (!ensurePrerequisites(AgentMode.LEARN_GUIDE)) return

        stopInternal()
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
                delay(700L)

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
                    val beforeHash = bmp?.let { capture.computePerceptualHash(it) }
                    val jpeg = bmp?.let {
                        val bytes = capture.encodeSetOfMarkJpeg(it, nodes)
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

                    val (model, action) = result.getOrElse { err ->
                        finishWithError(err.message ?: "Guide request failed")
                        return@launch
                    }

                    if (action.type == "done") {
                        cursorOverlay.clearGuideTarget()
                        speak("You did it! ${action.reason}")
                        updateState { it.copy(activeModel = model.displayName, statusText = "Completed!") }
                        delay(1500L)
                        emergencyStop("Guide finished")
                        return@launch
                    }

                    val targetNode = action.nodeId?.let { id -> nodes.firstOrNull { it.id == id } }
                    val tip = action.reason.ifBlank { targetNode?.label ?: "Tap highlighted area" }

                    if (action.type == "swipe") {
                        val x1 = normToPxX(action.x, sw)
                        val y1 = normToPxY(action.y, sh)
                        val x2 = normToPxX(action.x2, sw)
                        val y2 = normToPxY(action.y2, sh)
                        cursorOverlay.glideSwipe(x1, y1, x2, y2, "SWIPE: $tip") {}
                    } else {
                        val gx = targetNode?.centerX?.toFloat() ?: normToPxX(action.x, sw)
                        val gy = targetNode?.centerY?.toFloat() ?: normToPxY(action.y, sh)
                        cursorOverlay.showGuideTarget(gx, gy, tip)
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
                    logger.log(
                        AgentMode.LEARN_GUIDE.label,
                        model.id,
                        "Guided step $step: ${action.type}",
                        "$tip (norm x=${action.x}, y=${action.y})"
                    )

                    val tapBaseline = ActionAccessibilityService.userTapCounter.get()
                    var waitedMs = 0L
                    while (isActive && waitedMs < 45_000L) {
                        delay(450L)
                        waitedMs += 450L
                        if (_uiState.value.runState == AgentRunState.PAUSED) {
                            awaitIfPaused()
                            continue
                        }
                        if (ActionAccessibilityService.userTapCounter.get() > tapBaseline) {
                            delay(450L)
                            break
                        }
                        val checkBmp = capture.captureLatestBitmap()
                        if (checkBmp != null && beforeHash != null) {
                            val newHash = capture.computePerceptualHash(checkBmp)
                            checkBmp.recycle()
                            if (java.lang.Long.bitCount(beforeHash xor newHash) > 5) {
                                delay(400L)
                                break
                            }
                        } else {
                            checkBmp?.recycle()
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
        val badge = action.reason.ifBlank { action.type }
        return when (action.type) {
            "tap_node" -> {
                val node = action.nodeId?.let { id -> nodes.firstOrNull { it.id == id } }
                val x = node?.centerX?.toFloat() ?: normToPxX(action.x, sw)
                val y = node?.centerY?.toFloat() ?: normToPxY(action.y, sh)
                cursorOverlay.glideAndClick(x, y, badge) {
                    scope.launch { access.performTap(x, y) }
                }
                "Tapped [${action.nodeId}] ${node?.label.orEmpty()} at (${x.toInt()},${y.toInt()})"
            }
            "tap_xy" -> {
                val x = normToPxX(action.x, sw)
                val y = normToPxY(action.y, sh)
                cursorOverlay.glideAndClick(x, y, badge) {
                    scope.launch { access.performTap(x, y) }
                }
                "Tapped (${x.toInt()},${y.toInt()})"
            }
            "swipe" -> {
                val x1 = normToPxX(action.x, sw)
                val y1 = normToPxY(action.y, sh)
                val x2 = normToPxX(action.x2, sw)
                val y2 = normToPxY(action.y2, sh)
                cursorOverlay.glideSwipe(x1, y1, x2, y2, badge) {
                    scope.launch { access.performSwipe(x1, y1, x2, y2) }
                }
                "Swiped (${x1.toInt()},${y1.toInt()}) -> (${x2.toInt()},${y2.toInt()})"
            }
            "type_text" -> {
                val txt = action.text.orEmpty()
                val node = action.nodeId?.let { id -> nodes.firstOrNull { it.id == id } }
                if (node != null) {
                    cursorOverlay.glideAndClick(node.centerX.toFloat(), node.centerY.toFloat(), "Typing...") {
                        scope.launch { access.performTap(node.centerX.toFloat(), node.centerY.toFloat()) }
                    }
                    delay(350L)
                } else {
                    cursorOverlay.updateBadgeOnly("Typing: ${txt.take(18)}")
                }
                val ok = access.performTypeText(txt)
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
        while (_uiState.value.runState == AgentRunState.PAUSED) {
            delay(250L)
        }
    }

    fun togglePause() {
        val current = _uiState.value.runState
        if (current == AgentRunState.RUNNING || current == AgentRunState.WAITING_USER) {
            liveClient?.setPaused(true)
            updateState { it.copy(runState = AgentRunState.PAUSED, statusText = "Paused") }
            logger.log(_uiState.value.activeMode.label, _uiState.value.activeModel, "Paused by user")
        } else if (current == AgentRunState.PAUSED) {
            liveClient?.setPaused(false)
            updateState {
                it.copy(
                    runState = AgentRunState.RUNNING,
                    blockedAppName = null,
                    statusText = "Resumed"
                )
            }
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
        updateState {
            it.copy(
                runState = AgentRunState.ERROR,
                statusText = msg
            )
        }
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
