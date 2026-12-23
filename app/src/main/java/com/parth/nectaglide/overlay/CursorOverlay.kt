package com.parth.nectaglide.overlay

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.animation.AccelerateDecelerateInterpolator
import android.view.animation.DecelerateInterpolator
import com.parth.nectaglide.data.CursorStyle
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

class CursorOverlay(private val context: Context) {

    private val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val mainHandler = Handler(Looper.getMainLooper())
    private var canvasView: CursorCanvasView? = null
    private var isShown = false

    @Volatile
    var cursorStyle: CursorStyle = CursorStyle.CYBER_NEON

    @Volatile
    var trailEnabled: Boolean = true

    fun show() {
        mainHandler.post {
            if (isShown) return@post
            val view = CursorCanvasView(context)
            val params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    layoutInDisplayCutoutMode =
                        WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                }
            }
            runCatching {
                wm.addView(view, params)
                canvasView = view
                isShown = true
            }
        }
    }

    fun hide() {
        mainHandler.post {
            if (!isShown) return@post
            canvasView?.stopAnimations()
            runCatching { canvasView?.let { wm.removeView(it) } }
            canvasView = null
            isShown = false
        }
    }

    suspend fun glideAndClick(
        targetX: Float,
        targetY: Float,
        badge: String,
        onAtTarget: () -> Unit
    ) {
        show()
        suspendCancellableCoroutine<Unit> { cont ->
            mainHandler.post {
                val view = canvasView
                if (view == null) {
                    onAtTarget()
                    if (cont.isActive) cont.resume(Unit)
                    return@post
                }
                view.animateMoveTo(targetX, targetY, badge, 400L) {
                    view.triggerClickRipple()
                    onAtTarget()
                    mainHandler.postDelayed({
                        if (cont.isActive) cont.resume(Unit)
                    }, 220L)
                }
            }
        }
    }

    suspend fun glideLongPress(
        targetX: Float,
        targetY: Float,
        durationMs: Long,
        badge: String,
        onAtTarget: () -> Unit
    ) {
        show()
        suspendCancellableCoroutine<Unit> { cont ->
            mainHandler.post {
                val view = canvasView
                if (view == null) {
                    onAtTarget()
                    if (cont.isActive) cont.resume(Unit)
                    return@post
                }
                view.animateMoveTo(targetX, targetY, badge, 360L) {
                    view.triggerClickRipple()
                    onAtTarget()
                    mainHandler.postDelayed({
                        if (cont.isActive) cont.resume(Unit)
                    }, durationMs.coerceIn(450L, 1800L))
                }
            }
        }
    }

    suspend fun glideSwipe(
        x1: Float,
        y1: Float,
        x2: Float,
        y2: Float,
        badge: String,
        onStartSwipe: () -> Unit
    ) {
        show()
        suspendCancellableCoroutine<Unit> { cont ->
            mainHandler.post {
                val view = canvasView
                if (view == null) {
                    onStartSwipe()
                    if (cont.isActive) cont.resume(Unit)
                    return@post
                }
                view.animateMoveTo(x1, y1, badge, 260L) {
                    view.triggerClickRipple()
                    onStartSwipe()
                    view.animateMoveTo(x2, y2, badge, 480L) {
                        if (cont.isActive) cont.resume(Unit)
                    }
                }
            }
        }
    }

    /** Learn / Guide Mode pulsing halo + arrow for tap targets. */
    fun showGuideTarget(x: Float, y: Float, tooltip: String) {
        show()
        mainHandler.post {
            canvasView?.setGuideTarget(x, y, tooltip)
        }
    }

    /** Dedicated directional swipe ribbon for Learn / Guide Mode scrolling/swiping. */
    fun showGuideScroll(x1: Float, y1: Float, x2: Float, y2: Float, tooltip: String) {
        show()
        mainHandler.post {
            canvasView?.setGuideScroll(x1, y1, x2, y2, tooltip)
        }
    }

    fun clearGuideTarget() {
        mainHandler.post {
            canvasView?.clearGuideTarget()
        }
    }

    fun updateBadgeOnly(badge: String) {
        mainHandler.post {
            canvasView?.setBadge(badge)
        }
    }

    private inner class CursorCanvasView(ctx: Context) : View(ctx) {

        private var curX = resources.displayMetrics.widthPixels * 0.5f
        private var curY = resources.displayMetrics.heightPixels * 0.45f
        private var cursorVisible = false
        private var badgeText = ""

        private val trailPoints = ArrayDeque<Pair<Float, Float>>(18)
        private val winLoc = IntArray(2)

        private var rippleProgress = 0f
        private var rippleActive = false

        private var guideActive = false
        private var guideIsScroll = false
        private var guideX = 0f
        private var guideY = 0f
        private var guideX2 = 0f
        private var guideY2 = 0f
        private var guideTooltip = ""
        private var guidePulse = 0f

        private var moveAnimator: ValueAnimator? = null
        private var rippleAnimator: ValueAnimator? = null
        private var guideAnimator: ValueAnimator? = null

        private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#00F0FF")
            style = Paint.Style.FILL
        }
        private val corePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.FILL
        }
        private val accentStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#00F0FF")
            style = Paint.Style.STROKE
            strokeWidth = 5f
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        private val purpleStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#A855F7")
            style = Paint.Style.STROKE
            strokeWidth = 6f
            strokeCap = Paint.Cap.ROUND
        }
        private val ripplePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#00F0FF")
            style = Paint.Style.STROKE
            strokeWidth = 6f
        }
        private val guideFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#3300F0FF")
            style = Paint.Style.FILL
        }
        private val guideStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#00F0FF")
            style = Paint.Style.STROKE
            strokeWidth = 7f
            strokeCap = Paint.Cap.ROUND
        }
        private val badgeBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#E60B1020")
            style = Paint.Style.FILL
        }
        private val badgeBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#CC00F0FF")
            style = Paint.Style.STROKE
            strokeWidth = 2.5f
        }
        private val badgeTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 34f
            isFakeBoldText = true
        }
        private val cursorPath = Path()
        private val innerPath = Path()
        private val badgeRect = RectF()

        private fun toLocalX(rawX: Float): Float = rawX - winLoc[0]
        private fun toLocalY(rawY: Float): Float = rawY - winLoc[1]

        fun setBadge(text: String) {
            badgeText = text.take(36)
            invalidate()
        }

        fun animateMoveTo(
            tx: Float,
            ty: Float,
            badge: String,
            durationMs: Long,
            onComplete: () -> Unit
        ) {
            guideActive = false
            guideAnimator?.cancel()
            cursorVisible = true
            badgeText = badge.take(36)

            val sx = curX
            val sy = curY
            val midX = (sx + tx) / 2f + (ty - sy) * 0.08f
            val midY = (sy + ty) / 2f - (tx - sx) * 0.08f

            moveAnimator?.cancel()
            moveAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = durationMs
                interpolator = AccelerateDecelerateInterpolator()
                addUpdateListener { anim ->
                    val t = anim.animatedValue as Float
                    val inv = 1f - t
                    curX = inv * inv * sx + 2f * inv * t * midX + t * t * tx
                    curY = inv * inv * sy + 2f * inv * t * midY + t * t * ty

                    if (trailEnabled) {
                        if (trailPoints.size >= 16) trailPoints.removeFirst()
                        trailPoints.addLast(curX to curY)
                    } else {
                        trailPoints.clear()
                    }
                    invalidate()
                }
                addListener(object : AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: Animator) {
                        curX = tx
                        curY = ty
                        invalidate()
                        onComplete()
                    }
                })
                start()
            }
        }

        fun triggerClickRipple() {
            rippleActive = true
            rippleAnimator?.cancel()
            rippleAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 420L
                interpolator = DecelerateInterpolator()
                addUpdateListener {
                    rippleProgress = it.animatedValue as Float
                    invalidate()
                }
                addListener(object : AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: Animator) {
                        rippleActive = false
                        invalidate()
                    }
                })
                start()
            }
        }

        fun setGuideTarget(x: Float, y: Float, tooltip: String) {
            cursorVisible = false
            trailPoints.clear()
            guideActive = true
            guideIsScroll = false
            guideX = x
            guideY = y
            guideTooltip = tooltip.take(54)

            startGuideAnimator()
        }

        fun setGuideScroll(x1: Float, y1: Float, x2: Float, y2: Float, tooltip: String) {
            cursorVisible = false
            trailPoints.clear()
            guideActive = true
            guideIsScroll = true
            guideX = x1
            guideY = y1
            guideX2 = x2
            guideY2 = y2
            guideTooltip = tooltip.take(54)

            startGuideAnimator()
        }

        private fun startGuideAnimator() {
            guideAnimator?.cancel()
            guideAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 1200L
                repeatCount = ValueAnimator.INFINITE
                repeatMode = ValueAnimator.RESTART
                addUpdateListener {
                    guidePulse = it.animatedValue as Float
                    invalidate()
                }
                start()
            }
        }

        fun clearGuideTarget() {
            guideActive = false
            guideAnimator?.cancel()
            invalidate()
        }

        fun stopAnimations() {
            moveAnimator?.cancel()
            rippleAnimator?.cancel()
            guideAnimator?.cancel()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            getLocationOnScreen(winLoc)

            if (guideActive) {
                if (guideIsScroll) {
                    drawGuideScrollOverlay(
                        canvas,
                        toLocalX(guideX), toLocalY(guideY),
                        toLocalX(guideX2), toLocalY(guideY2)
                    )
                } else {
                    drawGuideOverlay(canvas, toLocalX(guideX), toLocalY(guideY))
                }
                return
            }

            if (!cursorVisible) return

            val lx = toLocalX(curX)
            val ly = toLocalY(curY)

            if (trailEnabled && trailPoints.size > 1) {
                val total = trailPoints.size
                for (i in 1 until total) {
                    val ratio = i.toFloat() / total
                    val p0 = trailPoints[i - 1]
                    val p1 = trailPoints[i]
                    purpleStroke.alpha = (ratio * 185).toInt()
                    purpleStroke.strokeWidth = 3f + ratio * 11f
                    canvas.drawLine(
                        toLocalX(p0.first), toLocalY(p0.second),
                        toLocalX(p1.first), toLocalY(p1.second),
                        purpleStroke
                    )
                }
            }

            if (rippleActive) {
                val radius1 = 18f + rippleProgress * 92f
                val alpha1 = ((1f - rippleProgress) * 240).toInt().coerceIn(0, 255)
                ripplePaint.color = Color.parseColor("#00F0FF")
                ripplePaint.alpha = alpha1
                ripplePaint.strokeWidth = 7f * (1f - rippleProgress * 0.5f)
                canvas.drawCircle(lx, ly, radius1, ripplePaint)

                val radius2 = 10f + rippleProgress * 56f
                ripplePaint.color = Color.parseColor("#A855F7")
                ripplePaint.alpha = alpha1
                canvas.drawCircle(lx, ly, radius2, ripplePaint)
            }

            when (cursorStyle) {
                CursorStyle.CYBER_NEON -> drawCyberNeonBlade(canvas, lx, ly)
                CursorStyle.STEALTH_DOT -> drawStealthDot(canvas, lx, ly)
                CursorStyle.CROSSHAIR -> drawTacticalCrosshair(canvas, lx, ly)
            }

            if (badgeText.isNotBlank()) {
                drawTooltipBubble(canvas, lx + 46f, ly + 58f, badgeText)
            }
        }

        private fun drawCyberNeonBlade(canvas: Canvas, x: Float, y: Float) {
            glowPaint.color = Color.parseColor("#5500F0FF")
            canvas.drawCircle(x, y, 22f, glowPaint)

            cursorPath.reset()
            cursorPath.moveTo(x, y)
            cursorPath.lineTo(x + 56f, y + 32f)
            cursorPath.lineTo(x + 30f, y + 40f)
            cursorPath.lineTo(x + 44f, y + 66f)
            cursorPath.lineTo(x + 32f, y + 72f)
            cursorPath.lineTo(x + 19f, y + 46f)
            cursorPath.lineTo(x + 4f, y + 62f)
            cursorPath.close()

            glowPaint.color = Color.parseColor("#00F0FF")
            canvas.drawPath(cursorPath, glowPaint)

            innerPath.reset()
            innerPath.moveTo(x + 5f, y + 7f)
            innerPath.lineTo(x + 41f, y + 29f)
            innerPath.lineTo(x + 23f, y + 35f)
            innerPath.lineTo(x + 9f, y + 49f)
            innerPath.close()
            canvas.drawPath(innerPath, corePaint)

            accentStroke.color = Color.parseColor("#A855F7")
            accentStroke.strokeWidth = 3f
            canvas.drawPath(cursorPath, accentStroke)
        }

        private fun drawStealthDot(canvas: Canvas, x: Float, y: Float) {
            glowPaint.color = Color.parseColor("#4400F0FF")
            canvas.drawCircle(x, y, 32f, glowPaint)
            glowPaint.color = Color.parseColor("#00F0FF")
            canvas.drawCircle(x, y, 16f, glowPaint)
            canvas.drawCircle(x, y, 7f, corePaint)
            accentStroke.color = Color.parseColor("#A855F7")
            accentStroke.strokeWidth = 3.5f
            canvas.drawCircle(x, y, 22f, accentStroke)
        }

        private fun drawTacticalCrosshair(canvas: Canvas, x: Float, y: Float) {
            accentStroke.color = Color.parseColor("#00F0FF")
            accentStroke.strokeWidth = 4f
            canvas.drawCircle(x, y, 26f, accentStroke)
            canvas.drawLine(x - 38f, y, x - 14f, y, accentStroke)
            canvas.drawLine(x + 14f, y, x + 38f, y, accentStroke)
            canvas.drawLine(x, y - 38f, x, y - 14f, accentStroke)
            canvas.drawLine(x, y + 14f, x, y + 38f, accentStroke)
            glowPaint.color = Color.parseColor("#FF2E63")
            canvas.drawCircle(x, y, 6f, glowPaint)
        }

        private fun drawGuideOverlay(canvas: Canvas, gx: Float, gy: Float) {
            val outerR = 46f + guidePulse * 68f
            guideStrokePaint.alpha = ((1f - guidePulse) * 240).toInt().coerceIn(0, 255)
            guideStrokePaint.strokeWidth = 7f
            canvas.drawCircle(gx, gy, outerR, guideStrokePaint)

            canvas.drawCircle(gx, gy, 44f, guideFillPaint)
            guideStrokePaint.alpha = 255
            guideStrokePaint.strokeWidth = 6f
            canvas.drawCircle(gx, gy, 44f, guideStrokePaint)

            val bounce = (sin(guidePulse * 2.0 * PI) * 14.0).toFloat()
            val arrowTipY = gy - 56f - bounce
            val arrowPath = Path().apply {
                moveTo(gx, arrowTipY)
                lineTo(gx - 24f, arrowTipY - 34f)
                lineTo(gx - 9f, arrowTipY - 34f)
                lineTo(gx - 9f, arrowTipY - 72f)
                lineTo(gx + 9f, arrowTipY - 72f)
                lineTo(gx + 9f, arrowTipY - 34f)
                lineTo(gx + 24f, arrowTipY - 34f)
                close()
            }
            glowPaint.color = Color.parseColor("#00F0FF")
            canvas.drawPath(arrowPath, glowPaint)

            if (guideTooltip.isNotBlank()) {
                val bubbleY = if (gy > height * 0.25f) gy - 190f else gy + 86f
                drawTooltipBubble(canvas, gx, bubbleY, "TAP HERE: $guideTooltip", centered = true)
            }
        }

        private fun drawGuideScrollOverlay(canvas: Canvas, x1: Float, y1: Float, x2: Float, y2: Float) {
            // Faint track ribbon
            guideStrokePaint.color = Color.parseColor("#6600F0FF")
            guideStrokePaint.strokeWidth = 26f
            canvas.drawLine(x1, y1, x2, y2, guideStrokePaint)

            // Animated sliding orb along path
            val ox = x1 + (x2 - x1) * guidePulse
            val oy = y1 + (y2 - y1) * guidePulse
            glowPaint.color = Color.parseColor("#AA00F0FF")
            canvas.drawCircle(ox, oy, 30f, glowPaint)
            canvas.drawCircle(ox, oy, 14f, corePaint)

            // Arrowhead at destination (x2, y2)
            val angle = atan2((y2 - y1).toDouble(), (x2 - x1).toDouble())
            val headLen = 36f
            val a1 = angle + Math.toRadians(150.0)
            val a2 = angle - Math.toRadians(150.0)
            guideStrokePaint.color = Color.parseColor("#00F0FF")
            guideStrokePaint.strokeWidth = 9f
            canvas.drawLine(x2, y2, x2 + (cos(a1) * headLen).toFloat(), y2 + (sin(a1) * headLen).toFloat(), guideStrokePaint)
            canvas.drawLine(x2, y2, x2 + (cos(a2) * headLen).toFloat(), y2 + (sin(a2) * headLen).toFloat(), guideStrokePaint)

            if (guideTooltip.isNotBlank()) {
                val midX = (x1 + x2) / 2f
                val midY = ((y1 + y2) / 2f) - 110f
                drawTooltipBubble(canvas, midX, midY, "SWIPE: $guideTooltip", centered = true)
            }
        }

        private fun drawTooltipBubble(
            canvas: Canvas,
            anchorX: Float,
            anchorY: Float,
            text: String,
            centered: Boolean = false
        ) {
            val padX = 24f
            val padY = 16f
            val textW = badgeTextPaint.measureText(text)
            val boxW = textW + padX * 2
            val boxH = 44f + padY * 2

            var left = if (centered) anchorX - boxW / 2f else anchorX
            var top = anchorY
            left = left.coerceIn(18f, (width - boxW - 18f).coerceAtLeast(18f))
            top = top.coerceIn(90f, (height - boxH - 40f).coerceAtLeast(90f))

            badgeRect.set(left, top, left + boxW, top + boxH)
            canvas.drawRoundRect(badgeRect, 24f, 24f, badgeBgPaint)
            canvas.drawRoundRect(badgeRect, 24f, 24f, badgeBorderPaint)
            canvas.drawText(text, left + padX, top + padY + 33f, badgeTextPaint)
        }
    }
}
