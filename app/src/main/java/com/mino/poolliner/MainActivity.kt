package com.mino.poolliner

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.media.projection.MediaProjectionManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.layout.ContentScale
import com.mino.poolliner.geometry.AimResult
import com.mino.poolliner.geometry.Ball
import com.mino.poolliner.geometry.Pocket
import com.mino.poolliner.geometry.PoolGeometry
import com.mino.poolliner.geometry.TableBounds
import com.mino.poolliner.geometry.Vec2
import com.mino.poolliner.settings.GuideSettingsStore
import com.mino.poolliner.overlay.PoolOverlayService
import com.mino.poolliner.vision.PoolImageDetector
import com.mino.poolliner.vision.VisionResult
import kotlin.math.min

private val Background = Color(0xFF0B1017)
private val Panel = Color(0xFF151E29)
private val Neon = Color(0xFF35E6A2)
private val Cyan = Color(0xFF35C8E8)
private val Muted = Color(0xFF9BAAB8)
private val Purple = Color(0xFF9A72E8)
private val Orange = Color(0xFFFFB45C)

private enum class PickMode { CUE, OBJECT, POCKET }

class MainActivity : ComponentActivity() {
    private var overlayPermissionGranted by mutableStateOf(false)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        overlayPermissionGranted = Settings.canDrawOverlays(this)
        setContent {
            MinoApp(
                permissionGranted = overlayPermissionGranted,
                requestOverlayPermission = {
                    startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
                }
            )
        }
    }
    override fun onResume() {
        super.onResume()
        overlayPermissionGranted = Settings.canDrawOverlays(this)
    }
}

