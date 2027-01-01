package io.github.sauvio.ocr.tasker

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.widget.TextView
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.FileProvider
import com.joaomgcd.taskerpluginlibrary.config.TaskerPluginConfig
import com.joaomgcd.taskerpluginlibrary.config.TaskerPluginConfigHelper
import com.joaomgcd.taskerpluginlibrary.input.TaskerInput
import io.github.sauvio.ocr.R
import io.github.sauvio.ocr.SettingsActivity
import io.github.sauvio.ocr.databinding.ActivityConfigOcrBinding
import io.github.sauvio.ocr.tasker.Analyzer.OnAnalyzeListener
import io.github.sauvio.ocr.utils.BitmapUtils
import io.github.sauvio.ocr.utils.Constants
import io.github.sauvio.ocr.utils.ImageFileProvider
import io.github.sauvio.ocr.utils.SpUtil
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.File


class BackgroundWork: CoroutineScope by MainScope() {
    private var imageDrawer: ImageDrawer? = null
    private var mOnAnalyzeListener: OnAnalyzeListener<AnalyzeResult<OcrText?>>? = null
    private var mOnDrawListener: ImageDrawer.OnDrawListener? = null
    private val shouldGroupRecognizedTextInBlocks: Boolean = false
    private val showLanguageTag: Boolean = true
    private val showConfidence: Boolean = true

    fun readText(context: Context, imagePathName: String): Deferred<OCROutput> {
        imageDrawer = ImageDrawer(context)
        imageDrawer?.clear()
        // start OCR
        // Use the withContext function to switch context. The withContext function
        // can switch to the specified scheduler inside the coroutine.
        return readTextFromOCRAPI(context, imagePathName)

    }
    private fun readTextFromOCRAPI(context: Context, pathName: String): Deferred<OCROutput> {
        val deferred = CompletableDeferred<OCROutput>()
        var ocrResult = OCROutput("","", "")
        val imageFile = File(pathName)
        val imageUri = FileProvider.getUriForFile(context, ImageFileProvider.authority(context), imageFile)
        val bitmap = BitmapUtils.getBitmapFromContentUri(context, imageUri!!)
        val processedBitmap = BitmapUtils.preProcessBitmap(context, bitmap)
        mOnAnalyzeListener = object : OnAnalyzeListener<AnalyzeResult<OcrText?>> {
            override fun onSuccess(result: AnalyzeResult<OcrText?>) {

                val text = result.text
                if ( text != null) {
                    /**
                    val textOnImage: StringBuilder = StringBuilder()
                    for (textBlock in text.textBlocks){
                        textOnImage.append(textBlock.text).append(",")
                    }
                    if (textOnImage.length > 1) {
                        textOnImage.delete(textOnImage.length - 1, textOnImage.length)
                    }
                    */

                    val coordinatesData = coordinatesJson(result)
                    ocrResult = OCROutput(text.text, coordinatesData, convertTextToJson(text))
                    drawTextAndSaveImage(context, imageUri, text)
                    deferred.complete(ocrResult)
                }
            }

            override fun onFailure() {
                deferred.complete(ocrResult)
            }
        }

        launch {
            withContext(IO) {
                TextRecognitionAnalyzer.fromPreferences(context).analyze(
                    processedBitmap,
                    0,
                    mOnAnalyzeListener!!
                )
            }
        }
        return deferred
    }

    private fun drawTextAndSaveImage(context: Context, imageUri: Uri, text: OcrText){
        // Reload and process the selected image
        val bitmap = BitmapUtils.getBitmapFromContentUri(context, imageUri)
        // Set up the draw listener to handle post-draw actions
        mOnDrawListener = object : ImageDrawer.OnDrawListener {
            override fun onDrawCompleted(bitmap: Bitmap) {
                // Save to local storage after drawing is complete, if needed
                if (SpUtil.getInstance().getBoolean(Constants.KEY_PERSIST_DATA, R.bool.default_persist_data)) {
                    BitmapUtils.saveBitmapToStorage(context, bitmap)
                }
                bitmap.recycle()
            }

            override fun postBitmap(): Bitmap {
                return bitmap
            }
        }

        // Process the recognition result
        imageDrawer?.add(
            InMemoryImageDrawer(
                imageDrawer!!,
                context,
                text,
                shouldGroupRecognizedTextInBlocks,
                showLanguageTag,
                showConfidence
            )
        )
        imageDrawer?.setImageSourceInfo(bitmap.width, bitmap.height, false)
        imageDrawer?.setOnDrawListener(mOnDrawListener as ImageDrawer.OnDrawListener)
    }

    /**
     * Assemble the key-value information for every region the result can locate on its own.
     *
     * Regions rather than textBlocks: a block covers a whole paragraph and a line can cover several
     * items that only the element level tells apart, so a caller that has to say where one of them sits
     * cannot use either. See OcrRegions.
     *
     * internal so the instrumented granularity test asserts the string the Tasker variable really
     * receives instead of a reimplementation of this loop.
     *
     * @return JSON string. eg:[{"12.30":[62,2057,191,2099]},{"12.31":[210,2057,320,2099]}]
     */
    internal fun coordinatesJson(result: AnalyzeResult<OcrText?>): String {
        val text = result.text ?: return ""
        val jsonRegions = JSONArray()

        for (region in OcrRegions.of(text)) {
            val jsonRegion = JSONObject()
            jsonRegion.put(region.text, JSONArray(region.boundingBox.toIntArray()))
            jsonRegions.put(jsonRegion)
        }
        return jsonRegions.toString()
    }



