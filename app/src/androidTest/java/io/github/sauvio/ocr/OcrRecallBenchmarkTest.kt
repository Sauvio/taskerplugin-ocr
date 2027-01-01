package io.github.sauvio.ocr

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Log
import androidx.preference.PreferenceManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.sauvio.ocr.tasker.LineCandidate
import io.github.sauvio.ocr.tasker.OcrBounds
import io.github.sauvio.ocr.tasker.OcrLine
import io.github.sauvio.ocr.tasker.OcrText
import io.github.sauvio.ocr.tasker.TextMerger
import io.github.sauvio.ocr.tasker.TextRecognitionAnalyzer
import io.github.sauvio.ocr.utils.Constants
import kotlinx.coroutines.runBlocking
import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Measures what the tiled dual-model pipeline actually buys on real screenshots.
 *
 * Push images first; anything named bench_* is picked up:
 *   adb push shot.png /sdcard/Android/data/io.github.sauvio.ocr.dev/files/bench_settings.png
 *
 * The point of this test is the number it prints and the three dumps it leaves behind per image - what
 * the whole image read, what the merged result kept, and every candidate in between - which is how the
 * merge rules get reviewed against real text rather than against a guess.
 *
 * Recall is compared by the characters that sit in a spot that went empty. Counting lines punishes the
 * merged reading for splitting a row in two; counting characters document-wide punishes it for reading
 * 兑换 where the baseline read 兌换 - both are improvements scored as losses. What is left is the text
 * the baseline found at some place and the merged result has nothing for there any more.
 *
 * Every such loss is then blamed: the raw candidates are kept so the run can say whether the merge rules
 * discarded a reading that existed or whether no tile produced one at all. Only the first is a bug here.
 */
@RunWith(AndroidJUnit4::class)
class OcrRecallBenchmarkTest {

    private companion object {
        const val TAG = "OcrRecall"

        /**
         * Readings of one row that the merger still lets through, as a share of the output. Zero would
         * be the goal; the number is a budget, and the dumps show which rows still need a rule.
         */
        const val DUPLICATE_BUDGET_PERCENT = 3

        /** The stricter of the two overlap checks, so a near-miss duplication is still counted. */
        const val DUPLICATE_AXIS_OVERLAP = 0.5f

        /**
         * How many of the baseline's characters may end up in a spot the merged result left empty.
         * Zero is not attainable: part of what a single whole-image read produces is invented - icons
         * become 口 and 田 - and dropping that is one of the goals. Weighted by characters rather than by
         * lines so noise costs almost nothing while a lost sentence fails the run. The budget is a
         * tripwire; the lines listed in the log are what a reviewer actually looks at.
         */
        const val LOST_CHARACTERS_BUDGET_PERCENT = 3

        /** A baseline line counts as still present when this much of it is covered by merged output. */
        const val COVERAGE_PERCENT = 20

        /** By how much of its own size a line box is grown before looking for coverage in it. */
        const val BOX_INFLATION = 0.5f

        /**
         * How much of that loss the merge rules themselves may account for. Kept far below the overall
         * budget because this part is ours: a spot that some tile read and that the output then left
         * empty outright is a rule that needs fixing rather than model variance.
         */
        const val DISCARDED_BUDGET_PERCENT = 1

        const val LOSS_DISCARDED = "discarded by the merger"
        const val LOSS_REPLACED = "replaced by a narrower reading"
        const val LOSS_UNREPORTED = "never reported by any tile"

        /** The dumps this test itself writes share the bench_ prefix, so pick images by extension. */
        val IMAGE_EXTENSIONS = listOf(".png", ".jpg", ".jpeg", ".webp", ".bmp")
    }

    @Test
    fun mergedResultIsNeverPoorerThanWholeImageChineseOnly() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val directory = checkNotNull(context.getExternalFilesDir(null)) {
            "the app has no external files dir on this device"
        }
        val images = directory.listFiles()
            ?.filter {
                it.name.startsWith("bench_") && it.length() > 0 && IMAGE_EXTENSIONS.any { ext ->
                    it.name.endsWith(ext, ignoreCase = true)
                }
            }
            .orEmpty()
        // A benchmark needs fixtures someone has to push, so their absence is not a regression: skip
        // rather than fail, otherwise every plain connectedAndroidTest run goes red on a fresh device.
        assumeTrue(
            "no bench_* image in ${directory.absolutePath}, push screenshots to run this benchmark",
            images.isNotEmpty()
        )
        val problems = ArrayList<String>()

