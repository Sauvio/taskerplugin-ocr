package io.github.sauvio.ocr

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.util.Log
import androidx.preference.PreferenceManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.sauvio.ocr.tasker.AnalyzeResult
import io.github.sauvio.ocr.tasker.AnnotationPainter
import io.github.sauvio.ocr.tasker.BackgroundWork
import io.github.sauvio.ocr.tasker.ImageDrawer
import io.github.sauvio.ocr.tasker.InMemoryImageDrawer
import io.github.sauvio.ocr.tasker.LineCandidate
import io.github.sauvio.ocr.tasker.OcrAnnotations
import io.github.sauvio.ocr.tasker.OcrBounds
import io.github.sauvio.ocr.tasker.OcrRegions
import io.github.sauvio.ocr.tasker.OcrText
import io.github.sauvio.ocr.tasker.TextMerger
import io.github.sauvio.ocr.tasker.TextRecognitionAnalyzer
import io.github.sauvio.ocr.utils.Constants
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Guards the granularity of what a caller receives: one boundingBox must not stand for two pieces of
 * text that sit next to each other.
 *
 * The layouts are drawn at coordinates this test picks, so the assertions can name the row they belong
 * to: dates side by side (drawn apart, and drawn as one string, because ML Kit joins a single run of
 * text with a space in it), and a dashed 第N次 series where each item is a separate tap target.
 *
 * Every run is dumped at three levels - raw candidates, merged lines/blocks, regions - because a box
 * that is too wide has two very different causes: the model returned one line for several items, which
 * only the element level can recover, or the merge stitched items together, which would be a bug in
 * TextMerger. The numbers printed here are how that distinction was made.
 */
@RunWith(AndroidJUnit4::class)
class OcrGranularityTest {

    private companion object {
        const val TAG = "OcrGranularity"
        const val TEXT_SIZE = 56f

        /** Row bands of fixture(), keyed by what the row contains; a band is generous on purpose. */
        val BANDS = listOf(
            Band("dates drawn apart", 150, 260, listOf("12.30", "12.31")),
            Band("dashed series", 360, 480, listOf("第1次", "第2次", "第3次")),
            Band("dates drawn apart across a tile border", 1050, 1160, listOf("12.30", "12.31")),
            Band("dashed series across a tile border", 1240, 1360, listOf("第1次", "第2次", "第3次")),
            Band("dates drawn as one string", 2040, 2160, listOf("12.30", "12.31"))
        )

        /** Half a pixel of slop: edges are drawn as float rectangles one pixel wide. */
        const val EDGE_TOLERANCE = 2
        val IMAGE_EXTENSIONS = listOf(".png", ".jpg", ".jpeg", ".webp", ".bmp")
    }

    private data class Band(val label: String, val top: Int, val bottom: Int, val items: List<String>)

    /**
     * Quantifies what the finer granularity costs on a real screenful of text: how many boxes a caller
     * gets for the lines the model recognised, and how large %coordinates becomes. Skipped without a
     * pushed screenshot, because it measures rather than asserts.
     */
    @Test
    fun reportHowManyRegionsADenseScreenYields() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val images = context.getExternalFilesDir(null)?.listFiles()
            ?.filter {
                it.name.startsWith("bench_") && it.length() > 0 &&
                        IMAGE_EXTENSIONS.any { extension -> it.name.endsWith(extension, ignoreCase = true) }
            }
            .orEmpty()
        assumeTrue("no bench_* image to measure", images.isNotEmpty())

