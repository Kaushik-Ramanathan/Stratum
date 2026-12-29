package com.stratum.ml

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.util.Base64
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Assume.assumeNotNull
import org.junit.Test
import java.io.File
import java.util.zip.ZipFile

class CameraInferenceTest {
    // Optional offline benchmark. The host supplies a ZIP of numbered PNGs in the
    // debug app's private cache. Ground truth stays on the host, outside the APK.
    @Test fun runLocalHoldout() {
        val args = InstrumentationRegistry.getArguments()
        assumeNotNull(args.getString("holdout"))
        val cache = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir
        val model = ModelManager.getInstance()
        assertTrue("Primary classifier must be active", model.isEndToEndModelActive())
        assertEquals(InferenceEngine.DEFAULT_CONFIDENCE_THRESHOLD, model.getConfidenceThreshold(), 0f)
        ZipFile(File(cache, "inspection-holdout.zip")).use { photos ->
            assertTrue(photos.size() > 0)
            File(cache, "inspection-predictions.txt").bufferedWriter().use { output ->
                for (index in 0 until photos.size()) {
                    val entry = checkNotNull(photos.getEntry("$index.png"))
                    val image = photos.getInputStream(entry).use { checkNotNull(BitmapFactory.decodeStream(it)) }
                    val result = model.runInference(image)
                    val tag = when (result) {
                        InspectionResult.OutsideDomain -> "OTHER"
                        InspectionResult.Inconclusive -> "REVIEW"
                        is InspectionResult.Assessed ->
                            result.detections.firstOrNull()?.canonicalCategory ?: "SOUND_EQUIPMENT"
                    }
                    output.appendLine(tag)
                    image.recycle()
                }
            }
        }
    }

    @Test fun blankFramesNeverBecomeDefectsOrSoundEquipment() {
        val bitmap = Bitmap.createBitmap(224, 224, Bitmap.Config.ARGB_8888)
        for (color in listOf(Color.BLACK, Color.GRAY, Color.RED, Color.WHITE)) {
            bitmap.eraseColor(color)
            val result = ModelManager.getInstance().runInference(bitmap)
            assertSame(InspectionResult.OutsideDomain, result)
            assertTrue(result.detections.isEmpty())
            assertFalse(bitmap.isRecycled)
        }
    }

    // Supply local fixtures through the test runner. Never package benchmark photos.
    @Test fun checkLocalPhoto() {
        val args = InstrumentationRegistry.getArguments()
        val sample = args.getString("photo")
        assumeNotNull(sample)
        val bytes = Base64.decode(sample, Base64.DEFAULT)
        val image = checkNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size))
        val result = ModelManager.getInstance().runInference(image)
        assertFalse(image.isRecycled)
        val label = when (result) {
            InspectionResult.OutsideDomain -> "OTHER"
            InspectionResult.Inconclusive -> "REVIEW"
            is InspectionResult.Assessed -> result.detections.firstOrNull()?.canonicalCategory ?: "SOUND_EQUIPMENT"
        }
        assertEquals(args.getString("expected"), label)
    }
}
