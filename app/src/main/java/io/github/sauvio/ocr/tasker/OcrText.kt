package io.github.sauvio.ocr.tasker

import kotlin.math.abs

/**
 * Framework-free mirror of com.google.mlkit.vision.text.Text.
 *
 * ML Kit's result objects cannot be re-created with translated coordinates (Text.Symbol has no
 * public constructor), yet the tiled pipeline has to move every box from tile space back into
 * image space and to mix the output of two recognizers. The pipeline therefore converts to these
 * types first and works on them afterwards.
 *
 * Property names deliberately follow the ML Kit names so TextGraphic / InMemoryImageDrawer /
 * OCRConfig read the same as before. Nothing here imports android.* so the merging rules can be
 * covered by plain JVM unit tests.
 */
data class OcrPoint(val x: Int, val y: Int)

data class OcrBounds(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val width: Int get() = right - left
    val height: Int get() = bottom - top
    val isEmpty: Boolean get() = width <= 0 || height <= 0
    val area: Long
        get() {
            val w = width.toLong()
            val h = height.toLong()
            return if (w <= 0 || h <= 0) 0L else w * h
        }

    fun offsetBy(dx: Int, dy: Int) = OcrBounds(left + dx, top + dy, right + dx, bottom + dy)

    fun intersect(other: OcrBounds): OcrBounds {
        val l = maxOf(left, other.left)
        val t = maxOf(top, other.top)
        val r = minOf(right, other.right)
        val b = minOf(bottom, other.bottom)
        return if (r <= l || b <= t) EMPTY else OcrBounds(l, t, r, b)
    }

    fun union(other: OcrBounds) = OcrBounds(
        minOf(left, other.left),
        minOf(top, other.top),
        maxOf(right, other.right),
        maxOf(bottom, other.bottom)
    )

    /** Overlap over the area of the smaller box; tolerant of one box being a fragment of the other. */
    fun containment(other: OcrBounds): Float {
        val intersection = intersect(other).area
        if (intersection == 0L) return 0f
        val smaller = minOf(area, other.area)
        return if (smaller == 0L) 0f else intersection.toFloat() / smaller
    }

    fun iou(other: OcrBounds): Float {
        val intersection = intersect(other).area
        if (intersection == 0L) return 0f
        val union = area + other.area - intersection
        return if (union == 0L) 0f else intersection.toFloat() / union
    }

    /** Horizontal distance between two boxes; negative when they already overlap. */
    fun horizontalGap(other: OcrBounds): Int =
        maxOf(other.left - right, left - other.right)

    /** How much the two boxes share vertically, relative to the shorter one. */
    fun verticalOverlapRatio(other: OcrBounds): Float {
        val overlap = maxOf(
            0,
            minOf(bottom, other.bottom) - maxOf(top, other.top)
        ).toFloat()
        val shorter = minOf(height, other.height).coerceAtLeast(1)
        return overlap / shorter
    }

    /**
     * True when the two boxes cover the same run of pixels on both axes, measured against the smaller
     * extent of that axis. Area measures such as IoU miss this case: a box spanning a whole row and a
     * box covering half of it intersect weakly and are still two readings of the same text.
     */
    fun coincidesWith(other: OcrBounds, threshold: Float): Boolean =
        axisOverlap(left, right, other.left, other.right) >= threshold &&
                axisOverlap(top, bottom, other.top, other.bottom) >= threshold

    private fun axisOverlap(fromA: Int, toA: Int, fromB: Int, toB: Int): Float {
        val overlap = minOf(toA, toB) - maxOf(fromA, fromB)
        if (overlap <= 0) return 0f
        val smaller = minOf(toA - fromA, toB - fromB).coerceAtLeast(1)
        return overlap.toFloat() / smaller
    }

    companion object {
        val EMPTY = OcrBounds(0, 0, 0, 0)

        /**
         * Bounding box of a group of boxes. Starting from EMPTY instead would drag the image origin
         * into every union, because EMPTY is a box at (0, 0) rather than the absence of one - the same
         * reason empty boxes are skipped here: ML Kit reports one whenever it has no rect for a line.
         */
        fun unionOf(boxes: List<OcrBounds>): OcrBounds =
            boxes.filter { !it.isEmpty }.reduceOrNull { acc, box -> acc.union(box) } ?: EMPTY

        fun of(points: List<OcrPoint>): OcrBounds {
            if (points.isEmpty()) return EMPTY
            var l = points[0].x
            var t = points[0].y
            var r = l
            var b = t
            for (p in points) {
                l = minOf(l, p.x)
                t = minOf(t, p.y)
                r = maxOf(r, p.x)
                b = maxOf(b, p.y)
            }
            return OcrBounds(l, t, r, b)
        }
    }
}

