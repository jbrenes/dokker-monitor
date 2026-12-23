package dev.dokker.monitor

import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import com.github.takahirom.roborazzi.captureRoboImage
import dev.dokker.obd.CarState
import dev.dokker.obd.Judgement
import dev.dokker.obd.Level
import dev.dokker.obd.OutsideAir
import dev.dokker.obd.Phase
import dev.dokker.obd.Pids
import dev.dokker.obd.Rate
import dev.dokker.obd.Reading
import dev.dokker.obd.Sample
import dev.dokker.obd.SimScenario
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.sin

private const val UPRIGHT = "w390dp-h844dp-xhdpi"
private const val SIDEWAYS = "w844dp-h390dp-land-xhdpi"
private const val TALL = "w390dp-h1100dp-xhdpi"

/** Pictures of the dashboards in the sizes and with the numbers of docs/mockups, for comparing. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DashboardTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private fun show(ui: MonitorUiState, view: LiveView = LiveView.DRIVING, dark: Boolean = true, font: Float = 1f) = compose.setContent {
        CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, font)) {
            MonitorTheme(dark) { MonitorApp(ui, BluetoothStatus.Off, MonitorActions(), Tab.LIVE, startView = view) }
        }
    }

    private fun shot(name: String) = compose.onRoot().captureRoboImage("build/screens/$name.png")
    private fun spoken(text: String) = compose.onNodeWithContentDescription(text, substring = true)

    /** At the normal font size, nothing on Driving may need scrolling. */
    private fun assertFits() {
        val range = compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange)).fetchSemanticsNode()
            .config[SemanticsProperties.VerticalScrollAxisRange]
        assertEquals(0f, range.maxValue(), 0f)
    }

    @Test @Config(qualifiers = "w760dp-h360dp-land-xhdpi") fun smallPhoneSideways() {
        show(mock(coolant = 112.0, level = Level.DANGER))
        assertFits()
        shot("driving-small-phone-sideways")
    }

    @Test @Config(qualifiers = "w360dp-h720dp-xhdpi") fun smallPhoneUpright() {
        show(mock(coolant = 112.0, level = Level.DANGER))
        assertFits()
        shot("driving-small-phone-upright")
    }

    @Test @Config(qualifiers = UPRIGHT) fun drivingUpright() {
        show(mock(speed = 48.0, rpm = 2060.0, coolant = 46.0, level = Level.WARMING_UP, boost = 0.3))
        spoken("Vehicle speed: 48 km/h").assertIsDisplayed()
        spoken("Coolant: 46 °C, Warming up").assertIsDisplayed()
        spoken("Turbo boost: 0.3 bar, Above outside air").assertIsDisplayed()
        spoken("Battery: 14.2 V, Charging").assertIsDisplayed()
        compose.onNodeWithText("Engine health").assertIsDisplayed()
        assertFits()
        shot("09-driving-upright-without-tyre-panel")
    }

    @Test @Config(qualifiers = SIDEWAYS) fun drivingSidewaysAndBack() {
        show(mock())
        compose.onNodeWithText("Faults").assertDoesNotExist()
        assertFits()
        shot("08-driving-without-tyre-panel")
        compose.onNodeWithContentDescription("Leave full screen").performClick()
        compose.onNodeWithText("Faults").assertIsDisplayed()
        shot("driving-sideways-with-tabs")
        compose.onNodeWithText("Driving").performClick()
        compose.onNodeWithText("Faults").assertDoesNotExist()
    }

    @Test @Config(qualifiers = SIDEWAYS) fun coolantTooHot() {
        show(mock(coolant = 112.0, level = Level.DANGER))
        spoken("Warning: coolant too hot").assertIsDisplayed()
        spoken("Coolant: 112 °C, Too hot").assertIsDisplayed()
        shot("driving-hot-sideways")
    }

    @Test @Config(qualifiers = UPRIGHT) fun coolantTooHotUpright() {
        show(mock(coolant = 112.0, level = Level.DANGER))
        spoken("Warning: coolant too hot").assertIsDisplayed()
        shot("driving-hot-upright")
    }

    @Test @Config(qualifiers = SIDEWAYS) fun coolantAboveUsualOnlyChangesTheCard() {
        show(mock(coolant = 106.0, level = Level.ATTENTION))
        spoken("Coolant: 106 °C, Above usual").assertIsDisplayed()
        assertEquals(0, compose.onAllNodesWithContentDescription("Warning", substring = true).fetchSemanticsNodes().size)
        shot("driving-coolant-amber")
    }

    @Test @Config(qualifiers = SIDEWAYS) fun carStoppedAnswering() {
        show(mock(silent = 12_000))
        spoken("Warning: no data from the car for 12 s").assertIsDisplayed()
        spoken("Vehicle speed: 90 km/h, 12 s old").assertIsDisplayed()
        spoken("Battery: 14.2 V, 20 s old").assertIsDisplayed()
        assertFits()
        shot("driving-stopped-sideways")
    }

    @Test @Config(qualifiers = UPRIGHT) fun twoWarningsShowTheMoreImportantLight() {
        show(mock(coolant = 112.0, level = Level.DANGER, silent = 12_000))
        spoken("Warning: no data from the car").assertIsDisplayed()
        assertEquals(1, compose.onAllNodesWithContentDescription("Warning", substring = true).fetchSemanticsNodes().size)
        spoken("Coolant: 112 °C, 12 s old").assertIsDisplayed()
        shot("driving-two-warnings")
    }

    @Test @Config(qualifiers = UPRIGHT) fun largeFontUpright() {
        show(mock(coolant = 112.0, level = Level.DANGER), font = 2f)
        shot("driving-large-font-upright")
    }

    @Test @Config(qualifiers = SIDEWAYS) fun largeFontSideways() {
        show(mock(), font = 2f)
        shot("driving-large-font-sideways")
    }

    @Test @Config(qualifiers = UPRIGHT) fun missingValuesGiveTheirSpaceAway() {
        val ui = mock()
        show(ui.copy(car = ui.car.copy(supported = mapOf("7E8" to setOf(Pids.SPEED, Pids.RPM, Pids.COOLANT)))))
        assertEquals(0, compose.onAllNodesWithContentDescription("Turbo boost", substring = true).fetchSemanticsNodes().size)
        shot("driving-without-boost")
    }

    @Test @Config(qualifiers = UPRIGHT) fun drivingIsDarkOnALightPhone() {
        show(mock(), dark = false)
        shot("driving-light-phone")
    }

    @Test @Config(qualifiers = UPRIGHT) fun simulatedCars() {
        // The same screens with real session states instead of set-up ones.
        show(drive(90, SimScenario.COOLANT_HOT).ui)
        spoken("Warning: coolant too hot").assertIsDisplayed()
        spoken("Approx.").assertIsDisplayed()
    }

    @Test @Config(qualifiers = TALL) fun healthNormal() {
        show(mock(), LiveView.HEALTH)
        spoken("Cooling: in the usual range").assertIsDisplayed()
        spoken("Air: cannot be judged now").assertIsDisplayed()
        spoken("Fuel: cannot be judged now").assertIsDisplayed()
        spoken("Electrical: in the usual range").assertIsDisplayed()
        shot("05-engine-health-normal")
    }

    @Test @Config(qualifiers = TALL) fun healthAttention() {
        val ui = mock(coolant = 106.0, level = Level.ATTENTION, airFlowAge = 70_000)
        show(ui, LiveView.HEALTH)
        spoken("Cooling: needs attention").assertIsDisplayed()
        spoken("Coolant: 106 °C. Above 100 for 2 min").assertIsDisplayed()
        spoken("Air flow: 38 g/s. No reply for 70 s").assertIsDisplayed()
        shot("06-engine-health-attention")
    }

    @Test @Config(qualifiers = TALL) fun healthDanger() {
        show(mock(coolant = 112.0, level = Level.DANGER), LiveView.HEALTH)
        spoken("Cooling: danger").assertIsDisplayed()
        shot("health-danger")
    }

    @Test @Config(qualifiers = TALL) fun healthLight() {
        show(mock(coolant = 106.0, level = Level.ATTENTION), LiveView.HEALTH, dark = false)
        shot("health-light")
    }

    @Test @Config(qualifiers = TALL) fun healthWhenTheCarStops() {
        show(mock(silent = 12_000), LiveView.HEALTH)
        for (group in listOf("Cooling", "Air", "Fuel", "Electrical")) spoken("$group: cannot be judged now").assertIsDisplayed()
        shot("health-stopped")
    }

    @Test @Config(qualifiers = "w390dp-h1900dp-xhdpi") fun healthLargeFont() {
        show(mock(), LiveView.HEALTH, font = 2f)
        shot("health-large-font")
    }

    @Test @Config(qualifiers = TALL) fun gapInTheCharts() {
        val ui = mock()
        val coolant = ui.car.readings.getValue(Pids.COOLANT)
        val holed = coolant.copy(history = coolant.history.filter { ui.now - it.at !in 200_000L..380_000L })
        assertEquals(2, segments(holed, ui.now).size)
        assertEquals(1, segments(coolant, ui.now).size)
        show(ui.copy(car = ui.car.copy(readings = ui.car.readings + (Pids.COOLANT to holed))), LiveView.HEALTH)
        shot("health-gap")
    }
}

