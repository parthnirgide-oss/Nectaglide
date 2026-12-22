package com.parth.nectaglide.core

import android.Manifest
import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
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
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.parth.nectaglide.MainActivity
import com.parth.nectaglide.R
import com.parth.nectaglide.data.UiElementNode
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.ByteArrayOutputStream
import kotlin.math.min

/**
 * Foreground Service managing MediaProjection screen capture, resized JPEG encoding,
 * Set-of-Mark numbered box stamping, and perceptual hashing for screen-change detection.
 */
class ScreenCaptureService : Service() {

    companion object {
        const val ACTION_START = "com.parth.nectaglide.START_CAPTURE"
        const val ACTION_STOP = "com.parth.nectaglide.STOP_CAPTURE"
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_RESULT_DATA = "result_data"

        private const val CHANNEL_ID = "nectaglide_capture_channel"
        private const val NOTIF_ID = 4109

        @Volatile
        var instance: ScreenCaptureService? = null
            private set

        private val _isRunning = MutableStateFlow(false)
        val isRunningFlow: StateFlow<Boolean> = _isRunning.asStateFlow()

        fun start(context: Context, resultCode: Int, data: Intent) {
            val intent = Intent(context, ScreenCaptureService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_RESULT_CODE, resultCode)
                putExtra(EXTRA_RESULT_DATA, data)
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun stop(context: Context) {
            val intent = Intent(context, ScreenCaptureService::class.java).apply {
                action = ACTION_STOP
            }
            context.startService(intent)
        }
    }

    private var projection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var bgThread: HandlerThread? = null
    private var bgHandler: Handler? = null

    private var captureWidth = 720
    private var captureHeight = 1280
    private var fullScreenWidth = 1080
    private var fullScreenHeight = 2400

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        instance = this
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                teardownProjection()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_START -> {
                val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
                val resultData: Intent? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(EXTRA_RESULT_DATA)
                }

                if (resultCode != Activity.RESULT_OK || resultData == null) {
                    stopSelf()
                    return START_NOT_STICKY
                }

                promoteToForeground()
                setupProjection(resultCode, resultData)
            }
        }
        return START_STICKY
    }

    private fun promoteToForeground() {
        val notif = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            var serviceType = ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            val hasMic = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.RECORD_AUDIO
            ) == PackageManager.PERMISSION_GRANTED
            if (hasMic && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                serviceType = serviceType or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            }
            startForeground(NOTIF_ID, notif, serviceType)
        } else {
            startForeground(NOTIF_ID, notif)
        }
    }

    private fun setupProjection(resultCode: Int, data: Intent) {
        teardownProjection()

        val dm = resources.displayMetrics
        fullScreenWidth = dm.widthPixels
        fullScreenHeight = dm.heightPixels

        // Downscale to max 720px width to keep TPM low while keeping Set-of-Mark labels crisp
        val scale = min(1f, 720f / fullScreenWidth.toFloat())
        captureWidth = (fullScreenWidth * scale).toInt().coerceAtLeast(360)
        captureHeight = (fullScreenHeight * scale).toInt().coerceAtLeast(640)

        bgThread = HandlerThread("NectaGlideCapture").apply { start() }
        bgHandler = Handler(bgThread!!.looper)

        val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val mp = mpm.getMediaProjection(resultCode, data) ?: run {
            stopSelf()
            return
        }
        projection = mp

        // Required on Android 14+ BEFORE createVirtualDisplay()
        mp.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() {
                teardownProjection()
                stopSelf()
            }
        }, bgHandler)

        val reader = ImageReader.newInstance(captureWidth, captureHeight, PixelFormat.RGBA_8888, 2)
        imageReader = reader

        virtualDisplay = mp.createVirtualDisplay(
            "NectaGlideDisplay",
            captureWidth,
            captureHeight,
            dm.densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            reader.surface,
            null,
            bgHandler
        )
        _isRunning.value = true
    }

    /** Grabs the latest screen frame as an ARGB_8888 Bitmap. */
    fun captureLatestBitmap(): Bitmap? {
        val reader = imageReader ?: return null
        val image = reader.acquireLatestImage() ?: return null
        return try {
            val plane = image.planes[0]
            val buffer = plane.buffer
            val pixelStride = plane.pixelStride
            val rowStride = plane.rowStride
            val rowPadding = rowStride - pixelStride * captureWidth

            val raw = Bitmap.createBitmap(
                captureWidth + rowPadding / pixelStride,
                captureHeight,
                Bitmap.Config.ARGB_8888
            )
            raw.copyPixelsFromBuffer(buffer)
            val cropped = Bitmap.createBitmap(raw, 0, 0, captureWidth, captureHeight)
            raw.recycle()
            cropped
        } catch (_: Exception) {
            null
        } finally {
            image.close()
        }
    }

    /**
     * Stamps Set-of-Mark numbered boxes [1], [2], [3]... onto a copy of [source]
     * and encodes it as a compact JPEG for Gemini vision.
     */
    fun encodeSetOfMarkJpeg(
        source: Bitmap,
        nodes: List<UiElementNode>,
        quality: Int = 72
    ): ByteArray {
        val annotated = source.copy(Bitmap.Config.ARGB_8888, true)
        val canvas = Canvas(annotated)
        val scaleX = annotated.width.toFloat() / fullScreenWidth.toFloat()
        val scaleY = annotated.height.toFloat() / fullScreenHeight.toFloat()

        val boxPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#CC00F0FF")
            style = Paint.Style.STROKE
            strokeWidth = 2.2f
        }
        val tagBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#E6070A12")
            style = Paint.Style.FILL
        }
        val tagTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#00F0FF")
            textSize = 18f
            isFakeBoldText = true
        }

        val rect = RectF()
        nodes.take(65).forEach { node ->
            val l = node.boundsLeft * scaleX
            val t = node.boundsTop * scaleY
            val r = node.boundsRight * scaleX
            val b = node.boundsBottom * scaleY
            rect.set(l, t, r, b)
            canvas.drawRect(rect, boxPaint)

            val label = "${node.id}"
            val tw = tagTextPaint.measureText(label)
            val tagL = l.coerceIn(0f, (annotated.width - tw - 10f).coerceAtLeast(0f))
            val tagT = t.coerceIn(0f, (annotated.height - 24f).coerceAtLeast(0f))
            canvas.drawRoundRect(tagL, tagT, tagL + tw + 10f, tagT + 22f, 5f, 5f, tagBgPaint)
            canvas.drawText(label, tagL + 5f, tagT + 17f, tagTextPaint)
        }

        val out = ByteArrayOutputStream()
        annotated.compress(Bitmap.CompressFormat.JPEG, quality, out)
        annotated.recycle()
        return out.toByteArray()
    }

    /** 64-bit average perceptual hash for fast screen-change & stuck-loop detection. */
    fun computePerceptualHash(bitmap: Bitmap): Long {
        val small = Bitmap.createScaledBitmap(bitmap, 8, 8, true)
        val pixels = IntArray(64)
        small.getPixels(pixels, 0, 8, 0, 0, 8, 8)
        small.recycle()

        val luma = IntArray(64)
        var sum = 0
        for (i in 0 until 64) {
            val c = pixels[i]
            val gray = ((Color.red(c) * 30 + Color.green(c) * 59 + Color.blue(c) * 11) / 100)
            luma[i] = gray
            sum += gray
        }
        val avg = sum / 64
        var hash = 0L
        for (i in 0 until 64) {
            if (luma[i] >= avg) {
                hash = hash or (1L shl i)
            }
        }
        return hash
    }

    fun getFullScreenDimensions(): Pair<Int, Int> = fullScreenWidth to fullScreenHeight

    private fun teardownProjection() {
        _isRunning.value = false
        runCatching { virtualDisplay?.release() }
        virtualDisplay = null
        runCatching { imageReader?.close() }
        imageReader = null
        runCatching { projection?.stop() }
        projection = null
        runCatching { bgThread?.quitSafely() }
        bgThread = null
        bgHandler = null
    }

    override fun onDestroy() {
        teardownProjection()
        instance = null
        super.onDestroy()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "NectaGlide Vision & Voice",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Keeps screen vision and voice active while NectaGlide is running."
            }
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_NEW_TASK
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val stopIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, ScreenCaptureService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_nectaglide)
            .setContentTitle("NectaGlide Active")
            .setContentText("Screen vision ready • Double-press Vol Down to Emergency Stop")
            .setOngoing(true)
            .setContentIntent(openIntent)
            .addAction(0, "Stop Capture", stopIntent)
            .build()
    }
}
