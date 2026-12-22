package dev.dokker.monitor

import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import com.github.takahirom.roborazzi.captureRoboImage
import dev.dokker.obd.CarSession
import dev.dokker.obd.CarState
import dev.dokker.obd.Phase
import dev.dokker.obd.Pids
import dev.dokker.obd.SimulatedElm327
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ScreensTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val twoAdapters = BluetoothStatus.Ready(listOf(PairedDevice("OBDLink LX", "00:00"), PairedDevice("Headphones", "00:01")))

    private fun show(ui: MonitorUiState, tab: Tab, dark: Boolean = true, bluetooth: BluetoothStatus = twoAdapters, actions: MonitorActions = MonitorActions()) =
        compose.setContent { MonitorTheme(dark) { MonitorApp(ui, bluetooth, actions, tab) } }

    private fun shot(name: String) = compose.onRoot().captureRoboImage("build/screens/$name.png")

    @Test fun live() {
        show(MonitorUiState(driven, simulated = true), Tab.LIVE)
        compose.onNodeWithText("Simulated car. These values are invented.").assertIsDisplayed()
        val speed = Pids.definitions.getValue(Pids.SPEED)
        val shown = speed.format(driven.readings.getValue(Pids.SPEED).value)
        compose.onNodeWithContentDescription("Vehicle speed: $shown km/h").assertIsDisplayed()
        shot("live-dark")
    }

    @Test fun liveLight() {
        show(MonitorUiState(driven, simulated = true), Tab.LIVE, dark = false)
        shot("live-light")
    }

    @Test @Config(qualifiers = "w891dp-h411dp-land-xxhdpi") fun liveLandscape() {
        show(MonitorUiState(driven), Tab.LIVE)
        shot("live-landscape")
    }

    @Test fun ignitionOff() {
        show(MonitorUiState(driven.copy(carAnswering = false)), Tab.LIVE)
        compose.onNodeWithText("The car stopped answering. Is the ignition on?").assertIsDisplayed()
        shot("live-ignition-off")
    }

    @Test fun connectionLost() {
        show(MonitorUiState(driven.copy(phase = Phase.RECONNECTING, message = "Connection lost. Reconnecting")), Tab.LIVE)
        compose.onNodeWithText("Connection lost. Reconnecting. Values are not updating.").assertIsDisplayed()
        shot("live-reconnecting")
    }

    @Test fun connectionGivenUp() {
        show(MonitorUiState(driven.copy(phase = Phase.FAILED, message = "The connection to the adapter was lost.")), Tab.LIVE)
        compose.onNodeWithText("Disconnected. Values are not updating.").assertIsDisplayed()
        shot("live-failed")
    }

    @Test fun faults() {
        var asked = 0
        show(MonitorUiState(driven, simulated = true), Tab.FAULTS, actions = MonitorActions(readFaults = { asked++ }))
        compose.onNodeWithText("P0401").assertIsDisplayed()
        compose.onNodeWithText("Turbo underboost").assertIsDisplayed()
        compose.onNodeWithText("Read again").performClick()
        assertEquals(1, asked)
        shot("faults")
    }

    @Test fun faultsUnanswered() {
        show(MonitorUiState(driven.copy(faults = driven.faults!!.copy(stored = null, pending = emptyList()), carAnswering = false)), Tab.FAULTS)
        compose.onNodeWithText("The car did not answer this question, so there may or may not be faults.").assertIsDisplayed()
        compose.onNodeWithText("No pending faults.").assertIsDisplayed()
        compose.onNodeWithText("Read again").assertIsNotEnabled()
    }

    @Test fun data() {
        show(MonitorUiState(driven, simulated = true), Tab.DATA)
        shot("data")
    }

    @Test fun connectionStart() {
        var address = ""
        show(MonitorUiState(), Tab.CONNECTION, bluetooth = BluetoothStatus.Ready(twoAdapters.paired.take(1)), actions = MonitorActions(connect = { address = it }))
        compose.onNodeWithText("Connect").performClick()
        assertEquals("00:00", address)
        shot("connection-start")
    }

    @Test fun connectionFailed() {
        show(MonitorUiState(CarState(Phase.FAILED, "Could not reach the adapter.")), Tab.CONNECTION, bluetooth = BluetoothStatus.NeedsPermission)
        compose.onNodeWithText("Allow Bluetooth").assertIsDisplayed()
        shot("connection-failed")
    }

    @Test fun connected() {
        show(MonitorUiState(driven, simulated = true), Tab.CONNECTION)
        shot("connection-connected")
    }

    @Test fun opensDashboardAfterConnecting() {
        var ui by mutableStateOf(MonitorUiState(CarState(Phase.CONNECTING, "Finding the car")))
        compose.setContent { MonitorTheme { MonitorApp(ui, twoAdapters, MonitorActions()) } }
        compose.onNodeWithText("Finding the car").assertIsDisplayed()
        ui = MonitorUiState(driven)
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Vehicle speed", substring = true).assertIsDisplayed()
    }

    private companion object {
        /** State of the real session code after a stretch of simulated driving, on a fast clock. */
        val driven: CarState by lazy {
            runBlocking {
                var time = 0L
                val clock = { time }
                val session = CarSession({ SimulatedElm327(latencyMs = 0, now = clock) }, now = clock)
                val job = launch { session.run() }
                while (time < 55_000) {
                    time += 50
                    delay(1)
                }
                job.cancelAndJoin()
                session.state.value
            }
        }
    }
}
