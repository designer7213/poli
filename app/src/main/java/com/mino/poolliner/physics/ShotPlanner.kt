package com.mino.poolliner.physics

import com.mino.poolliner.geometry.Ball
import com.mino.poolliner.geometry.Pocket
import com.mino.poolliner.geometry.TableBounds
import com.mino.poolliner.geometry.Vec2
import kotlin.math.acos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

enum class Cushion { LEFT, RIGHT, TOP, BOTTOM }
enum class ShotRoute { DIRECT, BANK_LEFT, BANK_RIGHT, BANK_TOP, BANK_BOTTOM }

data class ShotSpin(
    /** Side spin: -1 = left, +1 = right. */
    val side: Double = 0.0,
    /** Vertical spin: -1 = draw/backspin, +1 = follow/topspin. */
    val vertical: Double = 0.0
) {
    fun clamped() = ShotSpin(side.coerceIn(-1.0, 1.0), vertical.coerceIn(-1.0, 1.0))
}

data class ShotTable(
    val bounds: TableBounds,
    /** Approximate center positions of the six pockets in table coordinates. */
    val pockets: List<Pocket>,
    /** Calibrated later from observed cushion rebounds. */
    val cushionRestitution: Double = 0.72,
    /** Calibration multiplier; do not treat default as a real-world power model. */
    val powerDistanceFactor: Double = 0.85
) {
    init {
        require(cushionRestitution in 0.0..1.0)
        require(powerDistanceFactor > 0.0 && powerDistanceFactor.isFinite())
    }
}

data class ShotRequest(
    val cueBall: Ball,
    val objectBall: Ball,
    val targetPocket: Pocket,
    val blockers: List<Ball>,
    val table: ShotTable,
    val spin: ShotSpin = ShotSpin(),
    /** Normalized user-selected power in the range 0..1. */
    val power: Double = 0.65
)

enum class ShotWarning {
    CUE_PATH_BLOCKED,
    OBJECT_PATH_BLOCKED,
    BALLS_OVERLAP,
    INVALID_OR_OUTSIDE_TABLE,
    HIGH_CUT_ANGLE,
    POWER_MAY_BE_INSUFFICIENT,
    SPIN_PREVIEW_UNCALIBRATED,
    BANK_REBOUND_UNCALIBRATED
}

data class ShotPlan(
    val route: ShotRoute,
    val cuePath: List<Vec2>,
    val objectPath: List<Vec2>,
    val ghostBallCenter: Vec2,
    val cushionContact: Vec2?,
    val cutAngleDegrees: Double,
    val cueToGhostDistance: Double,
    val estimatedObjectTravel: Double,
    val estimatedPowerReach: Double,
    val predictedCueAfterContactDirection: Vec2?,
    val warnings: Set<ShotWarning>
) {
    val isClear: Boolean
        get() = ShotWarning.CUE_PATH_BLOCKED !in warnings &&
            ShotWarning.OBJECT_PATH_BLOCKED !in warnings &&
            ShotWarning.BALLS_OVERLAP !in warnings &&
            ShotWarning.INVALID_OR_OUTSIDE_TABLE !in warnings
}

sealed interface ShotPlanningResult {
    data class Success(val plan: ShotPlan) : ShotPlanningResult
    data class Failure(val reason: FailureReason) : ShotPlanningResult
}

enum class FailureReason {
    INVALID_INPUT,
    BALLS_OVERLAP,
    NO_VALID_ROUTE
}

/**
 * Deterministic geometry planner for a user-operated visual training guide.
 *
 * Coordinates must be aspect-correct table coordinates. This class does not
 * inspect game memory, inject input, or automate a shot.
 *
 * Power, spin response and cushion restitution are advisory estimates until
 * calibrated against measured shots on the actual table/game version.
 */
object ShotPlanner {

    fun planBank(request: ShotRequest, cushion: Cushion): ShotPlanningResult {
        if (!valid(request)) return ShotPlanningResult.Failure(FailureReason.INVALID_INPUT)
        if (request.cueBall.center.distanceTo(request.objectBall.center) <
            request.cueBall.radius + request.objectBall.radius) {
            return ShotPlanningResult.Failure(FailureReason.BALLS_OVERLAP)
        }
        val candidate = bankCandidate(request, cushion)
            ?: return ShotPlanningResult.Failure(FailureReason.NO_VALID_ROUTE)
        return ShotPlanningResult.Success(candidate)
    }

