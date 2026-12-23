package dev.dokker.monitor

import android.os.Looper
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import dev.dokker.obd.Phase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

/** The app as a whole: the real activity, engine and simulated car. */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w390dp-h844dp-xhdpi")
class MainActivityTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    private fun letPass(seconds: Int) = repeat(seconds * 10) {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
        compose.mainClock.advanceTimeBy(100)
    }

    @Test fun startDriveRotateAndDisconnect() {
        compose.mainClock.autoAdvance = false
        letPass(1)
        compose.onNodeWithText("Start simulated car").performScrollTo().performClick()
        letPass(15)
        compose.onNodeWithContentDescription("Vehicle speed", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Simulated car").assertIsDisplayed()
        val engine = (compose.activity.application as DokkerApp).engine
        assertEquals(Phase.CONNECTED, engine.ui.value.car.phase)
        assertEquals(1, compose.onAllNodesWithContentDescription("Tyres:", substring = true).fetchSemanticsNodes().size)

        // Turning the phone recreates the activity, but must not touch the connection.
        val session = engine.session
        compose.activityRule.scenario.recreate()
        letPass(2)
        assertSame(session, engine.session)
        assertEquals(Phase.CONNECTED, engine.ui.value.car.phase)
        compose.onNodeWithContentDescription("Vehicle speed", substring = true).assertIsDisplayed()

        compose.onNodeWithText("Connection").performClick()
        letPass(1)
        compose.onNodeWithText("Disconnect").performClick()
        letPass(2)
        assertEquals(Phase.IDLE, engine.ui.value.car.phase)
        compose.onNodeWithText("Start simulated car").assertExists()
    }
}
