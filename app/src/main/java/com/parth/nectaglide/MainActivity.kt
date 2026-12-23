package com.parth.nectaglide

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.speech.RecognizerIntent
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.core.content.ContextCompat
import com.parth.nectaglide.core.ActionAccessibilityService
import com.parth.nectaglide.core.AgentEngine
import com.parth.nectaglide.core.ScreenCaptureService
import com.parth.nectaglide.ui.HomeScreen
import com.parth.nectaglide.ui.MissingPermission
import com.parth.nectaglide.ui.NectaColors
import com.parth.nectaglide.ui.NectaGlideTheme
import com.parth.nectaglide.ui.OnboardingScreen
import com.parth.nectaglide.ui.PermissionHelper
import com.parth.nectaglide.ui.SettingsScreen
import java.util.Locale

class MainActivity : ComponentActivity() {

    private lateinit var engine: AgentEngine

    private var permissionRefreshTick by mutableIntStateOf(0)
    private var selectedTab by mutableIntStateOf(0)
    private var promptText by mutableStateOf("")
    private var guidedPermissionChainActive = false

    private val runtimePermLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) {
        permissionRefreshTick++
        if (guidedPermissionChainActive) {
            continueGuidedPermissionChain()
        }
    }

    private val screenCaptureLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK && result.data != null) {
            val captureIntent = Intent(this, ScreenCaptureService::class.java).apply {
                putExtra(ScreenCaptureService.EXTRA_RESULT_CODE, result.resultCode)
                putExtra(ScreenCaptureService.EXTRA_DATA, result.data!!)
            }
            ContextCompat.startForegroundService(this, captureIntent)
            Toast.makeText(this, "Screen vision ready!", Toast.LENGTH_SHORT).show()
        } else {
            guidedPermissionChainActive = false
            Toast.makeText(this, "Screen capture is needed for NectaGlide to see the screen.", Toast.LENGTH_SHORT).show()
        }
        permissionRefreshTick++
    }

    private val voicePromptLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val matches = result.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
            val spoken = matches?.firstOrNull().orEmpty()
            if (spoken.isNotBlank()) {
                promptText = spoken
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        engine = AgentEngine.getInstance(applicationContext)

        selectedTab = if (!engine.prefs.isOnboardingComplete() || engine.prefs.getApiKey().isBlank()) 1 else 0

        setContent {
            NectaGlideTheme {
                val accessConnected by ActionAccessibilityService.isConnectedFlow.collectAsState()
                val captureRunning by ScreenCaptureService.isRunningFlow.collectAsState()
                @Suppress("UNUSED_EXPRESSION")
                permissionRefreshTick + (if (accessConnected) 1 else 0) + (if (captureRunning) 2 else 0)

                val permStatus = PermissionHelper.getStatus(this@MainActivity)

                Scaffold(
                    containerColor = NectaColors.BgDark,
                    bottomBar = {
                        NavigationBar(containerColor = NectaColors.SurfaceDark) {
                            NavigationBarItem(
                                selected = selectedTab == 0,
                                onClick = { selectedTab = 0 },
                                icon = { Icon(Icons.Default.Home, contentDescription = "Home") },
                                label = { Text("Home") },
                                colors = NavigationBarItemDefaults.colors(
                                    selectedIconColor = NectaColors.NeonCyan,
                                    selectedTextColor = NectaColors.NeonCyan,
                                    indicatorColor = NectaColors.NeonCyan.copy(alpha = 0.16f)
                                )
                            )
                            NavigationBarItem(
                                selected = selectedTab == 1,
                                onClick = { selectedTab = 1 },
                                icon = { Icon(Icons.Default.Build, contentDescription = "Setup") },
                                label = { Text("Setup") },
                                colors = NavigationBarItemDefaults.colors(
                                    selectedIconColor = NectaColors.NeonCyan,
                                    selectedTextColor = NectaColors.NeonCyan,
                                    indicatorColor = NectaColors.NeonCyan.copy(alpha = 0.16f)
                                )
                            )
                            NavigationBarItem(
                                selected = selectedTab == 2,
                                onClick = { selectedTab = 2 },
                                icon = { Icon(Icons.Default.Settings, contentDescription = "Settings") },
                                label = { Text("Settings") },
                                colors = NavigationBarItemDefaults.colors(
                                    selectedIconColor = NectaColors.NeonCyan,
                                    selectedTextColor = NectaColors.NeonCyan,
                                    indicatorColor = NectaColors.NeonCyan.copy(alpha = 0.16f)
                                )
                            )
                        }
                    }
                ) { innerPadding ->
                    Box(modifier = Modifier.padding(innerPadding)) {
                        when (selectedTab) {
                            0 -> HomeScreen(
                                engine = engine,
                                status = permStatus,
                                promptText = promptText,
                                onPromptChange = { promptText = it },
                                onVoiceInputClick = { launchAndroidVoicePrompt() },
                                onGrantNextPermission = {
                                    guidedPermissionChainActive = true
                                    continueGuidedPermissionChain()
                                },
                                onLaunchBackground = { moveTaskToBack(true) }
                            )
                            1 -> OnboardingScreen(
                                engine = engine,
                                status = permStatus,
                                onRequestPermission = { missing ->
                                    guidedPermissionChainActive = false
                                    triggerPermission(missing)
                                },
                                onGrantNextGuided = {
                                    guidedPermissionChainActive = true
                                    continueGuidedPermissionChain()
                                },
                                onFinishOnboarding = { selectedTab = 0 }
                            )
                            else -> SettingsScreen(engine = engine)
                        }
                    }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        permissionRefreshTick++
        if (guidedPermissionChainActive) {
            val next = PermissionHelper.nextMissing(PermissionHelper.getStatus(this))
            if (next == null) {
                guidedPermissionChainActive = false
                Toast.makeText(this, "All NectaGlide permissions granted!", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun continueGuidedPermissionChain() {
        val next = PermissionHelper.nextMissing(PermissionHelper.getStatus(this))
        if (next == null) {
            guidedPermissionChainActive = false
            Toast.makeText(this, "All permissions ready!", Toast.LENGTH_SHORT).show()
            return
        }
        triggerPermission(next)
    }

    private fun triggerPermission(missing: MissingPermission) {
        when (missing) {
            MissingPermission.NOTIFICATIONS -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    runtimePermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                }
            }
            MissingPermission.MICROPHONE -> {
                runtimePermLauncher.launch(Manifest.permission.RECORD_AUDIO)
            }
            MissingPermission.OVERLAY -> {
                Toast.makeText(this, "Enable 'Allow display over other apps' for NectaGlide", Toast.LENGTH_LONG).show()
                PermissionHelper.openOverlaySettings(this)
            }
            MissingPermission.ACCESSIBILITY -> {
                Toast.makeText(this, "Open 'Installed apps' -> enable NectaGlide Agent Control", Toast.LENGTH_LONG).show()
                PermissionHelper.openAccessibilitySettings(this)
            }
            MissingPermission.SCREEN_CAPTURE -> {
                val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
                screenCaptureLauncher.launch(mpm.createScreenCaptureIntent())
            }
        }
    }

    private fun launchAndroidVoicePrompt() {
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault())
            putExtra(RecognizerIntent.EXTRA_PROMPT, "Tell NectaGlide what to do...")
        }
        runCatching { voicePromptLauncher.launch(intent) }
            .onFailure { Toast.makeText(this, "Speech recognizer not available on device", Toast.LENGTH_SHORT).show() }
    }
}
