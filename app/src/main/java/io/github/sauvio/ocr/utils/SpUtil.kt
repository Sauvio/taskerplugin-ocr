package io.github.sauvio.ocr.utils

import android.content.Context
import android.content.SharedPreferences
import androidx.annotation.BoolRes
import androidx.annotation.Nullable
import androidx.annotation.StringRes
import androidx.preference.PreferenceManager

/**
 * A util class for SharedPreferences
 */
class SpUtil private constructor() {

    private var mContext: Context? = null
    private var mPref: SharedPreferences? = null

    init {
        // private constructor
    }

    companion object {
        private var mInstance: SpUtil? = null

        /**
         * A factory method for
         *
         * @return a instance of this class
         */
        fun getInstance(): SpUtil {
            if (null == mInstance) {
                synchronized(SpUtil::class.java) {
                    if (null == mInstance) {
                        mInstance = SpUtil()
                    }
                }
            }
            return mInstance!!
        }
    }

    /**
     * initialization of context, use only first time later it will use this again and again
     *
     * @param context app context: first time
     */
    fun init(context: Context) {
        if (mContext == null) {
            mContext = context
        }
        if (mPref == null) {
            mPref = PreferenceManager.getDefaultSharedPreferences(context)
        }
    }

    fun putString(key: String, value: String) {
        val editor = mPref!!.edit()
        editor.putString(key, value)
        editor.apply()
    }

    fun putLong(key: String, value: Long) {
        val editor = mPref!!.edit()
        editor.putLong(key, value)
        editor.apply()
    }

    fun putInt(key: String, value: Int) {
        val editor = mPref!!.edit()
        editor.putInt(key, value)
        editor.apply()
    }

    fun putFloat(key:String, value: Float) {
        val editor = mPref!!.edit()
        editor.putFloat(key, value)
        editor.apply()
    }

    fun putBoolean(key: String, value: Boolean) {
        val editor = mPref!!.edit()
        editor.putBoolean(key, value)
        editor.apply()
    }

    fun getBoolean(key: String): Boolean {
        return mPref!!.getBoolean(key, false)
    }

    @Deprecated(
        "A literal default duplicates what res/xml/ocr_preference.xml declares. " +
                "Use getBoolean(key, @BoolRes defaultResId) and put the value in res/values/bools.xml."
    )
    fun getBoolean(key: String, def: Boolean): Boolean {
        return mPref!!.getBoolean(key, def)
    }

    /**
     * Same as [getBoolean] but takes the fallback from a <bool> resource, so the default value is
     * declared once in res/values/bools.xml and shared with res/xml/ocr_preference.xml.
     */
    fun getBoolean(key: String, @BoolRes defaultResId: Int): Boolean {
        return mPref!!.getBoolean(key, mContext!!.resources.getBoolean(defaultResId))
    }

    @Nullable
    fun getString(key: String): String? {
    return mPref!!.getString(key, "")
    }

    @Nullable
    @Deprecated(
        "A literal default duplicates what res/xml/ocr_preference_adaptive_threshold.xml declares. " +
                "Use getString(key, @StringRes defaultResId) and put the value in res/values/strings.xml."
    )
    fun getString(key: String, def: String): String? {
    return mPref!!.getString(key, def)
    }

    /**
     * Same as [getString] but takes the fallback from a string resource, so the default value is
     * declared once in res/values/strings.xml and shared with the adaptive threshold preferences.
     */
    @Nullable
    fun getString(key: String, @StringRes defaultResId: Int): String? {
        return mPref!!.getString(key, mContext!!.getString(defaultResId))
    }

    fun getStringSet(key: String, def: Set<String>): Set<String>? {
        return mPref!!.getStringSet(key, def)
    }

    fun getLong(key: String): Long {
        return mPref!!.getLong(key, 0)
    }

    fun getLong(key: String, defInt: Int): Long {
        return mPref!!.getLong(key, defInt.toLong())
    }

    fun getFloat(key: String): Float {
        return mPref!!.getFloat(key, 0f)
    }

    fun getFloat(key: String, defFloat: Float): Float {
        return mPref!!.getFloat(key, defFloat)
    }

    fun getInt(key: String): Int {
        return mPref!!.getInt(key, 0)
    }

    fun getInt(key: String, defInt: Int): Int {
        return mPref!!.getInt(key, defInt)
    }

    fun contains(key: String): Boolean {
        return mPref!!.contains(key)
    }

    fun remove(key: String) {
        val editor = mPref!!.edit()
        editor.remove(key)
        editor.apply()
    }

    fun clear() {
        val editor = mPref!!.edit()
        editor.clear()
        editor.apply()
    }
}
