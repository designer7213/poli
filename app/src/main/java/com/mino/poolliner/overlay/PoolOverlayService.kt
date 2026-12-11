package com.mino.poolliner.overlay

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.pm.ServiceInfo
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.util.DisplayMetrics
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.Toast
import androidx.core.app.NotificationCompat
import com.mino.poolliner.geometry.AimResult
import com.mino.poolliner.geometry.Ball
import com.mino.poolliner.geometry.Pocket
import com.mino.poolliner.geometry.PoolGeometry
import com.mino.poolliner.geometry.Vec2
import com.mino.poolliner.vision.PoolImageDetector
import kotlin.math.max

class PoolOverlayService : Service() {
    private var projection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var worker: HandlerThread? = null
    private var workerHandler: Handler? = null
    private var overlayView: GuideOverlayView? = null
    private var windowManager: WindowManager? = null
    private var lastFrameAt = 0L
    private var cue: Vec2? = null
    private var objectBall: Vec2? = null
    private var pocket: Vec2? = null
    private var opacity = 0.82f
    private var lineWidth = 5f

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (projection != null) return START_STICKY
        val resultCode = intent?.getIntExtra(EXTRA_RESULT_CODE, 0) ?: 0
        @Suppress("DEPRECATION")
        val data = intent?.getParcelableExtra<Intent>(EXTRA_RESULT_DATA)
        if (data == null || resultCode == 0) {
            stopSelf()
            return START_NOT_STICKY
        }
        cue = readPoint(intent, EXTRA_CUE_X, EXTRA_CUE_Y)
        objectBall = readPoint(intent, EXTRA_OBJECT_X, EXTRA_OBJECT_Y)
        pocket = readPoint(intent, EXTRA_POCKET_X, EXTRA_POCKET_Y)
        opacity = intent.getFloatExtra(EXTRA_OPACITY, 0.82f).coerceIn(0.1f, 1f)
        lineWidth = intent.getFloatExtra(EXTRA_LINE_WIDTH, 5f).coerceIn(2f, 14f)

