package com.stratum.ml

import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

class InspectionDomainTest {
    private val bytes = File("src/main/assets", InspectionDomain.FILE).readBytes()
    private val domain = InspectionDomain.load(bytes)

    @Test fun knownDirectionsAreIndependentOfMagnitude() {
        val direction = FloatArray(InferenceEngine.CHANNELS)
        ByteBuffer.wrap(bytes, 8, bytes.size - 8).order(ByteOrder.LITTLE_ENDIAN)
            .asFloatBuffer().get(direction)
        assertTrue(domain.accepts(direction))
        assertTrue(domain.accepts(FloatArray(direction.size) { 17f * direction[it] }))
    }

    @Test fun unsupportedIsDistinctFromASoundAssessment() {
        assertFalse(domain.accepts(FloatArray(InferenceEngine.CHANNELS)))
        val unsupported: InspectionResult = InspectionResult.OutsideDomain
        assertTrue(unsupported.detections.isEmpty())
        assertNotEquals(InspectionResult.Assessed(emptyList()), unsupported)
    }

    @Test(expected = IllegalArgumentException::class)
    fun truncatedWeightsAreAnError() {
        InspectionDomain.load(bytes.copyOf(bytes.size - 1))
    }

    @Test(expected = IllegalStateException::class)
    fun invalidInferenceIsAnError() {
        domain.accepts(FloatArray(InferenceEngine.CHANNELS) { Float.NaN })
    }
}
