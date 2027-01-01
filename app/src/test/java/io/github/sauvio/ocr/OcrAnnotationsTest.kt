package io.github.sauvio.ocr

import io.github.sauvio.ocr.tasker.OcrAnnotations
import io.github.sauvio.ocr.tasker.OcrBounds
import io.github.sauvio.ocr.tasker.OcrElement
import io.github.sauvio.ocr.tasker.OcrLine
import io.github.sauvio.ocr.tasker.OcrPoint
import io.github.sauvio.ocr.tasker.OcrText
import io.github.sauvio.ocr.tasker.OcrTextBlock
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Covers what the picture preview outlines, which has to stay the same granularity as %coordinates:
 * a preview that boxes a whole row while the variable reports its words separately shows the user a
 * selection the caller never gets.
 */
class OcrAnnotationsTest {

    private val lineBox = OcrBounds(62, 2057, 320, 2099)

    private fun line(
        text: String,
        box: OcrBounds,
        elements: List<OcrElement>,
        confidence: Float = 0.75f
    ) = OcrLine(
        text,
        box,
        box.toCorners(),
        "zh",
        confidence,
        0f,
        elements
    )

    private fun element(text: String, box: OcrBounds) =
        OcrElement(text, box, box.toCorners(), "zh", 0.9f, 0f, emptyList())

    private fun OcrBounds.toCorners() = listOf(
        OcrPoint(left, top), OcrPoint(right, top), OcrPoint(right, bottom), OcrPoint(left, bottom)
    )

    private fun text(vararg lines: OcrLine) =
        OcrText(listOf(OcrTextBlock(lines.joinToString("\n") { it.text }, lineBox, emptyList(), "zh", lines.toList())))

    private val datesAsOneLine = line(
        "12.30 12.31",
        lineBox,
        listOf(
            element("12.30", OcrBounds(62, 2057, 191, 2099)),
            element("12.31", OcrBounds(210, 2057, 320, 2099))
        )
    )

    @Test
    fun `a row of two items is outlined twice, once per item`() {
        val boxes = OcrAnnotations.of(text(datesAsOneLine), groupInBlocks = false)
            .map { it.boundingBox }

        assertEquals(
            listOf(OcrBounds(62, 2057, 191, 2099), OcrBounds(210, 2057, 320, 2099)),
            boxes
        )
        // The regression this locks in: no drawn box may be the row's own boundingBox.
        assertFalse(boxes.contains(lineBox))
    }

    @Test
    fun `a row is labelled once above its first box`() {
        // Printing the sentence beside every word would overlap the labels into an unreadable strip,
        // which is why only the first annotation of a row carries text.
        val annotations = OcrAnnotations.of(text(datesAsOneLine), groupInBlocks = false)

        assertEquals(2, annotations.size)
        assertEquals("12.30 12.31", annotations[0].label)
        assertNull(annotations[1].label)
        assertEquals("zh", annotations[0].languageTag)
        assertEquals(0.75, annotations[0].confidence!!.toDouble(), 0.0001)
        // The label belongs to the row, so it must not be reported as if it were the item's text.
        assertEquals("zh", annotations[1].languageTag)
        assertEquals(0.75, annotations[1].confidence!!.toDouble(), 0.0001)
    }

    @Test
    fun `a word the model only segmented internally stays one box`() {
        val boxes = OcrAnnotations.of(
            text(
                line(
                    "Hello",
                    OcrBounds(100, 200, 300, 250),
                    listOf(
                        element("Hel", OcrBounds(100, 200, 200, 250)),
                        element("lo", OcrBounds(202, 200, 300, 250))
                    )
                )
            ),
            groupInBlocks = false
        ).map { it.boundingBox }

        assertEquals(listOf(OcrBounds(100, 200, 300, 250)), boxes)
    }

    @Test
    fun `grouping in blocks still draws the paragraph outline`() {
        val annotations = OcrAnnotations.of(text(datesAsOneLine), groupInBlocks = true)

        assertEquals(1, annotations.size)
        assertEquals(lineBox, annotations[0].boundingBox)
        assertEquals("12.30 12.31", annotations[0].label)
        // Block grouping has no single confidence to report.
        assertNull(annotations[0].confidence)
    }

    @Test
    fun `rows are drawn in reading order`() {
        val upper = line("upper", OcrBounds(100, 200, 400, 250), emptyList())
        val lower = line("lower", OcrBounds(100, 600, 400, 650), emptyList())

        val labels = OcrAnnotations.of(text(lower, upper), groupInBlocks = false).map { it.label }

        assertEquals(listOf("upper", "lower"), labels)
    }
}
