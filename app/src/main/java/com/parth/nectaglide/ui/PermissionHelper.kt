package com.parth.nectaglide.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.ContextCompat
import com.parth.nectaglide.core.ActionAccessibilityService
import com.parth.nectaglide.core.ScreenCaptureService

data class PermissionStatus(
    val notifications: Boolean,
    val microphone: Boolean,
    val overlay: Boolean,
    val accessibility: Boolean,
    val screenCapture: Boolean
) {
    val allCoreReady: Boolean
        get() = overlay && accessibility && screenCapture

    val allReady: Boolean
        get() = notifications && microphone && overlay && accessibility && screenCapture
}

enum class MissingPermission {
    NOTIFICATIONS,
    MICROPHONE,
    OVERLAY,
    ACCESSIBILITY,
    SCREEN_CAPTURE
}

object PermissionHelper {

    const val AI_STUDIO_KEY_URL = "https://aistudio.google.com/api-keys"
    const val PARTH_PORTFOLIO_URL = "https://basicportfolio1parthnirgide.netlify.app/"
    const val PARTH_CONTACT_URL = "https://contactmeparthnirgide.netlify.app/"

    fun getStatus(context: Context): PermissionStatus {
        val notifOk = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        } else true

        val micOk = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED

        val overlayOk = Settings.canDrawOverlays(context)
        val accessOk = isAccessibilityEnabled(context)
        val captureOk = ScreenCaptureService.isRunningFlow.value

        return PermissionStatus(
            notifications = notifOk,
            microphone = micOk,
            overlay = overlayOk,
            accessibility = accessOk,
            screenCapture = captureOk
        )
    }

    fun nextMissing(status: PermissionStatus): MissingPermission? = when {
        !status.notifications -> MissingPermission.NOTIFICATIONS
        !status.microphone -> MissingPermission.MICROPHONE
        !status.overlay -> MissingPermission.OVERLAY
        !status.accessibility -> MissingPermission.ACCESSIBILITY
        !status.screenCapture -> MissingPermission.SCREEN_CAPTURE
        else -> null
    }

    fun isAccessibilityEnabled(context: Context): Boolean {
        if (ActionAccessibilityService.isConnectedFlow.value) return true
        val enabled = Settings.Secure.getString(
            context.contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        ) ?: return false
        return enabled.contains(context.packageName) &&
            enabled.contains(ActionAccessibilityService::class.java.simpleName)
    }

    fun openOverlaySettings(context: Context) {
        val intent = Intent(
            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            Uri.parse("package:${context.packageName}")
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
    }

    fun openAccessibilitySettings(context: Context) {
        val intent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
    }

    /** Direct jump to App Info so Android 13+ users can tap (⋮) -> Allow restricted settings. */
    fun openAppInfoSettings(context: Context) {
        val intent = Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.parse("package:${context.packageName}")
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
    }

    fun openUrl(context: Context, url: String) {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { context.startActivity(intent) }
    }
}
