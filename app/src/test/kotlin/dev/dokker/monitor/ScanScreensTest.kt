package dev.dokker.monitor

import android.app.Notification
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import com.github.takahirom.roborazzi.captureRoboImage
import dev.dokker.obd.CarSession
import dev.dokker.obd.EcuAddress
import dev.dokker.obd.Reading
import dev.dokker.obd.RenaultValues
import dev.dokker.obd.Reread
import dev.dokker.obd.SimScenario
import kotlinx.coroutines.delay
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

private const val TALL = "w390dp-h1500dp-xhdpi"

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ScanScreensTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private fun show(ui: MonitorUiState, actions: MonitorActions = MonitorActions(), dark: Boolean = true) = compose.setContent {
        MonitorTheme(dark) { MonitorApp(ui, BluetoothStatus.Off, actions, Tab.CONNECTION, Tool.SCAN) }
    }

    private fun shot(name: String) = compose.onRoot().captureRoboImage("build/screens/$name.png")

    private fun parked(during: suspend (CarSession) -> Unit = {}) = drive(10, SimScenario.PARKED) { session, _ -> during(session) }.ui

    @Test @Config(qualifiers = "w360dp-h640dp-xhdpi") fun bothToolsAreVisibleWithoutScrolling() {
        compose.setContent { MonitorTheme(true) { MonitorApp(MonitorUiState(), BluetoothStatus.Off, MonitorActions()) } }
        compose.onNodeWithText("Debug").assertIsDisplayed()
        compose.onNodeWithText("Renault scan").assertIsDisplayed().performClick()
        compose.onNodeWithText("Read known list").assertExists()
    }

    @Test @Config(qualifiers = TALL) fun beforeTheFirstScan() {
        var started: Triple<EcuAddress, Int, Int>? = null
        show(parked(), MonitorActions(startScan = { ecu, first, last -> started = Triple(ecu, first, last) }))
        shot("scan-start")
        compose.onNodeWithText("743 Fuel level").performClick()
        compose.onNodeWithText("745", substring = true).assertDoesNotExist()
        compose.onNodeWithText("From").performTextClearance()
        compose.onNodeWithText("Start").assertIsNotEnabled()
        compose.onNodeWithText("From").performTextInput("2000")
        compose.onNodeWithText("Start").performClick()
        assertNull(started) // It asks to park first.
        compose.onNodeWithText("Is the car parked?").assertIsDisplayed()
        compose.onNodeWithText("Cancel").performClick()
        assertNull(started)
    }

    @Test @Config(qualifiers = TALL) fun knownList() {
        show(parked {
            it.readKnownList()
            delay(8_000)
            it.setConfirmed(RenaultValues.FUEL_LEVEL, true)
        })
        compose.onNodeWithText("8 of 8 known values answered.").assertIsDisplayed()
        compose.onNodeWithText("62 %").assertExists()
        compose.onNodeWithText("Fuel level (Renault)").performClick()
        compose.onNodeWithText("Re-read repeatedly").assertIsEnabled()
        shot("scan-known-list")
    }

    @Test @Config(qualifiers = TALL) fun running() {
        show(parked {
            it.startScan(EcuAddress.ENGINE)
            delay(60_000)
        })
        compose.onNodeWithText("Stop").assertIsEnabled()
        compose.onNodeWithText("Read known list").assertIsNotEnabled()
        compose.onNodeWithText("per second", substring = true).assertIsDisplayed()
        shot("scan-running")
    }

    @Test @Config(qualifiers = TALL) fun stoppedWithResults() {
        var startedOver = false
        show(parked {
            it.startScan(EcuAddress.ENGINE, 0x1FF0, 0x2600)
            delay(40_000)
            it.stopScan()
            delay(2_000)
        }, MonitorActions(startScan = { _, _, _ -> startedOver = true }))
        compose.onNodeWithText("Resume").assertIsEnabled()
        shot("scan-stopped")
        compose.onNodeWithText("Start over").performClick()
        compose.onNodeWithText("This deletes the saved progress", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Delete and start over").performClick()
        assertTrue(startedOver)
    }

    @Test @Config(qualifiers = TALL) fun pausedBecauseTheCarMoves() {
        show(drive(20, SimScenario.NORMAL) { session, _ ->
            session.startScan(EcuAddress.ENGINE)
            delay(3_000)
        }.ui, dark = false)
        compose.onNodeWithText("The car is moving", substring = true).assertIsDisplayed()
        shot("scan-paused-light")
    }

    @Test @Config(qualifiers = TALL) fun rereading() {
        val ui = parked()
        val reread = Reread(EcuAddress.ENGINE, 0x2100, listOf(0, 3, 6, 9, 0x4C, 15), changedNow = setOf(4), changedEver = setOf(1, 4), count = 12)
        show(ui.copy(car = ui.car.copy(scan = ui.car.scan.copy(reread = reread))))
        compose.onNodeWithContentDescription("Changed: byte 5", substring = true).assertIsDisplayed()
        shot("scan-reread")
    }

    @Test @Config(qualifiers = "w844dp-h390dp-land-xhdpi") fun confirmedFuelReplacesTheBattery() {
        val ui = mock()
        val car = ui.car.copy(scan = ui.car.scan.copy(confirmed = setOf(RenaultValues.FUEL_LEVEL)), fuel = Reading.first(62.0, 690_000, 60_000))
        compose.setContent { MonitorTheme(true) { MonitorApp(ui.copy(car = car), BluetoothStatus.Off, MonitorActions(), Tab.LIVE) } }
        compose.onNodeWithContentDescription("Fuel: 62 %, Of a full tank").assertIsDisplayed()
        compose.onNodeWithContentDescription("Battery", substring = true).assertDoesNotExist()
        shot("driving-fuel")
    }

    @Test fun notificationHasAStopButton() {
        val ui = parked {
            it.startScan(EcuAddress.ENGINE)
            delay(60_000)
        }
        val busy = ScanService.notification(compose.activity, ui.car.scan, simulated = true)
        assertEquals("Stop", busy.actions.single().title)
        assertEquals("Simulated car: Scanning 7E0", busy.extras.getString(Notification.EXTRA_TITLE))
        assertTrue(busy.extras.getString(Notification.EXTRA_TEXT)!!.contains("left"))
        val over = ScanService.notification(compose.activity, ui.car.scan.copy(activity = dev.dokker.obd.ScanActivity.IDLE, message = "The car is moving."), simulated = false)
        assertNull(over.actions)
        assertEquals("The car is moving.", over.extras.getString(Notification.EXTRA_TEXT))
    }

    @Test fun numbersAndTimes() {
        assertEquals(0xFFFF, readId("ffff"))
        for (wrong in listOf("", "G000", "12345", "-1")) assertNull(readId(wrong))
        assertEquals("1 h 20 min", timeLeft(4_800))
        assertEquals("2 min", timeLeft(61))
    }
}
