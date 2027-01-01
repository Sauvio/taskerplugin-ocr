package io.github.sauvio.ocr.tasker

/**
 * Splits an image into overlapping tiles.
 *
 * ML Kit's text recognizer resizes what it is given, so small glyphs on a tall phone screenshot
 * can disappear before the model ever sees them. Handing it pieces that are each close to the
 * size the model works at keeps those glyphs readable. The overlap exists so that a line crossing
 * a tile border is still read whole by at least one of the two neighbours.
 */
object TilePlanner {

    fun plan(
        imageWidth: Int,
        imageHeight: Int,
        tileSize: Int,
        overlapPercent: Int,
        maxTiles: Int
    ): List<TileRegion> {
        if (imageWidth <= 0 || imageHeight <= 0) return emptyList()
        val full = full(imageWidth, imageHeight)
        if (imageWidth <= tileSize && imageHeight <= tileSize) return listOf(full)

        // Doubling the tile size is the only way to get the count down; if even one whole-image
        // tile is not enough, fall back to not tiling at all rather than spending unbounded time.
        var size = minOf(tileSize, maxOf(imageWidth, imageHeight))
        repeat(3) {
            val layout = layout(imageWidth, imageHeight, size, overlapPercent)
            if (layout.size <= maxTiles) return layout
            if (size >= maxOf(imageWidth, imageHeight)) return listOf(full)
            size = minOf(maxOf(imageWidth, imageHeight), size * 2)
        }
        return listOf(full)
    }

    private fun full(width: Int, height: Int) =
        TileRegion(OcrBounds(0, 0, width, height), coversRightEdge = true, coversBottomEdge = true)

    private fun layout(width: Int, height: Int, size: Int, overlapPercent: Int): List<TileRegion> {
        val overlap = size * overlapPercent / 100
        // Never let a huge overlap setting turn the tiling into an endless staircase.
        val step = maxOf(size / 4, size - overlap)
        val columns = positions(width, size, step)
        val rows = positions(height, size, step)
        return rows.flatMap { y ->
            columns.map { x ->
                // A tile may be shorter than the nominal size when the image is narrower than a
                // tile in one dimension; going past the edge would blow up Bitmap.createBitmap.
                val right = minOf(x + size, width)
                val bottom = minOf(y + size, height)
                TileRegion(
                    bounds = OcrBounds(x, y, right, bottom),
                    coversRightEdge = right >= width,
                    coversBottomEdge = bottom >= height
                )
            }
        }
    }

    /** Tile origins along one axis; the last one is flush with the image edge. */
    private fun positions(extent: Int, size: Int, step: Int): List<Int> {
        if (extent <= size) return listOf(0)
        val origins = ArrayList<Int>()
        var origin = 0
        while (origin + size < extent) {
            origins.add(origin)
            origin += step
        }
        origins.add(extent - size)
        return origins.distinct()
    }
}