@Composable
private fun MinoApp(permissionGranted: Boolean, requestOverlayPermission: () -> Unit) {
    val context = LocalContext.current
    val settings = remember { GuideSettingsStore(context) }
    var isPersian by rememberSaveable { mutableStateOf(settings.isPersian) }
    var opacity by rememberSaveable { mutableFloatStateOf(settings.opacity) }
    var thickness by rememberSaveable { mutableFloatStateOf(settings.thickness) }
    var guideEnabled by rememberSaveable { mutableStateOf(settings.enabled) }
    var bitmap by remember { mutableStateOf<Bitmap?>(null) }
    var vision by remember { mutableStateOf<VisionResult?>(null) }
    var pickMode by rememberSaveable { mutableStateOf(PickMode.CUE) }
    var cuePoint by remember { mutableStateOf<Vec2?>(null) }
    var objectPoint by remember { mutableStateOf<Vec2?>(null) }
    var pocketPoint by remember { mutableStateOf<Vec2?>(null) }
    var aimResult by remember { mutableStateOf<AimResult?>(null) }
    var status by remember { mutableStateOf("") }

    val captureLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val data = result.data
        if (result.resultCode == android.app.Activity.RESULT_OK && data != null) {
            if (!permissionGranted) {
                status = if (isPersian) "ابتدا مجوز نمایش شناور را فعال کن." else "Enable overlay permission first."
            } else {
                val serviceIntent = Intent(context, PoolOverlayService::class.java).apply {
                    putExtra(PoolOverlayService.EXTRA_RESULT_CODE, result.resultCode)
                    putExtra(PoolOverlayService.EXTRA_RESULT_DATA, data)
                    cuePoint?.let { putExtra(PoolOverlayService.EXTRA_CUE_X, it.x); putExtra(PoolOverlayService.EXTRA_CUE_Y, it.y) }
                    objectPoint?.let { putExtra(PoolOverlayService.EXTRA_OBJECT_X, it.x); putExtra(PoolOverlayService.EXTRA_OBJECT_Y, it.y) }
                    pocketPoint?.let { putExtra(PoolOverlayService.EXTRA_POCKET_X, it.x); putExtra(PoolOverlayService.EXTRA_POCKET_Y, it.y) }
                    putExtra(PoolOverlayService.EXTRA_OPACITY, opacity)
                    putExtra(PoolOverlayService.EXTRA_LINE_WIDTH, thickness * 1.5f)
                }
                context.startForegroundService(serviceIntent)
                status = if (isPersian) "تحلیل زنده و پنجره شناور فعال شد." else "Live capture and overlay started."
            }
        } else {
            status = if (isPersian) "مجوز ضبط صفحه لغو شد." else "Screen capture permission was cancelled."
        }
    }

    LaunchedEffect(isPersian) { settings.isPersian = isPersian }
    LaunchedEffect(opacity) { settings.opacity = opacity }
    LaunchedEffect(thickness) { settings.thickness = thickness }
    LaunchedEffect(guideEnabled) { settings.enabled = guideEnabled }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) {
            try {
                context.contentResolver.openInputStream(uri)?.use { stream ->
                    bitmap = BitmapFactory.decodeStream(stream)
                    vision = null
                    cuePoint = null; objectPoint = null; pocketPoint = null; aimResult = null
                    status = ""
                }
            } catch (_: Exception) {
                status = if (isPersian) "خواندن تصویر ناموفق بود." else "Could not read image."
            }
        }
    }

    MaterialTheme(colorScheme = darkColorScheme(primary = Neon, secondary = Cyan, background = Background, surface = Panel)) {
        Surface(Modifier.fillMaxSize(), color = Background) {
            Column(
                Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text("MINO", color = Neon, fontSize = 19.sp, fontWeight = FontWeight.Black)
                    OutlinedButton(onClick = { isPersian = !isPersian }) { Text(if (isPersian) "EN" else "FA") }
                }
                Spacer(Modifier.height(16.dp))
                Text("POOL LINER", color = Color.White, fontSize = 28.sp, fontWeight = FontWeight.ExtraBold)
                Text(if (isPersian) "انتخاب نقاط و محاسبه مسیر مستقیم" else "Point selection & direct-shot calculation", color = Muted)
                Spacer(Modifier.height(16.dp))

                PanelCard {
                    Text(if (isPersian) "۱. تصویر میز" else "1. Table image", color = Color.White, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.height(8.dp))
                    Button(onClick = { picker.launch("image/*") }, modifier = Modifier.fillMaxWidth()) {
                        Text(if (isPersian) "انتخاب اسکرین‌شات" else "Choose screenshot")
                    }
                    bitmap?.let { image ->
                        Spacer(Modifier.height(10.dp))
                        TableImageEditor(
                            bitmap = image,
                            cue = cuePoint,
                            obj = objectPoint,
                            pocket = pocketPoint,
                            solution = (aimResult as? AimResult.Success)?.solution,
                            candidates = vision?.balls.orEmpty(),
                            guideEnabled = guideEnabled,
                            opacity = opacity,
                            thickness = thickness,
                            onTap = { p ->
                                when (pickMode) {
                                    PickMode.CUE -> cuePoint = p
                                    PickMode.OBJECT -> objectPoint = p
                                    PickMode.POCKET -> pocketPoint = p
                                }
                                aimResult = null
                                status = if (isPersian) "نقطه ثبت شد." else "Point set."
                            }
                        )
                        Text(
                            if (isPersian) "روی تصویر لمس کن تا نقطه انتخاب‌شده ثبت شود. مختصات نسبت به کل تصویر ذخیره می‌شود."
                            else "Tap the image to set the active point. Coordinates are normalized to the image.",
                            color = Muted, fontSize = 11.sp
                        )
                    }
                }

                Spacer(Modifier.height(12.dp))
                PanelCard {
                    Text(if (isPersian) "۲. انتخاب نقاط" else "2. Select points", color = Color.White, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.height(8.dp))
                    Text(if (isPersian) "ابتدا توپ سفید، سپس توپ هدف و در آخر پاکت مقصد را انتخاب کن."
                        else "Select the cue ball, object ball, then the target pocket.", color = Muted, fontSize = 12.sp)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        ModeButton(if (isPersian) "توپ سفید" else "Cue", pickMode == PickMode.CUE, Modifier.weight(1f)) { pickMode = PickMode.CUE }
                        ModeButton(if (isPersian) "توپ هدف" else "Object", pickMode == PickMode.OBJECT, Modifier.weight(1f)) { pickMode = PickMode.OBJECT }
                        ModeButton(if (isPersian) "پاکت" else "Pocket", pickMode == PickMode.POCKET, Modifier.weight(1f)) { pickMode = PickMode.POCKET }
                    }
                    Spacer(Modifier.height(8.dp))
                    PointStatus(if (isPersian) "توپ سفید" else "Cue", cuePoint, Cyan)
                    PointStatus(if (isPersian) "توپ هدف" else "Object", objectPoint, Neon)
                    PointStatus(if (isPersian) "پاکت مقصد" else "Pocket", pocketPoint, Orange)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = {
                            cuePoint = null; objectPoint = null; pocketPoint = null; aimResult = null
                        }, modifier = Modifier.weight(1f)) { Text(if (isPersian) "پاک کردن نقاط" else "Clear points") }
                        Button(
                            onClick = {
                                val c = cuePoint; val o = objectPoint; val p = pocketPoint
                                if (c == null || o == null || p == null) {
                                    status = if (isPersian) "هر سه نقطه را انتخاب کن." else "Select all three points."
                                } else {
                                    val radius = 0.012
                                    aimResult = PoolGeometry.directAim(
                                        Ball(c, radius), Ball(o, radius), Pocket(p)
                                    )
                                    status = when (aimResult) {
                                        is AimResult.Success -> if (isPersian) "مسیر مستقیم محاسبه شد." else "Direct path calculated."
                                        is AimResult.Failure -> (aimResult as AimResult.Failure).reason.name
                                        null -> ""
                                    }
                                }
                            }, modifier = Modifier.weight(1f), enabled = bitmap != null
                        ) { Text(if (isPersian) "محاسبه مسیر" else "Calculate aim") }
                    }
                    if (status.isNotBlank()) Text(status, color = Cyan, fontSize = 12.sp)
                    (aimResult as? AimResult.Success)?.solution?.let { s ->
                        Text(
                            if (isPersian) "زاویه برش: ${"%.1f".format(s.cutAngleDegrees)}°  |  فاصله توپ سفید تا نقطه برخورد: ${"%.3f".format(s.cueToGhostDistance)}"
                            else "Cut angle: ${"%.1f".format(s.cutAngleDegrees)}°  |  Cue-to-ghost: ${"%.3f".format(s.cueToGhostDistance)}",
                            color = Neon, fontWeight = FontWeight.Bold, fontSize = 12.sp
                        )
                    }
                }

                Spacer(Modifier.height(12.dp))
                PanelCard {
                    Text(if (isPersian) "۳. تشخیص کمکی تصویر" else "3. Assisted image proposals", color = Color.White, fontWeight = FontWeight.Bold)
                    Text(if (isPersian) "این ابزار فقط نامزدهای توپ را پیشنهاد می‌دهد؛ انتخاب دستی همچنان مرجع محاسبه است."
                        else "This tool only proposes ball candidates; manual point selection remains authoritative.",
                        color = Muted, fontSize = 11.sp)
                    Button(onClick = {
                        bitmap?.let { vision = PoolImageDetector.analyze(it) }
                    }, enabled = bitmap != null, modifier = Modifier.fillMaxWidth()) {
                        Text(if (isPersian) "تحلیل رنگی تصویر" else "Run color proposal detector")
                    }
                    vision?.let { Text(
                        if (isPersian) "نامزدهای توپ: ${it.balls.size}" else "Ball candidates: ${it.balls.size}",
                        color = Cyan
                    ) }
                }

                Spacer(Modifier.height(12.dp))
                PanelCard {
                    Text(if (isPersian) "۴. شناور زنده روی بازی" else "4. Live overlay on game", color = Color.White, fontWeight = FontWeight.Bold)
                    Text(
                        if (isPersian) "برای نمایش خطوط روی بازی، مجوز شناور و مجوز ضبط صفحه لازم است. در صورت انتخاب سه نقطه، مسیر مستقیم نیز روی صفحه رسم می‌شود."
                        else "Overlay and screen-capture permissions are required. If three points are selected, the direct-shot guide is drawn on screen.",
                        color = Muted, fontSize = 11.sp
                    )
                    Button(
                        onClick = {
                            if (!permissionGranted) requestOverlayPermission()
                            else {
                                val manager = context.getSystemService(android.content.Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
                                captureLauncher.launch(manager.createScreenCaptureIntent())
                            }
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text(if (isPersian) "شروع شناور و تحلیل زنده" else "Start live overlay & analysis") }
                    OutlinedButton(
                        onClick = {
                            context.stopService(Intent(context, PoolOverlayService::class.java))
                            status = if (isPersian) "سرویس شناور متوقف شد." else "Overlay service stopped."
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text(if (isPersian) "توقف شناور" else "Stop overlay") }
                    Text(
                        if (permissionGranted) (if (isPersian) "مجوز نمایش شناور فعال است." else "Overlay permission granted.")
                        else (if (isPersian) "مجوز نمایش شناور هنوز فعال نیست." else "Overlay permission is not enabled."),
                        color = if (permissionGranted) Neon else Orange, fontSize = 11.sp
                    )
                    OutlinedButton(onClick = requestOverlayPermission, modifier = Modifier.fillMaxWidth()) {
                        Text(if (isPersian) "مدیریت مجوز نمایش شناور" else "Manage overlay permission")
                    }
                }

                Spacer(Modifier.height(12.dp))
                PanelCard {
                    Text(if (isPersian) "تنظیمات راهنما" else "Guide settings", color = Color.White, fontWeight = FontWeight.Bold)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Text(if (isPersian) "فعال بودن راهنما" else "Guide enabled", color = Muted)
                        Switch(checked = guideEnabled, onCheckedChange = { guideEnabled = it })
                    }
                    Text(if (isPersian) "شفافیت ${ (opacity * 100).toInt() }٪" else "Opacity ${(opacity * 100).toInt()}%", color = Muted)
                    Slider(value = opacity, onValueChange = { opacity = it }, valueRange = 0.1f..1f)
                    Text(if (isPersian) "ضخامت ${thickness.toInt()} px" else "Thickness ${thickness.toInt()} px", color = Muted)
                    Slider(value = thickness, onValueChange = { thickness = it }, valueRange = 1f..8f)
                }
                Spacer(Modifier.height(10.dp))
                Text("MINO POOL LINER • v1.0.0 • No license", color = Muted, fontSize = 11.sp)
            }
        }
    }
}

