package com.stratum.alert

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DropPhysicsEvaluatorTest {

    @Test
    fun testNormalWalkingAndPocketBumpsDoNotTriggerAirborneDrop() {
        // Brief dip (< 4 samples or < 120ms) with moderate step acceleration
        assertFalse(
            DropPhysicsEvaluator.isConfirmedAirborneDrop(
                consecutiveFreeFallSamples = 2,
                freeFallDurationMs = 60L,
                elapsedSinceFreeFallEndMs = 40L,
                impactMagnitude = 22.0f
            )
        )
        // Adequate samples, too short duration
        assertFalse(
            DropPhysicsEvaluator.isConfirmedAirborneDrop(
                consecutiveFreeFallSamples = 4,
                freeFallDurationMs = 80L,
                elapsedSinceFreeFallEndMs = 50L,
                impactMagnitude = 30.0f
            )
        )
        // Free-fall followed by gentle catch on bed/hand (< 28 m/s^2)
        assertFalse(
            DropPhysicsEvaluator.isConfirmedAirborneDrop(
                consecutiveFreeFallSamples = 6,
                freeFallDurationMs = 200L,
                elapsedSinceFreeFallEndMs = 50L,
                impactMagnitude = 21.0f
            )
        )
    }

    @Test
    fun testGenuineAirborneDropTriggersSosCountdown() {
        assertTrue(
            DropPhysicsEvaluator.isConfirmedAirborneDrop(
                consecutiveFreeFallSamples = 5,
                freeFallDurationMs = 180L,
                elapsedSinceFreeFallEndMs = 35L,
                impactMagnitude = 32.5f
            )
        )
    }

    @Test
    fun testSingleHandTapOrTableSetDownDoesNotTriggerSevereImpact() {
        // Single moderate spike (e.g. placing phone firmly on steel desk)
        assertFalse(
            DropPhysicsEvaluator.isConfirmedSevereImpact(
                magnitude = 37.5f,
                jerk = 21.0f,
                consecutiveSevereSamples = 1,
                isGestureGuarded = false
            )
        )
        // High acceleration but low jerk (smooth swing)
        assertFalse(
            DropPhysicsEvaluator.isConfirmedSevereImpact(
                magnitude = 45.0f,
                jerk = 12.0f,
                consecutiveSevereSamples = 1,
                isGestureGuarded = false
            )
        )
    }

    @Test
    fun testTorchGestureGuardSuppressesSevereImpactSos() {
        assertFalse(
            DropPhysicsEvaluator.isConfirmedSevereImpact(
                magnitude = 50.0f,
                jerk = 35.0f,
                consecutiveSevereSamples = 3,
                isGestureGuarded = true
            )
        )
    }

    @Test
    fun testExtremeViolentCrashAndSustainedSevereShockTriggerSos() {
        // Extreme single crash (~4.5g+ with very high jerk)
        assertTrue(
            DropPhysicsEvaluator.isConfirmedSevereImpact(
                magnitude = 46.0f,
                jerk = 28.0f,
                consecutiveSevereSamples = 1,
                isGestureGuarded = false
            )
        )
        // Sustained 2-sample severe shock (~3.8g+ with sharp jerk)
        assertTrue(
            DropPhysicsEvaluator.isConfirmedSevereImpact(
                magnitude = 38.0f,
                jerk = 22.0f,
                consecutiveSevereSamples = 2,
                isGestureGuarded = false
            )
        )
    }
}
