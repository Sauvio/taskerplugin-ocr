package io.github.sauvio.ocr.tasker

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import kotlin.math.max
import kotlin.math.min

/**
 * Outlines recognised boxes and prints their labels onto a canvas.
 *
 * The on screen overlay (TextGraphic) and the off screen drawer (InMemoryImageDrawer) extend two
 * unrelated base classes, each of which owns its own coordinate translation, so the translation is
 * handed in as parameters. Everything else - the paints, the box geometry, the label formatting -
 * lives here, because the two previews each carried a copy of it and had already drifted apart in
 * what they outlined.
 */
internal class AnnotationPainter(
    private val showLanguageTag: Boolean,
    private val showConfidence: Boolean
) {
    private val rectPaint = Paint().apply {
        color = MARKER_COLOR
        style = Paint.Style.STROKE
        strokeWidth = STROKE_WIDTH
    }

    private val textPaint = Paint().apply {
        color = TEXT_COLOR
        textSize = TEXT_SIZE
        style = Paint.Style.FILL
        strokeWidth = STROKE_WIDTH
        typeface = Typeface.DEFAULT_BOLD
        textAlign = Paint.Align.LEFT
        isAntiAlias = true
        strokeJoin = Paint.Join.ROUND
        isDither = true
    }

    fun draw(
        canvas: Canvas,
        annotations: List<OcrAnnotation>,
        translateX: (Float) -> Float,
        translateY: (Float) -> Float,
        isImageFlipped: Boolean
    ) {
        for (annotation in annotations) {
            val rect = toCanvasRect(annotation.boundingBox, canvas, translateX, translateY, isImageFlipped)
            canvas.drawRect(rect, rectPaint)
            val label = annotation.label
            if (!label.isNullOrEmpty()) {
                canvas.drawText(
                    format(label, annotation.languageTag, annotation.confidence),
                    rect.left,
                    rect.top - STROKE_WIDTH,
                    textPaint
                )
            }
        }
    }

    private fun toCanvasRect(
        bounds: OcrBounds,
        canvas: Canvas,
        translateX: (Float) -> Float,
        translateY: (Float) -> Float,
        isImageFlipped: Boolean
    ): RectF {
        val left = translateX(bounds.left.toFloat())
        val top = translateY(bounds.top.toFloat())
        val right = translateX(bounds.right.toFloat())
        val bottom = translateY(bounds.bottom.toFloat())
        val width = canvas.width.toFloat()
        val flippedLeft = if (isImageFlipped) width - right else left
        val flippedRight = if (isImageFlipped) width - left else right
        return RectF(
            min(flippedLeft, flippedRight),
            min(top, bottom),
            max(flippedLeft, flippedRight),
            max(top, bottom)
        )
    }

    private fun format(text: String, languageTag: String, confidence: Float?): String {
        val labelled =
            if (showLanguageTag) String.format(TEXT_WITH_LANGUAGE_TAG_FORMAT, languageTag, text) else text
        return if (showConfidence && confidence != null) String.format("%s (%.2f)", labelled, confidence)
        else labelled
    }

    internal companion object {
        /** The box colour, so a test can find the outlines it drew. */
        val MARKER_COLOR = Color.BLUE
        private const val TEXT_WITH_LANGUAGE_TAG_FORMAT = "%s:%s"
        private const val TEXT_COLOR = Color.GREEN
        private const val TEXT_SIZE = 20.0f
        private const val STROKE_WIDTH = 1.0f
    }
}
