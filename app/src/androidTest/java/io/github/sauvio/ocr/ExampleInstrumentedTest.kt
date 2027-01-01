package io.github.sauvio.ocr

import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.ext.junit.runners.AndroidJUnit4

import org.junit.Test
import org.junit.runner.RunWith

import org.junit.Assert.*

/**
 * Instrumented test, which will execute on an Android device.
 *
 * See [testing documentation](http://d.android.com/tools/testing).
 */
@RunWith(AndroidJUnit4::class)
class ExampleInstrumentedTest {
    @Test
    fun useAppContext() {
        // Context of the app under test.
        val appContext = InstrumentationRegistry.getInstrumentation().targetContext
        // The debug build adds a ".dev" application id suffix so it can sit next to the released app,
        // so the package can only be checked as a prefix.
        assertTrue(appContext.packageName, appContext.packageName.startsWith("io.github.sauvio.ocr"))
    }
}