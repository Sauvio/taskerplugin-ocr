package io.github.sauvio.ocr.tasker

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.TextRecognizerOptionsInterface
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import io.github.sauvio.ocr.R
import io.github.sauvio.ocr.tasker.Analyzer.OnAnalyzeListener
import io.github.sauvio.ocr.utils.BitmapUtils
import io.github.sauvio.ocr.utils.Constants
import io.github.sauvio.ocr.utils.SpUtil
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext


interface RecognizerFactory {

    /** Which script this client is good at; the merger uses it to break ties between readings. */
    val model: RecognizerModel

    fun createClient(): TextRecognizerOptionsInterface

}

interface Analyzer<T> {
    /**
     * Analyzes an image to produce a result.
     *
     * @param bitmap The image bitmap to analyze
     */
    fun analyze(bitmap: Bitmap?, rotationDegress: Int?, listener: OnAnalyzeListener<AnalyzeResult<T?>>)
    fun analyze(uri: Uri?, listener: OnAnalyzeListener<AnalyzeResult<T?>>)
    interface OnAnalyzeListener<T> {
        fun onSuccess(result: T)
        fun onFailure()
    }
}

data class AnalyzeResult<T>(
    var bitmap: Bitmap? = null,
    var text: T? = null
)

class ChineseRecognizer : RecognizerFactory {

    override val model = RecognizerModel.CHINESE

    override fun createClient(): TextRecognizerOptionsInterface {
        return ChineseTextRecognizerOptions.Builder().build()
    }

}

/** The Latin-only model. It ships with com.google.mlkit:text-recognition but was never used. */
class LatinRecognizer : RecognizerFactory {

    override val model = RecognizerModel.LATIN

    override fun createClient(): TextRecognizerOptionsInterface {
        return TextRecognizerOptions.Builder().build()
    }

}

/**
 * Runs every configured recognizer over every tile of the image and merges the readings.
 *
 * Two things are combined here:
 *  - tiling, because ML Kit resizes large inputs and small glyphs are lost before the model sees
 *    them (see TilePlanner);
 *  - the Chinese and the Latin model together, because each one misreads script the other handles
 *    well, and neither exposes a tuning parameter that could fix it.
 *
 * The cost is more wall-clock time and a duplicate-free result rebuilt from all readings
 * (TextMerger). The listener is always called, on the main thread, exactly once.
 */