    fun plan(request: ShotRequest, includeBankRoutes: Boolean = true): ShotPlanningResult {
        if (!valid(request)) return ShotPlanningResult.Failure(FailureReason.INVALID_INPUT)

        val cue = request.cueBall
        val target = request.objectBall
        if (cue.center.distanceTo(target.center) < cue.radius + target.radius) {
            return ShotPlanningResult.Failure(FailureReason.BALLS_OVERLAP)
        }

        val candidates = mutableListOf<ShotPlan>()
        directCandidate(request)?.let(candidates::add)

        if (includeBankRoutes) {
            Cushion.values().forEach { cushion ->
                bankCandidate(request, cushion)?.let(candidates::add)
            }
        }

        if (candidates.isEmpty()) return ShotPlanningResult.Failure(FailureReason.NO_VALID_ROUTE)

        // Prefer a clear route. Among equally clear routes, prefer the shorter one.
        val best = candidates.minByOrNull { candidate ->
            val blockedPenalty =
                (if (ShotWarning.CUE_PATH_BLOCKED in candidate.warnings) 1_000.0 else 0.0) +
                (if (ShotWarning.OBJECT_PATH_BLOCKED in candidate.warnings) 1_000.0 else 0.0)
            blockedPenalty + candidate.cueToGhostDistance + candidate.estimatedObjectTravel
        } ?: return ShotPlanningResult.Failure(FailureReason.NO_VALID_ROUTE)

        return ShotPlanningResult.Success(best)
    }

    private fun valid(r: ShotRequest): Boolean {
        val values = listOf(
            r.cueBall.radius, r.objectBall.radius, r.power,
            r.cueBall.center.x, r.cueBall.center.y,
            r.objectBall.center.x, r.objectBall.center.y,
            r.targetPocket.center.x, r.targetPocket.center.y
        )
        if (values.any { !it.isFinite() }) return false
        if (r.cueBall.radius <= 0.0 || r.objectBall.radius <= 0.0) return false
        if (r.power !in 0.0..1.0) return false
        if (!r.table.bounds.contains(r.cueBall.center) ||
            !r.table.bounds.contains(r.objectBall.center) ||
            !r.table.bounds.contains(r.targetPocket.center)) return false
        return true
    }

    private fun directCandidate(r: ShotRequest): ShotPlan? {
        val objectDirection = (r.targetPocket.center - r.objectBall.center).normalized() ?: return null
        val ghost = r.objectBall.center - objectDirection * (r.cueBall.radius + r.objectBall.radius)
        val cueDirection = (ghost - r.cueBall.center).normalized() ?: return null
        return buildPlan(
            request = r,
            route = ShotRoute.DIRECT,
            ghost = ghost,
            cueDirection = cueDirection,
            objectDirection = objectDirection,
            objectPath = listOf(r.objectBall.center, r.targetPocket.center),
            cushionContact = null
        )
    }

    private fun bankCandidate(r: ShotRequest, cushion: Cushion): ShotPlan? {
        val radius = r.objectBall.radius
        val bounds = r.table.bounds
        val rail = when (cushion) {
            Cushion.LEFT -> bounds.left + radius
            Cushion.RIGHT -> bounds.right - radius
            Cushion.TOP -> bounds.top + radius
            Cushion.BOTTOM -> bounds.bottom - radius
        }

        val pocket = r.targetPocket.center
        val mirroredPocket = when (cushion) {
            Cushion.LEFT, Cushion.RIGHT -> Vec2(2.0 * rail - pocket.x, pocket.y)
            Cushion.TOP, Cushion.BOTTOM -> Vec2(pocket.x, 2.0 * rail - pocket.y)
        }

        val delta = mirroredPocket - r.objectBall.center
        val denominator = when (cushion) {
            Cushion.LEFT, Cushion.RIGHT -> delta.x
            Cushion.TOP, Cushion.BOTTOM -> delta.y
        }
        if (kotlin.math.abs(denominator) < Vec2.EPSILON) return null

        val startAxis = when (cushion) {
            Cushion.LEFT, Cushion.RIGHT -> r.objectBall.center.x
            Cushion.TOP, Cushion.BOTTOM -> r.objectBall.center.y
        }
        val t = (rail - startAxis) / denominator
        if (t <= 0.0 || t >= 1.0) return null

        val contact = r.objectBall.center + delta * t
        val withinOtherAxis = when (cushion) {
            Cushion.LEFT, Cushion.RIGHT ->
                contact.y in (bounds.top + radius)..(bounds.bottom - radius)
            Cushion.TOP, Cushion.BOTTOM ->
                contact.x in (bounds.left + radius)..(bounds.right - radius)
        }
        if (!withinOtherAxis) return null

        val incoming = (contact - r.objectBall.center).normalized() ?: return null
        val ghost = r.objectBall.center - incoming * (r.cueBall.radius + r.objectBall.radius)
        val cueDirection = (ghost - r.cueBall.center).normalized() ?: return null

        val route = when (cushion) {
            Cushion.LEFT -> ShotRoute.BANK_LEFT
            Cushion.RIGHT -> ShotRoute.BANK_RIGHT
            Cushion.TOP -> ShotRoute.BANK_TOP
            Cushion.BOTTOM -> ShotRoute.BANK_BOTTOM
        }
        return buildPlan(
            request = r,
            route = route,
            ghost = ghost,
            cueDirection = cueDirection,
            objectDirection = incoming,
            objectPath = listOf(r.objectBall.center, contact, pocket),
            cushionContact = contact
        )
    }

