package com.mino.poolliner.vision

import android.graphics.Bitmap
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

data class DetectedBall(
    val centerX: Float,
    val centerY: Float,
    val radius: Float,
    val kind: BallKind,
    val confidence: Float
)

enum class BallKind { COLORED, CUE_CANDIDATE }

data class TableProfile(
    val left: Float = 0.035f,
    val top: Float = 0.075f,
    val right: Float = 0.925f,
    val bottom: Float = 0.925f
)

data class VisionResult(
    val imageWidth: Int,
    val imageHeight: Int,
    val table: TableProfile,
    val balls: List<DetectedBall>,
    val note: String
)

/**
 * Lightweight, on-device color-component proposal detector.
 * It proposes candidate balls; it is not a trained classifier and must be calibrated
 * against each game theme/device before being treated as authoritative.
 */
object PoolImageDetector {
    private data class Component(
        val minX: Int, val minY: Int, val maxX: Int, val maxY: Int,
        val count: Int, val sumX: Long, val sumY: Long, val kind: BallKind
    )

    fun analyze(source: Bitmap): VisionResult {
        val maxWidth = 900
        val scale = min(1f, maxWidth.toFloat() / source.width)
        val w = max(1, (source.width * scale).toInt())
        val h = max(1, (source.height * scale).toInt())
        val bitmap = if (w != source.width || h != source.height)
            Bitmap.createScaledBitmap(source, w, h, true) else source
        val pixels = IntArray(w * h)
        bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
        val mask = BooleanArray(pixels.size)
        val kind = ByteArray(pixels.size)

        for (i in pixels.indices) {
            val c = pixels[i]
            val r = ((c shr 16) and 255) / 255f
            val g = ((c shr 8) and 255) / 255f
            val b = (c and 255) / 255f
            val hi = max(r, max(g, b))
            val lo = min(r, min(g, b))
            val sat = if (hi <= 0f) 0f else (hi - lo) / hi
            val colored = sat > 0.28f && hi > 0.28f
            val white = sat < 0.20f && hi > 0.78f
            if (colored || white) {
                mask[i] = true
                kind[i] = if (colored) 1 else 2
            }
        }

        val visited = BooleanArray(mask.size)
        val queue = IntArray(mask.size.coerceAtMost(250_000))
        val components = ArrayList<Component>()
        for (start in mask.indices) {
            if (!mask[start] || visited[start]) continue
            val targetKind = kind[start]
            var head = 0
            var tail = 0
            if (tail < queue.size) queue[tail++] = start else continue
            visited[start] = true
            var minX = w; var minY = h; var maxX = 0; var maxY = 0
            var count = 0; var sx = 0L; var sy = 0L
            while (head < tail) {
                val p = queue[head++]
                val x = p % w; val y = p / w
                minX = min(minX, x); minY = min(minY, y)
                maxX = max(maxX, x); maxY = max(maxY, y)
                count++; sx += x; sy += y
                for (dy in -1..1) for (dx in -1..1) {
                    if (dx == 0 && dy == 0) continue
                    val nx = x + dx; val ny = y + dy
                    if (nx !in 0 until w || ny !in 0 until h) continue
                    val ni = ny * w + nx
                    if (mask[ni] && !visited[ni] && kind[ni] == targetKind && tail < queue.size) {
                        visited[ni] = true
                        queue[tail++] = ni
                    }
                }
            }
            val bw = maxX - minX + 1
            val bh = maxY - minY + 1
            val minDim = min(bw, bh).toFloat()
            val maxDim = max(bw, bh).toFloat()
            val aspect = if (maxDim == 0f) 99f else minDim / maxDim
            // Ball-sized connected regions after downscaling. This is a proposal filter.
            if (count >= 8 && count <= 850 && minDim >= 4f && maxDim <= 34f &&
                aspect >= 0.48f && bw.toFloat() / bh.coerceAtLeast(1) in 0.48f..2.08f) {
                components += Component(minX, minY, maxX, maxY, count, sx, sy,
                    if (targetKind.toInt() == 1) BallKind.COLORED else BallKind.CUE_CANDIDATE)
            }
        }

        val candidates = components.mapNotNull { c ->
            val bw = c.maxX - c.minX + 1
            val bh = c.maxY - c.minY + 1
            val radius = (bw + bh) / 4f
            val cx = c.sumX.toFloat() / c.count / w
            val cy = c.sumY.toFloat() / c.count / h
            // Ignore colored UI accents outside the approximate playing surface.
            if (cx < 0.045f || cx > 0.93f || cy < 0.08f || cy > 0.92f) null
            else DetectedBall(cx, cy, radius / w, c.kind,
                (0.55f + (c.count / 400f).coerceIn(0f, 0.35f)))
        }.sortedByDescending { it.confidence }

        // Merge fragmented highlights/numbers that belong to the same physical ball.
        val merged = ArrayList<DetectedBall>()
        for (candidate in candidates) {
            val near = merged.indexOfFirst {
                abs(it.centerX - candidate.centerX) < 0.020f &&
                    abs(it.centerY - candidate.centerY) < 0.025f
            }
            if (near < 0) merged += candidate
            else if (candidate.kind == BallKind.COLORED && merged[near].kind != BallKind.COLORED)
                merged[near] = candidate
        }

        if (bitmap !== source) bitmap.recycle()
        return VisionResult(
            source.width, source.height, TableProfile(),
            merged.take(40),
            "Candidate detector only: verify and correct centers manually before using geometry."
        )
    }
}