        createNotificationChannel()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                buildNotification(),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            )
        } else {
            startForeground(NOTIFICATION_ID, buildNotification())
        }
        startCapture(resultCode, data)
        return START_NOT_STICKY
    }

    private fun readPoint(i: Intent, xKey: String, yKey: String): Vec2? {
        if (!i.hasExtra(xKey) || !i.hasExtra(yKey)) return null
        return Vec2(i.getDoubleExtra(xKey, 0.0), i.getDoubleExtra(yKey, 0.0))
    }

    private fun startCapture(resultCode: Int, data: Intent) {
        try {
            val metrics = DisplayMetrics()
            @Suppress("DEPRECATION")
            windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
            @Suppress("DEPRECATION")
            windowManager?.defaultDisplay?.getRealMetrics(metrics)
            val width = max(1, metrics.widthPixels)
            val height = max(1, metrics.heightPixels)
            val density = metrics.densityDpi
            val manager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            projection = manager.getMediaProjection(resultCode, data)
            worker = HandlerThread("mino-screen-analysis").also { it.start() }
            workerHandler = Handler(worker!!.looper)
            imageReader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2)
            imageReader?.setOnImageAvailableListener({ reader ->
                val now = android.os.SystemClock.elapsedRealtime()
                if (now - lastFrameAt < 650L) {
                    reader.acquireLatestImage()?.close()
                    return@setOnImageAvailableListener
                }
                lastFrameAt = now
                val image = reader.acquireLatestImage() ?: return@setOnImageAvailableListener
                try {
                    val frame = imageToBitmap(image)
                    val candidates = PoolImageDetector.analyze(frame).balls
                    val path = calculatePath()
                    overlayView?.post { overlayView?.update(candidates, path) }
                    frame.recycle()
                } catch (_: Exception) {
                    // Ignore a malformed frame and continue with the next capture.
                } finally {
                    image.close()
                }
            }, workerHandler)
            projection?.registerCallback(object : MediaProjection.Callback() {
                override fun onStop() { stopSelf() }
            }, workerHandler)
            virtualDisplay = projection?.createVirtualDisplay(
                "MINO_POOL_LINER_CAPTURE", width, height, density,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                imageReader?.surface, null, workerHandler
            )
            attachOverlay(width, height)
        } catch (_: SecurityException) {
            Toast.makeText(this, "Screen capture permission was not granted.", Toast.LENGTH_LONG).show()
            stopSelf()
        } catch (_: Exception) {
            stopSelf()
        }
    }

    private fun calculatePath(): GuidePath? {
        val c = cue ?: return null
        val o = objectBall ?: return null
        val p = pocket ?: return null
        return when (val result = PoolGeometry.directAim(Ball(c, 0.012), Ball(o, 0.012), Pocket(p))) {
            is AimResult.Success -> GuidePath(
                result.solution.cueCenter, result.solution.ghostBallCenter,
                result.solution.objectCenter, result.solution.pocketCenter
            )
            is AimResult.Failure -> null
        }
    }

    private fun imageToBitmap(image: Image): Bitmap {
        val plane = image.planes[0]
        val buffer = plane.buffer
        val pixelStride = plane.pixelStride
        val rowStride = plane.rowStride
        val rowPadding = rowStride - pixelStride * image.width
        val paddedWidth = image.width + rowPadding / pixelStride
        val padded = Bitmap.createBitmap(paddedWidth, image.height, Bitmap.Config.ARGB_8888)
        buffer.rewind()
        padded.copyPixelsFromBuffer(buffer)
        val cropped = Bitmap.createBitmap(padded, 0, 0, image.width, image.height)
        padded.recycle()
        return cropped
    }

    private fun attachOverlay(width: Int, height: Int) {
        val wm = windowManager ?: return
        val view = GuideOverlayView(this, opacity, lineWidth)
        overlayView = view
        val params = WindowManager.LayoutParams(
            width, height,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            alpha = 0.75f
        }
        wm.addView(view, params)
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(CHANNEL_ID, "MINO live guide", NotificationManager.IMPORTANCE_LOW)
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }

    private fun buildNotification(): Notification {
        val stopIntent = Intent(this, PoolOverlayService::class.java).setAction(ACTION_STOP)
        val stopPending = PendingIntent.getService(
            this, 20, stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 23) PendingIntent.FLAG_IMMUTABLE else 0)
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle("MINO POOL LINER is active")
            .setContentText("Screen analysis and transparent guide overlay are running.")
            .setOngoing(true)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Stop", stopPending)
            .build()
    }

    override fun onDestroy() {
        try { virtualDisplay?.release() } catch (_: Exception) {}
        try { imageReader?.setOnImageAvailableListener(null, null); imageReader?.close() } catch (_: Exception) {}
        try { projection?.stop() } catch (_: Exception) {}
        try { overlayView?.let { windowManager?.removeView(it) } } catch (_: Exception) {}
        worker?.quitSafely()
        projection = null; virtualDisplay = null; imageReader = null; overlayView = null
        worker = null; workerHandler = null
        super.onDestroy()
    }

    companion object {
        const val ACTION_STOP = "com.mino.poolliner.overlay.STOP"
        const val EXTRA_RESULT_CODE = "projection_result_code"
        const val EXTRA_RESULT_DATA = "projection_result_data"
        const val EXTRA_CUE_X = "cue_x"; const val EXTRA_CUE_Y = "cue_y"
        const val EXTRA_OBJECT_X = "object_x"; const val EXTRA_OBJECT_Y = "object_y"
        const val EXTRA_POCKET_X = "pocket_x"; const val EXTRA_POCKET_Y = "pocket_y"
        const val EXTRA_OPACITY = "opacity"; const val EXTRA_LINE_WIDTH = "line_width"
        const val NOTIFICATION_ID = 4102
        const val CHANNEL_ID = "mino_live_overlay"
    }
}

private data class GuidePath(
    val cue: Vec2, val ghost: Vec2, val objectBall: Vec2, val pocket: Vec2
)

private class GuideOverlayView(
    context: Context,
    private val alpha: Float,
    private val lineWidth: Float
) : View(context) {
    private val ballPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = lineWidth
        color = Color.rgb(53, 230, 162)
        this.alpha = (alpha * 255).toInt()
    }
    private val cuePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = lineWidth
        color = Color.rgb(53, 200, 232)
        this.alpha = (alpha * 255).toInt()
    }
    private val pocketPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = lineWidth
        color = Color.rgb(255, 180, 92)
        this.alpha = (alpha * 255).toInt()
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 30f
        setShadowLayer(5f, 1f, 1f, Color.BLACK)
    }
    @Volatile private var ballPoints: List<Pair<Float, Float>> = emptyList()
    @Volatile private var guide: GuidePath? = null

    fun update(candidates: List<com.mino.poolliner.vision.DetectedBall>, path: GuidePath?) {
        ballPoints = candidates.map { it.centerX to it.centerY }
        guide = path
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        ballPoints.forEach { (x, y) ->
            val radius = (width * 0.012f).coerceAtLeast(8f)
            canvas.drawCircle(x * width, y * height, radius, ballPaint)
        }
        guide?.let { g ->
            fun px(p: Vec2) = p.x.toFloat() * width
            fun py(p: Vec2) = p.y.toFloat() * width
            canvas.drawLine(px(g.cue), py(g.cue), px(g.ghost), py(g.ghost), cuePaint)
            canvas.drawLine(px(g.objectBall), py(g.objectBall), px(g.pocket), py(g.pocket), ballPaint)
            canvas.drawCircle(px(g.ghost), py(g.ghost), (width * 0.012f).coerceAtLeast(9f), pocketPaint)
        }
        canvas.drawText("MINO LIVE", 28f, 54f, textPaint)
    }
}