data class OcrSymbol(
    val text: String,
    val boundingBox: OcrBounds,
    val cornerPoints: List<OcrPoint>,
    val recognizedLanguage: String,
    val confidence: Float,
    val angle: Float
)

data class OcrElement(
    val text: String,
    val boundingBox: OcrBounds,
    val cornerPoints: List<OcrPoint>,
    val recognizedLanguage: String,
    val confidence: Float,
    val angle: Float,
    val symbols: List<OcrSymbol>
)

data class OcrLine(
    val text: String,
    val boundingBox: OcrBounds,
    val cornerPoints: List<OcrPoint>,
    val recognizedLanguage: String,
    val confidence: Float,
    val angle: Float,
    val elements: List<OcrElement>
)

data class OcrTextBlock(
    val text: String,
    val boundingBox: OcrBounds,
    val cornerPoints: List<OcrPoint>,
    val recognizedLanguage: String,
    val lines: List<OcrLine>
)

data class OcrText(val textBlocks: List<OcrTextBlock>) {
    val text: String get() = textBlocks.joinToString("\n") { it.text }

    companion object {
        val EMPTY = OcrText(emptyList())
    }
}

/** Which script model produced a candidate; used as a tie-break when both read the same text. */
enum class RecognizerModel { CHINESE, LATIN }

/**
 * One tile expressed in image coordinates.
 *
 * coversRightEdge / coversBottomEdge tell the merger whether a box touching the tile border was
 * really cut by the tiling (and therefore lost part of the line) or simply reached the image edge.
 */
data class TileRegion(
    val bounds: OcrBounds,
    val coversRightEdge: Boolean,
    val coversBottomEdge: Boolean
)

/** A line together with the evidence needed to decide whether it survives the merge. */
data class LineCandidate(
    val line: OcrLine,
    val model: RecognizerModel,
    /** Identifies the source TextBlock so surviving lines can be regrouped into blocks. */
    val blockId: Int,
    val tile: TileRegion
) {
    /**
     * A line that ends exactly on a tile border was very likely sliced by the tiling itself, so its
     * text is incomplete. Borders that coincide with the image edge carry no such suspicion, which
     * is why TileRegion records whether the tile reached that edge.
     */
    val cutLeft: Boolean
        get() = tile.bounds.left > 0 && abs(line.boundingBox.left - tile.bounds.left) <= EDGE_TOLERANCE

    val cutRight: Boolean
        get() = !tile.coversRightEdge &&
                abs(line.boundingBox.right - tile.bounds.right) <= EDGE_TOLERANCE

    val cutTop: Boolean
        get() = tile.bounds.top > 0 && abs(line.boundingBox.top - tile.bounds.top) <= EDGE_TOLERANCE

    val cutBottom: Boolean
        get() = !tile.coversBottomEdge &&
                abs(line.boundingBox.bottom - tile.bounds.bottom) <= EDGE_TOLERANCE

    val clipped: Boolean get() = cutLeft || cutRight || cutTop || cutBottom

    companion object {
        private const val EDGE_TOLERANCE = 2
    }
}

/**
 * True when the text contains characters from the CJK unified ideographs ranges. The Chinese model
 * is preferred for those, the Latin model for everything else.
 */
