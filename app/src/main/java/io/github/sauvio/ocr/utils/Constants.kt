package io.github.sauvio.ocr.utils

class Constants {
    companion object {
        const val KEY_GRAYSCALE: String = "key_grayscale"
        const val KEY_ADAPTIVE_THRESHOLD_MEAN: String = "key_adaptive_threshold_mean"
        const val KEY_ADAPTIVE_THRESHOLD_BLOCK_SIZE: String = "key_adaptive_threshold_block_size"
        const val KEY_ADAPTIVE_THRESHOLD_TYPE: String = "key_adaptive_threshold_type"
        const val KEY_ADAPTIVE_THRESHOLD_METHOD: String = "key_adaptive_threshold_method"
        const val KEY_ADAPTIVE_THRESHOLD_MAX_VALUE: String = "key_adaptive_threshold_max_value"
        const val KEY_CONTRAST = "process_contrast"
        const val KEY_UN_SHARP_MASKING = "un_sharp_mask"
        const val KEY_OTSU_THRESHOLD = "otsu_threshold"
        const val KEY_FIND_SKEW_AND_DESKEW = "deskew_img"
        const val KEY_ADAPTIVE_THRESHOLD = "adaptive_threshold"
        const val KEY_PERSIST_DATA = "persist_data"
        const val KEY_TILE_IMAGE = "tile_image"
        const val KEY_RECOGNIZE_LATIN = "recognize_latin"

        // Tiling geometry. Not exposed in the settings screen on purpose: picking a good value
        // needs an A/B run on real screenshots, and a wrong one silently costs recall. 1080 keeps a
        // phone-width screenshot at its native scale; 20% overlap lets TextMerger recover any line
        // the borders cut.
        const val TILE_SIZE_PX = 1080
        const val TILE_OVERLAP_PERCENT = 20

        /** Upper bound on recognizer invocations per image, whichever model set is enabled. */
        const val TILE_MAX_COUNT = 12

        // Default values are intentionally absent from this class. They are declared once as
        // resources so the preference screens and the preprocessing code cannot drift apart:
        //   R.bool.default_*                      res/values/bools.xml
        //   R.string.value_adaptive_threshold_*   res/values/strings.xml
    }
}