@Composable
private fun TableImageEditor(
    bitmap: Bitmap, cue: Vec2?, obj: Vec2?, pocket: Vec2?,
    solution: com.mino.poolliner.geometry.AimSolution?,
    candidates: List<com.mino.poolliner.vision.DetectedBall>, guideEnabled: Boolean,
    opacity: Float, thickness: Float, onTap: (Vec2) -> Unit
) {
    Canvas(
        Modifier.fillMaxWidth().height(230.dp).background(Color(0xFF080B10), RoundedCornerShape(12.dp))
            .pointerInput(bitmap) {
                detectTapGestures { tap ->
                    val scale = min(size.width / bitmap.width.toFloat(), size.height / bitmap.height.toFloat())
                    val drawnW = bitmap.width * scale
                    val drawnH = bitmap.height * scale
                    val left = (size.width - drawnW) / 2f
                    val top = (size.height - drawnH) / 2f
                    val x = (tap.x - left) / drawnW
                    val y = ((tap.y - top) / drawnH) * (bitmap.height.toFloat() / bitmap.width.toFloat())
                    if (x in 0f..1f && y >= 0f && y <= bitmap.height.toFloat() / bitmap.width.toFloat()) onTap(Vec2(x.toDouble(), y.toDouble()))
                }
            }
    ) {
        val scale = min(size.width / bitmap.width.toFloat(), size.height / bitmap.height.toFloat())
        val drawnW = bitmap.width * scale
        val drawnH = bitmap.height * scale
        val left = (size.width - drawnW) / 2f
        val top = (size.height - drawnH) / 2f
        drawImage(bitmap.asImageBitmap(), dstOffset = androidx.compose.ui.unit.IntOffset(left.toInt(), top.toInt()),
            dstSize = androidx.compose.ui.unit.IntSize(drawnW.toInt(), drawnH.toInt()))
        fun pos(v: Vec2) = Offset(left + v.x.toFloat() * drawnW, top + (v.y * bitmap.width / bitmap.height).toFloat() * drawnH)
        cue?.let { drawCircle(Cyan.copy(alpha = opacity), 10.dp.toPx(), pos(it), style = Stroke(thickness.dp.toPx())) }
        obj?.let { drawCircle(Neon.copy(alpha = opacity), 10.dp.toPx(), pos(it), style = Stroke(thickness.dp.toPx())) }
        pocket?.let { drawCircle(Orange.copy(alpha = opacity), 12.dp.toPx(), pos(it), style = Stroke(thickness.dp.toPx())) }
        candidates.forEach { candidate ->
            val candidatePoint = Vec2(candidate.centerX.toDouble(),
                candidate.centerY.toDouble() * bitmap.height / bitmap.width)
            drawCircle(
                color = if (candidate.kind == com.mino.poolliner.vision.BallKind.COLORED) Neon.copy(alpha = 0.55f) else Cyan.copy(alpha = 0.55f),
                radius = 4.dp.toPx(), center = pos(candidatePoint), style = Stroke(1.dp.toPx())
            )
        }
        if (guideEnabled && opacity > 0f) {
            solution?.let {
                drawLine(Cyan.copy(alpha = opacity), pos(it.cueCenter), pos(it.ghostBallCenter), thickness.dp.toPx())
                drawLine(Neon.copy(alpha = opacity), pos(it.objectCenter), pos(it.pocketCenter), thickness.dp.toPx())
                drawCircle(Purple.copy(alpha = opacity), 7.dp.toPx(), pos(it.ghostBallCenter), style = Stroke(2.dp.toPx()))
            }
        }
    }
}

@Composable
private fun ModeButton(label: String, selected: Boolean, modifier: Modifier, onClick: () -> Unit) {
    OutlinedButton(onClick = onClick, modifier = modifier,
        colors = ButtonDefaults.outlinedButtonColors(contentColor = if (selected) Neon else Muted)) {
        Text(label, fontSize = 11.sp, textAlign = TextAlign.Center)
    }
}

@Composable
private fun PointStatus(label: String, point: Vec2?, color: Color) {
    Text("$label: " + (point?.let { "x=${"%.3f".format(it.x)}  y=${"%.3f".format(it.y)}" } ?: "—"),
        color = color, fontSize = 11.sp)
}

@Composable
private fun PanelCard(content: @Composable ColumnScope.() -> Unit) {
    Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(18.dp), colors = CardDefaults.cardColors(containerColor = Panel)) {
        Column(Modifier.padding(15.dp), content = content)
    }
}
