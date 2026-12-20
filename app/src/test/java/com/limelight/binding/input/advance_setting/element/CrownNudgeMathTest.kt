package com.limelight.binding.input.advance_setting.element

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class CrownNudgeMathTest {
    @Test fun scalesExposePixelPresets() {
        assertArrayEquals(floatArrayOf(1.0f, 0.5f), CrownNudgeMath.SCALES, 0.0001f)
    }

    @Test fun clampedTargetMovesWithinBounds() {
        assertEquals(120, CrownNudgeMath.clampedTarget(100, 20, 0, 1000))
        assertEquals(80, CrownNudgeMath.clampedTarget(100, -20, 0, 1000))
    }

    @Test fun clampedTargetClampsAtMinAndMax() {
        assertEquals(0, CrownNudgeMath.clampedTarget(3, -10, 0, 1000))
        assertEquals(1000, CrownNudgeMath.clampedTarget(995, 10, 0, 1000))
        assertEquals(24, CrownNudgeMath.clampedTarget(24, 0, 24, 24))
    }

    @Test fun clampedTargetZeroDeltaKeepsCurrentWhenInBounds() {
        assertEquals(250, CrownNudgeMath.clampedTarget(250, 0, 0, 1000))
    }

    @Test fun clampedTargetGuardsAgainstInvertedBounds() {
        assertEquals(42, CrownNudgeMath.clampedTarget(42, 10, 100, 0))
        assertEquals(42, CrownNudgeMath.clampedTarget(42, -10, 50, 25))
    }

    @Test fun consumeDeltaAtFullScaleSplitsWholeAndFractionalPixels() {
        val (step, remainder) = CrownNudgeMath.consumeDelta(0f, 10.7f, 1.0f)
        assertEquals(10, step)
        assertEquals(0.7f, remainder, 0.0001f)
    }

    @Test fun consumeDeltaAccumulatesSubPixelMovesAtFullScale() {
        var acc = 0f
        val steps = ArrayList<Int>()
        repeat(4) {
            val result = CrownNudgeMath.consumeDelta(acc, 0.4f, 1.0f)
            steps.add(result.first)
            acc = result.second
        }
        assertEquals(listOf(0, 0, 1, 0), steps)
        assertEquals(0.6f, acc, 0.0001f)
    }

    @Test fun consumeDeltaHalfScaleAccumulatesPositiveSmallMoves() {
        var acc = 0f
        val steps = ArrayList<Int>()
        repeat(3) {
            val result = CrownNudgeMath.consumeDelta(acc, 1.0f, 0.5f)
            steps.add(result.first)
            acc = result.second
        }
        assertEquals(listOf(0, 1, 0), steps)
        assertEquals(0.5f, acc, 0.0001f)
    }

    @Test fun consumeDeltaHalfScaleAccumulatesNegativeSmallMoves() {
        var acc = 0f
        val steps = ArrayList<Int>()
        repeat(3) {
            val result = CrownNudgeMath.consumeDelta(acc, -1.0f, 0.5f)
            steps.add(result.first)
            acc = result.second
        }
        assertEquals(listOf(0, -1, 0), steps)
        assertEquals(-0.5f, acc, 0.0001f)
    }

    @Test fun consumeDeltaTruncatesTowardZeroForNegativeDeltas() {
        val (step, remainder) = CrownNudgeMath.consumeDelta(0f, -3.6f, 1.0f)
        assertEquals(-3, step)
        assertEquals(-0.6f, remainder, 0.0001f)
    }

    @Test fun consumeDeltaCarriesNegativeRemainderIntoNextMove() {
        val first = CrownNudgeMath.consumeDelta(0f, -0.6f, 1.0f)
        assertEquals(0, first.first)
        assertEquals(-0.6f, first.second, 0.0001f)
        val second = CrownNudgeMath.consumeDelta(first.second, -0.4f, 1.0f)
        assertEquals(-1, second.first)
        assertEquals(0f, second.second, 0.0001f)
    }

    @Test fun consumeDeltaKeepsTotalConservationAcrossMixedMoves() {
        var acc = 0f
        var totalSteps = 0
        val deltas = floatArrayOf(0.3f, 0.3f, 0.3f, 0.3f, -0.5f, -0.25f)
        for (delta in deltas) {
            val result = CrownNudgeMath.consumeDelta(acc, delta, 0.5f)
            totalSteps += result.first
            acc = result.second
        }
        val total = deltas.sum() * 0.5f
        assertEquals(total, totalSteps + acc, 0.0001f)
    }

    @Test fun consumeDeltaZeroRawDeltaReturnsNoStepAndKeepsRemainder() {
        val result = CrownNudgeMath.consumeDelta(0.25f, 0f, 0.5f)
        assertEquals(0, result.first)
        assertEquals(0.25f, result.second, 0.0001f)
    }
}