internal fun containsCjk(text: String): Boolean = text.any { c ->
    c.code in 0x4E00..0x9FFF ||      // CJK Unified Ideographs
            c.code in 0x3400..0x4DBF ||  // Extension A
            c.code in 0xF900..0xFAFF ||  // Compatibility Ideographs
            c.code in 0x3040..0x30FF ||  // Hiragana + Katakana
            c.code in 0xAC00..0xD7AF     // Hangul syllables
}

/**
 * One region a caller can act on: a run of text whose box belongs to it and to nothing else.
 *
 * A line is not necessarily one thing. ML Kit puts whatever shares a baseline on one line, so
 * "第1次 - 第2次 -" arrives as a single line whose box covers three items, and the only place where the
 * position of each item survives is the element level below it. Blocks are worse still: a block groups
 * a whole paragraph, and with tiling its id comes from one tile, so it is not even a stable unit.
 */
data class OcrRegion(val text: String, val boundingBox: OcrBounds)

/**
 * The recognised lines in the order a caller reads them: top edge first, then left edge.
 *
 * Shared by %coordinates and by the preview, which must agree on more than the granularity - two
 * copies of this sort are how an output ends up listing the same page in two different orders.
 */
internal fun linesInReadingOrder(text: OcrText): List<OcrLine> = text.textBlocks
    .flatMap { block -> block.lines }
    .sortedWith(compareBy({ it.boundingBox.top }, { it.boundingBox.left }))

object OcrRegions {

    /**
     * Elements count as separate regions only when whitespace this wide - relative to the height of the
     * line - sits between them. Without the gap two elements are just the model segmenting one word, and
     * handing the caller half a word with half a box would be worse than handing it the whole line.
     */
    private const val MIN_GAP_RATIO = 0.25f

    /**
     * How much of a line's characters the elements have to account for before they may replace it.
     * Measured on a real run: for the line "第1次 - 第2次-" ML Kit hands back three elements and simply
     * leaves the trailing dash out, so requiring an exact match would reject a good split. Requiring
     * nothing at all would silently drop the text of an element ML Kit failed to box.
     */
    private const val COVER_RATIO = 0.8f

    /**
     * The finest positions a recognition result distinguishes, in reading order.
     *
     * A line whose elements carry no visible gap is reported as the line itself: descending would split
     * nothing and would risk turning one word into several unusable fragments.
     *
     * The order follows the line a region came from rather than the region's own top edge, because a
     * dash or a superscript is boxed shorter than the glyphs around it: sorting by that top would move
     * it behind everything on its row and the caller would read "第1次 第2次 第3次 - -".
     *
     * An ML Kit element is a word, so a sentence comes back as one box per word. That is the price of
     * separating "12.30" from "12.31": both are the model's own element boundaries, and no gap rule
     * here can tell two dates written side by side from two words without also merging one of them.
     */
    fun of(text: OcrText): List<OcrRegion> = linesInReadingOrder(text).flatMap { line -> regionsOf(line) }

    /** internal because the preview draws exactly these boxes and shares the decision. */
    internal fun regionsOf(line: OcrLine): List<OcrRegion> {
        val elements = line.elements
            .filter { it.text.isNotBlank() && !it.boundingBox.isEmpty }
            .sortedBy { it.boundingBox.left }
        if (elements.size < 2 || !accountsForTheLine(line, elements) || !hasVisibleGap(elements, line.boundingBox.height)) {
            return if (line.text.isBlank()) emptyList() else listOf(OcrRegion(line.text, line.boundingBox))
        }
        return elements.map { OcrRegion(it.text, it.boundingBox) }
    }

    private fun accountsForTheLine(line: OcrLine, elements: List<OcrElement>): Boolean {
        val characters = line.text.count { !it.isWhitespace() }
        if (characters == 0) return false
        val covered = elements.sumOf { it.text.count { character -> !character.isWhitespace() } }
        return covered >= characters * COVER_RATIO
    }

