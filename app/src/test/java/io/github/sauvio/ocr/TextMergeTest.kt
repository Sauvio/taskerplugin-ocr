package io.github.sauvio.ocr

import io.github.sauvio.ocr.tasker.LineCandidate
import io.github.sauvio.ocr.tasker.OcrBounds
import io.github.sauvio.ocr.tasker.OcrLine
import io.github.sauvio.ocr.tasker.OcrPoint
import io.github.sauvio.ocr.tasker.RecognizerModel
import io.github.sauvio.ocr.tasker.TextMerger
import io.github.sauvio.ocr.tasker.TileRegion
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Covers the rules that decide what the user finally sees: which of two readings of the same spot
 * survives, and whether two halves of a sliced line get glued back together.
 */
class TextMergeTest {

    private val wholeImage = TileRegion(OcrBounds(0, 0, 2000, 1000), coversRightEdge = true, coversBottomEdge = true)

    /** A tile that stops halfway across the image: anything touching its right border was cut. */
    private val leftTile = TileRegion(OcrBounds(0, 0, 1000, 1000), coversRightEdge = false, coversBottomEdge = true)
    private val rightTile = TileRegion(OcrBounds(1000, 0, 2000, 1000), coversRightEdge = true, coversBottomEdge = true)

    private fun line(
        text: String,
        left: Int,
        top: Int,
        right: Int,
        bottom: Int,
        confidence: Float = 0.5f
    ) = OcrLine(
        text,
        OcrBounds(left, top, right, bottom),
        listOf(OcrPoint(left, top), OcrPoint(right, top), OcrPoint(right, bottom), OcrPoint(left, bottom)),
        "zh",
        confidence,
        0f,
        emptyList()
    )

    private fun candidate(
        text: String,
        box: OcrBounds,
        model: RecognizerModel = RecognizerModel.CHINESE,
        tile: TileRegion = wholeImage,
        blockId: Int = 0,
        confidence: Float = 0.5f
    ) = LineCandidate(line(text, box.left, box.top, box.right, box.bottom, confidence), model, blockId, tile)

    private fun mergedLines(candidates: List<LineCandidate>) =
        TextMerger.merge(candidates).textBlocks.flatMap { it.lines }

    @Test
    fun `no candidates produces no text`() {
        assertEquals(0, TextMerger.merge(emptyList()).textBlocks.size)
        assertEquals("", TextMerger.merge(emptyList()).text)
    }

    @Test
    fun `the same line read by both models survives once`() {
        val box = OcrBounds(100, 200, 600, 260)
        val lines = mergedLines(
            listOf(
                candidate("Save data", box, RecognizerModel.CHINESE),
                candidate("Save data", box, RecognizerModel.LATIN)
            )
        )
        assertEquals(1, lines.size)
    }

    @Test
    fun `the latin reading wins for text without cjk`() {
        val box = OcrBounds(100, 200, 600, 260)
        val lines = mergedLines(
            listOf(
                // The Chinese model mis-segments latin runs; it reports this with higher confidence.
                candidate("5ave aata", box, RecognizerModel.CHINESE, confidence = 0.95f),
                candidate("Save data", box, RecognizerModel.LATIN, confidence = 0.60f)
            )
        )
        assertEquals(listOf("Save data"), lines.map { it.text })
    }

    @Test
    fun `the chinese reading wins for cjk text`() {
        val box = OcrBounds(100, 200, 600, 260)
        val lines = mergedLines(
            listOf(
                candidate("ii5t", box, RecognizerModel.LATIN, confidence = 0.95f),
                candidate("设置项", box, RecognizerModel.CHINESE, confidence = 0.30f)
            )
        )
        assertEquals(listOf("设置项"), lines.map { it.text })
    }

