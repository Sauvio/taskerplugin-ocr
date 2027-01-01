package io.github.sauvio.ocr

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.preference.PreferenceManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.sauvio.ocr.utils.BitmapUtils
import io.github.sauvio.ocr.utils.Constants
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Turning on Adaptive Threshold used to make every Tasker run report
 * "No implementation found for long org.opencv.core.Mat.n_Mat()": OpenCV's Java bindings never load
 * their own native library, and the only place this app asked for it was MainActivity.onResume, which
 * a background action never passes through.
 *
 * This calls the preprocessing entry point from a process in which no screen was ever shown, which
 * is what a Tasker-triggered run looks like, and it checks the shape of the returned image rather
 * than only that nothing was thrown - a step that quietly skipped OpenCV would not pass.
 */
@RunWith(AndroidJUnit4::class)
class AdaptiveThresholdWithoutScreenTest {

    private companion object {
        val PREPROCESSING_SWITCHES = listOf(
            Constants.KEY_ADAPTIVE_THRESHOLD,
            Constants.KEY_GRAYSCALE,
            Constants.KEY_CONTRAST,
            Constants.KEY_UN_SHARP_MASKING,
            Constants.KEY_OTSU_THRESHOLD,
            Constants.KEY_FIND_SKEW_AND_DESKEW
        )
    }

    /** Leaves the device the way the other instrumented tests expect it: unprocessed input. */
    @After
    fun turnEverySwitchOff() {
        PreferenceManager.getDefaultSharedPreferences(
            InstrumentationRegistry.getInstrumentation().targetContext
        ).edit().apply {
            PREPROCESSING_SWITCHES.forEach { putBoolean(it, false) }
        }.commit()
    }

    @Test
    fun adaptiveThresholdRunsWhenNoScreenWasEverShown() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        PreferenceManager.getDefaultSharedPreferences(context)
            .edit()
            .putBoolean(Constants.KEY_ADAPTIVE_THRESHOLD, true)
            .commit()

        val source = sampleText()
        val processed = BitmapUtils.preProcessBitmap(context, source)

        assertEquals(source.width, processed.width)
        assertEquals(source.height, processed.height)
        // An adaptive threshold leaves the image with a handful of levels - endpoints plus whatever
        // the antialiased glyph edges collapse to - while the drawn source has a gradient of them.
        val after = luminances(processed)
        val before = luminances(source)
        assertTrue("expected a binarised image, still has ${after.size} brightness levels", after.size <= 4)
        assertTrue("the image was passed through untouched ($before)", after != before)
        assertTrue("expected both ink and paper to survive, got $after", after.size >= 2)
    }

    private fun sampleText(): Bitmap {
        val bitmap = Bitmap.createBitmap(400, 120, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.WHITE)
        canvas.drawText(
            "12.30 12.31",
            20f,
            70f,
            Paint().apply { isAntiAlias = true; color = Color.BLACK; textSize = 48f }
        )
        return bitmap
    }

    /** Distinct brightnesses in the image, sampled every few pixels. */
    private fun luminances(bitmap: Bitmap): Set<Int> {
        val levels = mutableSetOf<Int>()
        var y = 0
        while (y < bitmap.height) {
            var x = 0
            while (x < bitmap.width) {
                val pixel = bitmap.getPixel(x, y)
                levels.add((Color.red(pixel) + Color.green(pixel) + Color.blue(pixel)) / 3)
                x += 3
            }
            y += 3
        }
        return levels
    }
}
