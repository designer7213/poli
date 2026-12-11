package com.mino.poolliner.geometry

import org.junit.Assert.*
import org.junit.Test

class PoolGeometryTest {
    @Test fun straightShotProducesGhostPointBehindObjectBall() {
        val cue = Ball(Vec2(0.1, 0.5), 0.02)
        val objectBall = Ball(Vec2(0.5, 0.5), 0.02)
        val pocket = Pocket(Vec2(0.9, 0.5))
        val result = PoolGeometry.directAim(cue, objectBall, pocket)
        assertTrue(result is AimResult.Success)
        val solution = (result as AimResult.Success).solution
        assertEquals(0.46, solution.ghostBallCenter.x, 1e-6)
        assertEquals(0.5, solution.ghostBallCenter.y, 1e-6)
        assertEquals(0.0, solution.cutAngleDegrees, 1e-6)
    }

    @Test fun overlappingBallsAreRejected() {
        val result = PoolGeometry.directAim(
            Ball(Vec2(0.5, 0.5), 0.03),
            Ball(Vec2(0.54, 0.5), 0.03),
            Pocket(Vec2(0.9, 0.5))
        )
        assertEquals(Reason.OVERLAPPING_BALLS, (result as AimResult.Failure).reason)
    }
}
