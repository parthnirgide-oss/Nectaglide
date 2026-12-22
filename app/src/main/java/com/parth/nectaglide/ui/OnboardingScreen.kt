package com.parth.nectaglide.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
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
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.OpenInNew
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.parth.nectaglide.core.AgentEngine
import kotlinx.coroutines.launch

@Composable
fun OnboardingScreen(
    engine: AgentEngine,
    status: PermissionStatus,
    onRequestPermission: (MissingPermission) -> Unit,
    onGrantNextGuided: () -> Unit,
    onFinishOnboarding: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var apiKey by remember { mutableStateOf(engine.prefs.getApiKey()) }
    var showKey by remember { mutableStateOf(false) }
    var testingKey by remember { mutableStateOf(false) }
    var testMessage by remember { mutableStateOf<String?>(null) }
    var testSuccess by remember { mutableStateOf(false) }

    val nextMissing = PermissionHelper.nextMissing(status)

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(NectaColors.BgDark)
            .verticalScroll(rememberScrollState())
            .padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // Header
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                imageVector = Icons.Default.Bolt,
                contentDescription = null,
                tint = NectaColors.NeonCyan,
                modifier = Modifier.size(30.dp)
            )
            Spacer(Modifier.width(8.dp))
            Column {
                Text(
                    text = "NectaGlide Setup",
                    color = NectaColors.TextPrimary,
                    fontSize = 22.sp,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "Zero-backend Android Skydive Agent • Free Gemini API",
                    color = NectaColors.TextSecondary,
                    fontSize = 12.sp
                )
            }
        }

        // 1. Step-by-step Google AI Studio API Key Guide + Direct Link
        Card(
            colors = CardDefaults.cardColors(containerColor = NectaColors.SurfaceDark),
            border = BorderStroke(1.dp, NectaColors.BorderSubtle),
            shape = RoundedCornerShape(16.dp)
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.Key, null, tint = NectaColors.NeonCyan)
                    Spacer(Modifier.width(8.dp))
                    Text(
                        "Step 1: Free Google AI Studio API Key",
                        color = NectaColors.TextPrimary,
                        fontWeight = FontWeight.Bold,
                        fontSize = 15.sp
                    )
                }

                Text(
                    text = "1. Open Google AI Studio API Keys using the button below.\n" +
                        "2. Sign in with your Google account & accept terms.\n" +
                        "3. Tap 'Create API key' (select or create a project).\n" +
                        "4. Copy the key (new keys may take ~1 min to activate) and paste it here. It is encrypted with Android Keystore.",
                    color = NectaColors.TextSecondary,
                    fontSize = 12.5.sp,
                    lineHeight = 18.sp
                )

                OutlinedButton(
                    onClick = { PermissionHelper.openUrl(context, PermissionHelper.AI_STUDIO_KEY_URL) },
                    border = BorderStroke(1.dp, NectaColors.NeonCyan),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Default.OpenInNew, null, tint = NectaColors.NeonCyan, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Get Free API Key (aistudio.google.com)", color = NectaColors.NeonCyan)
                }

                OutlinedTextField(
                    value = apiKey,
                    onValueChange = { apiKey = it },
                    label = { Text("Paste Gemini API Key") },
                    singleLine = true,
                    visualTransformation = if (showKey) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = {
                        IconButton(onClick = { showKey = !showKey }) {
                            Icon(
                                if (showKey) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                contentDescription = "Toggle visibility",
                                tint = NectaColors.TextSecondary
                            )
                        }
                    },
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = NectaColors.NeonCyan,
                        unfocusedBorderColor = NectaColors.BorderSubtle,
                        focusedTextColor = NectaColors.TextPrimary,
                        unfocusedTextColor = NectaColors.TextPrimary
                    ),
                    modifier = Modifier.fillMaxWidth()
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Button(
                        onClick = {
                            engine.prefs.setApiKey(apiKey)
                            testingKey = true
                            testMessage = null
                            scope.launch {
                                val res = engine.geminiClient.testApiKey(apiKey)
                                testingKey = false
                                res.onSuccess {
                                    testSuccess = true
                                    testMessage = it
                                }.onFailure {
                                    testSuccess = false
                                    testMessage = it.message ?: "Key test failed"
                                }
                            }
                        },
                        enabled = !testingKey && apiKey.isNotBlank(),
                        colors = ButtonDefaults.buttonColors(containerColor = NectaColors.NeonCyan),
                        modifier = Modifier.weight(1f)
                    ) {
                        if (testingKey) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                color = NectaColors.BgDark,
                                strokeWidth = 2.dp
                            )
                        } else {
                            Text("Save & Test Key", color = NectaColors.BgDark, fontWeight = FontWeight.Bold)
                        }
                    }
                }

                testMessage?.let { msg ->
                    Text(
                        text = msg,
                        color = if (testSuccess) NectaColors.SuccessGreen else NectaColors.AlertRed,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium
                    )
                }
            }
        }

        // 2. Smart Guided Permission Checklist (Auto-rechecks on return)
        Card(
            colors = CardDefaults.cardColors(containerColor = NectaColors.SurfaceDark),
            border = BorderStroke(1.dp, NectaColors.BorderSubtle),
            shape = RoundedCornerShape(16.dp)
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.Shield, null, tint = NectaColors.NeonPurple)
                    Spacer(Modifier.width(8.dp))
                    Text(
                        "Step 2: Required Permissions",
                        color = NectaColors.TextPrimary,
                        fontWeight = FontWeight.Bold,
                        fontSize = 15.sp
                    )
                }

                Text(
                    text = "Tap any item or hit 'Grant Next Permission' — NectaGlide jumps directly to the exact Android toggle and checks it automatically when you return.",
                    color = NectaColors.TextSecondary,
                    fontSize = 12.sp
                )

                PermissionCheckRow(
                    title = "Notifications",
                    subtitle = "Keeps vision & voice alive in background",
                    granted = status.notifications,
                    onClick = { onRequestPermission(MissingPermission.NOTIFICATIONS) }
                )
                PermissionCheckRow(
                    title = "Microphone",
                    subtitle = "Voice prompts & Skydive continuous listening",
                    granted = status.microphone,
                    onClick = { onRequestPermission(MissingPermission.MICROPHONE) }
                )
                PermissionCheckRow(
                    title = "Appear on Top (Overlay)",
                    subtitle = "Draws the fancy cursor, Guide halo & Stop HUD",
                    granted = status.overlay,
                    onClick = { onRequestPermission(MissingPermission.OVERLAY) }
                )
                PermissionCheckRow(
                    title = "Accessibility Service",
                    subtitle = "Reads UI buttons, taps/swipes & Vol-Down Emergency Kill",
                    granted = status.accessibility,
                    onClick = { onRequestPermission(MissingPermission.ACCESSIBILITY) }
                )

                // Helper for Android 13+ sideloaded APKs where Accessibility shows "Restricted setting"
                if (!status.accessibility) {
                    OutlinedButton(
                        onClick = { PermissionHelper.openAppInfoSettings(context) },
                        border = BorderStroke(1.dp, NectaColors.WarnAmber.copy(alpha = 0.7f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            "Greyed out? Open App Info → ⋮ → Allow restricted settings",
                            color = NectaColors.WarnAmber,
                            fontSize = 11.5.sp
                        )
                    }
                }

                PermissionCheckRow(
                    title = "Screen Capture (MediaProjection)",
                    subtitle = "Lets Gemini see your screen with Set-of-Mark boxes",
                    granted = status.screenCapture,
                    onClick = { onRequestPermission(MissingPermission.SCREEN_CAPTURE) }
                )

                if (nextMissing != null) {
                    Button(
                        onClick = onGrantNextGuided,
                        colors = ButtonDefaults.buttonColors(containerColor = NectaColors.NeonPurple),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            "Grant Next Permission (${nextMissing.name.replace('_', ' ')})",
                            color = Color.White,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }
        }

        // Launch button
        Button(
            onClick = {
                if (apiKey.isNotBlank()) engine.prefs.setApiKey(apiKey)
                engine.prefs.setOnboardingComplete(true)
                onFinishOnboarding()
            },
            colors = ButtonDefaults.buttonColors(
                containerColor = if (status.allCoreReady && apiKey.isNotBlank()) NectaColors.NeonCyan else NectaColors.SurfaceVariant
            ),
            modifier = Modifier
                .fillMaxWidth()
                .height(52.dp)
        ) {
            Text(
                text = if (status.allCoreReady && apiKey.isNotBlank()) "Launch NectaGlide" else "Continue to Dashboard",
                color = if (status.allCoreReady && apiKey.isNotBlank()) NectaColors.BgDark else NectaColors.TextPrimary,
                fontWeight = FontWeight.Bold,
                fontSize = 15.sp
            )
        }

        Spacer(Modifier.height(12.dp))
    }
}

@Composable
private fun PermissionCheckRow(
    title: String,
    subtitle: String,
    granted: Boolean,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(NectaColors.SurfaceVariant.copy(alpha = 0.65f), RoundedCornerShape(12.dp))
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = if (granted) Icons.Default.CheckCircle else Icons.Default.Warning,
            contentDescription = null,
            tint = if (granted) NectaColors.SuccessGreen else NectaColors.WarnAmber,
            modifier = Modifier.size(22.dp)
        )
        Spacer(Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(title, color = NectaColors.TextPrimary, fontWeight = FontWeight.SemiBold, fontSize = 13.5.sp)
            Text(subtitle, color = NectaColors.TextSecondary, fontSize = 11.sp)
        }
        if (!granted) {
            TextButton(onClick = onClick) {
                Text("ALLOW", color = NectaColors.NeonCyan, fontWeight = FontWeight.Bold, fontSize = 12.sp)
            }
        } else {
            Text("ON", color = NectaColors.SuccessGreen, fontWeight = FontWeight.Bold, fontSize = 12.sp)
        }
    }
}
