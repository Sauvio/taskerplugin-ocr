package io.github.sauvio.ocr

import android.annotation.SuppressLint
import android.app.Application
import androidx.annotation.XmlRes
import androidx.preference.PreferenceManager

/**
 * Persists the default values declared in the preference XML the first time the app runs.
 *
 * Without this, keys that the user has never touched are absent from SharedPreferences, so
 * BitmapUtils would have to rely on its own fallback for them.
 */
class OcrApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        // PreferenceManager.setDefaultValues is not used here on purpose: its
        // "_has_set_default_values" marker lives in a single shared file and covers every call, so
        // only the first XML passed in the process would ever be persisted. Inflating into a bare
        // PreferenceManager performs the same write without that flag - a preference persists its
        // android:defaultValue only when the key is absent, leaving user choices untouched.
        persistDefaults(R.xml.ocr_preference)
        persistDefaults(R.xml.ocr_preference_adaptive_threshold)
    }

    @SuppressLint("RestrictedApi")
    private fun persistDefaults(@XmlRes preferencesResId: Int) {
        val manager = PreferenceManager(this)
        manager.inflateFromResource(this, preferencesResId, manager.createPreferenceScreen(this))
    }
}
