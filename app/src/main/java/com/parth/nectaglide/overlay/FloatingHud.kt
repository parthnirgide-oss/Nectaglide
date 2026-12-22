package com.parth.nectaglide.overlay

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import com.parth.nectaglide.data.AgentRunState
import com.parth.nectaglide.data.AgentUiState
import com.parth.nectaglide.data.PendingConfirmation
import kotlin.math.abs

/**
 * Draggable dark-neon floating mini-HUD pill (Active Model, Step Status, Pause/Resume, Red STOP)
 * with collapsible edge-bubble mode AND an on-screen Sensitive Action Confirmation modal.
 */
class FloatingHud(
    private val context: Context,
    private val onPauseToggle: () -> Unit,
    private val onEmergencyStop: () -> Unit
) {

    private val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val mainHandler = Handler(Looper.getMainLooper())
    private val density = context.resources.displayMetrics.density

    private var hudRoot: LinearLayout? = null
    private var hudParams: WindowManager.LayoutParams? = null
    private var dotView: View? = null
    private var modelTextView: TextView? = null
    private var statusTextView: TextView? = null
    private var pauseBtn: TextView? = null
    private var expandedGroup: LinearLayout? = null
    private var collapsed = false
    private var hudVisible = false

    private var confirmRoot: LinearLayout? = null

    private fun dp(v: Int): Int = (v * density).toInt()

    @SuppressLint("ClickableViewAccessibility")
    fun show() {
        mainHandler.post {
            if (hudVisible) return@post

            val container = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(12), dp(8), dp(10), dp(8))
                background = GradientDrawable().apply {
                    setColor(Color.parseColor("#EB0B1020"))
                    cornerRadius = dp(28).toFloat()
                    setStroke(dp(1), Color.parseColor("#9900F0FF"))
                }
                elevation = dp(10).toFloat()
            }

            // Pulse dot (tap to collapse/expand pill)
            val dot = View(context).apply {
                layoutParams = LinearLayout.LayoutParams(dp(12), dp(12)).apply {
                    marginEnd = dp(8)
                }
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(Color.parseColor("#00F0FF"))
                }
            }
            dotView = dot

            // Text stack (Model + current step)
            val infoCol = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(dp(155), LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                    marginEnd = dp(8)
                }
            }

            val modelTv = TextView(context).apply {
                text = "NectaGlide • Auto"
                setTextColor(Color.parseColor("#00F0FF"))
                textSize = 11f
                typeface = Typeface.DEFAULT_BOLD
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }
            modelTextView = modelTv

            val statusTv = TextView(context).apply {
                text = "Starting..."
                setTextColor(Color.WHITE)
                textSize = 12f
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }
            statusTextView = statusTv

            infoCol.addView(modelTv)
            infoCol.addView(statusTv)

            // Pause / Resume button
            val pause = TextView(context).apply {
                text = "PAUSE"
                setTextColor(Color.parseColor("#FFE066"))
                textSize = 11f
                typeface = Typeface.DEFAULT_BOLD
                setPadding(dp(10), dp(6), dp(10), dp(6))
                background = GradientDrawable().apply {
                    setColor(Color.parseColor("#33FFE066"))
                    cornerRadius = dp(16).toFloat()
                    setStroke(dp(1), Color.parseColor("#88FFE066"))
                }
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = dp(6) }
                setOnClickListener { onPauseToggle() }
            }
            pauseBtn = pause

            // Bright Red Emergency STOP button
            val stop = TextView(context).apply {
                text = "STOP"
                setTextColor(Color.WHITE)
                textSize = 11f
                typeface = Typeface.DEFAULT_BOLD
                setPadding(dp(11), dp(6), dp(11), dp(6))
                background = GradientDrawable().apply {
                    setColor(Color.parseColor("#E51A3C"))
                    cornerRadius = dp(16).toFloat()
                }
                setOnClickListener { onEmergencyStop() }
            }

            val group = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                addView(infoCol)
                addView(pause)
                addView(stop)
            }
            expandedGroup = group

            container.addView(dot)
            container.addView(group)

            val params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                x = dp(14)
                y = dp(76)
            }

            // Drag & tap-to-collapse handler on the pill container
            var initX = 0
            var initY = 0
            var touchX = 0f
            var touchY = 0f
            var moved = false

            container.setOnTouchListener { _, event ->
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
                        val dy = (event.rawY - touchY).toInt()
                        if (abs(dx) > 6 || abs(dy) > 6) {
                            moved = true
                            params.x = initX + dx
                            params.y = initY + dy
                            runCatching { wm.updateViewLayout(container, params) }
                        }
                        true
                    }
                    MotionEvent.ACTION_UP -> {
                        if (!moved) {
                            collapsed = !collapsed
                            group.visibility = if (collapsed) View.GONE else View.VISIBLE
                        }
                        true
                    }
                    else -> false
                }
            }

            runCatching {
                wm.addView(container, params)
                hudRoot = container
                hudParams = params
                hudVisible = true
            }
        }
    }

    fun update(state: AgentUiState) {
        mainHandler.post {
            if (!hudVisible) return@post
            modelTextView?.text = "${state.activeMode.label.substringBefore(' ')} •${state.activeModel}"
            statusTextView?.text = state.statusText

            val isPaused = state.runState == AgentRunState.PAUSED
            pauseBtn?.text = if (isPaused) "RESUME" else "PAUSE"

            val dotColor = when (state.runState) {
                AgentRunState.RUNNING -> "#00F0FF"
                AgentRunState.PAUSED -> "#FFE066"
                AgentRunState.WAITING_USER -> "#A855F7"
                AgentRunState.ERROR -> "#FF2E63"
                AgentRunState.IDLE -> "#64748B"
            }
            (dotView?.background as? GradientDrawable)?.setColor(Color.parseColor(dotColor))
        }
    }

    fun showConfirmation(pending: PendingConfirmation) {
        mainHandler.post {
            dismissConfirmationInternal()

            val card = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(20), dp(18), dp(20), dp(18))
                background = GradientDrawable().apply {
                    setColor(Color.parseColor("#F50D1326"))
                    cornerRadius = dp(20).toFloat()
                    setStroke(dp(2), Color.parseColor("#FF2E63"))
                }
                elevation = dp(16).toFloat()
            }

            val title = TextView(context).apply {
                text = "Sensitive Action Check"
                setTextColor(Color.parseColor("#FF5C7A"))
                textSize = 16f
                typeface = Typeface.DEFAULT_BOLD
            }

            val body = TextView(context).apply {
                text = pending.description
                setTextColor(Color.WHITE)
                textSize = 14f
                setPadding(0, dp(8), 0, dp(16))
            }

            val btnRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.END
            }

            val denyBtn = TextView(context).apply {
                text = "CANCEL"
                setTextColor(Color.parseColor("#CBD5E1"))
                textSize = 13f
                typeface = Typeface.DEFAULT_BOLD
                setPadding(dp(16), dp(10), dp(16), dp(10))
                background = GradientDrawable().apply {
                    setColor(Color.parseColor("#243047"))
                    cornerRadius = dp(12).toFloat()
                }
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = dp(10) }
                setOnClickListener {
                    dismissConfirmationInternal()
                    pending.onDecision(false)
                }
            }

            val allowBtn = TextView(context).apply {
                text = "ALLOW ACTION"
                setTextColor(Color.parseColor("#070A12"))
                textSize = 13f
                typeface = Typeface.DEFAULT_BOLD
                setPadding(dp(16), dp(10), dp(16), dp(10))
                background = GradientDrawable().apply {
                    setColor(Color.parseColor("#00F0FF"))
                    cornerRadius = dp(12).toFloat()
                }
                setOnClickListener {
                    dismissConfirmationInternal()
                    pending.onDecision(true)
                }
            }

            btnRow.addView(denyBtn)
            btnRow.addView(allowBtn)
            card.addView(title)
            card.addView(body)
            card.addView(btnRow)

            val params = WindowManager.LayoutParams(
                (context.resources.displayMetrics.widthPixels * 0.88f).toInt(),
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_DIM_BEHIND,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.CENTER
                dimAmount = 0.45f
            }

            runCatching {
                wm.addView(card, params)
                confirmRoot = card
            }
        }
    }

    fun dismissConfirmation() {
        mainHandler.post { dismissConfirmationInternal() }
    }

    private fun dismissConfirmationInternal() {
        runCatching { confirmRoot?.let { wm.removeView(it) } }
        confirmRoot = null
    }

    fun hide() {
        mainHandler.post {
            dismissConfirmationInternal()
            if (!hudVisible) return@post
            runCatching { hudRoot?.let { wm.removeView(it) } }
            hudRoot = null
            hudVisible = false
            collapsed = false
        }
    }
}