    @Test
    fun `an intact reading survives over one cut by a tile border`() {
        val cut = candidate("Hello wor", OcrBounds(100, 200, 1000, 260), tile = leftTile)
        val intact = candidate("Hello world", OcrBounds(100, 200, 1400, 260), tile = rightTile)
        val lines = mergedLines(listOf(cut, intact))
        assertEquals(listOf("Hello world"), lines.map { it.text })
    }

    @Test
    fun `a band sliced horizontally is dropped in favour of the intact line`() {
        // Tiles are horizontal bands, so what a border really cuts is the top or bottom of a line.
        // The upper slice then contains half a glyph per character: its reading shares no character
        // with the intact one and only geometry can link the two.
        val upperTile = TileRegion(OcrBounds(0, 0, 1080, 1080), coversRightEdge = true, coversBottomEdge = false)
        val lowerTile = TileRegion(OcrBounds(0, 864, 1080, 1944), coversRightEdge = true, coversBottomEdge = false)
        val slice = candidate("#1k", OcrBounds(100, 1050, 500, 1080), tile = upperTile, confidence = 0.9f)
        val intact = candidate("签到有礼", OcrBounds(100, 1050, 500, 1120), tile = lowerTile)

        val lines = mergedLines(listOf(slice, intact))
        assertEquals(listOf("签到有礼"), lines.map { it.text })
        assertEquals(OcrBounds(100, 1050, 500, 1120), lines[0].boundingBox)
    }

    @Test
    fun `two readings collapse although their boxes share only little area`() {
        // A whole-row reading and a reading of its left half barely intersect by area (IoU 0.29), yet
        // they are unmistakably the same line of text; only per-axis agreement notices.
        val whole = candidate("Status", OcrBounds(60, 100, 600, 160), confidence = 0.6f)
        val half = candidate("Statue", OcrBounds(60, 100, 320, 200))
        val lines = mergedLines(listOf(whole, half))

        assertEquals(1, lines.size)
        assertEquals("Status", lines[0].text)
    }

    @Test
    fun `a reading no other tile agrees with loses to a corroborated one`() {
        val lone = candidate("做司子響安流量且包", OcrBounds(500, 1600, 900, 1650), confidence = 0.95f)
        val corroborated = candidate("签到1GB流量月包", OcrBounds(500, 1600, 700, 1650), confidence = 0.4f)
        val repeated = candidate("签到1GB流量月包", OcrBounds(500, 1600, 700, 1650), confidence = 0.4f)

        val lines = mergedLines(listOf(lone, corroborated, repeated))
        assertEquals(listOf("签到1GB流量月包"), lines.map { it.text })
    }

    @Test
    fun `separate glyphs on one row are not merged`() {
        // Two icons side by side share the row but no pixel column: collapsing them would lose one.
        val left = candidate("△", OcrBounds(301, 2309, 342, 2355))
        val right = candidate("口", OcrBounds(738, 2311, 782, 2355))
        assertEquals(2, mergedLines(listOf(left, right)).size)
    }

    @Test
    fun `the reading that wins a spot still stands where the other one was`() {
        // Observed on a real screenshot: the whole-image pass boxed a reward label as 1GE across 58px
        // while the tiles boxed the same glyph run as GE across 15px, so the merged output looks like a
        // lost line. It is not one, and this is the invariant the benchmark's blame step depends on: the
        // survivor of a dedup still covers the same run of pixels as the reading it replaced.
        val wide = candidate("1GE", OcrBounds(918, 2008, 976, 2039), RecognizerModel.CHINESE)
        val tight = candidate("GE", OcrBounds(958, 2020, 973, 2038), RecognizerModel.LATIN)

        val lines = mergedLines(listOf(wide, tight))
        assertEquals(listOf("GE"), lines.map { it.text })
        assertTrue(lines[0].boundingBox.coincidesWith(wide.line.boundingBox, 0.5f))
    }