    private fun hasVisibleGap(elements: List<OcrElement>, lineHeight: Int): Boolean =
        elements.zipWithNext().any { (left, right) ->
            right.boundingBox.horizontalGap(left.boundingBox) >= lineHeight * MIN_GAP_RATIO
        }
}

/**
 * One rectangle the preview draws, together with the label to print above it.
 *
 * The preview walked blocks and lines, so it outlined several items as one selection while
 * %coordinates reported them apart - what the user saw and what a Tasker task receives were two
 * different granularities. Both now come from OcrRegions.
 */
data class OcrAnnotation(
    val boundingBox: OcrBounds,
    /** Null draws the rectangle without a label. */
    val label: String?,
    val languageTag: String,
    val confidence: Float?
)

object OcrAnnotations {

    /**
     * The boxes to outline, in reading order.
     *
     * @param groupInBlocks the legacy whole-paragraph outline, kept for the setting that asks for it.
     */
    fun of(text: OcrText, groupInBlocks: Boolean): List<OcrAnnotation> {
        if (groupInBlocks) {
            return text.textBlocks.map {
                OcrAnnotation(it.boundingBox, it.text, it.recognizedLanguage, null)
            }
        }
        return linesInReadingOrder(text).flatMap { line -> labelled(line) }
    }

    private fun labelled(line: OcrLine): List<OcrAnnotation> =
        OcrRegions.regionsOf(line).mapIndexed { index, region ->
            OcrAnnotation(
                boundingBox = region.boundingBox,
                // A row is labelled once, above its first box: repeating the sentence beside every
                // word would pile the labels onto each other into an unreadable strip.
                label = if (index == 0) line.text else null,
                languageTag = line.recognizedLanguage,
                confidence = line.confidence
            )
        }
}

/**
 * Removes the duplicates that tiling and running two recognizers create, and glues back together
 * the lines that a tile border happened to cut in half.
 */
object TextMerger {

    /** Above this, two boxes are the same piece of text even if the readings differ. */
    private const val DUPLICATE_IOU = 0.45f

    /** Above this, a box that contains another one is considered the same text. */
    private const val DUPLICATE_CONTAINMENT = 0.70f

    /** How much of the smaller extent both axes have to share for two boxes to be one line. */
    private const val COINCIDENT_AXIS_OVERLAP = 0.65f

    /**
     * Nesting this deep is a slice of the same line rather than two lines, provided the inner
     * reading was cut by a tile border - see isTileFragment.
     */
    private const val FRAGMENT_CONTAINMENT = 0.85f

    /** A fragment may only be stitched to another one that starts this close, relative to height. */
    private const val STITCH_MAX_GAP_RATIO = 0.6f
    private const val STITCH_MIN_VERTICAL_OVERLAP = 0.5f
    private const val MAX_STITCH_PASSES = 8

    fun merge(candidates: List<LineCandidate>): OcrText {
        if (candidates.isEmpty()) return OcrText.EMPTY
        val deduped = deduplicate(candidates)
        return assemble(stitchFragments(deduped))
    }

    private fun deduplicate(candidates: List<LineCandidate>): List<LineCandidate> {
        val support = supportCounts(candidates)
        val kept = ArrayList<LineCandidate>(candidates.size)
        val keptSupport = ArrayList<Int>(candidates.size)
        val byPosition = candidates.indices.sortedWith(
            compareBy({ candidates[it].line.boundingBox.top }, { candidates[it].line.boundingBox.left })
        )
        for (index in byPosition) {
            val candidate = candidates[index]
            val candidateSupport = support[index]
            val existing = kept.indexOfFirst { isDuplicate(candidate, it) }
            if (existing < 0) {
                kept.add(candidate)
                keptSupport.add(candidateSupport)
            } else if (prefer(candidate, kept[existing], candidateSupport, keptSupport[existing])) {
                kept[existing] = candidate
                keptSupport[existing] = candidateSupport
            }
        }
        return kept
    }

