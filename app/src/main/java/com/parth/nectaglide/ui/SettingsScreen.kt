package com.parth.nectaglide.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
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
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.OpenInNew
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Upload
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.parth.nectaglide.ai.ModelRouter
import com.parth.nectaglide.core.AgentEngine
import com.parth.nectaglide.data.CursorStyle
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(engine: AgentEngine) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val logs by engine.logger.logsFlow.collectAsState()

    var apiKey by remember { mutableStateOf(engine.prefs.getApiKey()) }
    var testStatus by remember { mutableStateOf<String?>(null) }
    var autoRouter by remember { mutableStateOf(engine.prefs.isAutoRouterEnabled()) }
    var manualRest by remember { mutableStateOf(engine.prefs.getManualRestModel()) }
    var manualLive by remember { mutableStateOf(engine.prefs.getManualLiveModel()) }
    var cursorStyle by remember { mutableStateOf(engine.prefs.getCursorStyle()) }
    var cursorTrail by remember { mutableStateOf(engine.prefs.isCursorTrailEnabled()) }
    var sensitiveConfirm by remember { mutableStateOf(engine.prefs.isSensitiveConfirmEnabled()) }
    var voiceFeedback by remember { mutableStateOf(engine.prefs.isVoiceFeedbackEnabled()) }
    var micThreshold by remember { mutableFloatStateOf(engine.prefs.getMicSensitivityThreshold()) }
    var blocklist by remember { mutableStateOf(engine.prefs.getBlocklist().sorted()) }
    var newPkg by remember { mutableStateOf("") }
    var quotaRefreshTick by remember { mutableIntStateOf(0) }
    var showImportDialog by remember { mutableStateOf(false) }
    var importJsonText by remember { mutableStateOf("") }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(NectaColors.BgDark)
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Text(
            "Settings & Control Center",
            color = NectaColors.TextPrimary,
            fontSize = 21.sp,
            fontWeight = FontWeight.Bold
        )

        // 1. API KEY + GUIDE
        SectionCard(title = "Google AI Studio API Key", icon = Icons.Default.Key, accent = NectaColors.NeonCyan) {
            OutlinedTextField(
                value = apiKey,
                onValueChange = { apiKey = it },
                label = { Text("Encrypted Gemini API Key") },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = NectaColors.NeonCyan,
                    unfocusedBorderColor = NectaColors.BorderSubtle,
                    focusedTextColor = NectaColors.TextPrimary,
                    unfocusedTextColor = NectaColors.TextPrimary
                ),
                modifier = Modifier.fillMaxWidth()
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                Button(
                    onClick = {
                        engine.prefs.setApiKey(apiKey)
                        testStatus = "Testing..."
                        scope.launch {
                            val res = engine.geminiClient.testApiKey(apiKey)
                            testStatus = res.fold(
                                onSuccess = { it },
                                onFailure = { "Error: ${it.message}" }
                            )
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = NectaColors.NeonCyan),
                    modifier = Modifier.weight(1f)
                ) {
                    Text("Save & Test", color = NectaColors.BgDark, fontWeight = FontWeight.Bold)
                }
                OutlinedButton(
                    onClick = { PermissionHelper.openUrl(context, PermissionHelper.AI_STUDIO_KEY_URL) },
                    border = BorderStroke(1.dp, NectaColors.NeonCyan)
                ) {
                    Icon(Icons.Default.OpenInNew, null, tint = NectaColors.NeonCyan, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Get Key", color = NectaColors.NeonCyan)
                }
            }
            testStatus?.let {
                Text(
                    it,
                    color = if (it.startsWith("Error")) NectaColors.AlertRed else NectaColors.SuccessGreen,
                    fontSize = 12.sp
                )
            }
        }

        // 2. AUTO-ROUTER & MANUAL MODEL OVERRIDE + QUOTA MONITOR
        SectionCard(title = "Free-Tier Model Router & Quotas", icon = Icons.Default.Refresh, accent = NectaColors.NeonPurple) {
            SettingToggleRow(
                title = "Auto-Router (Best Free Quota)",
                subtitle = "Prefers 500 RPD Flash-Lite & 14.4K Gemma 4, falls back on 429 automatically",
                checked = autoRouter,
                onCheckedChange = {
                    autoRouter = it
                    engine.prefs.setAutoRouterEnabled(it)
                }
            )

            if (!autoRouter) {
                Text("Manual Vision / One-Time Model:", color = NectaColors.TextSecondary, fontSize = 12.sp)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    ModelRouter.REST_MODELS.forEach { spec ->
                        FilterChip(
                            selected = manualRest == spec.id,
                            onClick = {
                                manualRest = spec.id
                                engine.prefs.setManualRestModel(spec.id)
                            },
                            label = { Text(spec.displayName, fontSize = 11.sp) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = NectaColors.NeonCyan,
                                selectedLabelColor = NectaColors.BgDark
                            )
                        )
                    }
                }
                Spacer(Modifier.height(4.dp))
                Text("Manual Skydive Live Model:", color = NectaColors.TextSecondary, fontSize = 12.sp)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    ModelRouter.LIVE_MODELS.forEach { spec ->
                        FilterChip(
                            selected = manualLive == spec.id,
                            onClick = {
                                manualLive = spec.id
                                engine.prefs.setManualLiveModel(spec.id)
                            },
                            label = { Text(spec.displayName, fontSize = 11.sp) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = NectaColors.NeonPurple,
                                selectedLabelColor = Color.White
                            )
                        )
                    }
                }
            }

            HorizontalDivider(color = NectaColors.BorderSubtle)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Local Daily Usage (Resets Midnight PT)", color = NectaColors.TextPrimary, fontWeight = FontWeight.SemiBold, fontSize = 12.5.sp)
                TextButton(onClick = {
                    engine.quota.resetAll()
                    quotaRefreshTick++
                }) {
                    Text("Reset", color = NectaColors.NeonCyan, fontSize = 12.sp)
                }
            }

            @Suppress("UNUSED_EXPRESSION")
            quotaRefreshTick
            ModelRouter.ALL_MODELS.forEach { spec ->
                val used = engine.quota.getUsedToday(spec.id)
                val cooldown = engine.quota.getRemainingCooldownSec(spec.id)
                val capStr = if (spec.rpdLimit == Int.MAX_VALUE) "Unlimited" else "${spec.rpdLimit} RPD"
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(spec.displayName, color = NectaColors.TextSecondary, fontSize = 11.5.sp)
                    Text(
                        text = if (cooldown > 0) "Cooldown ${cooldown}s" else "$used / $capStr",
                        color = if (cooldown > 0) NectaColors.AlertRed else NectaColors.NeonCyan,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.Medium
                    )
                }
            }
        }

        // 3. CURSOR STYLE, VOICE & MIC SENSITIVITY
        SectionCard(title = "Cursor Style & Feedback", icon = Icons.Default.Info, accent = NectaColors.NeonCyan) {
            Text("Animated Cursor Theme (One-Time & Skydive Modes):", color = NectaColors.TextSecondary, fontSize = 12.sp)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CursorStyle.entries.forEach { style ->
                    FilterChip(
                        selected = cursorStyle == style,
                        onClick = {
                            cursorStyle = style
                            engine.prefs.setCursorStyle(style)
                            engine.syncVisualSettings()
                        },
                        label = { Text(style.label, fontSize = 12.sp) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = NectaColors.NeonCyan,
                            selectedLabelColor = NectaColors.BgDark
                        )
                    )
                }
            }

            SettingToggleRow(
                title = "Glowing Motion Trail",
                subtitle = "Draws a neon streak behind the cursor while gliding",
                checked = cursorTrail,
                onCheckedChange = {
                    cursorTrail = it
                    engine.prefs.setCursorTrailEnabled(it)
                    engine.syncVisualSettings()
                }
            )
            SettingToggleRow(
                title = "Spoken Voice Updates (TTS)",
                subtitle = "Speaks step guidance in Learn Mode & completion notices",
                checked = voiceFeedback,
                onCheckedChange = {
                    voiceFeedback = it
                    engine.prefs.setVoiceFeedbackEnabled(it)
                }
            )

            HorizontalDivider(color = NectaColors.BorderSubtle)
            Text(
                "Skydive Mic Barge-In Sensitivity (RMS: ${micThreshold.toInt()})",
                color = NectaColors.TextPrimary,
                fontWeight = FontWeight.SemiBold,
                fontSize = 13.sp
            )
            Text(
                "Lower = interrupts easier • Higher = ignores louder speaker echo",
                color = NectaColors.TextSecondary,
                fontSize = 11.sp
            )
            Slider(
                value = micThreshold,
                onValueChange = {
                    micThreshold = it
                    engine.prefs.setMicSensitivityThreshold(it)
                },
                valueRange = 400f..4500f,
                colors = SliderDefaults.colors(
                    thumbColor = NectaColors.NeonCyan,
                    activeTrackColor = NectaColors.NeonCyan
                )
            )
        }

        // 4. SAFETY & APP BLOCKLIST
        SectionCard(title = "Safety & App Blocklist", icon = Icons.Default.Shield, accent = NectaColors.AlertRed) {
            SettingToggleRow(
                title = "Sensitive Action Confirmation",
                subtitle = "Asks before tapping Send, Pay, UPI, Delete, Buy, or Post",
                checked = sensitiveConfirm,
                onCheckedChange = {
                    sensitiveConfirm = it
                    engine.prefs.setSensitiveConfirmEnabled(it)
                }
            )

            HorizontalDivider(color = NectaColors.BorderSubtle)
            Text(
                "Blocked Packages (Auto-pauses when opened):",
                color = NectaColors.TextPrimary,
                fontWeight = FontWeight.SemiBold,
                fontSize = 12.5.sp
            )

            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = newPkg,
                    onValueChange = { newPkg = it },
                    placeholder = { Text("com.example.bankapp", fontSize = 12.sp) },
                    singleLine = true,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = NectaColors.NeonCyan,
                        unfocusedBorderColor = NectaColors.BorderSubtle,
                        focusedTextColor = NectaColors.TextPrimary,
                        unfocusedTextColor = NectaColors.TextPrimary
                    ),
                    modifier = Modifier.weight(1f)
                )
                IconButton(
                    onClick = {
                        val cleaned = newPkg.trim()
                        if (cleaned.isNotEmpty()) {
                            val updated = (blocklist + cleaned).distinct().sorted()
                            blocklist = updated
                            engine.prefs.setBlocklist(updated.toSet())
                            newPkg = ""
                        }
                    }
                ) {
                    Icon(Icons.Default.Add, contentDescription = "Add package", tint = NectaColors.NeonCyan)
                }
            }

            blocklist.forEach { pkg ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(NectaColors.SurfaceVariant.copy(alpha = 0.6f), RoundedCornerShape(8.dp))
                        .padding(horizontal = 10.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(pkg, color = NectaColors.TextSecondary, fontSize = 11.5.sp, modifier = Modifier.weight(1f))
                    IconButton(
                        onClick = {
                            val updated = blocklist.filterNot { it == pkg }
                            blocklist = updated
                            engine.prefs.setBlocklist(updated.toSet())
                        },
                        modifier = Modifier.size(28.dp)
                    ) {
                        Icon(Icons.Default.Delete, contentDescription = "Remove", tint = NectaColors.AlertRed, modifier = Modifier.size(16.dp))
                    }
                }
            }
        }

        // 5. LOCAL ACTION LOGS & JSON BACKUP
        SectionCard(title = "Local Logs & Settings Backup", icon = Icons.Default.History, accent = NectaColors.NeonCyan) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                OutlinedButton(
                    onClick = {
                        val json = engine.prefs.exportSettingsJson()
                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        cm.setPrimaryClip(ClipData.newPlainText("nectaglide_backup", json))
                        Toast.makeText(context, "Settings JSON copied (API key excluded)", Toast.LENGTH_SHORT).show()
                    },
                    border = BorderStroke(1.dp, NectaColors.NeonCyan),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(Icons.Default.ContentCopy, null, tint = NectaColors.NeonCyan, modifier = Modifier.size(15.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Copy JSON", color = NectaColors.NeonCyan, fontSize = 12.sp)
                }
                OutlinedButton(
                    onClick = { showImportDialog = true },
                    border = BorderStroke(1.dp, NectaColors.NeonPurple),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(Icons.Default.Upload, null, tint = NectaColors.NeonPurple, modifier = Modifier.size(15.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Import JSON", color = NectaColors.NeonPurple, fontSize = 12.sp)
                }
            }

            OutlinedButton(
                onClick = {
                    val fmt = SimpleDateFormat("HH:mm:ss", Locale.getDefault())
                    val text = logs.joinToString("\n") {
                        "${fmt.format(Date(it.timestampMs))} [${it.mode} / ${it.modelId}] ${it.summary} — ${it.detail}"
                    }.ifBlank { "No logs yet." }
                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    cm.setPrimaryClip(ClipData.newPlainText("nectaglide_logs", text))
                    Toast.makeText(context, "Action logs copied!", Toast.LENGTH_SHORT).show()
                },
                border = BorderStroke(1.dp, NectaColors.SuccessGreen),
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(Icons.Default.ContentCopy, null, tint = NectaColors.SuccessGreen, modifier = Modifier.size(15.dp))
                Spacer(Modifier.width(6.dp))
                Text("Copy Action Logs", color = NectaColors.SuccessGreen, fontSize = 12.sp)
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Recent Activity (${logs.size})", color = NectaColors.TextSecondary, fontSize = 12.sp)
                if (logs.isNotEmpty()) {
                    TextButton(onClick = { engine.logger.clear() }) {
                        Text("Clear Logs", color = NectaColors.AlertRed, fontSize = 12.sp)
                    }
                }
            }

            if (logs.isEmpty()) {
                Text("No actions logged yet.", color = NectaColors.TextSecondary, fontSize = 12.sp)
            } else {
                val fmt = remember { SimpleDateFormat("HH:mm:ss", Locale.getDefault()) }
                logs.take(15).forEach { entry ->
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(NectaColors.SurfaceVariant.copy(alpha = 0.5f), RoundedCornerShape(8.dp))
                            .padding(8.dp)
                    ) {
                        Text(
                            "${fmt.format(Date(entry.timestampMs))} • ${entry.mode} (${entry.modelId})",
                            color = if (entry.isError) NectaColors.AlertRed else NectaColors.NeonCyan,
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Text(entry.summary, color = NectaColors.TextPrimary, fontSize = 12.sp)
                        if (entry.detail.isNotBlank()) {
                            Text(entry.detail, color = NectaColors.TextSecondary, fontSize = 11.sp)
                        }
                    }
                }
            }
        }

        // 6. CREDITS & ABOUT
        Card(
            colors = CardDefaults.cardColors(containerColor = NectaColors.SurfaceDark),
            border = BorderStroke(1.dp, NectaColors.NeonCyan.copy(alpha = 0.45f)),
            shape = RoundedCornerShape(16.dp)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    "NectaGlide v1.0",
                    color = NectaColors.NeonCyan,
                    fontWeight = FontWeight.ExtraBold,
                    fontSize = 16.sp
                )
                Text(
                    "Built by Parth Nirgide & Gemini",
                    color = NectaColors.TextPrimary,
                    fontWeight = FontWeight.Bold,
                    fontSize = 14.sp
                )
                Text(
                    "Standalone Android voice & vision GUI agent powered purely by your Google AI Studio key — zero backend, zero database, 100% local privacy.",
                    color = NectaColors.TextSecondary,
                    fontSize = 12.sp
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    OutlinedButton(
                        onClick = { PermissionHelper.openUrl(context, PermissionHelper.PARTH_PORTFOLIO_URL) },
                        border = BorderStroke(1.dp, NectaColors.NeonCyan),
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("Portfolio", color = NectaColors.NeonCyan, fontSize = 12.sp)
                    }
                    OutlinedButton(
                        onClick = { PermissionHelper.openUrl(context, PermissionHelper.PARTH_CONTACT_URL) },
                        border = BorderStroke(1.dp, NectaColors.NeonPurple),
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("Contact Parth", color = NectaColors.NeonPurple, fontSize = 12.sp)
                    }
                }
            }
        }

        Spacer(Modifier.height(14.dp))
    }

    if (showImportDialog) {
        AlertDialog(
            onDismissRequest = { showImportDialog = false },
            containerColor = NectaColors.SurfaceDark,
            title = { Text("Import Settings JSON", color = NectaColors.TextPrimary) },
            text = {
                OutlinedTextField(
                    value = importJsonText,
                    onValueChange = { importJsonText = it },
                    placeholder = { Text("Paste exported JSON here...") },
                    minLines = 4,
                    maxLines = 8
                )
            },
            confirmButton = {
                Button(onClick = {
                    val ok = engine.prefs.importSettingsJson(importJsonText)
                    if (ok) {
                        autoRouter = engine.prefs.isAutoRouterEnabled()
                        manualRest = engine.prefs.getManualRestModel()
                        manualLive = engine.prefs.getManualLiveModel()
                        cursorStyle = engine.prefs.getCursorStyle()
                        cursorTrail = engine.prefs.isCursorTrailEnabled()
                        sensitiveConfirm = engine.prefs.isSensitiveConfirmEnabled()
                        voiceFeedback = engine.prefs.isVoiceFeedbackEnabled()
                        micThreshold = engine.prefs.getMicSensitivityThreshold()
                        blocklist = engine.prefs.getBlocklist().sorted()
                        engine.syncVisualSettings()
                        Toast.makeText(context, "Settings imported!", Toast.LENGTH_SHORT).show()
                        showImportDialog = false
                    } else {
                        Toast.makeText(context, "Invalid JSON format", Toast.LENGTH_SHORT).show()
                    }
                }) {
                    Text("Import")
                }
            },
            dismissButton = {
                TextButton(onClick = { showImportDialog = false }) {
                    Text("Cancel")
                }
            }
        )
    }
}

@Composable
private fun SectionCard(
    title: String,
    icon: ImageVector,
    accent: Color,
    content: @Composable () -> Unit
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = NectaColors.SurfaceDark),
        border = BorderStroke(1.dp, NectaColors.BorderSubtle),
        shape = RoundedCornerShape(16.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(15.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(icon, null, tint = accent, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(8.dp))
                Text(title, color = NectaColors.TextPrimary, fontWeight = FontWeight.Bold, fontSize = 14.5.sp)
            }
            content()
        }
    }
}

@Composable
private fun SettingToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, color = NectaColors.TextPrimary, fontWeight = FontWeight.SemiBold, fontSize = 13.5.sp)
            Text(subtitle, color = NectaColors.TextSecondary, fontSize = 11.5.sp)
        }
        Spacer(Modifier.width(8.dp))
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = NectaColors.BgDark,
                checkedTrackColor = NectaColors.NeonCyan
            )
        )
    }
}
