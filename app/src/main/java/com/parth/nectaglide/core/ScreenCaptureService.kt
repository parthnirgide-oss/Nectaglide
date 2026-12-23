package com.parth.nectaglide.core

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.util.DisplayMetrics
import android.view.WindowManager
import androidx.core.app.NotificationCompat
import com.parth.nectaglide.R
import com.parth.nectaglide.data.UiElementNode
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.ByteArrayOutputStream

class ScreenCaptureService : Service() {

    companion object {
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_DATA = "data"
        private const val CHANNEL_ID = "nectaglide_capture"
        private const val NOTIF_ID = 707

        @Volatile
        var instance: ScreenCaptureService? = null
            private set

        private val _isRunning = MutableStateFlow(false)
        val isRunningFlow: StateFlow<Boolean> = _isRunning.asStateFlow()
    }

    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var handlerThread: HandlerThread? = null
    private var handler: Handler? = null

    private var fullScreenWidth = 1080
    private var fullScreenHeight = 2400
    private var captureWidth = 900
    private var captureHeight = 2000

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        instance = this
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val notification = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIF_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            )
        } else {
            startForeground(NOTIF_ID, notification)
        }

        val resultCode = intent?.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
            ?: Activity.RESULT_CANCELED
        @Suppress("DEPRECATION")
        val data: Intent? = intent?.getParcelableExtra(EXTRA_DATA)

        if (resultCode == Activity.RESULT_OK && data != null) {
            setupProjection(resultCode, data)
        } else {
            stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun setupProjection(resultCode: Int, data: Intent) {
        releaseProjection()

        val wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = wm.maximumWindowMetrics.bounds
            fullScreenWidth = bounds.width()
            fullScreenHeight = bounds.height()
        } else {
            val realMetrics = DisplayMetrics()
            @Suppress("DEPRECATION")
            wm.defaultDisplay.getRealMetrics(realMetrics)
            fullScreenWidth = realMetrics.widthPixels
            fullScreenHeight = realMetrics.heightPixels
        }

        val dm = resources.displayMetrics
        // Higher resolution capture (up to 900px wide) so tiny buttons/text stay sharp
        val scale = (900f / fullScreenWidth.toFloat()).coerceAtMost(1f)
        captureWidth = (fullScreenWidth * scale).toInt().coerceAtLeast(480)
        captureHeight = (fullScreenHeight * scale).toInt().coerceAtLeast(800)

        handlerThread = HandlerThread("NectaGlideCapture").apply { start() }
        handler = Handler(handlerThread!!.looper)

        val mpManager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val projection = mpManager.getMediaProjection(resultCode, data) ?: run {
            stopSelf()
            return
        }
        mediaProjection = projection
        projection.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() {
                releaseProjection()
                stopSelf()
            }
        }, handler)

        imageReader = ImageReader.newInstance(captureWidth, captureHeight, PixelFormat.RGBA_8888, 3)
        virtualDisplay = projection.createVirtualDisplay(
            "NectaGlideScreen",
            captureWidth,
            captureHeight,
            dm.densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            imageReader!!.surface,
            null,
            handler
        )
        _isRunning.value = true
    }

    fun getFullScreenDimensions(): Pair<Int, Int> = fullScreenWidth to fullScreenHeight

    /** Drains buffered older images and returns the freshest available frame. */
    fun captureLatestBitmap(): Bitmap? {
        val reader = imageReader ?: return null
        return try {
            var latest = reader.acquireNextImage()
            while (true) {
                val next = reader.acquireNextImage()
                if (next == null) break
                latest?.close()
                latest = next
            }
            val image = latest ?: return null
            val plane = image.planes[0]
            val buffer = plane.buffer
            val pixelStride = plane.pixelStride
            val rowStride = plane.rowStride
            val rowPadding = rowStride - pixelStride * image.width

            val raw = Bitmap.createBitmap(
                image.width + rowPadding / pixelStride,
                image.height,
                Bitmap.Config.ARGB_8888
            )
            raw.copyPixelsFromBuffer(buffer)
            image.close()

            if (raw.width != captureWidth || raw.height != captureHeight) {
                val cropped = Bitmap.createBitmap(raw, 0, 0, captureWidth, captureHeight)
                raw.recycle()
                cropped
            } else {
                raw
            }
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Stamps Set-of-Mark boxes, a faint 0..1000 coordinate ruler along edges (helps chess/Colab),
     * and an optional last-tap crosshair marker so Gemini sees where its previous click landed.
     */
    fun encodeSetOfMarkJpeg(
        source: Bitmap,
        nodes: List<UiElementNode>,
        quality: Int = 85,
        lastTapX: Float? = null,
        lastTapY: Float? = null
    ): ByteArray {
        val annotated = source.copy(Bitmap.Config.ARGB_8888, true)
        val canvas = Canvas(annotated)
        val sx = annotated.width.toFloat() / fullScreenWidth.toFloat()
        val sy = annotated.height.toFloat() / fullScreenHeight.toFloat()

        // 1. Faint 0..1000 edge ruler ticks
        val rulerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#88FFFFFF")
            strokeWidth = 1.5f
        }
        val rulerTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#AA00F0FF")
            textSize = 14f
            isFakeBoldText = true
        }
        for (tick in 100..900 step 100) {
            val rx = (tick / 1000f) * annotated.width
            val ry = (tick / 1000f) * annotated.height
            canvas.drawLine(rx, 0f, rx, 10f, rulerPaint)
            canvas.drawLine(0f, ry, 10f, ry, rulerPaint)
            if (tick % 200 == 0) {
                canvas.drawText("$tick", rx - 12f, 24f, rulerTextPaint)
                canvas.drawText("$tick", 14f, ry + 5f, rulerTextPaint)
            }
        }

        // 2. Set-of-Mark boxes
        val boxPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#BB00F0FF")
            style = Paint.Style.STROKE
            strokeWidth = 2.2f
        }
        val tagBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#E60B1020")
            style = Paint.Style.FILL
        }
        val tagTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#00F0FF")
            textSize = 18f
            isFakeBoldText = true
        }

        nodes.take(65).forEach { n ->
            val l = (n.boundsLeft * sx).coerceIn(0f, annotated.width.toFloat())
            val t = (n.boundsTop * sy).coerceIn(0f, annotated.height.toFloat())
            val r = (n.boundsRight * sx).coerceIn(l + 1f, annotated.width.toFloat())
            val b = (n.boundsBottom * sy).coerceIn(t + 1f, annotated.height.toFloat())
            canvas.drawRect(l, t, r, b, boxPaint)

            val label = n.id.toString()
            val tw = tagTextPaint.measureText(label)
            val tagRect = RectF(l, (t - 20f).coerceAtLeast(0f), l + tw + 8f, (t + 2f).coerceAtLeast(22f))
            canvas.drawRoundRect(tagRect, 4f, 4f, tagBgPaint)
            canvas.drawText(label, tagRect.left + 4f, tagRect.bottom - 5f, tagTextPaint)
        }

        // 3. Subtle last-tap crosshair marker (red/pink)
        if (lastTapX != null && lastTapY != null) {
            val mx = (lastTapX * sx).coerceIn(0f, annotated.width.toFloat())
            val my = (lastTapY * sy).coerceIn(0f, annotated.height.toFloat())
            val markerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.parseColor("#CCFF2E63")
                style = Paint.Style.STROKE
                strokeWidth = 3f
            }
            canvas.drawCircle(mx, my, 12f, markerPaint)
            canvas.drawLine(mx - 18f, my, mx + 18f, my, markerPaint)
            canvas.drawLine(mx, my - 18f, mx, my + 18f, markerPaint)
        }

        val out = ByteArrayOutputStream()
        annotated.compress(Bitmap.CompressFormat.JPEG, quality, out)
        annotated.recycle()
        return out.toByteArray()
    }

    /** Creates a compact thumbnail for older history steps (deleted when session ends). */
    fun encodeThumbnailJpeg(source: Bitmap, maxWidth: Int = 420, quality: Int = 45): ByteArray {
        val scale = (maxWidth.toFloat() / source.width.toFloat()).coerceAtMost(1f)
        val tw = (source.width * scale).toInt().coerceAtLeast(160)
        val th = (source.height * scale).toInt().coerceAtLeast(280)
        val thumb = Bitmap.createScaledBitmap(source, tw, th, true)
        val out = ByteArrayOutputStream()
        thumb.compress(Bitmap.CompressFormat.JPEG, quality, out)
        thumb.recycle()
        return out.toByteArray()
    }

    fun computePerceptualHash(bmp: Bitmap): Long {
        val small = Bitmap.createScaledBitmap(bmp, 8, 8, false)
        val lum = IntArray(64)
        var sum = 0
        for (y in 0 until 8) {
            for (x in 0 until 8) {
                val px = small.getPixel(x, y)
                val v = (Color.red(px) * 3 + Color.green(px) * 6 + Color.blue(px)) / 10
                lum[y * 8 + x] = v
                sum += v
            }
        }
        small.recycle()
        val avg = sum / 64
        var hash = 0L
        for (i in 0 until 64) {
            if (lum[i] >= avg) hash = hash or (1L shl i)
        }
        return hash
    }

    private fun releaseProjection() {
        _isRunning.value = false
        runCatching { virtualDisplay?.release() }
        virtualDisplay = null
        runCatching { imageReader?.close() }
        imageReader = null
        runCatching { mediaProjection?.stop() }
        mediaProjection = null
        runCatching { handlerThread?.quitSafely() }
        handlerThread = null
        handler = null
    }

    override fun onDestroy() {
        releaseProjection()
        instance = null
        super.onDestroy()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(
                CHANNEL_ID,
                "NectaGlide Screen Capture",
                NotificationManager.IMPORTANCE_LOW
            )
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(ch)
        }
    }

    private fun buildNotification(): Notification {
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_nectaglide)
            .setContentTitle("NectaGlide Active")
            .setContentText("Screen capture ready for on-device agent")
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }
}
