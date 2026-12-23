package com.stratum.ml

import android.util.Log
import com.stratum.data.model.CorrectionEntity
import com.stratum.data.model.DefectClass
import com.stratum.data.model.TrainingMetrics
import com.stratum.data.model.toFloatArray
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * On-device adapter trainer.
 * Runs mini-batch SGD on the model adapter using stored corrections.
 */
class AdapterTrainer {
    companion object {
        const val TAG = "AdapterTrainer"
        const val DEFAULT_EPOCHS = 12
        const val DEMO_FEW_SHOT_EPOCHS = 20
        const val BATCH_SIZE = 4
        const val INITIAL_LR = 0.002f
        const val DEMO_FEW_SHOT_LR = 0.015f
        const val LR_DECAY = 0.96f // per epoch
        const val MIN_CORRECTIONS = 1
    }

    /**
     * Train adapter on correction data.
     * Returns the updated adapter (original is not modified).
     */
    suspend fun trainOnCorrections(
        corrections: List<CorrectionEntity>,
        adapter: ModelAdapter,
        epochs: Int = if (corrections.size <= 5) DEMO_FEW_SHOT_EPOCHS else DEFAULT_EPOCHS,
        onProgress: (TrainingMetrics) -> Unit = {}
    ): ModelAdapter = withContext(Dispatchers.Default) {
        require(corrections.size >= MIN_CORRECTIONS) {
            "Need at least $MIN_CORRECTIONS corrections, got ${corrections.size}"
        }

        val trainAdapter = adapter.clone()
        val startTime = System.currentTimeMillis()

        // Prepare training data: extract feature vectors and labels
        val trainingData = corrections.mapNotNull { correction ->
            val features = correction.featureVector?.toFloatArray() ?: return@mapNotNull null
            val label = getTargetLabel(correction)
            Pair(features, label)
        }

        if (trainingData.isEmpty()) {
            Log.w(TAG, "No valid training data found in corrections")
            return@withContext adapter
        }

        val isFewShotDemo = trainingData.size <= 5
        var learningRate = if (isFewShotDemo) DEMO_FEW_SHOT_LR else INITIAL_LR

        Log.i(TAG, "Training on ${trainingData.size} samples for $epochs epochs (fewShotDemo=$isFewShotDemo, lr=$learningRate)")

        for (epoch in 0 until epochs) {
            val shuffled = trainingData.shuffled()
            var epochLoss = 0f
            var correct = 0
            var total = 0

            // Mini-batch training
            for (batch in shuffled.chunked(BATCH_SIZE)) {
                for ((features, label) in batch) {
                    val loss = trainAdapter.backward(features, label, learningRate)
                    epochLoss += loss

                    // Track accuracy
                    val (predicted, _) = trainAdapter.predict(features)
                    if (predicted == label) correct++
                    total++
                }
            }

            val avgLoss = epochLoss / total
            val accuracy = correct.toFloat() / total
            learningRate *= LR_DECAY

            val metrics = TrainingMetrics(
                epoch = epoch + 1,
                loss = avgLoss,
                accuracy = accuracy,
                correctionCount = trainingData.size,
                durationMs = System.currentTimeMillis() - startTime
            )
            onProgress(metrics)

            Log.d(TAG, "Epoch ${epoch + 1}/$epochs — loss: %.4f, accuracy: %.2f%%, lr: %.6f".format(
                avgLoss, accuracy * 100, learningRate
            ))
        }

        val totalDuration = System.currentTimeMillis() - startTime
        Log.i(TAG, "Training complete in ${totalDuration}ms")

        trainAdapter
    }

    /**
     * Evaluate adapter accuracy on a set of corrections.
     */
    suspend fun evaluateAccuracy(
        corrections: List<CorrectionEntity>,
        adapter: ModelAdapter
    ): Float = withContext(Dispatchers.Default) {
        val testData = corrections.mapNotNull { correction ->
            val features = correction.featureVector?.toFloatArray() ?: return@mapNotNull null
            val label = getTargetLabel(correction)
            Pair(features, label)
        }

        if (testData.isEmpty()) return@withContext 0f

        var correct = 0
        for ((features, label) in testData) {
            val (predicted, _) = adapter.predict(features)
            if (predicted == label) correct++
        }

        correct.toFloat() / testData.size
    }

    /**
     * Evaluate average confidence of target label on a set of corrections.
     * Demonstrates visible confidence shift even with few-shot samples.
     */
    suspend fun evaluateConfidence(
        corrections: List<CorrectionEntity>,
        adapter: ModelAdapter
    ): Float = withContext(Dispatchers.Default) {
        val testData = corrections.mapNotNull { correction ->
            val features = correction.featureVector?.toFloatArray() ?: return@mapNotNull null
            val label = getTargetLabel(correction)
            Pair(features, label)
        }

        if (testData.isEmpty()) return@withContext 0f

        var totalConfidence = 0f
        for ((features, label) in testData) {
            val probs = adapter.forward(features)
            totalConfidence += probs.getOrElse(label) { 0f }
        }

        totalConfidence / testData.size
    }

    /**
     * Determine the correct label from a correction:
     * - FP: model said defect, worker says no → label is NONE
     * - FN / RECLASSIFY / ADJUST: label is determined from correctedClass
     */
    private fun getTargetLabel(correction: CorrectionEntity): Int {
        if (correction.correctionType == "FP") {
            return DefectClass.NONE.index
        }
        val correctedClass = correction.correctedClass?.trim()
        if (!correctedClass.isNullOrBlank()) {
            return DefectClass.fromLabel(correctedClass).index
        }
        return DefectClass.CRACK.index
    }
}
