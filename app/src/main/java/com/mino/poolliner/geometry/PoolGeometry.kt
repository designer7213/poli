package com.mino.poolliner.geometry

import kotlin.math.abs
import kotlin.math.hypot

/** Normalized screen/table coordinate. Coordinates are expressed in the same unit system. */
data class Vec2(val x: Double, val y: Double) {
    operator fun plus(other: Vec2) = Vec2(x + other.x, y + other.y)
    operator fun minus(other: Vec2) = Vec2(x - other.x, y - other.y)
    operator fun times(scale: Double) = Vec2(x * scale, y * scale)
    fun length(): Double = hypot(x, y)
    fun distanceTo(other: Vec2): Double = (this - other).length()
    fun normalized(): Vec2? {
        val length = length()
        return if (length <= EPSILON) null else this * (1.0 / length)
    }
    companion object { const val EPSILON = 1e-9 }
}

data class Ball(val center: Vec2, val radius: Double) {
    init { require(radius > 0.0 && radius.isFinite()) }
}

data class TableBounds(val left: Double, val top: Double, val right: Double, val bottom: Double) {
    init { require(left < right && top < bottom) }
    fun contains(point: Vec2, margin: Double = 0.0): Boolean =
        point.x >= left + margin && point.x <= right - margin &&
            point.y >= top + margin && point.y <= bottom - margin
}

data class Pocket(val center: Vec2)

data class AimSolution(
    val cueCenter: Vec2,
    val objectCenter: Vec2,
    val pocketCenter: Vec2,
    val ghostBallCenter: Vec2,
    val cueDirection: Vec2,
    val objectDirection: Vec2,
    val cutAngleDegrees: Double,
    val cueToGhostDistance: Double
)

sealed interface AimResult {
    data class Success(val solution: AimSolution) : AimResult
    data class Failure(val reason: Reason) : AimResult
}

enum class Reason { OVERLAPPING_BALLS, POCKET_AT_OBJECT_CENTER, CUE_AT_GHOST_POINT, INVALID_GEOMETRY }

/**
 * Computes the ideal center-to-center ghost-ball position for a basic direct pot.
 * This is a geometric baseline; it does not model spin, throw, cloth friction or collision loss.
 */
object PoolGeometry {
    fun directAim(cue: Ball, objectBall: Ball, pocket: Pocket): AimResult {
        if (!cue.radius.isFinite() || !objectBall.radius.isFinite())
            return AimResult.Failure(Reason.INVALID_GEOMETRY)
        val pocketVector = pocket.center - objectBall.center
        val objectDirection = pocketVector.normalized()
            ?: return AimResult.Failure(Reason.POCKET_AT_OBJECT_CENTER)
        val ghost = objectBall.center - objectDirection * (cue.radius + objectBall.radius)
        val cueVector = ghost - cue.center
        val cueDirection = cueVector.normalized()
            ?: return AimResult.Failure(Reason.CUE_AT_GHOST_POINT)
        if (cue.center.distanceTo(objectBall.center) < cue.radius + objectBall.radius)
            return AimResult.Failure(Reason.OVERLAPPING_BALLS)
        val dot = (cueDirection.x * objectDirection.x + cueDirection.y * objectDirection.y)
            .coerceIn(-1.0, 1.0)
        val angle = Math.toDegrees(kotlin.math.acos(dot))
        return AimResult.Success(
            AimSolution(cue.center, objectBall.center, pocket.center, ghost,
                cueDirection, objectDirection, angle, cueVector.length())
        )
    }

    /** Returns the intersection of segment AB with a vertical or horizontal cushion line. */
    fun segmentLineIntersection(a: Vec2, b: Vec2, vertical: Boolean, line: Double): Vec2? {
        val delta = b - a
        val denominator = if (vertical) delta.x else delta.y
        if (abs(denominator) <= Vec2.EPSILON) return null
        val t = (line - if (vertical) a.x else a.y) / denominator
        if (t <= 0.0 || t >= 1.0) return null
        return a + delta * t
    }
}
