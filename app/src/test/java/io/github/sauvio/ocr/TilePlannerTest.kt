package io.github.sauvio.ocr

import io.github.sauvio.ocr.tasker.OcrBounds
import io.github.sauvio.ocr.tasker.TilePlanner
import io.github.sauvio.ocr.tasker.TileRegion
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Tiling is only useful if it never loses part of the image and never asks for pixels that do not
 * exist, so both invariants are asserted for a range of shapes.
 */
class TilePlannerTest {

    private fun unionOf(tiles: List<TileRegion>) =
        OcrBounds.unionOf(tiles.map { it.bounds })

    @Test
    fun `an image smaller than one tile is not split`() {
        val tiles = TilePlanner.plan(800, 600, 1080, 20, 12)
        assertEquals(1, tiles.size)
        assertEquals(OcrBounds(0, 0, 800, 600), tiles[0].bounds)
        assertTrue(tiles[0].coversRightEdge)
        assertTrue(tiles[0].coversBottomEdge)
    }

    @Test
    fun `tiles still cover the whole image`() {
        val tiles = TilePlanner.plan(1080, 2400, 1080, 20, 12)
        assertEquals(OcrBounds(0, 0, 1080, 2400), unionOf(tiles))
    }

    @Test
    fun `consecutive tiles overlap so a cut line is read whole by one of them`() {
        val tiles = TilePlanner.plan(1080, 2400, 1080, 20, 12).sortedBy { it.bounds.top }
        assertTrue(tiles.size > 1)
        for (i in 1 until tiles.size) {
            val overlap = tiles[i - 1].bounds.intersect(tiles[i].bounds)
            assertTrue("tile $i does not overlap its predecessor", overlap.height > 0)
        }
    }

    @Test
    fun `no tile ever reaches past the image edge`() {
        // Bitmap.createBitmap throws on a rectangle outside the source, so this is a crash guard.
        val shapes = listOf(
            1080 to 2400, 720 to 1560, 4000 to 3000, 800 to 2400, 2400 to 800, 1080 to 1081
        )
        for ((width, height) in shapes) {
            val tiles = TilePlanner.plan(width, height, 1080, 20, 12)
            for (tile in tiles) {
                assertTrue("tile ${tile.bounds} outside ${width}x$height", tile.bounds.left >= 0)
                assertTrue(tile.bounds.top >= 0)
                assertTrue(tile.bounds.right <= width)
                assertTrue(tile.bounds.bottom <= height)
                assertTrue(tile.bounds.width > 0 && tile.bounds.height > 0)
            }
            assertEquals("coverage lost on ${width}x$height", OcrBounds(0, 0, width, height), unionOf(tiles))
        }
    }

    @Test
    fun `the tile count stays under the configured budget`() {
        val tiles = TilePlanner.plan(1440, 12800, 1080, 20, 12)
        assertTrue("planned ${tiles.size} tiles", tiles.size <= 12)
    }

    @Test
    fun `the last tile of a row is flagged as reaching the image edge`() {
        // Without this flag the merger would treat ordinary text at the image border as if a tile
        // had cut it, and would prefer a worse reading over it.
        val tiles = TilePlanner.plan(4000, 1000, 1080, 20, 60)
        val rightMost = tiles.maxByOrNull { it.bounds.right }!!
        assertEquals(4000, rightMost.bounds.right)
        assertTrue(rightMost.coversRightEdge)
        assertTrue(tiles.filter { it.bounds.right < 4000 }.none { it.coversRightEdge })
    }

    @Test
    fun `an empty image yields no tiles`() {
        assertEquals(0, TilePlanner.plan(0, 0, 1080, 20, 12).size)
    }
}
