package com.amplayer.navidrome.benchmark

import android.content.Intent
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import com.amplayer.navidrome.benchmark.BenchmarkJourneys.STEP_EXPAND_PLAYER
import com.amplayer.navidrome.benchmark.BenchmarkJourneys.TARGET_PACKAGE
import com.amplayer.navidrome.benchmark.BenchmarkJourneys.clearTargetAppData
import com.amplayer.navidrome.benchmark.BenchmarkJourneys.exerciseNowPlayingMotionStrict
import com.amplayer.navidrome.benchmark.BenchmarkJourneys.waitForInitialContent
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Contract verification ensuring the strict 4-step Now Playing benchmark journey never silently
 * passes on an empty / unseeded app state.
 */
@RunWith(AndroidJUnit4::class)
class BenchmarkJourneyContractTest {

    @Test
    fun nowPlayingJourneyFailsWithStepNameWhenDataIsEmpty() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val device = UiDevice.getInstance(instrumentation)

        clearTargetAppData(device, TARGET_PACKAGE)
        device.pressHome()

        val context = instrumentation.context
        val launchIntent = context.packageManager.getLaunchIntentForPackage(TARGET_PACKAGE)
        if (launchIntent != null) {
            launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            context.startActivity(launchIntent)
        } else {
            device.executeShellCommand("monkey -p $TARGET_PACKAGE -c android.intent.category.LAUNCHER 1")
        }

        waitForInitialContent(device, TARGET_PACKAGE)

        try {
            exerciseNowPlayingMotionStrict(device, TARGET_PACKAGE)
            fail("Expected strict Now Playing journey to fail on empty app state, but it returned normally")
        } catch (error: AssertionError) {
            val message = error.message.orEmpty()
            assertTrue(
                "Expected failure message to name step '$STEP_EXPAND_PLAYER', actual: $message",
                message.contains(STEP_EXPAND_PLAYER),
            )
            assertTrue(
                "Expected failure message to report missing 'mini_player_bar', actual: $message",
                message.contains("mini_player_bar"),
            )
            assertTrue(
                "Expected failure message to include visible UI summary, actual: $message",
                message.contains("Visible UI:"),
            )
        }
    }
}
