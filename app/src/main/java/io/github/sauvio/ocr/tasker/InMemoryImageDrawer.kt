package io.github.sauvio.ocr.tasker

import android.content.Context
import android.graphics.Canvas
import android.hardware.display.DisplayManager
import android.os.Build
import android.util.DisplayMetrics
import android.view.Display
import android.view.WindowManager

/**
 * Draws the recognised boxes onto the bitmap the Tasker action returns.
 *
 * Outlines the same regions %coordinates reports, through the same AnnotationPainter the on screen
 * preview uses, so an image saved by the plugin shows what a task will actually receive.
 */
class InMemoryImageDrawer constructor(
    drawer: ImageDrawer,
    private val context: Context,
    private val text: OcrText,
    private val shouldGroupTextInBlocks: Boolean,
    showLanguageTag: Boolean,
    showConfidence: Boolean
) : ImageDrawer.Drawer(drawer) {

    private val painter = AnnotationPainter(showLanguageTag, showConfidence)

    init {
        drawer.awareResolution(getScreenResolution(context))
        // Redraw the image, as this drawer has been added.
        postInvalidate()
    }

    fun getScreenResolution(context: Context): Pair<Int, Int> {
        val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val displayManager = context.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
        val displayMetrics = DisplayMetrics()
        val displays: Array<out Display> = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            displayManager.displays
        } else {
            arrayOf(windowManager.defaultDisplay)
        }
        val display = displays.firstOrNull()
        display?.getRealMetrics(displayMetrics)
        val screenWidth = displayMetrics.widthPixels
        val screenHeight = displayMetrics.heightPixels
        return Pair(screenWidth, screenHeight)
    }

    /** Draws the recognised boxes and their labels on the supplied canvas. */
    override fun draw(canvas: Canvas) {
        painter.draw(
            canvas,
            OcrAnnotations.of(text, shouldGroupTextInBlocks),
            ::translateX,
            ::translateY,
            isImageFlipped()
        )
    }
}
