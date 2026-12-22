package com.parth.nectaglide.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.School
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.TouchApp
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.parth.nectaglide.ai.ModelRouter
import com.parth.nectaglide.core.AgentEngine
import com.parth.nectaglide.data.AgentMode
import com.parth.nectaglide.data.AgentRunState

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun HomeScreen(
    engine: AgentEngine,
    status: PermissionStatus,
    promptText: String,
    onPromptChange: (String) -> Unit,
    onVoiceInputClick: () -> Unit,
    onGrantNextPermission: () -> Unit,
    onLaunchBackground: () -> Unit
) {
    val uiState by engine.uiState.collectAsState()
    var selectedMode by remember { mutableStateOf(AgentMode.ONE_TIME) }

    val nextMissing = PermissionHelper.nextMissing(status)
    val hasApiKey = engine.prefs.getApiKey().isNotBlank()
    val isActiveSession = uiState.runState != AgentRunState.IDLE && uiState.runState != AgentRunState.ERROR

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(NectaColors.BgDark)
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // Title Banner
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column {
                Text(
                    "NectaGlide",
                    color = NectaColors.NeonCyan,
                    fontSize = 24.sp,
                    fontWeight = FontWeight.ExtraBold
                )
                Text(
                    "Android Skydive Agent • Vol-Down x2 = Emergency Stop",
                    color = NectaColors.TextSecondary,
                    fontSize = 11.5.sp
                )
            }
            val routerLabel = if (engine.prefs.isAutoRouterEnabled()) "AUTO FREE" else "MANUAL"
            Text(
                text = routerLabel,
                color = NectaColors.NeonCyan,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier
                    .background(NectaColors.NeonCyan.copy(alpha = 0.14f), RoundedCornerShape(20.dp))
                    .padding(horizontal = 10.dp, vertical = 5.dp)
            )
        }

        // Smart Missing-Permission Banner (Non-irritating one-tap jump)
        if (nextMissing != null || !hasApiKey) {
            Card(
                colors = CardDefaults.cardColors(containerColor = NectaColors.WarnAmber.copy(alpha = 0.12f)),
                border = BorderStroke(1.dp, NectaColors.WarnAmber.copy(alpha = 0.65f)),
                shape = RoundedCornerShape(14.dp)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.Default.Warning, null, tint = NectaColors.WarnAmber)
                    Spacer(Modifier.width(10.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = if (!hasApiKey) "Gemini API Key Required" else "Permission Needed: ${nextMissing!!.name.replace('_', ' ')}",
                            color = NectaColors.WarnAmber,
                            fontWeight = FontWeight.Bold,
                            fontSize = 13.sp
                        )
                        Text(
                            text = if (!hasApiKey) "Open Setup or Settings to paste your free AI Studio key." else "Tap ALLOW to jump straight to the toggle.",
                            color = NectaColors.TextPrimary,
                            fontSize = 11.5.sp
                        )
                    }
                    if (nextMissing != null) {
                        Button(
                            onClick = onGrantNextPermission,
                            colors = ButtonDefaults.buttonColors(containerColor = NectaColors.WarnAmber)
                        ) {
                            Text("ALLOW", color = NectaColors.BgDark, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                        }
                    }
                }
            }
        }

        // Active Session / Status Card
        if (uiState.runState != AgentRunState.IDLE) {
            val borderColor = when (uiState.runState) {
                AgentRunState.RUNNING -> NectaColors.NeonCyan
                AgentRunState.PAUSED -> NectaColors.WarnAmber
                AgentRunState.WAITING_USER -> NectaColors.NeonPurple
                AgentRunState.ERROR -> NectaColors.AlertRed
                AgentRunState.IDLE -> NectaColors.BorderSubtle
            }
            Card(
                colors = CardDefaults.cardColors(containerColor = NectaColors.SurfaceDark),
                border = BorderStroke(1.5.dp, borderColor),
                shape = RoundedCornerShape(16.dp)
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            "${uiState.activeMode.label} • ${uiState.activeModel}",
                            color = borderColor,
                            fontWeight = FontWeight.Bold,
                            fontSize = 13.sp
                        )
                        if (uiState.stepCount > 0) {
                            Text("Step ${uiState.stepCount}", color = NectaColors.TextSecondary, fontSize = 12.sp)
                        }
                    }
                    Text(uiState.statusText, color = NectaColors.TextPrimary, fontSize = 14.sp)

                    if (isActiveSession) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            OutlinedButton(
                                onClick = { engine.togglePause() },
                                border = BorderStroke(1.dp, NectaColors.WarnAmber),
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(
                                    if (uiState.runState == AgentRunState.PAUSED) Icons.Default.PlayArrow else Icons.Default.Pause,
                                    null,
                                    tint = NectaColors.WarnAmber
                                )
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    if (uiState.runState == AgentRunState.PAUSED) "RESUME" else "PAUSE",
                                    color = NectaColors.WarnAmber,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                            Button(
                                onClick = { engine.emergencyStop("Stopped from dashboard") },
                                colors = ButtonDefaults.buttonColors(containerColor = NectaColors.AlertRed),
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(Icons.Default.Stop, null, tint = Color.White)
                                Spacer(Modifier.width(6.dp))
                                Text("EMERGENCY STOP", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                            }
                        }
                    }
                }
            }
        }

        // 3 Mode Selector Cards
        Text("Choose Mode", color = NectaColors.TextPrimary, fontWeight = FontWeight.Bold, fontSize = 15.sp)

        ModeCard(
            mode = AgentMode.ONE_TIME,
            icon = Icons.Default.TouchApp,
            accent = NectaColors.NeonCyan,
            selected = selectedMode == AgentMode.ONE_TIME,
            onSelect = { selectedMode = AgentMode.ONE_TIME }
        )
        ModeCard(
            mode = AgentMode.SKYDIVE_LIVE,
            icon = Icons.Default.GraphicEq,
            accent = NectaColors.NeonPurple,
            selected = selectedMode == AgentMode.SKYDIVE_LIVE,
            onSelect = { selectedMode = AgentMode.SKYDIVE_LIVE }
        )
        ModeCard(
            mode = AgentMode.LEARN_GUIDE,
            icon = Icons.Default.School,
            accent = NectaColors.SuccessGreen,
            selected = selectedMode == AgentMode.LEARN_GUIDE,
            onSelect = { selectedMode = AgentMode.LEARN_GUIDE }
        )

        // Prompt Input for One-Time and Learn/Guide Modes
        if (selectedMode != AgentMode.SKYDIVE_LIVE) {
            OutlinedTextField(
                value = promptText,
                onValueChange = onPromptChange,
                label = {
                    Text(
                        if (selectedMode == AgentMode.ONE_TIME) "What should NectaGlide do for you?"
                        else "What do you want to learn step-by-step?"
                    )
                },
                placeholder = { Text("e.g., Open YouTube and play lo-fi study music") },
                trailingIcon = {
                    IconButton(onClick = onVoiceInputClick) {
                        Icon(
                            Icons.Default.Mic,
                            contentDescription = "Voice prompt (Android STT)",
                            tint = NectaColors.NeonCyan
                        )
                    }
                },
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = NectaColors.NeonCyan,
                    unfocusedBorderColor = NectaColors.BorderSubtle,
                    focusedTextColor = NectaColors.TextPrimary,
                    unfocusedTextColor = NectaColors.TextPrimary
                ),
                minLines = 2,
                maxLines = 4,
                modifier = Modifier.fillMaxWidth()
            )

            // Quick example chips
            val examples = if (selectedMode == AgentMode.ONE_TIME) {
                listOf(
                    "Open YouTube and search coding music",
                    "Open Calculator and compute 256 * 128",
                    "Turn on Airplane Mode check in Settings"
                )
            } else {
                listOf(
                    "Show me how to clear Chrome cache",
                    "Guide me to change screen timeout",
                    "Show me how to turn on Dark Mode"
                )
            }

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                examples.forEach { sample ->
                    AssistChip(
                        onClick = { onPromptChange(sample) },
                        label = { Text(sample, fontSize = 11.5.sp, color = NectaColors.TextSecondary) },
                        colors = AssistChipDefaults.assistChipColors(
                            containerColor = NectaColors.SurfaceDark
                        ),
                        border = BorderStroke(1.dp, NectaColors.BorderSubtle)
                    )
                }
            }
        } else {
            Card(
                colors = CardDefaults.cardColors(containerColor = NectaColors.NeonPurple.copy(alpha = 0.12f)),
                border = BorderStroke(1.dp, NectaColors.NeonPurple.copy(alpha = 0.5f)),
                shape = RoundedCornerShape(14.dp)
            ) {
                Row(
                    modifier = Modifier.padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.Default.AutoAwesome, null, tint = NectaColors.NeonPurple)
                    Spacer(Modifier.width(10.dp))
                    Text(
                        "Skydive Live streams mic + screen continuously over Gemini 4 Live / 3.8 Live (Unlimited RPD) and glides the glowing cursor whenever you ask it to tap or type.",
                        color = NectaColors.TextPrimary,
                        fontSize = 12.sp,
                        lineHeight = 17.sp
                    )
                }
            }
        }

        // Primary Start CTA
        val canStart = status.allCoreReady && hasApiKey &&
            (selectedMode == AgentMode.SKYDIVE_LIVE || promptText.isNotBlank()) &&
            (selectedMode != AgentMode.SKYDIVE_LIVE || status.microphone)

        Button(
            onClick = {
                when (selectedMode) {
                    AgentMode.ONE_TIME -> {
                        engine.startOneTimeTask(promptText)
                        onLaunchBackground()
                    }
                    AgentMode.SKYDIVE_LIVE -> {
                        engine.startSkydiveLive()
                        onLaunchBackground()
                    }
                    AgentMode.LEARN_GUIDE -> {
                        engine.startLearnGuide(promptText)
                        onLaunchBackground()
                    }
                }
            },
            enabled = canStart,
            colors = ButtonDefaults.buttonColors(
                containerColor = when (selectedMode) {
                    AgentMode.ONE_TIME -> NectaColors.NeonCyan
                    AgentMode.SKYDIVE_LIVE -> NectaColors.NeonPurple
                    AgentMode.LEARN_GUIDE -> NectaColors.SuccessGreen
                }
            ),
            modifier = Modifier
                .fillMaxWidth()
                .height(54.dp)
        ) {
            Icon(
                Icons.Default.PlayArrow,
                null,
                tint = if (selectedMode == AgentMode.SKYDIVE_LIVE) Color.White else NectaColors.BgDark
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = when (selectedMode) {
                    AgentMode.ONE_TIME -> "START ONE-TIME AGENT"
                    AgentMode.SKYDIVE_LIVE -> "LAUNCH SKYDIVE LIVE"
                    AgentMode.LEARN_GUIDE -> "START LEARN / GUIDE"
                },
                color = if (selectedMode == AgentMode.SKYDIVE_LIVE) Color.White else NectaColors.BgDark,
                fontWeight = FontWeight.ExtraBold,
                fontSize = 15.sp
            )
        }

        // Compact Free-Tier Quota Summary
        Card(
            colors = CardDefaults.cardColors(containerColor = NectaColors.SurfaceDark),
            border = BorderStroke(1.dp, NectaColors.BorderSubtle),
            shape = RoundedCornerShape(14.dp)
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text("Today's Free Quota Snapshot (PT Reset)", color = NectaColors.TextPrimary, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                val topModels = ModelRouter.REST_MODELS.take(3)
                topModels.forEach { m ->
                    val used = engine.quota.getUsedToday(m.id)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(m.displayName, color = NectaColors.TextSecondary, fontSize = 12.sp)
                        Text("$used / ${m.rpdLimit} RPD", color = NectaColors.NeonCyan, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text("Gemini 4 Live / 3.8 Live", color = NectaColors.TextSecondary, fontSize = 12.sp)
                    Text("Unlimited RPD", color = NectaColors.SuccessGreen, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                }
            }
        }

        Spacer(Modifier.height(10.dp))
    }
}

@Composable
private fun ModeCard(
    mode: AgentMode,
    icon: ImageVector,
    accent: Color,
    selected: Boolean,
    onSelect: () -> Unit
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onSelect() },
        colors = CardDefaults.cardColors(
            containerColor = if (selected) accent.copy(alpha = 0.14f) else NectaColors.SurfaceDark
        ),
        border = BorderStroke(if (selected) 1.8.dp else 1.dp, if (selected) accent else NectaColors.BorderSubtle),
        shape = RoundedCornerShape(14.dp)
    ) {
        Row(
            modifier = Modifier.padding(14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(icon, contentDescription = null, tint = accent, modifier = Modifier.size(28.dp))
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(mode.label, color = NectaColors.TextPrimary, fontWeight = FontWeight.Bold, fontSize = 14.5.sp)
                Text(mode.subtitle, color = NectaColors.TextSecondary, fontSize = 12.sp, lineHeight = 16.sp)
            }
        }
    }
}