    private fun buildPlan(
        request: ShotRequest,
        route: ShotRoute,
        ghost: Vec2,
        cueDirection: Vec2,
        objectDirection: Vec2,
        objectPath: List<Vec2>,
        cushionContact: Vec2?
    ): ShotPlan {
        val cue = request.cueBall
        val target = request.objectBall
        val cueToGhost = ghost.distanceTo(cue.center)
        val cueSegmentBlocked = request.blockers.any { blocker ->
            segmentHitsBall(cue.center, ghost, cue.radius + blocker.radius, blocker.center)
        }
        val objectSegmentBlocked = objectPath.zipWithNext().any { (a, b) ->
            request.blockers.any { blocker ->
                segmentHitsBall(a, b, target.radius + blocker.radius, blocker.center)
            }
        }

        val dot = (cueDirection.x * objectDirection.x + cueDirection.y * objectDirection.y)
            .coerceIn(-1.0, 1.0)
        val cutAngle = Math.toDegrees(acos(dot))
        val objectTravel = objectPath.zipWithNext().sumOf { (a, b) -> a.distanceTo(b) }

        val bounds = request.table.bounds
        val tableDiagonal = sqrt(
            (bounds.right - bounds.left) * (bounds.right - bounds.left) +
                (bounds.bottom - bounds.top) * (bounds.bottom - bounds.top)
        )
        val powerReach = tableDiagonal * request.power * request.table.powerDistanceFactor

        val spin = request.spin.clamped()
        val tangent = Vec2(-objectDirection.y, objectDirection.x)
        val normalComponent = objectDirection * spin.vertical * 0.22
        val sideComponent = tangent * spin.side * 0.18
        val cueResidual = (cueDirection - objectDirection * dot) + normalComponent + sideComponent
        val postContactDirection = cueResidual.normalized()

        val warnings = linkedSetOf<ShotWarning>()
        if (cueSegmentBlocked) warnings += ShotWarning.CUE_PATH_BLOCKED
        if (objectSegmentBlocked) warnings += ShotWarning.OBJECT_PATH_BLOCKED
        if (cutAngle > 65.0) warnings += ShotWarning.HIGH_CUT_ANGLE
        if (powerReach < objectTravel) warnings += ShotWarning.POWER_MAY_BE_INSUFFICIENT
        if (spin.side != 0.0 || spin.vertical != 0.0) {
            warnings += ShotWarning.SPIN_PREVIEW_UNCALIBRATED
        }
        if (route != ShotRoute.DIRECT) warnings += ShotWarning.BANK_REBOUND_UNCALIBRATED

        return ShotPlan(
            route = route,
            cuePath = listOf(cue.center, ghost),
            objectPath = objectPath,
            ghostBallCenter = ghost,
            cushionContact = cushionContact,
            cutAngleDegrees = cutAngle,
            cueToGhostDistance = cueToGhost,
            estimatedObjectTravel = objectTravel,
            estimatedPowerReach = powerReach,
            predictedCueAfterContactDirection = postContactDirection,
            warnings = warnings
        )
    }

    private fun segmentHitsBall(
        start: Vec2,
        end: Vec2,
        combinedRadius: Double,
        center: Vec2
    ): Boolean {
        val segment = end - start
        val lengthSquared = segment.x * segment.x + segment.y * segment.y
        if (lengthSquared <= Vec2.EPSILON) return center.distanceTo(start) < combinedRadius

        val relative = center - start
        val t = ((relative.x * segment.x + relative.y * segment.y) / lengthSquared)
            .coerceIn(0.0, 1.0)
        val closest = start + segment * t
        return closest.distanceTo(center) < combinedRadius
    }
}