        for (image in images) {
            val bitmap = BitmapFactory.decodeFile(image.absolutePath)
            assertTrue("failed to decode ${image.name}", bitmap != null)
            Log.i(TAG, "== ${image.name} ${bitmap.width}x${bitmap.height}")

            val baseline = recognizeWith(context, bitmap, tiling = false, latin = false)
            val tiled = recognizeTiled(context, bitmap)
            val merged = tiled.outcome

            Log.i(
                TAG,
                "${image.name}: baseline ${baseline.measure} | tiled+latin ${merged.measure} | " +
                        "missing ${merged.text.missingCharactersFrom(baseline.text)} chars"
            )
            // Dump before judging: a run that fails still has to leave the evidence behind, and one
            // bad image should not hide how the remaining images behaved.
            writeText(directory, "${image.name}.baseline.txt", describe(baseline.text))
            writeText(directory, "${image.name}.merged.txt", describe(merged.text))
            writeText(directory, "${image.name}.candidates.txt", describe(tiled.candidates))

            val lost = baseline.text.linesMissingFrom(merged.text)
            val lostCharacters = lost.sumOf { it.text.length }
            val lostBudget = baseline.measure.characters * LOST_CHARACTERS_BUDGET_PERCENT / 100
            var discardedCharacters = 0
            for (line in lost) {
                // Two different faults look identical in the output. Either some tile read that spot and
                // the merger threw every reading of it away - our code, our bug - or the output does speak
                // for the spot with another reading, or no tile reported it at all, which is ML Kit
                // reacting differently to the crop and cannot be fixed by a rule.
                val cause = lossCause(line, tiled.candidates, merged.text)
                if (cause == LOSS_DISCARDED) discardedCharacters += line.text.length
                Log.i(TAG, "  ${image.name} lost ${line.boundingBox} ${line.text} - $cause")
            }
            val discardedBudget = baseline.measure.characters * DISCARDED_BUDGET_PERCENT / 100
            if (discardedCharacters > discardedBudget) {
                problems += "${image.name}: the merger discarded $discardedCharacters characters at spots " +
                        "it then left empty, budget $discardedBudget"
            }
            if (lostCharacters > lostBudget) {
                problems += "${image.name}: ${lost.size} lines with nothing left at their spot, " +
                        "$lostCharacters characters, budget $lostBudget"
            }
            val duplicateBudget = merged.measure.lines * DUPLICATE_BUDGET_PERCENT / 100
            if (merged.measure.duplicates > duplicateBudget) {
                problems += "${image.name}: ${merged.measure.duplicates} duplicated lines, budget $duplicateBudget"
            }
            bitmap.recycle()
        }
        assertTrue(problems.joinToString("\n"), problems.isEmpty())
    }

    private fun writeText(directory: File, name: String, text: String) {
        val target = File(directory, name)
        target.writeText(text)
        Log.i(TAG, "wrote ${target.absolutePath}")
    }

    /** Line boxes alongside the text: without them a line that vanished cannot be traced back. */
    private fun describe(text: OcrText) = buildString {
        text.textBlocks.flatMap { it.lines }
            .sortedWith(compareBy({ it.boundingBox.top }, { it.boundingBox.left }))
            .forEach { line -> append(row(line.boundingBox, "", line.text)) }
    }

    /**
     * Every reading the tiled run produced, annotated with the evidence the merge rules weighed: which
     * model and which tile it came from, and which border of that tile cut it. Read together with the
     * merged dump this shows which rule dropped a line, which is the only way to review the thresholds
     * against real screenshots instead of against a hunch.
     */
    private fun describe(candidates: List<LineCandidate>) = buildString {
        candidates.sortedWith(compareBy({ it.line.boundingBox.top }, { it.line.boundingBox.left }))
            .forEach { candidate ->
                append(row(candidate.line.boundingBox, evidence(candidate), candidate.line.text))
            }
    }

    private fun evidence(candidate: LineCandidate) = with(candidate) {
        val cut = listOfNotNull(
            "L".takeIf { cutLeft },
            "R".takeIf { cutRight },
            "T".takeIf { cutTop },
            "B".takeIf { cutBottom }
        ).joinToString("")
        "$model#$blockId of ${tile.bounds.left},${tile.bounds.top}-${tile.bounds.right},${tile.bounds.bottom}" +
                if (cut.isEmpty()) " intact" else " cut$cut"
    }

    private fun row(box: OcrBounds, evidence: String, text: String) = buildString {
        append("${box.left},${box.top}-${box.right},${box.bottom}")
        if (evidence.isNotEmpty()) append("\t$evidence")
        append("\t$text\n")
    }

    private data class Measure(
        val lines: Int,
        val characters: Int,
        val millis: Long,
        /** Readings that stayed in the output although they occupy the same spot: the duplicate rate. */
        val duplicates: Int
    ) {
        override fun toString() = "$lines lines/$characters chars/${duplicates}dup in ${millis}ms"
    }

    /** What one configuration produced: the numbers to compare plus the text to eyeball. */
    private data class Outcome(val measure: Measure, val text: OcrText)

    /** The merged outcome together with the readings it was built from, so a loss can be traced. */
    private data class Tiled(val outcome: Outcome, val candidates: List<LineCandidate>)

    private fun OcrText.measure(millis: Long) = Measure(
        textBlocks.sumOf { it.lines.size },
        textBlocks.sumOf { it.text.length },
        millis,
        duplicatePairs()
    )

    /**
     * Counts pairs of lines that share the same spot on both axes. Those are readings of one visual
     * line that the merger failed to collapse, which is the failure mode tiling and a second model
     * introduce - recall alone could be reached by simply duplicating the output.
     */
    private fun OcrText.duplicatePairs(): Int {
        val lines = textBlocks.flatMap { it.lines }.map { it.boundingBox }
        var pairs = 0
        for (i in lines.indices) {
            for (j in i + 1 until lines.size) {
                if (lines[i].coincidesWith(lines[j], DUPLICATE_AXIS_OVERLAP)) pairs++
            }
        }
        return pairs
    }

    /**
     * Lines this reading found nothing for. Boxes are compared loosely on purpose: a row that ended up
     * as two lines, or that was boxed a few pixels away, is still present, while a spot that is
     * completely empty is text the merge threw away.
     */
    private fun OcrText.linesMissingFrom(merged: OcrText): List<OcrLine> {
        val boxes = merged.textBlocks.flatMap { it.lines }.map { it.boundingBox }
        return textBlocks.flatMap { it.lines }.filter { line ->
            val reference = line.boundingBox
            val grown = reference.inflated(BOX_INFLATION)
            val covered = boxes.any { mergedBox ->
                grown.intersect(mergedBox).area * 100 >= reference.area * COVERAGE_PERCENT
            }
            !covered
        }
    }

    /**
     * Characters the baseline read that the merged document does not contain, counted per character so
     * that re-segmenting a row is not mistaken for losing it. Whitespace is ignored: it is the writing
     * itself that must survive. Reported next to the line count, but not asserted on: it also reacts to
     * the merged reading simply choosing better characters.
     */
    private fun OcrText.missingCharactersFrom(reference: OcrText): Int {
        val available = HashMap<Char, Int>()
        text.replace(" ", "").forEach { available[it] = (available[it] ?: 0) + 1 }
        var missing = 0
        reference.text.replace(" ", "").forEach { character ->
            val left = available[character] ?: 0
            if (left == 0) missing++ else available[character] = left - 1
        }
        return missing
    }

    /** Grow a box by a share of its own size, so a slightly shifted reading still counts as coverage. */
    private fun OcrBounds.inflated(ratio: Float): OcrBounds {
        val dx = (width * ratio).toInt()
        val dy = (height * ratio).toInt()
        return OcrBounds(left - dx, top - dy, right + dx, bottom + dy)
    }

    private fun recognizeWith(
        context: Context,
        bitmap: Bitmap,
        tiling: Boolean,
        latin: Boolean
    ): Outcome {
        setPreference(context, Constants.KEY_TILE_IMAGE, tiling)
        setPreference(context, Constants.KEY_RECOGNIZE_LATIN, latin)
        val analyzer = TextRecognitionAnalyzer.fromPreferences(context)
        val startedAt = System.currentTimeMillis()
        val result = runBlocking { analyzer.recognize(bitmap, 0) }
        return Outcome(result.measure(System.currentTimeMillis() - startedAt), result)
    }

    /**
     * Drives the tiled configuration one step below recognize() to keep the pre-merge candidates.
     * recognize() is these two calls and nothing else, and the callback path around it is covered by
     * OcrAnalyzeCallbackTest.
     */
    private fun recognizeTiled(context: Context, bitmap: Bitmap): Tiled {
        setPreference(context, Constants.KEY_TILE_IMAGE, true)
        setPreference(context, Constants.KEY_RECOGNIZE_LATIN, true)
        val analyzer = TextRecognitionAnalyzer.fromPreferences(context)
        val startedAt = System.currentTimeMillis()
        val candidates = runBlocking { analyzer.recognizeCandidates(bitmap, 0) }
        val result = TextMerger.merge(candidates)
        return Tiled(Outcome(result.measure(System.currentTimeMillis() - startedAt), result), candidates)
    }

    /**
     * Splits a lost baseline line into the three things it can have been.
     *
     * Candidates are compared to the whole row rather than to the merged line that might stand in for
     * it, because the merger discards candidates - the very thing being looked for here - so only the
     * raw list shows what was available to it. A candidate that was dropped for one that coincides with
     * it is not a hole in the output either: the spot is represented, and whether the other reading was
     * the better one is a question for the dumps, not for a threshold.
     */
    private fun lossCause(lost: OcrLine, candidates: List<LineCandidate>, merged: OcrText): String {
        val atSpot = candidates.filter {
            it.line.boundingBox.coincidesWith(lost.boundingBox, DUPLICATE_AXIS_OVERLAP)
        }
        if (atSpot.isEmpty()) return LOSS_UNREPORTED
        val boxes = merged.textBlocks.flatMap { it.lines }.map { it.boundingBox }
        val survived = atSpot.any { candidate ->
            boxes.any { it.coincidesWith(candidate.line.boundingBox, DUPLICATE_AXIS_OVERLAP) }
        }
        return if (survived) LOSS_REPLACED else LOSS_DISCARDED
    }

    private fun setPreference(context: Context, key: String, value: Boolean) {
        PreferenceManager.getDefaultSharedPreferences(context)
            .edit()
            .putBoolean(key, value)
            .commit()
    }
}
