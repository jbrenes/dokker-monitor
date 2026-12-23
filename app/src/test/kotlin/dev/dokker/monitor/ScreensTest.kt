package dev.dokker.monitor

import androidx.compose.ui.unit.Density
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performScrollTo
import com.github.takahirom.roborazzi.captureRoboImage
import dev.dokker.obd.CarState
import dev.dokker.obd.LimitValues
import dev.dokker.obd.Phase
import dev.dokker.obd.Pids
import dev.dokker.obd.SimScenario
import kotlinx.coroutines.delay
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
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

    private fun show(
        ui: MonitorUiState, tab: Tab, dark: Boolean = true, bluetooth: BluetoothStatus = twoAdapters,
        actions: MonitorActions = MonitorActions(), tool: Tool? = null, view: LiveView = LiveView.DRIVING,
    ) = compose.setContent { MonitorTheme(dark) { MonitorApp(ui, bluetooth, actions, tab, tool, view) } }

    private fun shot(name: String) = compose.onRoot().captureRoboImage("build/screens/$name.png")

    private fun ui(car: CarState = driven.car, later: Long = 0) = MonitorUiState(car, simulated = true, now = driven.now + later)

    @Test fun live() {
        show(ui(), Tab.LIVE, view = LiveView.ALL)
        compose.onNodeWithText("Simulated car").assertIsDisplayed()
        compose.onNodeWithText("Connected").assertIsDisplayed()
        compose.onNodeWithText("Receiving data").assertIsDisplayed()
        val speed = Pids.definitions.getValue(Pids.SPEED)
        val shown = speed.format(driven.car.readings.getValue(Pids.SPEED).value)
        compose.onNodeWithContentDescription("Vehicle speed: $shown km/h").assertIsDisplayed()
        shot("live-dark")
    }

    @Test @Config(qualifiers = "w390dp-h1900dp-xhdpi") fun allValuesLargeFont() {
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 2f)) {
                MonitorTheme(true) { MonitorApp(ui(), BluetoothStatus.Off, MonitorActions(), Tab.LIVE, startView = LiveView.ALL) }
            }
        }
        shot("live-large-font")
    }

    @Test fun liveLight() {
        show(ui(), Tab.LIVE, view = LiveView.ALL, dark = false)
        shot("live-light")
    }

    @Test @Config(qualifiers = "w891dp-h411dp-land-xxhdpi") fun liveLandscape() {
        show(ui(), Tab.LIVE, view = LiveView.ALL)
        compose.onNodeWithText("Adapter connected").assertIsDisplayed()
        shot("live-landscape")
    }

    @Test fun ignitionOff() {
        show(ui(driven.car.copy(carAnswering = false), later = 12_000), Tab.LIVE, view = LiveView.ALL)
        compose.onNodeWithText("Connected").assertIsDisplayed()
        compose.onNodeWithText("Stopped answering · 12 s").assertIsDisplayed()
        shot("live-ignition-off")
    }

    @Test fun connectionLost() {
        val lost = driven.car.copy(phase = Phase.RECONNECTING, message = "Connection lost. Reconnecting", adapterReady = false, carHeard = false)
        show(ui(lost, later = 8_000), Tab.LIVE, view = LiveView.ALL)
        compose.onNodeWithText("Reconnecting").assertIsDisplayed()
        compose.onNodeWithText("No data").assertIsDisplayed()
        shot("live-reconnecting")
    }

    @Test fun connectionGivenUp() {
        val lost = driven.car.copy(phase = Phase.FAILED, message = "The connection to the adapter was lost.", adapterReady = false, carHeard = false)
        show(ui(lost, later = 40_000), Tab.LIVE, view = LiveView.ALL)
        compose.onNodeWithText("Failed").assertIsDisplayed()
        shot("live-failed")
    }

    @Test fun connectionDetails() {
        show(ui(driven.car.copy(carAnswering = false, lastError = "Nothing answered in time"), later = 12_000), Tab.FAULTS)
        compose.onNodeWithText("Stopped answering · 12 s").performClick()
        for (text in listOf("12 s ago", "ELM327 v1.5 (simulated)", "CAN 11-bit, 500 kbit/s", "7E8, 12 s ago", "Nothing answered in time")) {
            assertTrue(text, compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty())
        }
        compose.onNode(isDialog()).captureRoboImage("build/screens/status-details.png")
    }

    @Test fun faults() {
        var asked = 0
        show(ui(), Tab.FAULTS, actions = MonitorActions(readFaults = { asked++ }))
        compose.onNodeWithText("P0401").assertIsDisplayed()
        compose.onNodeWithText("Turbo underboost").assertIsDisplayed()
        compose.onNodeWithText("Read again").performClick()
        assertEquals(1, asked)
        shot("faults")
    }

    @Test fun faultsUnanswered() {
        show(ui(driven.car.copy(faults = driven.car.faults!!.copy(stored = null, pending = emptyList()), carAnswering = false)), Tab.FAULTS)
        compose.onNodeWithText("The car did not answer this question, so there may or may not be faults.").assertIsDisplayed()
        compose.onNodeWithText("No pending faults.").assertIsDisplayed()
        compose.onNodeWithText("Read again").assertIsNotEnabled()
    }

    @Test @Config(qualifiers = "w390dp-h1500dp-xhdpi") fun data() {
        var saved: Pair<String, LimitValues?>? = null
        show(ui(), Tab.DATA, actions = MonitorActions(setLimits = { id, values -> saved = id to values }))
        shot("data")
        compose.onNodeWithText("Vehicle number (VIN)").assertIsDisplayed()
        compose.onNodeWithText("Engine speed").assertDoesNotExist() // Live values are only on Live.
        compose.onNodeWithText("Use defaults").assertDoesNotExist()
        compose.onNodeWithText("Save coolant").assertIsNotEnabled()
        compose.onNodeWithText("110").performTextReplacement("95")
        compose.onNodeWithText("The danger limit must be above the maximum").assertIsDisplayed()
        compose.onNodeWithText("Save coolant").assertIsNotEnabled()
        compose.onNodeWithText("95").performTextReplacement("112,5")
        compose.onNodeWithText("Save coolant").performClick()
        assertEquals("coolant" to LimitValues(80.0, 100.0, 112.5), saved)
    }

    @Test @Config(qualifiers = "w390dp-h1500dp-xhdpi") fun dataWithChangedLimits() {
        var saved: Pair<String, LimitValues?>? = null
        val changed = drive(10) { session, _ -> session.setLimits("battery", LimitValues(13.0, 15.0, null)) }
        show(changed.ui, Tab.DATA, actions = MonitorActions(setLimits = { id, values -> saved = id to values }))
        compose.onNodeWithText("Show list").performClick()
        shot("data-changed-limits")
        compose.onNodeWithText("Use defaults").performClick()
        assertEquals("battery" to null, saved)
    }

    @Test fun connectionStart() {
        var address = ""
        var started: SimScenario? = null
        val actions = MonitorActions(connect = { address = it }, connectSimulator = { started = it })
        show(MonitorUiState(), Tab.CONNECTION, bluetooth = BluetoothStatus.Ready(twoAdapters.paired.take(1)), actions = actions)
        compose.onNodeWithText("Disconnected").assertIsDisplayed()
        compose.onNodeWithText("Connect").performClick()
        assertEquals("00:00", address)
        shot("connection-start")
        compose.onNodeWithText("Normal drive").performScrollTo().performClick()
        compose.onNodeWithText("Coolant too hot").performScrollTo().performClick()
        compose.onNodeWithText("Start simulated car").performScrollTo().performClick()
        assertEquals(SimScenario.COOLANT_HOT, started)
    }

    @Test fun connectionFailed() {
        show(MonitorUiState(CarState(Phase.FAILED, "Could not reach the adapter.")), Tab.CONNECTION, bluetooth = BluetoothStatus.NeedsPermission)
        compose.onNodeWithText("Allow Bluetooth").assertIsDisplayed()
        shot("connection-failed")
    }

    @Test fun connected() {
        var shared = 0
        show(ui(), Tab.CONNECTION, actions = MonitorActions(shareLog = { shared++ }))
        shot("connection-connected")
        compose.onNodeWithText("Share log").performScrollTo().performClick()
        compose.onNodeWithText("vehicle number (VIN)", substring = true).assertIsDisplayed()
        assertEquals(0, shared)
        compose.onNode(hasText("Share") and hasClickAction()).performClick()
        assertEquals(1, shared)
    }

    @Test fun debug() {
        val sent = mutableListOf<String>()
        val actions = MonitorActions(log = LogSource({ driven.log.lastId }, driven.log::entries), runPreset = { sent += it })
        show(ui(), Tab.CONNECTION, actions = actions, tool = Tool.DEBUG)
        compose.onNode(hasText("010C", substring = true) and hasClickAction()).performClick()
        assertEquals(listOf("010C"), sent)
        shot("debug")
    }

    @Test @Config(qualifiers = "w411dp-h2400dp-xhdpi") fun debugLog() {
        show(ui(), Tab.CONNECTION, actions = MonitorActions(log = LogSource({ driven.log.lastId }, driven.log::entries)), tool = Tool.DEBUG)
        compose.onNodeWithText("ECU 7E8").assertExists()
        shot("debug-log")
    }

    @Test fun debugDisconnected() {
        show(MonitorUiState(), Tab.CONNECTION, tool = Tool.DEBUG)
        for (request in listOf("ATI", "010C", "0902")) compose.onNodeWithText(request, substring = true).assertIsNotEnabled()
    }

    @Test fun debugOpensFromConnectionAndPauseEndsOnLeaving() {
        var ui by mutableStateOf(ui())
        val actions = MonitorActions(setPaused = { ui = ui.copy(car = ui.car.copy(paused = it)) })
        compose.setContent { MonitorTheme { MonitorApp(ui, twoAdapters, actions) } }
        compose.onNodeWithText("Debug").assertIsDisplayed().performClick()
        compose.onNodeWithText("010D", substring = true).assertIsEnabled()
        compose.onNodeWithText("Pause live values").performClick()
        compose.waitForIdle()
        assertEquals(true, ui.car.paused)
        compose.onNodeWithText("Live").performClick()
        compose.waitForIdle()
        assertEquals(false, ui.car.paused)
    }

    @Test fun opensDashboardAfterConnecting() {
        var ui by mutableStateOf(MonitorUiState(CarState(Phase.CONNECTING, "Finding the car", adapterReady = true)))
        compose.setContent { MonitorTheme { MonitorApp(ui, twoAdapters, MonitorActions()) } }
        compose.onNodeWithText("Finding the car").assertIsDisplayed()
        compose.onNodeWithText("Searching").assertIsDisplayed()
        ui = ui()
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Vehicle speed", substring = true).assertIsDisplayed()
    }

    private companion object {
        val driven: Drive by lazy {
            drive(55) { session, _ ->
                session.runPreset("010C")
                delay(400)
            }
        }
    }
}