    /**
     * Converts a Text object, representing recognized text in an image, into a JSON string.
     *
     * @see OcrText
     * @param text The OcrText object to be converted to JSON.
     * @return A JSON representation of the provided OcrText object. If the OcrText object is null or an exception
     *         occurs during the conversion, an empty string ("") is returned.
     */
    fun convertTextToJson(text: OcrText): String {
        return try {
            val jsonText = JSONObject()
            jsonText.put("text", text.text)
            val jsonTextBlocks = JSONArray()

            for (textBlock in text.textBlocks) {
                val jsonTextBlock = JSONObject()
                jsonTextBlock.put("text", textBlock.text)
                jsonTextBlock.put("boundingBox", JSONArray(textBlock.boundingBox.toIntArray()))
                jsonTextBlock.put("cornerPoints", JSONArray(textBlock.cornerPoints.toIntArray()))
                jsonTextBlock.put("recognizedLanguage", textBlock.recognizedLanguage)

                val jsonLines = JSONArray()
                for (line in textBlock.lines) {
                    val jsonLine = JSONObject()
                    jsonLine.put("recognizedLanguage", line.recognizedLanguage)
                    jsonLine.put("text", line.text)
                    jsonLine.put("boundingBox", JSONArray(line.boundingBox.toIntArray().contentToString()))
                    jsonLine.put("cornerPoints", JSONArray(line.cornerPoints.toIntArray().contentToString()))
                    jsonLine.put("confidence", line.confidence)
                    jsonLine.put("angle", line.angle)

                    val jsonElements = JSONArray()
                    for (element in line.elements) {
                        val jsonElement = JSONObject()
                        jsonElement.put("recognizedLanguage", element.recognizedLanguage)
                        jsonElement.put("text", element.text)
                        jsonElement.put("boundingBox", JSONArray(element.boundingBox.toIntArray().contentToString()))
                        jsonElement.put("cornerPoints", JSONArray(element.cornerPoints.toIntArray().contentToString()))
                        jsonElement.put("confidence", element.confidence)
                        jsonElement.put("angle", element.angle)

                        val jsonSymbols = JSONArray()
                        for (symbol in element.symbols) {
                            val jsonSymbol = JSONObject()
                            jsonSymbol.put("recognizedLanguage", symbol.recognizedLanguage)
                            jsonSymbol.put("text", symbol.text)
                            jsonSymbol.put("boundingBox", JSONArray(symbol.boundingBox.toIntArray().contentToString()))
                            jsonSymbol.put("cornerPoints", JSONArray(symbol.cornerPoints.toIntArray().contentToString()))
                            jsonSymbol.put("confidence", symbol.confidence)
                            jsonSymbol.put("angle", symbol.angle)
                            jsonSymbols.put(jsonSymbol)
                        }

                        jsonElement.put("symbols", jsonSymbols)
                        jsonElements.put(jsonElement)
                    }

                    jsonLine.put("elements", jsonElements)
                    jsonLines.put(jsonLine)
                }

                jsonTextBlock.put("lines", jsonLines)
                jsonTextBlocks.put(jsonTextBlock)
            }

            jsonText.put("textBlocks", jsonTextBlocks)
            jsonText.toString()
        } catch (e: JSONException) {
            e.printStackTrace()
            ""
        }
    }
}

class BackgroundHelper(config: TaskerPluginConfig<OCRInput>): TaskerPluginConfigHelper<OCRInput, OCROutput, OCRRunner>(config){
    override val inputClass get() = OCRInput::class.java
    override val outputClass get() = OCROutput::class.java
    override val runnerClass = OCRRunner::class.java

    override fun addToStringBlurb(input: TaskerInput<OCRInput>, blurbBuilder: StringBuilder) {
        if(!isInputValid(input).success)
            blurbBuilder.append("\nConfigure some variables to perform actions ")
    }

    override fun isInputValid(input: TaskerInput<OCRInput>) = input.regular.invalid

}

class ActivityConfigOCR :  ActivityConfigTasker<OCRInput, OCROutput, OCRRunner, BackgroundHelper, ActivityConfigOcrBinding>() {
    private lateinit var activityResultLauncher: ActivityResultLauncher<Intent>
    private val taskHelper by lazy { BackgroundHelper(this) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding?.editImagePathName?.setOnClickListener { showVariableDialog() }
        val settingsEntranceTextView: TextView = findViewById(R.id.settings_entrance)
        settingsEntranceTextView.setOnClickListener {
            openSettingsActivity()
        }
        activityResultLauncher = registerForActivityResult(
            ActivityResultContracts.StartActivityForResult()
        ) { result ->
            if (result.resultCode == RESULT_OK) {
                finishForTasker()
            }
        }
    }

    private fun showVariableDialog() {
        val relevantVariables = taskerHelper.relevantVariables.toList()
        if (relevantVariables.isEmpty()) return "No variables to select.\n\nCreate some local variables in Tasker to show here.".toToast(this)
        selectOne("Select a Tasker variable", relevantVariables) { binding?.editImagePathName?.setText(it) }
    }
    private fun finishForTasker() {
        taskHelper.finishForTasker()
    }

    override fun getNewHelper(config: TaskerPluginConfig<OCRInput>) = BackgroundHelper(config)

    override fun inflateBinding(layoutInflater: LayoutInflater) = ActivityConfigOcrBinding.inflate(layoutInflater)

    override val inputForTasker get() = TaskerInput(OCRInput(binding?.editImagePathName?.text?.toString(),binding?.editResultVariableName?.text?.toString()))

    override fun assignFromInput(input: TaskerInput<OCRInput>) {
        input.regular.run {
            binding?.editImagePathName?.setText(imagePathName)
            binding?.editResultVariableName?.setText(resultVariableName)
        }
    }

    private fun openSettingsActivity() {
        val intent = Intent(this, SettingsActivity::class.java)
        startActivity(intent)
    }


}