        // Measured with the shipped defaults, since that is the configuration whose output size matters.
        PreferenceManager.getDefaultSharedPreferences(context)
            .edit()
            .putBoolean(Constants.KEY_TILE_IMAGE, true)
            .putBoolean(Constants.KEY_RECOGNIZE_LATIN, true)
            .commit()
        val analyzer = TextRecognitionAnalyzer.fromPreferences(context)
        for (image in images) {
            val bitmap = BitmapFactory.decodeFile(image.absolutePath) ?: continue
            val merged = TextMerger.merge(runBlocking { analyzer.recognizeCandidates(bitmap, 0) })
            val lines = merged.textBlocks.sumOf { it.lines.size }
            val regions = OcrRegions.of(merged)
            val json = BackgroundWork().coordinatesJson(AnalyzeResult(text = merged))
            Log.i(
                TAG,
                "${image.name}: ${merged.textBlocks.size} blocks / $lines lines -> ${regions.size} regions; " +
                        "%coordinates ${json.toByteArray().size} bytes"
            )
            bitmap.recycle()
        }
    }

    @Test
    fun everyIndependentItemOnARowKeepsItsOwnBox() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val bitmap = fixture()

        // The configuration the plugin runs with by default, plus the single pass it degrades to: the
        // fix lives in the output layer, so it has to hold for both.
        val chineseOnly = recognize(context, bitmap, tiling = false, latin = false)
        val tiled = recognize(context, bitmap, tiling = true, latin = true)

        assertGranularity("whole image, chinese model only", chineseOnly)
        assertGranularity("tiled, both models", tiled)
    }

    /**
     * The picture returned by the plugin has to outline what a caller receives.
     *
     * It used to be annotated at block level, so a row of two dates was highlighted as one selection
     * while %coordinates reported them apart. Checking the list the drawer was handed would not be
     * enough: only the rendered pixels show whether a box that is in the list actually got drawn, and
     * whether anything still spans a whole row, so the fixture is drawn for real and read back.
     *
     * The on screen overlay (TextGraphic) goes through the same OcrAnnotations and AnnotationPainter,
     * which is why exercising the off screen drawer - the one that produces an image a test can
     * examine - covers both.
     */
    @Test
    fun previewOutlinesEachItemSeparately() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val bitmap = fixture()
        val merged = recognize(context, bitmap, tiling = true, latin = true).merged

        val drawn = drawPreview(context, bitmap, merged, groupInBlocks = false)
        assertDrawnGranularity("preview", drawn, merged)

        // The setting that asks for the coarse outline must keep working, and as a side effect it
        // proves the pixel walk below is not vacuous: it does notice a box spanning the paragraph.
        val grouped = drawPreview(context, bitmap, merged, groupInBlocks = true)
        val paragraph = merged.textBlocks.firstOrNull()?.boundingBox
        assertNotNull("nothing recognised, the fixture did not render", paragraph)
        val widestOutline = longestMarkerRun(grouped, paragraph!!.top - EDGE_TOLERANCE, paragraph.top + EDGE_TOLERANCE)
        assertTrue(
            "grouping in blocks no longer outlines the paragraph ${box(paragraph)} (widest edge $widestOutline px)",
            widestOutline >= paragraph.width - 2 * EDGE_TOLERANCE
        )
    }

    private data class Run(
        val candidates: List<LineCandidate>,
        val merged: OcrText
    )

    private fun recognize(
        context: Context,
        bitmap: Bitmap,
        tiling: Boolean,
        latin: Boolean
    ): Run {
        PreferenceManager.getDefaultSharedPreferences(context)
            .edit()
            .putBoolean(Constants.KEY_TILE_IMAGE, tiling)
            .putBoolean(Constants.KEY_RECOGNIZE_LATIN, latin)
            .commit()
        val analyzer = TextRecognitionAnalyzer.fromPreferences(context)
        val candidates = runBlocking { analyzer.recognizeCandidates(bitmap, 0) }
        return Run(candidates, TextMerger.merge(candidates))
    }

    private fun assertGranularity(label: String, run: Run) {
        dump(label, run)
        val regions = OcrRegions.of(run.merged)

        for (band in BANDS) {
            val inBand = regions.filter { it.boundingBox.centresWithin(band.top, band.bottom) }
            val texts = inBand.map { it.text }
            band.items.forEach { item ->
                assertTrue(
                    "$label / ${band.label}: expected a region for $item, got $texts",
                    texts.any { key(it) == key(item) }
                )
            }
            // The complaint this guards: one box advertising two neighbours at once.
            band.items.forEachIndexed { index, first ->
                band.items.drop(index + 1).forEach { second ->
                    val joined = inBand.filter {
                        key(it.text).contains(key(first)) && key(it.text).contains(key(second))
                    }
                    assertTrue(
                        "$label / ${band.label}: $first and $second share a box $joined",
                        joined.isEmpty()
                    )
                }
            }
            // And the same thing geometrically: no region may span the run the items occupy together.
            val span = inBand.map { it.boundingBox }.reduceOrNull(OcrBounds::union)
            if (span != null && inBand.size > 1) {
                assertTrue(
                    "$label / ${band.label}: a region is as wide as the whole row (${span.width}px)",
                    inBand.none { it.boundingBox.width >= span.width }
                )
            }
        }

        assertCoordinatesJson(label, run.merged)
    }

    /** %coordinates is a JSON object per region, so the caller's contract is checked where it lands. */
    private fun assertCoordinatesJson(label: String, merged: OcrText) {
        val json = BackgroundWork().coordinatesJson(AnalyzeResult(text = merged))
        Log.i(TAG, "$label %coordinates = $json")
        val array = JSONArray(json)
        assertEquals(
            "$label: one entry per region",
            OcrRegions.of(merged).size,
            array.length()
        )
        val dates = mutableListOf<List<Int>>()
        for (i in 0 until array.length()) {
            val entry = array.getJSONObject(i)
            val keys = entry.keys().asSequence().toList()
            if (keys.any { key(it).contains("1230") && key(it).contains("1231") }) {
                // A merged date pair under one key is exactly what a caller cannot use.
                fail("$label: %coordinates merged the dates: $entry")
            }
            keys.map { it to key(it) }
                .filter { (_, normalized) -> normalized == "1230" || normalized == "1231" }
                .forEach { (raw, _) ->
                    val box = entry.getJSONArray(raw)
                    dates.add(listOf(box.getInt(0), box.getInt(1), box.getInt(2), box.getInt(3)))
                }
        }
        // Both dates appear in three rows of the fixture, so several boxed occurrences are expected.
        assertTrue("$label: expected the dates boxed apart, got $dates", dates.size >= 4)
        assertEquals(
            "$label: two date entries share a box, so they cannot be told apart: $dates",
            dates.size,
            dates.distinct().size
        )
        dates.forEachIndexed { index, left ->
            dates.drop(index + 1).forEach { right ->
                val apart = left[2] <= right[0] || right[2] <= left[0] ||
                        left[3] <= right[1] || right[3] <= left[1]
                assertTrue("$label: date boxes overlap ($left, $right)", apart)
            }
        }
    }

    private fun OcrBounds.centresWithin(top: Int, bottom: Int): Boolean {
        val centre = (this.top + this.bottom) / 2
        return centre >= top && centre <= bottom
    }

    /**
     * What a region says, minus the separators the model argues about.
     *
     * This test is about whether two neighbouring items got two boxes. Whether a tiled band reads a
     * full stop as a comma (it does: both models return 12,31 for one crop of this fixture while the
     * whole-image pass returns 12.31) is an accuracy question the recall benchmark is the place for, and
     * letting it fail here would hide the geometry result behind a glyph the model chose.
     */
    private fun key(text: String) = text.filter { it.isLetterOrDigit() }

    private fun dump(label: String, run: Run) {
        Log.i(TAG, "######## $label")
        Log.i(TAG, "---- raw candidates ----")
        run.candidates.forEach { candidate ->
            Log.i(TAG, "  ${box(candidate.line.boundingBox)} ${candidate.model} \"${candidate.line.text}\"")
            candidate.line.elements.forEach { element ->
                Log.i(TAG, "      element ${box(element.boundingBox)} \"${element.text}\"")
            }
        }
        Log.i(TAG, "---- merged: what %coordinates used to publish (block level) ----")
        run.merged.textBlocks.forEach { block ->
            Log.i(TAG, "  BLOCK ${box(block.boundingBox)} ${block.text.replace("\n", "\\n")}")
            block.lines.forEach { line ->
                Log.i(TAG, "    LINE ${box(line.boundingBox)} \"${line.text}\"")
                line.elements.forEach { element ->
                    Log.i(TAG, "        element ${box(element.boundingBox)} \"${element.text}\"")
                }
            }
        }
        Log.i(TAG, "---- regions: what %coordinates publishes now ----")
        OcrRegions.of(run.merged).forEach { region ->
            Log.i(TAG, "  ${box(region.boundingBox)} \"${region.text}\"")
        }
    }

    private fun box(bounds: OcrBounds) = "(${bounds.left},${bounds.top}-${bounds.right},${bounds.bottom})"

    /** Hands the result to the drawer the Tasker action uses and returns what it painted. */
    private fun drawPreview(context: Context, base: Bitmap, text: OcrText, groupInBlocks: Boolean): Bitmap {
        val drawer = ImageDrawer(context)
        drawer.add(
            InMemoryImageDrawer(
                drawer,
                context,
                text,
                shouldGroupTextInBlocks = groupInBlocks,
                showLanguageTag = false,
                showConfidence = false
            )
        )
        // Calling this stops ImageDrawer from scaling coordinates to the screen, so a box reported at
        // image coordinate x lands on pixel x and the assertions can use the coordinates directly.
        drawer.setImageSourceInfo(base.width, base.height, false)
        var painted: Bitmap? = null
        drawer.setOnDrawListener(
            object : ImageDrawer.OnDrawListener {
                override fun postBitmap(): Bitmap = base.copy(Bitmap.Config.ARGB_8888, true)
                override fun onDrawCompleted(bitmap: Bitmap) {
                    painted = bitmap
                }
            }
        )
        return requireNotNull(painted) { "the drawer produced no bitmap" }
    }

    private fun assertDrawnGranularity(label: String, drawn: Bitmap, merged: OcrText) {
        val drawnBoxes = OcrAnnotations.of(merged, groupInBlocks = false).map { it.boundingBox }
        assertEquals(
            "$label: the preview must outline exactly the regions %coordinates reports",
            OcrRegions.of(merged).map { it.boundingBox },
            drawnBoxes
        )

        for (band in BANDS) {
            val inBand = drawnBoxes.filter { it.centresWithin(band.top, band.bottom) }
            assertTrue("$label / ${band.label}: expected the row split up, got ${inBand.map(::box)}", inBand.size >= 2)
            inBand.forEach { item ->
                assertTrue("$label / ${band.label}: nothing was drawn at ${box(item)}", outlined(drawn, item))
            }
            // What the report complained about, this time in the picture: one rectangle for a whole row.
            val span = inBand.reduce(OcrBounds::union)
            val widest = longestMarkerRun(drawn, band.top, band.bottom)
            assertTrue(
                "$label / ${band.label}: outlined a box as wide as the whole row ($widest of ${span.width}px, " +
                        "boxes=${inBand.map(::box)})",
                widest < span.width
            )
            Log.i(TAG, "$label / ${band.label}: ${inBand.size} boxes, widest edge $widest px, row span ${span.width}px")
        }
    }

    /**
     * A box counts as outlined when both its vertical edges stand at the coordinates the region claims.
     *
     * The top edge is deliberately left alone. A label is printed with its baseline one pixel above the
     * first box of its row, and measured on a drawn run of this fixture, the pixels of a CJK label sit
     * on the outline itself: at the top edge of 第1次 the corner pixel is still pure box colour, but the
     * next three are the label blended over it, so requiring pure colour there reports a correctly
     * drawn box as missing. Vertical edges are far from any label.
     */
    private fun outlined(drawn: Bitmap, bounds: OcrBounds): Boolean =
        listOf(
            bounds.top + (bounds.bottom - bounds.top) / 4,
            bounds.bottom - (bounds.bottom - bounds.top) / 4
        ).all { y -> hasVerticalEdge(drawn, bounds.left, y) && hasVerticalEdge(drawn, bounds.right, y) }

    private fun hasVerticalEdge(drawn: Bitmap, x: Int, y: Int): Boolean =
        (x - EDGE_TOLERANCE..x + EDGE_TOLERANCE).any { isBoxColour(drawn, it, y) }

    private fun isBoxColour(bitmap: Bitmap, x: Int, y: Int): Boolean =
        x in 0 until bitmap.width && y in 0 until bitmap.height && bitmap.getPixel(x, y) == AnnotationPainter.MARKER_COLOR

    /** Longest unbroken horizontal line of box colour in these rows, in pixels. */
    private fun longestMarkerRun(bitmap: Bitmap, top: Int, bottom: Int): Int {
        var widest = 0
        for (y in top.coerceAtLeast(0)..bottom.coerceAtMost(bitmap.height - 1)) {
            var run = 0
            for (x in 0 until bitmap.width) {
                run = if (isBoxColour(bitmap, x, y)) run + 1 else 0
                widest = maxOf(widest, run)
            }
        }
        return widest
    }

    /**
     * The fixture is 1080x2400 so that the tiled run really tiles, and two rows sit across a band
     * border on purpose: that is where a sliced row could be stitched into a shape whose box covers
     * more text than it belongs to.
     */
    private fun fixture(): Bitmap {
        val bitmap = Bitmap.createBitmap(1080, 2400, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.WHITE)
        val paint = Paint().apply {
            isAntiAlias = true
            color = Color.BLACK
            textSize = TEXT_SIZE
        }
        // Two dates, side by side, separated by a gap far wider than a glyph.
        canvas.drawText("12.30", 60f, 200f, paint)
        canvas.drawText("12.31", 340f, 200f, paint)
        // A dashed series of independent items on one baseline.
        drawSeries(canvas, paint, 420f)
        // The same two rows again, sitting across the border between two tiles.
        canvas.drawText("12.30", 60f, 1100f, paint)
        canvas.drawText("12.31", 340f, 1100f, paint)
        drawSeries(canvas, paint, 1300f)
        // One run of text with a wide space inside it: the model reports it as a single line, so only
        // the element level can still tell the two dates apart.
        canvas.drawText("12.30 12.31", 60f, 2100f, paint)
        return bitmap
    }

    private fun drawSeries(canvas: Canvas, paint: Paint, baseline: Float) {
        canvas.drawText("第1次", 60f, baseline, paint)
        canvas.drawText("-", 230f, baseline, paint)
        canvas.drawText("第2次", 330f, baseline, paint)
        canvas.drawText("-", 500f, baseline, paint)
        canvas.drawText("第3次", 600f, baseline, paint)
    }
}