private const val NOW = 700_000L

private fun trend(value: Double, interval: Long, at: Long = NOW, wave: (Double) -> Double): Reading {
    val points = (0L..600_000L step maxOf(interval, 2_000L)).map { Sample(at - 600_000 + it, wave(it / 600_000.0)) }
    return Reading(value, at, points.filter { it.at >= NOW - 600_000 }, interval)
}

/** A car in the state that the mockups show. */
fun mock(
    speed: Double = 90.0, rpm: Double = 2160.0, coolant: Double = 90.0, level: Level = Level.NORMAL, boost: Double = 0.5,
    silent: Long = 0, airFlowAge: Long = 0,
): MonitorUiState {
    val at = NOW - silent
    fun busy(t: Double) = sin(t * 44) * 0.5 + sin(t * 97) * 0.25
    val air = 100.0
    val readings = mapOf(
        Pids.SPEED to trend(speed, Rate.FAST.intervalMs, at) { speed },
        Pids.RPM to trend(rpm, Rate.FAST.intervalMs, at) { rpm },
        Pids.COOLANT to trend(coolant, Rate.NORMAL.intervalMs, at) { t -> if (coolant > 100 && t > 0.6) 90 + (coolant - 90) * (t - 0.6) / 0.4 else 90 + sin(t * 9) },
        Pids.INTAKE_PRESSURE to trend(air + boost * 100, Rate.FAST.intervalMs, at) { t -> air + 50 + 50 * busy(t) },
        0x10 to trend(if (airFlowAge > 0) 38.0 else 40.0, Rate.NORMAL.intervalMs, at - airFlowAge) { t -> 45 + 40 * busy(t) },
        0x0F to trend(24.0, Rate.NORMAL.intervalMs, at) { 24.0 },
        0x23 to trend(926.0, Rate.NORMAL.intervalMs, at) { t -> 800 + 600 * busy(t) },
    )
    val car = CarState(
        phase = Phase.CONNECTED, adapterReady = true, carHeard = true, carAnswering = silent < 4_000,
        supported = mapOf("7E8" to readings.keys), readings = readings,
        battery = trend(14.2, Rate.SLOW.intervalMs, at - if (silent > 0) 8_000 else 0) { t -> 14.2 + 0.1 * sin(t * 20) },
        ecuReplies = mapOf("7E8" to at), outsideAir = OutsideAir(air, OutsideAir.Source.ENGINE_OFF),
        judgements = mapOf("coolant" to Judgement(level, above = level > Level.WARMING_UP, since = NOW - 125_000, at = at), "battery" to Judgement(Level.NORMAL, at = at)),
    )
    return MonitorUiState(car, simulated = true, now = NOW)
}
