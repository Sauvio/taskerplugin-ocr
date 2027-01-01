package io.github.sauvio.ocr.tasker

import android.graphics.Point
import android.graphics.Rect
import com.google.mlkit.vision.text.Text

/**
 * Turns one ML Kit result into merge candidates whose boxes already live in full-image coordinates.
 *
 * ML Kit reports coordinates relative to whatever InputImage was handed to it, so every box coming
 * from a tile has to be shifted by that tile's origin before anything can be compared across
 * tiles or drawn on the original image.
 */
internal fun Text.toLineCandidates(
    model: RecognizerModel,
    tile: TileRegion,
    blockIdBase: Int
): List<LineCandidate> {
    val dx = tile.bounds.left
    val dy = tile.bounds.top
    return textBlocks.flatMapIndexed { index, block ->
        val blockId = blockIdBase + index
        block.lines.orEmpty().map { line ->
            LineCandidate(line.toOcrLine(dx, dy), model, blockId, tile)
        }
    }
}

private fun Text.Line.toOcrLine(dx: Int, dy: Int): OcrLine {
    // Line geometry is what the merger compares, so a missing rect is recovered from the corner
    // points, which describe the same quadrilateral, rather than left as an unplaceable box.
    val box = boundingBox?.toOcrBounds(dx, dy) ?: cornerPoints.toOcrBounds(dx, dy)
    return OcrLine(
        text = text.orEmpty(),
        boundingBox = box,
        cornerPoints = cornerPoints.toOcrPoints(dx, dy),
        recognizedLanguage = recognizedLanguage.orEmpty(),
        confidence = confidence,
        angle = angle,
        elements = elements.orEmpty().map { it.toOcrElement(dx, dy) }
    )
}

private fun Text.Element.toOcrElement(dx: Int, dy: Int) = OcrElement(
    text = text.orEmpty(),
    boundingBox = boundingBox.toOcrBounds(dx, dy),
    cornerPoints = cornerPoints.toOcrPoints(dx, dy),
    recognizedLanguage = recognizedLanguage.orEmpty(),
    confidence = confidence,
    angle = angle,
    symbols = symbols.orEmpty().map { it.toOcrSymbol(dx, dy) }
)

private fun Text.Symbol.toOcrSymbol(dx: Int, dy: Int) = OcrSymbol(
    text = text.orEmpty(),
    boundingBox = boundingBox.toOcrBounds(dx, dy),
    cornerPoints = cornerPoints.toOcrPoints(dx, dy),
    recognizedLanguage = recognizedLanguage.orEmpty(),
    confidence = confidence,
    angle = angle
)

/** ML Kit hands back null boxes for some symbols; an empty box simply never wins a merge. */
private fun Rect?.toOcrBounds(dx: Int, dy: Int): OcrBounds =
    this?.let { OcrBounds(it.left + dx, it.top + dy, it.right + dx, it.bottom + dy) } ?: OcrBounds.EMPTY

private fun Array<Point>?.toOcrBounds(dx: Int, dy: Int): OcrBounds =
    this?.takeIf { it.isNotEmpty() }?.let { points ->
        OcrBounds(
            points.minOf { it.x } + dx,
            points.minOf { it.y } + dy,
            points.maxOf { it.x } + dx,
            points.maxOf { it.y } + dy
        )
    } ?: OcrBounds.EMPTY

private fun Array<Point>?.toOcrPoints(dx: Int, dy: Int): List<OcrPoint> =
    this?.map { OcrPoint(it.x + dx, it.y + dy) } ?: emptyList()

fun OcrBounds.toIntArray(): IntArray = intArrayOf(left, top, right, bottom)

fun List<OcrPoint>.toIntArray(): IntArray = flatMap { listOf(it.x, it.y) }.toIntArray()