class TextRecognitionAnalyzer constructor(
    private val context: Context,
    private val factories: List<RecognizerFactory>
) : Analyzer<OcrText?> {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    companion object {
        private const val TAG = "TextRecognitionAnalyzer"

        /** Blocks used to give every source block an id that stays unique across models and tiles. */
        private const val BLOCKS_PER_TILE = 1000

        /**
         * A tile that does not answer in this time contributes nothing instead of wedging the whole
         * image - the listener in the caller would otherwise never be called back at all.
         */
        private const val TILE_TIMEOUT_MS = 60_000L

        /**
         * Builds the analyzer from what the settings screen holds, so the three entry points
         * (MainActivity, the Tasker config activity and the Tasker runner) behave identically.
         */
        fun fromPreferences(context: Context): TextRecognitionAnalyzer {
            SpUtil.getInstance().init(context)
            val factories = mutableListOf<RecognizerFactory>(ChineseRecognizer())
            if (SpUtil.getInstance().getBoolean(Constants.KEY_RECOGNIZE_LATIN, R.bool.default_recognize_latin)) {
                factories.add(LatinRecognizer())
            }
            return TextRecognitionAnalyzer(context, factories)
        }
    }

    override fun analyze(bitmap: Bitmap?, rotationDegrees: Int?, listener: OnAnalyzeListener<AnalyzeResult<OcrText?>>) {
        if (bitmap == null) {
            listener.onFailure()
            return
        }
        analyzeBitmap(bitmap, rotationDegrees ?: 0, listener)
    }

    override fun analyze(uri: Uri?, listener: OnAnalyzeListener<AnalyzeResult<OcrText?>>) {
        if (uri == null) {
            listener.onFailure()
            return
        }
        scope.launch {
            val bitmap = withContext(Dispatchers.IO) {
                runCatching { BitmapUtils.getBitmapFromContentUri(context, uri) }.getOrNull()
            }
            if (bitmap == null) {
                withContext(Dispatchers.Main) { listener.onFailure() }
            } else {
                // The bitmap is already upright: getBitmapFromContentUri applies the EXIF rotation,
                // so the tiles it feeds stay axis-aligned with what the caller will draw on.
                analyzeBitmap(bitmap, 0, listener)
            }
        }
    }

    private fun analyzeBitmap(bitmap: Bitmap, rotationDegrees: Int, listener: OnAnalyzeListener<AnalyzeResult<OcrText?>>) {
        scope.launch {
            val merged = try {
                recognize(bitmap, rotationDegrees)
            } catch (e: Exception) {
                Log.e(TAG, "recognition failed", e)
                null
            }
            withContext(Dispatchers.Main) {
                if (merged == null) listener.onFailure() else listener.onSuccess(AnalyzeResult(bitmap, merged))
            }
        }
    }

    /**
     * The pipeline without the callback plumbing, so it can also be driven straight from a test.
     * Never touches the main thread: callers that need to draw the result hop back themselves.
     */
    internal suspend fun recognize(bitmap: Bitmap, rotationDegrees: Int): OcrText {
        val startedAt = SystemClock.elapsedRealtime()
        val candidates = recognizeCandidates(bitmap, rotationDegrees)
        val merged = TextMerger.merge(candidates)
        Log.d(
            TAG,
            "merged ${candidates.size} raw lines -> " +
                    "${merged.textBlocks.sumOf { it.lines.size }} lines in " +
                    "${SystemClock.elapsedRealtime() - startedAt}ms"
        )
        return merged
    }

    /**
     * The readings of every tile and model before merging. Split out of recognize() because a missing
     * line can have two very different causes - the merger discarded it, or no tile ever reported it -
     * and only the instrumented benchmark can tell them apart by looking at the raw candidates.
     */
    internal suspend fun recognizeCandidates(bitmap: Bitmap, rotationDegrees: Int): List<LineCandidate> {
        val startedAt = SystemClock.elapsedRealtime()
        val tiles = planTiles(bitmap, rotationDegrees)
        val candidates = coroutineScope {
            factories.mapIndexed { modelIndex, factory ->
                // One coroutine per recognizer: a single TextRecognizer serialises the work it is
                // given, so the parallelism that matters is between models, not between their tiles.
                async(Dispatchers.IO) {
                    val recognizer = TextRecognition.getClient(factory.createClient())
                    try {
                        tiles.flatMapIndexed { tileIndex, tile ->
                            recognizer.read(factory, bitmap, tile,
                                modelIndex * BLOCKS_PER_TILE * tiles.size +
                                        tileIndex * BLOCKS_PER_TILE)
                        }
                    } finally {
                        recognizer.close()
                    }
                }
            }.awaitAll().flatten()
        }
        Log.d(
            TAG,
            "${tiles.size} tile(s) x ${factories.size} model(s) -> ${candidates.size} raw lines in " +
                    "${SystemClock.elapsedRealtime() - startedAt}ms"
        )
        return candidates
    }

    private fun planTiles(bitmap: Bitmap, rotationDegrees: Int): List<TileRegion> {
        SpUtil.getInstance().init(context)
        val whole = TileRegion(
            OcrBounds(0, 0, bitmap.width, bitmap.height),
            coversRightEdge = true,
            coversBottomEdge = true
        )
        val tiling = SpUtil.getInstance().getBoolean(Constants.KEY_TILE_IMAGE, R.bool.default_tile_image)
        // ML Kit rotates the coordinates it returns when the InputImage carries a rotation, which
        // would need a rotation-aware mapping from tile space to image space. No caller rotates,
        // so keep such images untiled instead of shipping an untested transform.
        if (!tiling || rotationDegrees != 0) return listOf(whole)
        return TilePlanner.plan(
            bitmap.width,
            bitmap.height,
            Constants.TILE_SIZE_PX,
            Constants.TILE_OVERLAP_PERCENT,
            Constants.TILE_MAX_COUNT
        ).ifEmpty { listOf(whole) }
    }

    private suspend fun TextRecognizer.read(
        factory: RecognizerFactory,
        source: Bitmap,
        tile: TileRegion,
        blockIdBase: Int
    ): List<LineCandidate> {
        val bounds = tile.bounds
        val coversEverything = bounds.left == 0 && bounds.top == 0 &&
                bounds.right == source.width && bounds.bottom == source.height
        // On an immutable source this shares its pixel buffer instead of copying it; either way the
        // tile is not recycled, because it may alias the bitmap the caller still draws on.
        val crop = if (coversEverything) source
        else Bitmap.createBitmap(source, bounds.left, bounds.top, bounds.width, bounds.height)
        val text = withTimeoutOrNull(TILE_TIMEOUT_MS) { await(InputImage.fromBitmap(crop, 0)) } ?: return emptyList()
        return text.toLineCandidates(factory.model, tile, blockIdBase)
    }

    /**
     * com.google.android.gms.tasks.Task in 18.2.0 has no await(), and kotlinx-coroutines-play-services
     * is not a dependency, so the callback is bridged by hand. A failing tile yields no lines rather
     * than aborting the whole image.
     */
    private suspend fun TextRecognizer.await(input: InputImage): Text? =
        suspendCancellableCoroutine { continuation ->
            process(input)
                .addOnSuccessListener { result ->
                    if (continuation.isActive) continuation.resumeWith(Result.success(result))
                }
                .addOnFailureListener { error ->
                    Log.w(TAG, "tile recognition failed", error)
                    if (continuation.isActive) continuation.resumeWith(Result.success(null))
                }
        }
}
