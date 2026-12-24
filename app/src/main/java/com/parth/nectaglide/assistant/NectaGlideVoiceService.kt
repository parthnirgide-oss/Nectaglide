package com.parth.nectaglide.assistant

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.service.voice.VoiceInteractionService
import android.service.voice.VoiceInteractionSession
import android.service.voice.VoiceInteractionSessionService
import android.widget.Toast
import com.parth.nectaglide.MainActivity
import com.parth.nectaglide.core.AgentEngine
import com.parth.nectaglide.core.ScreenCaptureService

class NectaGlideVoiceService : VoiceInteractionService()

class NectaGlideVoiceSessionService : VoiceInteractionSessionService() {
    override fun onNewSession(args: Bundle?): VoiceInteractionSession {
        return NectaGlideVoiceSession(this)
    }
}

class NectaGlideVoiceSession(context: Context) : VoiceInteractionSession(context) {
    override fun onShow(args: Bundle?, showFlags: Int) {
        super.onShow(args, showFlags)

        val engine = AgentEngine.getInstance(context)
        if (ScreenCaptureService.isRunningFlow.value) {
            // MediaProjection already active: launch Skydive Live immediately
            engine.startSkydiveLive()
            finish()
        } else {
            // Screen Capture not started yet: open NectaGlide so user can tap "Start" once
            Toast.makeText(context, "Grant Screen Capture once to start Skydive Live", Toast.LENGTH_SHORT).show()
            val launchIntent = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
                putExtra("auto_start_skydive", true)
            }
            context.startActivity(launchIntent)
            finish()
        }
    }
}
