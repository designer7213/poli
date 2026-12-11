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
import com.mino.poolliner.vision.DetectedBall
import com.mino.poolliner.vision.PoolImageDetector
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin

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

    private fun readPoint(intent: Intent, xKey: String, yKey: String): Vec2? {
        if (!intent.hasExtra(xKey) || !intent.hasExtra(yKey)) return null
        return Vec2(intent.getDoubleExtra(xKey, 0.0), intent.getDoubleExtra(yKey, 0.0))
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
                if (now - lastFrameAt < FRAME_INTERVAL_MS) {
                    reader.acquireLatestImage()?.close()
                    return@setOnImageAvailableListener
                }
                lastFrameAt = now

                val image = reader.acquireLatestImage() ?: return@setOnImageAvailableListener
                var frame: Bitmap? = null
                try {
                    val currentFrame = imageToBitmap(image)
                    frame = currentFrame
                    val candidates = PoolImageDetector.analyze(currentFrame).balls
                    val path = calculatePath()
                    overlayView?.post { overlayView?.update(candidates, path) }
                } catch (_: Exception) {
                    // Ignore a malformed frame; processing resumes on the next frame.
                } finally {
                    frame?.recycle()
                    image.close()
                }
            }, workerHandler)

            projection?.registerCallback(object : MediaProjection.Callback() {
                override fun onStop() { stopSelf() }
            }, workerHandler)

            virtualDisplay = projection?.createVirtualDisplay(
                "MINO_POOL_LINER_CAPTURE",
                width,
                height,
                density,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                imageReader?.surface,
                null,
                workerHandler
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
        val cuePoint = cue ?: return null
        val objectPoint = objectBall ?: return null
        val pocketPoint = pocket ?: return null

        return when (
            val result = PoolGeometry.directAim(
                Ball(cuePoint, BALL_RADIUS),
                Ball(objectPoint, BALL_RADIUS),
                Pocket(pocketPoint)
            )
        ) {
            is AimResult.Success -> GuidePath(
                cue = result.solution.cueCenter,
                ghost = result.solution.ghostBallCenter,
                objectBall = result.solution.objectCenter,
                pocket = result.solution.pocketCenter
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
            width,
            height,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            alpha = 1f
        }
        wm.addView(view, params)
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID, "MINO live guide", NotificationManager.IMPORTANCE_LOW
            )
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }

    private fun buildNotification(): Notification {
        val stopIntent = Intent(this, PoolOverlayService::class.java).setAction(ACTION_STOP)
        val stopPending = PendingIntent.getService(
            this, 20, stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or
                (if (Build.VERSION.SDK_INT >= 23) PendingIntent.FLAG_IMMUTABLE else 0)
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle("MINO POOL LINER is active")
            .setContentText("Live screen analysis and aiming lines are running.")
            .setOngoing(true)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Stop", stopPending)
            .build()
    }

    override fun onDestroy() {
        try { virtualDisplay?.release() } catch (_: Exception) {}
        try {
            imageReader?.setOnImageAvailableListener(null, null)
            imageReader?.close()
        } catch (_: Exception) {}
        try { projection?.stop() } catch (_: Exception) {}
        try { overlayView?.let { windowManager?.removeView(it) } } catch (_: Exception) {}

        worker?.quitSafely()
        projection = null
        virtualDisplay = null
        imageReader = null
        overlayView = null
        worker = null
        workerHandler = null
        super.onDestroy()
    }

    companion object {
        const val ACTION_STOP = "com.mino.poolliner.overlay.STOP"
        const val EXTRA_RESULT_CODE = "projection_result_code"
        const val EXTRA_RESULT_DATA = "projection_result_data"
        const val EXTRA_CUE_X = "cue_x"
        const val EXTRA_CUE_Y = "cue_y"
        const val EXTRA_OBJECT_X = "object_x"
        const val EXTRA_OBJECT_Y = "object_y"
        const val EXTRA_POCKET_X = "pocket_x"
        const val EXTRA_POCKET_Y = "pocket_y"
        const val EXTRA_OPACITY = "opacity"
        const val EXTRA_LINE_WIDTH = "line_width"
        const val NOTIFICATION_ID = 4102
        const val CHANNEL_ID = "mino_live_overlay"
        private const val FRAME_INTERVAL_MS = 650L
        private const val BALL_RADIUS = 0.012
    }
}

private data class GuidePath(
    val cue: Vec2,
    val ghost: Vec2,
    val objectBall: Vec2,
    val pocket: Vec2
)

/**
 * Transparent, non-touchable overlay.
 * Manually selected path y-values are normalized by screenshot width.
 * Detector y-values are normalized by frame height.
 */
