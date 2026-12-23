package com.parth.nectaglide.overlay

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import com.parth.nectaglide.data.AgentRunState
import com.parth.nectaglide.data.AgentUiState
import com.parth.nectaglide.data.PendingConfirmation
import kotlin.math.abs

/**
 * Draggable Floating HUD anchored near the bottom-left edge so it stays clear of
 * top app bars (YouTube Search, back buttons) and supports temporary invisibility
 * strictly during screenshot capture so Gemini never sees or taps its own overlay.
 */
class FloatingHud(
    private val context: Context,
    private val onPauseToggle: () -> Unit,
    private val onEmergencyStop: () -> Unit
) {

    private val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val mainHandler = Handler(Looper.getMainLooper())

    private var hudView: LinearLayout? = null
    private var hudParams: WindowManager.LayoutParams? = null
    private var statusTv: TextView? = null
    private var metaTv: TextView? = null
    private var pauseBtn: Button? = null
    private var isShown = false

    private var confirmView: LinearLayout? = null

    private fun dp(value: Int): Int = (value * context.resources.displayMetrics.density).toInt()

    @SuppressLint("ClickableViewAccessibility")
    fun show() {
        mainHandler.post {
            if (isShown) return@post

            val root = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(12), dp(8), dp(10), dp(8))
                background = GradientDrawable().apply {
                    setColor(Color.parseColor("#E60B1020"))
                    cornerRadius = dp(24).toFloat()
                    setStroke(dp(1), Color.parseColor("#AA00F0FF"))
                }
                elevation = 16f
            }

            val infoCol = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(dp(168), LinearLayout.LayoutParams.WRAP_CONTENT)
            }

            metaTv = TextView(context).apply {
                text = "NectaGlide • Auto"
                setTextColor(Color.parseColor("#00F0FF"))
                textSize = 10.5f
                isSingleLine = true
            }
            statusTv = TextView(context).apply {
                text = "Ready"
                setTextColor(Color.WHITE)
                textSize = 12f
                isSingleLine = true
            }
            infoCol.addView(metaTv)
            infoCol.addView(statusTv)

            pauseBtn = Button(context).apply {
                text = "PAUSE"
                textSize = 10f
                setTextColor(Color.parseColor("#0B1020"))
                setPadding(dp(10), dp(2), dp(10), dp(2))
                background = GradientDrawable().apply {
                    setColor(Color.parseColor("#00F0FF"))
                    cornerRadius = dp(14).toFloat()
                }
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    dp(32)
                ).apply { marginStart = dp(8) }
                setOnClickListener { onPauseToggle() }
            }

            val stopBtn = Button(context).apply {
                text = "STOP"
                textSize = 10f
                setTextColor(Color.WHITE)
                setPadding(dp(10), dp(2), dp(10), dp(2))
                background = GradientDrawable().apply {
                    setColor(Color.parseColor("#FF2E63"))
                    cornerRadius = dp(14).toFloat()
                }
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    dp(32)
                ).apply { marginStart = dp(6) }
                setOnClickListener { onEmergencyStop() }
            }

            root.addView(infoCol)
            root.addView(pauseBtn)
            root.addView(stopBtn)

            val params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.BOTTOM or Gravity.START
                x = dp(14)
                y = dp(78) // Sits safely above the 3-button nav bar and away from top search bars
            }

            var initX = 0
            var initY = 0
            var touchX = 0f
            var touchY = 0f
            var moved = false

            root.setOnTouchListener { _, event ->
                when (event.action) {
                    MotionEvent.ACTION_DOWN -> {
                        initX = params.x
                        initY = params.y
                        touchX = event.rawX
                        touchY = event.rawY
                        moved = false
                        true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val dx = (event.rawX - touchX).toInt()
                        val dy = (touchY - event.rawY).toInt()
                        if (abs(dx) > 6 || abs(dy) > 6) moved = true
                        params.x = initX + dx
                        params.y = initY + dy
                        runCatching { wm.updateViewLayout(root, params) }
                        true
                    }
                    else -> moved
                }
            }

            runCatching {
                wm.addView(root, params)
                hudView = root
                hudParams = params
                isShown = true
            }
        }
    }

    /** Temporarily hides the HUD during screenshot capture so Gemini never sees/taps it. */
    fun setTemporarilyHidden(hidden: Boolean) {
        mainHandler.post {
            hudView?.visibility = if (hidden) View.INVISIBLE else View.VISIBLE
        }
    }

    fun update(state: AgentUiState) {
        mainHandler.post {
            val isPaused = state.runState == AgentRunState.PAUSED
            metaTv?.text = if (isPaused) "PAUSED • ${state.activeMode.label}" else "${state.activeMode.label} • ${state.activeModel}"
            metaTv?.setTextColor(Color.parseColor(if (isPaused) "#FBBF24" else "#00F0FF"))
            statusTv?.text = state.statusText
            pauseBtn?.text = if (isPaused) "RESUME" else "PAUSE"
            pauseBtn?.background = GradientDrawable().apply {
                setColor(Color.parseColor(if (isPaused) "#FBBF24" else "#00F0FF"))
                cornerRadius = dp(14).toFloat()
            }
        }
    }

    fun showConfirmation(pending: PendingConfirmation) {
        mainHandler.post {
            dismissConfirmation()

            val card = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(20), dp(18), dp(20), dp(18))
                background = GradientDrawable().apply {
                    setColor(Color.parseColor("#F50B1020"))
                    cornerRadius = dp(20).toFloat()
                    setStroke(dp(2), Color.parseColor("#FF2E63"))
                }
                elevation = 24f
            }

            val title = TextView(context).apply {
                text = "Confirm Sensitive Action"
                setTextColor(Color.parseColor("#FF2E63"))
                textSize = 16f
                paint.isFakeBoldText = true
            }
            val desc = TextView(context).apply {
                text = pending.description
                setTextColor(Color.WHITE)
                textSize = 13.5f
                setPadding(0, dp(8), 0, dp(14))
            }

            val btnRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.END
            }
            val cancelBtn = Button(context).apply {
                text = "Cancel"
                setTextColor(Color.WHITE)
                background = GradientDrawable().apply {
                    setColor(Color.parseColor("#33FFFFFF"))
                    cornerRadius = dp(12).toFloat()
                }
                setOnClickListener {
                    dismissConfirmation()
                    pending.onDecision(false)
                }
            }
            val allowBtn = Button(context).apply {
                text = "Allow Once"
                setTextColor(Color.parseColor("#0B1020"))
                background = GradientDrawable().apply {
                    setColor(Color.parseColor("#00F0FF"))
                    cornerRadius = dp(12).toFloat()
                }
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { marginStart = dp(10) }
                setOnClickListener {
                    dismissConfirmation()
                    pending.onDecision(true)
                }
            }
            btnRow.addView(cancelBtn)
            btnRow.addView(allowBtn)

            card.addView(title)
            card.addView(desc)
            card.addView(btnRow)

            val params = WindowManager.LayoutParams(
                (context.resources.displayMetrics.widthPixels * 0.88f).toInt(),
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.CENTER
            }

            runCatching {
                wm.addView(card, params)
                confirmView = card
            }
        }
    }

    fun dismissConfirmation() {
        mainHandler.post {
            confirmView?.let { runCatching { wm.removeView(it) } }
            confirmView = null
        }
    }

    fun hide() {
        mainHandler.post {
            dismissConfirmation()
            if (!isShown) return@post
            runCatching { hudView?.let { wm.removeView(it) } }
            hudView = null
            isShown = false
        }
    }
}
