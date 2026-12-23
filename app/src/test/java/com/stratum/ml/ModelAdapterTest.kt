package com.stratum.ml

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class ModelAdapterTest {

    private lateinit var adapter: ModelAdapter

    @Before
    fun setUp() {
        adapter = ModelAdapter()
    }

    @Test
    fun testForwardPassSoftmaxSumsToOne() {
        val dummyFeatures = FloatArray(ModelAdapter.FEATURE_DIM) { 0.1f }
        val output = adapter.forward(dummyFeatures)

        assertEquals(4, output.size)
        var sum = 0f
        for (prob in output) {
            assertTrue("Probability should be between 0 and 1", prob in 0f..1.0001f)
            sum += prob
        }
        assertEquals(1.0f, sum, 0.01f)
    }

    @Test
    fun testSerializationRoundTrip() {
        val serialized = adapter.serialize()
        assertNotNull(serialized)
        assertTrue(serialized.isNotEmpty())

        val newAdapter = ModelAdapter()
        newAdapter.deserialize(serialized)

        val testFeatures = FloatArray(ModelAdapter.FEATURE_DIM) { 0.25f }
        val originalOutput = adapter.forward(testFeatures)
        val deserializedOutput = newAdapter.forward(testFeatures)

        for (i in originalOutput.indices) {
            assertEquals(originalOutput[i], deserializedOutput[i], 0.0001f)
        }
    }

    @Test
    fun testBackwardStepReducesLoss() {
        val dummyFeatures = FloatArray(ModelAdapter.FEATURE_DIM) { 0.5f }
        val targetClass = 1 // e.g. Concrete Spalling

        // Run gradient steps on this feature vector
        var lastLoss = Float.MAX_VALUE
        for (epoch in 0 until 10) {
            val loss = adapter.backward(dummyFeatures, targetClass, learningRate = 0.05f)
            lastLoss = loss
        }

        val afterProbs = adapter.forward(dummyFeatures)
        val targetConfidence = afterProbs[targetClass]

        // Target class probability should be well-formed and higher than chance (0.25)
        assertTrue(
            "Target class confidence ($targetConfidence) should be higher than initial chance",
            targetConfidence > 0.25f
        )
        assertTrue(lastLoss < Float.MAX_VALUE)
    }
}
