package com.supervisor515.mywiki

import android.content.Intent
import android.os.ParcelFileDescriptor
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/** 폰의 굵은 글꼴 설정을 켜도 화면에 두 번 더해지지 않는지 확인한다. */
@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 31)
class BoldTextTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    private fun shell(command: String) {
        val output = instrumentation.uiAutomation.executeShellCommand(command)
        ParcelFileDescriptor.AutoCloseInputStream(output).use { it.readBytes() }
    }

    @After fun reset() = shell("settings put secure font_weight_adjustment 0")

    @Test fun systemBoldIsHandledByTheme() {
        val app = instrumentation.targetContext.applicationContext
        shell("settings put secure font_weight_adjustment 300")
        val deadline = System.currentTimeMillis() + 10_000
        while (app.resources.configuration.fontWeightAdjustment != 300 && System.currentTimeMillis() < deadline) {
            Thread.sleep(100)
        }
        assertEquals(300, app.resources.configuration.fontWeightAdjustment)

        val activity = instrumentation.startActivitySync(
            Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
        assertEquals(0, activity.resources.configuration.fontWeightAdjustment)
        activity.finish()
    }
}