    @Test
    fun `a line sliced by a tile border is stitched back with a space`() {
        val head = candidate("Hello world", OcrBounds(100, 200, 1000, 260), tile = leftTile)
        val tail = candidate("again", OcrBounds(1000, 205, 1400, 255), tile = rightTile)
        val lines = mergedLines(listOf(head, tail))

        assertEquals(1, lines.size)
        assertEquals("Hello world again", lines[0].text)
        assertEquals(OcrBounds(100, 200, 1400, 260), lines[0].boundingBox)
    }

    @Test
    fun `a sliced cjk line is stitched without a space`() {
        val head = candidate("设置项", OcrBounds(100, 200, 1000, 260), tile = leftTile)
        val tail = candidate("目列表", OcrBounds(1000, 205, 1400, 255), tile = rightTile)
        val lines = mergedLines(listOf(head, tail))

        assertEquals(1, lines.size)
        assertEquals("设置项目列表", lines[0].text)
    }

    @Test
    fun `lines that are far apart stay separate`() {
        val lines = mergedLines(
            listOf(
                candidate("Grayscale", OcrBounds(100, 200, 400, 260)),
                candidate("Save data", OcrBounds(100, 600, 400, 660))
            )
        )
        assertEquals(listOf("Grayscale", "Save data"), lines.map { it.text })
    }

    @Test
    fun `a tile border alone does not stitch unrelated lines`() {
        // Both touch the border but the second one starts far to the right: a gap this wide means
        // they are two columns of text, not one sliced line.
        val head = candidate("left column", OcrBounds(100, 200, 1000, 260), tile = leftTile)
        val tail = candidate("far right", OcrBounds(1800, 200, 1990, 260), tile = rightTile)
        assertEquals(2, mergedLines(listOf(head, tail)).size)
    }

    @Test
    fun `lines keep their block grouping and the block text joins them`() {
        val text = TextMerger.merge(
            listOf(
                candidate("first line", OcrBounds(100, 200, 500, 260), blockId = 7),
                candidate("second line", OcrBounds(100, 270, 500, 330), blockId = 7),
                candidate("other block", OcrBounds(100, 600, 500, 660), blockId = 8)
            )
        )
        assertEquals(2, text.textBlocks.size)
        assertEquals("first line\nsecond line", text.textBlocks[0].text)
        assertEquals(2, text.textBlocks[0].lines.size)
        assertEquals(
            OcrBounds(100, 200, 500, 330),
            text.textBlocks[0].boundingBox
        )
        assertEquals("first line\nsecond line\nother block", text.text)
    }

    @Test
    fun `blocks are ordered by reading position`() {
        val text = TextMerger.merge(
            listOf(
                candidate("bottom", OcrBounds(100, 800, 500, 860), blockId = 1),
                candidate("top", OcrBounds(100, 100, 500, 160), blockId = 2)
            )
        )
        assertEquals(listOf("top", "bottom"), text.textBlocks.map { it.text })
    }

    @Test
    fun `a line with no box of its own does not drag the block to the image origin`() {
        // A block's box is the union of its lines, so a line that arrived without a rect would pull
        // (0, 0) into it and the block would then be reported as covering the whole screen.
        val text = TextMerger.merge(
            listOf(
                candidate("无框", OcrBounds.EMPTY, blockId = 5),
                candidate("有框", OcrBounds(400, 500, 900, 560), blockId = 5)
            )
        )
        assertEquals(1, text.textBlocks.size)
        assertEquals(OcrBounds(400, 500, 900, 560), text.textBlocks[0].boundingBox)
        assertEquals("无框\n有框", text.textBlocks[0].text)
    }

    @Test
    fun `merged lines still carry their elements so the json output stays populated`() {
        val box = OcrBounds(100, 200, 600, 260)
        val lines = mergedLines(
            listOf(
                candidate("Save data", box, RecognizerModel.CHINESE),
                candidate("Save data", box, RecognizerModel.LATIN)
            )
        )
        assertTrue(lines[0].cornerPoints.isNotEmpty())
    }
}