    /**
     * How many other readings say the same thing. Every line is seen by two models and, inside the
     * overlap, by two tiles, so a text that nothing else agrees with is more likely a misreading than
     * a corroborated one - which is what tells a garbled whole-row reading apart from the correct half.
     */
    private fun supportCounts(candidates: List<LineCandidate>): List<Int> = candidates.map { candidate ->
        val own = normalize(candidate.line.text)
        if (own.isEmpty()) {
            0
        } else {
            candidates.count { other ->
                val text = normalize(other.line.text)
                text.isNotEmpty() && (text == own || text.contains(own) || own.contains(text))
            } - 1
        }
    }

    private fun isDuplicate(candidate: LineCandidate, existing: LineCandidate): Boolean {
        val a = candidate.line
        val b = existing.line
        if (a.boundingBox.iou(b.boundingBox) >= DUPLICATE_IOU) return true
        if (a.boundingBox.coincidesWith(b.boundingBox, COINCIDENT_AXIS_OVERLAP)) return true
        val containment = a.boundingBox.containment(b.boundingBox)
        if (containment < DUPLICATE_CONTAINMENT) return false
        if (isTileFragment(candidate, containment)) return true
        if (isTileFragment(existing, containment)) return true
        val left = normalize(a.text)
        val right = normalize(b.text)
        return left.isNotEmpty() && (left == right || left.contains(right) || right.contains(left))
    }

    /**
     * A band clipped by a tile border reads as half a glyph high gibberish that shares no character
     * with the intact reading of the same line, so no text comparison can link the two. Geometry can:
     * if the clipped box sits almost entirely inside the other box, it is a slice of that line. The
     * tiles overlap by far more than one line height, so the intact reading is always available and
     * keeping it instead of the slice loses nothing.
     */
    private fun isTileFragment(fragment: LineCandidate, containment: Float): Boolean =
        containment >= FRAGMENT_CONTAINMENT && fragment.clipped

    /**
     * Ranking of two readings of the same spot: an intact line beats one that a tile border cut,
     * then the model that actually suits the script, then what the other readings corroborate, then
     * raw confidence, then completeness.
     */
    private fun prefer(
        candidate: LineCandidate,
        existing: LineCandidate,
        candidateSupport: Int,
        existingSupport: Int
    ): Boolean {
        val byClipping = existing.clipped.compareTo(candidate.clipped)
        if (byClipping != 0) return byClipping > 0
        val byScript = compareScript(candidate, existing)
        if (byScript != 0) return byScript > 0
        val bySupport = candidateSupport.compareTo(existingSupport)
        if (bySupport != 0) return bySupport > 0
        val byConfidence = candidate.line.confidence.compareTo(existing.line.confidence)
        if (byConfidence != 0) return byConfidence > 0
        return candidate.line.text.length > existing.line.text.length
    }

    /**
     * Which of two readings of the same spot is the one to keep.
     *
     * The asymmetry that matters: the Latin model cannot emit CJK glyphs at all, so a reading that
     * does contain them carries information the other model was physically unable to provide, and
     * it wins even when the Latin model reports it with more confidence. Once both readings agree on
     * the script, the model that specialises in that script is preferred.
     */
    private fun compareScript(candidate: LineCandidate, existing: LineCandidate): Int {
        val candidateHasCjk = containsCjk(candidate.line.text)
        val existingHasCjk = containsCjk(existing.line.text)
        if (candidateHasCjk != existingHasCjk) return if (candidateHasCjk) 1 else -1
        return fitsModel(candidate).compareTo(fitsModel(existing))
    }

    private fun fitsModel(candidate: LineCandidate): Boolean =
        if (containsCjk(candidate.line.text)) {
            candidate.model == RecognizerModel.CHINESE
        } else {
            candidate.model == RecognizerModel.LATIN
        }

    /**
     * A line whose right edge was produced by a tile border and another one starting at the left
     * border of the next tile is a single visual line that got sliced. Re-join them.
     */
    private fun stitchFragments(lines: List<LineCandidate>): List<LineCandidate> {
        var current = lines
        var pass = 0
        while (pass < MAX_STITCH_PASSES) {
            val merged = stitchOnce(current) ?: break
            current = merged
            pass++
        }
        return current
    }

