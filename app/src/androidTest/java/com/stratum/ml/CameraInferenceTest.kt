package com.stratum.ml

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.util.Base64
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Assume.assumeNotNull
import org.junit.Test

class CameraInferenceTest {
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
            is InspectionResult.Assessed -> result.detections.firstOrNull()?.canonicalCategory ?: "SOUND_EQUIPMENT"
        }
        assertEquals(args.getString("expected"), label)
    }
}
