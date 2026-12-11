package com.mino.poolliner.physics

import com.mino.poolliner.geometry.Ball
import com.mino.poolliner.geometry.Pocket
import com.mino.poolliner.geometry.TableBounds
import com.mino.poolliner.geometry.Vec2
import org.junit.Assert.*
import org.junit.Test

class ShotPlannerTest {
    private val bounds = TableBounds(0.0, 0.0, 2.0, 1.0)
    private val table = ShotTable(
        bounds = bounds,
        pockets = listOf(
            Pocket(Vec2(0.0, 0.0)), Pocket(Vec2(1.0, 0.0)), Pocket(Vec2(2.0, 0.0)),
            Pocket(Vec2(0.0, 1.0)), Pocket(Vec2(1.0, 1.0)), Pocket(Vec2(2.0, 1.0))
        )
    )

    @Test
    fun directShotBuildsGhostBallAndTwoSegments() {
        val request = ShotRequest(
            cueBall = Ball(Vec2(0.35, 0.5), 0.025),
            objectBall = Ball(Vec2(0.9, 0.5), 0.025),
            targetPocket = Pocket(Vec2(1.8, 0.5)),
            blockers = emptyList(),
            table = table,
            power = 0.8
        )

        val result = ShotPlanner.plan(request, includeBankRoutes = false)
        assertTrue(result is ShotPlanningResult.Success)
        val plan = (result as ShotPlanningResult.Success).plan
        assertEquals(ShotRoute.DIRECT, plan.route)
        assertEquals(0.85, plan.ghostBallCenter.x, 0.000001)
        assertEquals(0.5, plan.ghostBallCenter.y, 0.000001)
        assertTrue(plan.isClear)
    }

    @Test
    fun directShotDetectsBlockingBall() {
        val request = ShotRequest(
            cueBall = Ball(Vec2(0.25, 0.5), 0.03),
            objectBall = Ball(Vec2(1.0, 0.5), 0.03),
            targetPocket = Pocket(Vec2(1.8, 0.5)),
            blockers = listOf(Ball(Vec2(0.62, 0.5), 0.03)),
            table = table
        )

        val result = ShotPlanner.plan(request, includeBankRoutes = false) as ShotPlanningResult.Success
        assertTrue(ShotWarning.CUE_PATH_BLOCKED in result.plan.warnings)
        assertFalse(result.plan.isClear)
    }

    @Test
    fun bankShotCandidateContainsCushionContact() {
        val request = ShotRequest(
            cueBall = Ball(Vec2(0.65, 0.52), 0.025),
            objectBall = Ball(Vec2(1.15, 0.52), 0.025),
            targetPocket = Pocket(Vec2(0.12, 0.18)),
            blockers = emptyList(),
            table = table,
            power = 0.9
        )

        val result = ShotPlanner.planBank(request, Cushion.LEFT)
        assertTrue(result is ShotPlanningResult.Success)
        val plan = (result as ShotPlanningResult.Success).plan
        assertEquals(ShotRoute.BANK_LEFT, plan.route)
        assertNotNull(plan.cushionContact)
        assertEquals(3, plan.objectPath.size)
        assertEquals(
            bounds.left + request.objectBall.radius,
            plan.cushionContact!!.x,
            0.000001
        )
    }

    @Test
    fun spinValuesAreClampedToNormalizedRange() {
        val spin = ShotSpin(side = -4.0, vertical = 2.5).clamped()
        assertEquals(-1.0, spin.side, 0.0)
        assertEquals(1.0, spin.vertical, 0.0)
    }

    @Test
    fun powerMustBeNormalized() {
        val request = ShotRequest(
            cueBall = Ball(Vec2(0.3, 0.5), 0.025),
            objectBall = Ball(Vec2(0.9, 0.5), 0.025),
            targetPocket = Pocket(Vec2(1.8, 0.5)),
            blockers = emptyList(),
            table = table,
            power = 1.5
        )
        assertEquals(
            ShotPlanningResult.Failure(FailureReason.INVALID_INPUT),
            ShotPlanner.plan(request)
        )
    }
}
