package io.github.sauvio.ocr

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Looper
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.sauvio.ocr.tasker.AnalyzeResult
import io.github.sauvio.ocr.tasker.Analyzer
import io.github.sauvio.ocr.tasker.OcrText
import io.github.sauvio.ocr.tasker.TextRecognitionAnalyzer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Drives the callback API the app and the Tasker runner actually use.
 *
 * The benchmark test calls the pipeline directly; this one covers the plumbing around it - the hop
 * back to the main thread and the guarantee that a caller is always answered. Both matter most in
 * the cases that go wrong: an unanswerable call leaves a Tasker action waiting forever.
 */
@RunWith(AndroidJUnit4::class)
class OcrAnalyzeCallbackTest {

    private companion object {
        const val TAG = "OcrAnalyze"

        /** Recognition of a whole image needs the native model to load, which is not instant. */
        const val TIMEOUT_SECONDS = 120L
    }

    private class Answer {
        val latch = CountDownLatch(1)
        var result: AnalyzeResult<OcrText?>? = null
        var failed = false
        var onMainThread = false

        fun listener(): Analyzer.OnAnalyzeListener<AnalyzeResult<OcrText?>> =
            object : Analyzer.OnAnalyzeListener<AnalyzeResult<OcrText?>> {
                override fun onSuccess(result: AnalyzeResult<OcrText?>) {
                    onMainThread = Looper.myLooper() == Looper.getMainLooper()
                    this@Answer.result = result
                    latch.countDown()
                }

                override fun onFailure() {
                    failed = true
                    latch.countDown()
                }
            }
    }

    /**
     * AndroidJUnit4 runs the test body on the main thread, and analyze() reports on that same thread,
     * so waiting here would deadlock if it were done directly.
     */
    private fun analyze(context: Context, bitmap: Bitmap?): Answer {
        val answer = Answer()
        Thread {
            TextRecognitionAnalyzer.fromPreferences(context).analyze(bitmap, 0, answer.listener())
        }.start()
        return answer
    }

    @Test
    fun mergedResultIsReportedOnTheMainThread() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val bitmap = drawnTextBitmap()

        val answer = analyze(context, bitmap)
        assertTrue("the analyzer never answered", answer.latch.await(TIMEOUT_SECONDS, TimeUnit.SECONDS))
        assertFalse("recognition reported a failure", answer.failed)
        assertTrue("the callback ran off the main thread", answer.onMainThread)

        val text = checkNotNull(answer.result?.text) { "no result in the answer" }.text
        Log.i(TAG, "read back: $text")
        assertTrue("nothing was recognised in the drawn text", text.contains("OCR"))
        assertTrue(text.contains("文字识别"))
        bitmap.recycle()
    }

    @Test
    fun aBitmapThatCannotBeDecodedIsAFailureAndNotASilentHang() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext

        val answer = analyze(context, null)
        assertTrue("the analyzer never answered a null bitmap", answer.latch.await(5, TimeUnit.SECONDS))
        assertTrue("a null bitmap was reported as success", answer.failed)
        assertEquals(null, answer.result)
    }

    private fun drawnTextBitmap(): Bitmap {
        val bitmap = Bitmap.createBitmap(900, 240, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.WHITE)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.BLACK
            textSize = 90f
        }
        canvas.drawText("Hello OCR", 30f, 100f, paint)
        canvas.drawText("文字识别", 30f, 200f, paint)
        return bitmap
    }
}
