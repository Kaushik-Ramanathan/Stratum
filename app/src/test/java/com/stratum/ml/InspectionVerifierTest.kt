package com.stratum.ml

import com.stratum.ml.InspectionVerifier.Decision
import com.stratum.ml.InspectionVerifier.Evidence
import java.io.File
import org.junit.Assert.*
import org.junit.Test

class InspectionVerifierTest {
    private val weights = File("src/main/assets", InspectionVerifier.FILE).readBytes()
    private val agrees = Evidence(false, true, .9f)

    @Test fun uncertainFramesGetNoFindingOrClearance() {
        val uncertain = floatArrayOf(.22f, .20f, .21f, .19f, .18f)
        assertEquals(Decision.REVIEW, Evidence(false, false, .1f).decide(uncertain))
        assertEquals(Decision.REVIEW, agrees.decide(floatArrayOf(0f, 0f, .4f, 0f, .6f)))
        assertNotEquals(InspectionResult.Assessed(emptyList()), InspectionResult.Inconclusive)
        assertTrue(InspectionResult.Inconclusive.detections.isEmpty())
    }

    @Test fun soundRequiresCorroboration() {
        val p = floatArrayOf(0f, 0f, 0f, .1f, .9f)
        assertEquals(Decision.SOUND, agrees.decide(p))
        assertEquals(Decision.REVIEW, Evidence(false, true, .5f).decide(p))
        assertEquals(Decision.REVIEW, Evidence(false, false, .05f).decide(p))
        assertEquals(Decision.OUTSIDE, Evidence(true, true, .9f).decide(p))
    }

    @Test fun disputedDefectIsNotAnAlert() {
        val p = floatArrayOf(.82f, .04f, .04f, .03f, .07f)
        assertEquals(Decision.REVIEW, agrees.decide(p))
        assertEquals(Decision.DEFECT, Evidence(false, false, .03f).decide(p))
    }

    @Test(expected = IllegalStateException::class)
    fun invalidProbabilitiesCannotClearEquipment() {
        agrees.decide(floatArrayOf(Float.NaN, 0f, 0f, 0f, 1f))
    }

    @Test(expected = IllegalArgumentException::class)
    fun damagedVerifierIsRejected() {
        InspectionVerifier.load(weights.copyOf(weights.size - 1))
    }

    @Test fun supportIsInvariantToFeatureScale() {
        val verifier = InspectionVerifier.load(weights)
        val spatial = FloatArray(49 * 960) { ((it * 5) % 23 - 11).toFloat() }
        val mean = Tensor.globalAvgPool(spatial, 7, 7, 960)
        val a = verifier.checkFrame(mean, spatial)
        val b = verifier.checkFrame(FloatArray(960) { 2f * mean[it] }, FloatArray(spatial.size) { 2f * spatial[it] })
        assertEquals(a.soundSupport, b.soundSupport, 1e-5f)
        assertEquals(a.outside, b.outside)
        assertEquals(a.favorsSound, b.favorsSound)
    }
}