private class GuideOverlayView(
    context: Context,
    private val opacity: Float,
    private val lineWidth: Float
) : View(context) {

    private fun makeStroke(colorValue: Int, widthValue: Float = lineWidth) =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = widthValue
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            color = colorValue
            alpha = (opacity * 255).toInt()
            setShadowLayer(7f, 0f, 0f, colorValue)
        }

    private val cuePathPaint = makeStroke(Color.rgb(53, 200, 232), lineWidth * 1.2f)
    private val objectPathPaint = makeStroke(Color.rgb(53, 230, 162), lineWidth * 1.2f)
    private val pocketPaint = makeStroke(Color.rgb(255, 180, 92))
    private val ghostPaint = makeStroke(Color.rgb(154, 114, 232))
    private val cueMarkerPaint = makeStroke(Color.rgb(53, 200, 232), lineWidth.coerceAtLeast(3f))
    private val objectMarkerPaint = makeStroke(Color.rgb(53, 230, 162), lineWidth.coerceAtLeast(3f))

    private val centerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.WHITE
        alpha = (opacity * 220).toInt()
    }
    private val arrowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.WHITE
        alpha = (opacity * 245).toInt()
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 25f
        typeface = android.graphics.Typeface.create(
            "sans-serif-medium", android.graphics.Typeface.BOLD
        )
        setShadowLayer(5f, 1f, 1f, Color.BLACK)
    }
    private val candidatePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.5f
        color = Color.WHITE
        alpha = 150
    }

    @Volatile private var candidates: List<DetectedBall> = emptyList()
    @Volatile private var guide: GuidePath? = null

    fun update(detected: List<DetectedBall>, path: GuidePath?) {
        candidates = detected
        guide = path
        invalidate()
    }

    private fun drawArrow(
        canvas: Canvas,
        fromX: Float,
        fromY: Float,
        toX: Float,
        toY: Float,
        paint: Paint
    ) {
        canvas.drawLine(fromX, fromY, toX, toY, paint)

        val angle = atan2((toY - fromY).toDouble(), (toX - fromX).toDouble())
        val headLength = (lineWidth * 3.8f).coerceIn(14f, 25f)
        val spread = Math.toRadians(27.0)
        val leftX = toX - headLength * cos(angle - spread).toFloat()
        val leftY = toY - headLength * sin(angle - spread).toFloat()
        val rightX = toX - headLength * cos(angle + spread).toFloat()
        val rightY = toY - headLength * sin(angle + spread).toFloat()

        val head = android.graphics.Path().apply {
            moveTo(toX, toY)
            lineTo(leftX, leftY)
            lineTo(rightX, rightY)
            close()
        }
        arrowPaint.color = paint.color
        canvas.drawPath(head, arrowPaint)
    }

    private fun drawMarker(
        canvas: Canvas, x: Float, y: Float, radius: Float, paint: Paint
    ) {
        canvas.drawCircle(x, y, radius, paint)
        canvas.drawCircle(x, y, (radius * 0.18f).coerceAtLeast(2.5f), centerPaint)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)

        // Automatic image-analysis assistance: candidate centers, not confirmed identities.
        candidates.asSequence()
            .filter { it.confidence >= 0.58f }
            .take(32)
            .forEach { ball ->
                val x = ball.centerX * width
                val y = ball.centerY * height
                val radius = (ball.radius * width).coerceIn(width * 0.006f, width * 0.022f)
                canvas.drawCircle(x, y, radius, candidatePaint)
            }

        // Manual aim: cue-to-ghost line and object-ball-to-pocket line.
        guide?.let { path ->
            fun px(point: Vec2) = point.x.toFloat() * width
            // y is width-normalized by the geometry module to preserve aspect ratio.
            fun py(point: Vec2) = point.y.toFloat() * width

            val cueX = px(path.cue)
            val cueY = py(path.cue)
            val ghostX = px(path.ghost)
            val ghostY = py(path.ghost)
            val objectX = px(path.objectBall)
            val objectY = py(path.objectBall)
            val pocketX = px(path.pocket)
            val pocketY = py(path.pocket)

            drawArrow(canvas, cueX, cueY, ghostX, ghostY, cuePathPaint)
            drawArrow(canvas, objectX, objectY, pocketX, pocketY, objectPathPaint)

            val ballRadius = (width * 0.012f).coerceIn(10f, 30f)
            drawMarker(canvas, cueX, cueY, ballRadius, cueMarkerPaint)
            drawMarker(canvas, objectX, objectY, ballRadius, objectMarkerPaint)
            canvas.drawCircle(ghostX, ghostY, ballRadius, ghostPaint)
            canvas.drawCircle(pocketX, pocketY, ballRadius * 1.35f, pocketPaint)

            canvas.drawText("CUE", cueX + ballRadius, cueY - ballRadius, textPaint)
            canvas.drawText("GHOST", ghostX + ballRadius, ghostY - ballRadius, textPaint)
            canvas.drawText("OBJECT", objectX + ballRadius, objectY - ballRadius, textPaint)
            canvas.drawText("POCKET", pocketX + ballRadius, pocketY - ballRadius, textPaint)
        }

        canvas.drawText("MINO LIVE", 28f, 54f, textPaint)
    }
}