    private fun stitchOnce(lines: List<LineCandidate>): List<LineCandidate>? {
        for (i in lines.indices) {
            val head = lines[i]
            if (!head.cutRight) continue
            val best = lines.indices
                .filter { it != i }
                .map { it to lines[it] }
                .filter { (_, other) -> other.cutLeft && other.line.boundingBox.left >= head.line.boundingBox.left }
                .filter { (_, other) ->
                    other.line.boundingBox.verticalOverlapRatio(head.line.boundingBox) >= STITCH_MIN_VERTICAL_OVERLAP
                }
                .filter { (_, other) ->
                    other.line.boundingBox.horizontalGap(head.line.boundingBox) <=
                            (head.line.boundingBox.height * STITCH_MAX_GAP_RATIO).toInt()
                }
                .minByOrNull { (_, other) -> other.line.boundingBox.left }
                ?: continue
            val result = ArrayList<LineCandidate>(lines.size)
            for (j in lines.indices) {
                when (j) {
                    i -> result.add(join(head, best.second))
                    best.first -> Unit
                    else -> result.add(lines[j])
                }
            }
            return result
        }
        return null
    }

    private fun join(head: LineCandidate, tail: LineCandidate): LineCandidate {
        val separator = if (needsSpace(head.line.text, tail.line.text)) " " else ""
        val text = head.line.text.trimEnd() + separator + tail.line.text.trimStart()
        val mergedLine = head.line.copy(
            text = text,
            boundingBox = head.line.boundingBox.union(tail.line.boundingBox),
            cornerPoints = hull(head.line.cornerPoints, tail.line.cornerPoints),
            elements = head.line.elements + tail.line.elements,
            // The stitched reading is only as trustworthy as its weakest half.
            confidence = minOf(head.line.confidence, tail.line.confidence)
        )
        return head.copy(line = mergedLine)
    }

    private fun needsSpace(first: String, second: String): Boolean {
        if (first.isEmpty() || second.isEmpty()) return false
        if (first.last().isWhitespace() || second.first().isWhitespace()) return false
        // CJK glyphs are written without word separators; only latin needs one inserted.
        return !containsCjk(first) && !containsCjk(second)
    }

    private fun assemble(lines: List<LineCandidate>): OcrText {
        val blocks = lines
            .groupBy { it.blockId }
            .map { (_, members) ->
                val ordered = members
                    .sortedWith(compareBy({ it.line.boundingBox.top }, { it.line.boundingBox.left }))
                    .map { it.line }
                val corners = ordered.flatMap { it.cornerPoints }
                OcrTextBlock(
                    text = ordered.joinToString("\n") { it.text },
                    boundingBox = OcrBounds.unionOf(ordered.map { it.boundingBox }),
                    cornerPoints = if (corners.isEmpty()) emptyList() else hull(emptyList(), corners),
                    recognizedLanguage = ordered.asSequence()
                        .map { it.recognizedLanguage }
                        .firstOrNull { it.isNotEmpty() } ?: "",
                    lines = ordered
                )
            }
            .filter { !it.boundingBox.isEmpty }
        return OcrText(blocks.sortedWith(compareBy({ it.boundingBox.top }, { it.boundingBox.left })))
    }

    private fun hull(a: List<OcrPoint>, b: List<OcrPoint>): List<OcrPoint> {
        val bounds = OcrBounds.of(a + b)
        return listOf(
            OcrPoint(bounds.left, bounds.top),
            OcrPoint(bounds.right, bounds.top),
            OcrPoint(bounds.right, bounds.bottom),
            OcrPoint(bounds.left, bounds.bottom)
        )
    }

    private fun normalize(text: String): String =
        text.lowercase().filterNot { it.isWhitespace() || it in ".,;:!?()[]{}\"'-/\\、。，；：！？（）《》" }
}
