package com.parth.nectaglide.data

enum class AgentMode(val label: String, val subtitle: String) {
    ONE_TIME(
        "One-Time Prompt",
        "Give one text/voice task. Cursor glides and completes it step-by-step."
    ),
    SKYDIVE_LIVE(
        "Skydive Interactive",
        "Continuous Gemini Live voice + screen agent with real-time cursor actions."
    ),
    LEARN_GUIDE(
        "Learn / Guide Mode",
        "Points a pulsing halo and tooltip at each step so you tap it yourself."
    )
}

enum class CursorStyle(val label: String) {
    CYBER_NEON("Cyber Neon Blade"),
    STEALTH_DOT("Stealth Pulse Dot"),
    CROSSHAIR("Tactical Crosshair")
}

enum class ModelCategory {
    TEXT_VISION,
    LIVE
}

data class ModelSpec(
    val id: String,
    val displayName: String,
    val category: ModelCategory,
    val rpmLimit: Int,
    val tpmLimit: Int,
    val rpdLimit: Int,
    val supportsVision: Boolean = true,
    val priority: Int
)

data class UiElementNode(
    val id: Int,
    val text: String,
    val contentDesc: String,
    val className: String,
    val boundsLeft: Int,
    val boundsTop: Int,
    val boundsRight: Int,
    val boundsBottom: Int,
    val clickable: Boolean,
    val editable: Boolean
) {
    val centerX: Int get() = (boundsLeft + boundsRight) / 2
    val centerY: Int get() = (boundsTop + boundsBottom) / 2
    val label: String
        get() = when {
            text.isNotBlank() -> text.take(48)
            contentDesc.isNotBlank() -> contentDesc.take(48)
            else -> className.substringAfterLast('.')
        }
}

data class AgentAction(
    val type: String, // tap_node, tap_xy, tap_exact, long_press, swipe, scroll_up, scroll_down, scroll_left, scroll_right, type_text, back, home, recents, wait, done, ask_user
    val nodeId: Int? = null,
    val x: Int? = null,
    val y: Int? = null,
    val x2: Int? = null,
    val y2: Int? = null,
    val durationMs: Long? = null,
    val text: String? = null,
    val reason: String = "",
    val sensitive: Boolean = false
)

data class ActionLogEntry(
    val timestampMs: Long,
    val mode: String,
    val modelId: String,
    val summary: String,
    val detail: String = "",
    val isError: Boolean = false
)

data class PendingConfirmation(
    val action: AgentAction,
    val description: String,
    val onDecision: (Boolean) -> Unit
)

enum class AgentRunState {
    IDLE,
    RUNNING,
    PAUSED,
    WAITING_USER,
    ERROR
}

data class AgentUiState(
    val runState: AgentRunState = AgentRunState.IDLE,
    val activeMode: AgentMode = AgentMode.ONE_TIME,
    val activeModel: String = "Auto",
    val statusText: String = "Ready",
    val stepCount: Int = 0,
    val blockedAppName: String? = null,
    val pendingConfirmation: PendingConfirmation? = null,
    val guideInstruction: String? = null
)
