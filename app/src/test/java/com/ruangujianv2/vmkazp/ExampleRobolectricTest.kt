package com.ruangujianv2.vmkazp

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.ruangujianv2.vmkazp.data.ExamConfigManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ExampleRobolectricTest {

    @Test
    fun `read app name from context`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val appName = context.getString(R.string.app_name)
        assertEquals("Ruang Ujian", appName)
    }

    @Test
    fun `verify default config and exit pin validation`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val manager = ExamConfigManager(context)
        val config = manager.getConfig()

        assertEquals(
            "https://sites.google.com/view/cbt-sekolah-kita/untitled-page",
            config.examUrl
        )
        assertEquals("123456", config.exitPin)
        assertTrue(manager.verifyExitPin("123456"))
        assertFalse(manager.verifyExitPin("000000"))
    }
}
