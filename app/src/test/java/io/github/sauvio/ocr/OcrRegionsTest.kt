package io.github.sauvio.ocr

import io.github.sauvio.ocr.tasker.OcrBounds
import io.github.sauvio.ocr.tasker.OcrElement
import io.github.sauvio.ocr.tasker.OcrLine
import io.github.sauvio.ocr.tasker.OcrPoint
import io.github.sauvio.ocr.tasker.OcrRegions
import io.github.sauvio.ocr.tasker.OcrText
import io.github.sauvio.ocr.tasker.OcrTextBlock
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Covers the granularity a caller receives: how many independent boxes one recognised line yields.
 *
 * The boxes come from a real instrumented run against a synthetic screenshot, so the coordinates are
 * the shape of the problem rather than invented numbers: ML Kit puts everything sharing a baseline on
 * one line, and only the element level still knows where each item sits.
 */
class OcrRegionsTest {

    private fun element(text: String, box: OcrBounds) = OcrElement(
        text, box, box.toCorners(), "zh", 0.9f, 0f, emptyList()
    )

    private fun line(text: String, box: OcrBounds, elements: List<OcrElement>) = OcrLine(
        text, box, box.toCorners(), "zh", 0.9f, 0f, elements
    )

    private fun text(vararg lines: OcrLine) = OcrText(
        listOf(
            OcrTextBlock(
                lines.joinToString("\n") { it.text },
                OcrBounds.unionOf(lines.map { it.boundingBox }),
                emptyList(),
                "zh",
                lines.toList()
            )
        )
    )

    private fun OcrBounds.toCorners() = listOf(
        OcrPoint(left, top), OcrPoint(right, top), OcrPoint(right, bottom), OcrPoint(left, bottom)
    )

    @Test
    fun `two dates sharing a baseline get one box each`() {
        // Measured: the whole run "12.30 12.31" arrives as a single line, while the two elements are
        // boxed apart by a gap wider than a quarter of the line height.
        val box = OcrBounds(62, 2057, 320, 2099)
        val regions = OcrRegions.of(
            text(
                line(
                    "12.30 12.31",
                    box,
                    listOf(
                        element("12.30", OcrBounds(62, 2057, 191, 2099)),
                        element("12.31", OcrBounds(210, 2057, 320, 2099))
                    )
                )
            )
        )

        assertEquals(listOf("12.30", "12.31"), regions.map { it.text })
        assertEquals(OcrBounds(62, 2057, 191, 2099), regions[0].boundingBox)
        assertEquals(OcrBounds(210, 2057, 320, 2099), regions[1].boundingBox)
    }

    @Test
    fun `a dashed series splits into its items`() {
        // Measured: 第1次 - 第2次 - 第3次 is one line whose elements are the pieces a tap can target.
        val box = OcrBounds(60, 379, 715, 421)
        val regions = OcrRegions.of(
            text(
                line(
                    "第1次 - 第2次 - 第3次",
                    box,
                    listOf(
                        element("第1次", OcrBounds(60, 379, 170, 421)),
                        element("-", OcrBounds(225, 388, 240, 410)),
                        element("第2次", OcrBounds(330, 379, 440, 421)),
                        element("-", OcrBounds(495, 388, 510, 410)),
                        element("第3次", OcrBounds(600, 379, 715, 421))
                    )
                )
            )
        )

        assertEquals(listOf("第1次", "-", "第2次", "-", "第3次"), regions.map { it.text })
        assertEquals(5, regions.map { it.boundingBox }.distinct().size)
        // The point of the split: no region may inherit the box of the whole row, or the caller is
        // back to guessing which of the five items a tap belongs to.
        assertTrue(regions.none { it.boundingBox == box })
        assertTrue(regions.all { it.boundingBox.width < box.width })
        assertTrue(
            regions.all { it.boundingBox.left >= box.left && it.boundingBox.right <= box.right }
        )
    }

    @Test
    fun `an element cut inside a word does not fragment the line`() {
        // A gap of a few pixels is the model segmenting one word, not two things side by side; handing
        // back "Hel" and "lo" with half-boxes each would be worse than the whole line.
        val box = OcrBounds(100, 200, 300, 250)
        val regions = OcrRegions.of(
            text(
                line(
                    "Hello",
                    box,
                    listOf(
                        element("Hel", OcrBounds(100, 200, 200, 250)),
                        element("lo", OcrBounds(202, 200, 300, 250))
                    )
                )
            )
        )

        assertEquals(listOf("Hello"), regions.map { it.text })
        assertEquals(box, regions[0].boundingBox)
    }

    @Test
    fun `elements missing most of the text cannot replace the line`() {
        // The elements are only a claim about the line. If they account for too little of it, the
        // split would quietly drop what the model read.
        val box = OcrBounds(100, 200, 900, 250)
        val regions = OcrRegions.of(
            text(
                line(
                    "invoice number total amount",
                    box,
                    listOf(
                        element("invoice", OcrBounds(100, 200, 300, 250)),
                        element("number", OcrBounds(360, 200, 560, 250))
                    )
                )
            )
        )

        assertEquals(listOf("invoice number total amount"), regions.map { it.text })
    }

    @Test
    fun `a line the model never segmented is reported whole`() {
        val box = OcrBounds(100, 200, 400, 250)
        val regions = OcrRegions.of(text(line("设置项", box, emptyList())))
        assertEquals(listOf("设置项"), regions.map { it.text })
        assertEquals(box, regions[0].boundingBox)
    }

    @Test
    fun `a line with no text contributes no region`() {
        // %coordinates keys the box by its text, so a blank key would be an unusable entry.
        val regions = OcrRegions.of(
            text(
                line("   ", OcrBounds(100, 200, 400, 250), listOf(element(" ", OcrBounds(100, 200, 120, 250))))
            )
        )
        assertEquals(emptyList<String>(), regions.map { it.text })
    }

    @Test
    fun `an element with no box of its own is not used to split`() {
        // Without a box an element cannot be a region; keeping it would advertise a spot at (0, 0).
        val box = OcrBounds(100, 200, 500, 250)
        val regions = OcrRegions.of(
            text(
                line(
                    "12.30",
                    box,
                    listOf(element("12.30", OcrBounds.EMPTY))
                )
            )
        )
        assertEquals(listOf("12.30"), regions.map { it.text })
        assertEquals(box, regions[0].boundingBox)
    }

    @Test
    fun `regions come back in reading order across lines`() {
        val regions = OcrRegions.of(
            text(
                line(
                    "second row",
                    OcrBounds(100, 400, 500, 450),
                    listOf(
                        element("row", OcrBounds(360, 400, 500, 450)),
                        element("second", OcrBounds(100, 400, 300, 450))
                    )
                ),
                line("first row", OcrBounds(100, 200, 300, 250), emptyList())
            )
        )

        assertEquals(listOf("first row", "second", "row"), regions.map { it.text })
    }

    @Test
    fun `nothing recognised yields no regions`() {
        assertEquals(emptyList<String>(), OcrRegions.of(OcrText(emptyList())).map { it.text })
    }
}
