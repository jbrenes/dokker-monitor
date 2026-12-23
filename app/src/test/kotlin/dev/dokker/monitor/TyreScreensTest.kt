package dev.dokker.monitor

import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.Density
import com.github.takahirom.roborazzi.captureRoboImage
import dev.dokker.obd.Level
import dev.dokker.obd.SimScenario
import dev.dokker.obd.TyreFormat
import dev.dokker.obd.TyreResult
import dev.dokker.obd.TyreStatus
import dev.dokker.obd.Wheel
import dev.dokker.obd.WheelReading
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

private const val UPRIGHT = "w390dp-h844dp-xhdpi"
private const val SIDEWAYS = "w844dp-h390dp-land-xhdpi"

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TyreScreensTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private fun show(ui: MonitorUiState, tab: Tab = Tab.LIVE, tool: Tool? = null, actions: MonitorActions = MonitorActions(), font: Float = 1f) = compose.setContent {
        CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, font)) {
            MonitorTheme(true) { MonitorApp(ui, BluetoothStatus.Off, actions, tab, tool) }
        }
    }

    private fun MonitorUiState.with(tyres: TyreStatus) = copy(car = car.copy(tyres = tyres))

    private fun tyres(fl: Double? = 2.3, fr: Double? = 2.3, rl: Double? = 2.5, rr: Double? = 2.5, confirmed: Boolean = false, readAt: Long = 695_000, current: Boolean = true) = TyreStatus(
        result = TyreResult.SUPPORTED, checkedAt = 1_766_400_000_000, format = TyreFormat.A,
        wheels = Wheel.entries.zip(listOf(fl, fr, rl, rr)) { wheel, bar -> wheel to WheelReading(bar) }.toMap(),
        readAt = readAt, current = current, frontLabel = 2.3, rearLabel = 2.5, confirmed = confirmed,
    )

    private fun shot(name: String) = compose.onRoot().captureRoboImage("build/screens/$name.png")
    private fun spoken(text: String) = compose.onNodeWithContentDescription(text, substring = true)
    private fun assertFits() = assertEquals(
        0f, compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange)).fetchSemanticsNode()
            .config[SemanticsProperties.VerticalScrollAxisRange].maxValue(), 0f,
    )

    @Test @Config(qualifiers = UPRIGHT) fun normalUpright() {
        show(mock(speed = 48.0, rpm = 2060.0, coolant = 46.0, level = Level.WARMING_UP, boost = 0.3).with(tyres()))
        spoken("Tyres: front left 2.3 bar, front right 2.3 bar, rear left 2.5 bar, rear right 2.5 bar. Unconfirmed").assertIsDisplayed()
        assertFits()
        shot("01-driving-upright")
    }

    @Test @Config(qualifiers = SIDEWAYS) fun normalSideways() {
        show(mock().with(tyres()))
        assertFits()
        shot("02-driving-normal")
    }

    @Test @Config(qualifiers = "w760dp-h360dp-land-xhdpi") fun smallPhoneSideways() {
        show(mock().with(tyres(rr = 1.8)))
        shot("tyres-small-phone-sideways")
        assertFits()
    }

    @Test @Config(qualifiers = SIDEWAYS) fun coolantTooHotHidesNoCard() {
        show(mock(coolant = 112.0, level = Level.DANGER).with(tyres(fr = 0.4)))
        spoken("Warning: coolant too hot").assertIsDisplayed() // More important than the flat tyre.
        spoken("front right 0.4 bar flat").assertIsDisplayed()
        shot("tyres-hot-and-flat")
    }

    @Test @Config(qualifiers = SIDEWAYS) fun coolantTooHot() {
        show(mock(coolant = 112.0, level = Level.DANGER).with(tyres()))
        shot("03-driving-coolant-too-hot")
    }

    @Test @Config(qualifiers = SIDEWAYS) fun carStopped() {
        show(mock(silent = 12_000).with(tyres(readAt = 680_000)))
        spoken("Unconfirmed").assertDoesNotExist()
        spoken("rear right 2.5 bar. 20 s old").assertIsDisplayed()
        shot("04-driving-car-stopped-answering")
    }

    @Test @Config(qualifiers = SIDEWAYS) fun low() {
        show(mock().with(tyres(rr = 1.8)))
        spoken("Warning: rear right tyre low").assertIsDisplayed()
        assertFits()
        shot("07-driving-tyre-low")
    }

    @Test @Config(qualifiers = UPRIGHT) fun flatUpright() {
        show(mock().with(tyres(fr = 0.4, confirmed = true)))
        spoken("Warning: front right tyre flat").assertIsDisplayed()
        shot("tyres-flat-upright")
    }

    @Test @Config(qualifiers = UPRIGHT) fun overInflated() {
        show(mock().with(tyres(fl = 3.1, rl = 1.7)))
        spoken("Warning: rear left tyre low, front left tyre over-inflated").assertIsDisplayed()
        shot("tyres-over-inflated")
    }

    @Test @Config(qualifiers = SIDEWAYS) fun oneMissing() {
        show(mock().with(tyres(rr = null, confirmed = true)))
        spoken("rear right no reading").assertIsDisplayed()
        shot("tyres-one-missing")
    }

    @Test @Config(qualifiers = SIDEWAYS) fun waiting() {
        show(mock().with(TyreStatus(result = TyreResult.WAITING, format = TyreFormat.A)))
        spoken("Waiting for sensors. Drive for a few minutes.").assertIsDisplayed()
        assertFits()
        shot("tyres-waiting")
    }

    @Test @Config(qualifiers = UPRIGHT) fun oldAfterParking() {
        show(mock().with(tyres(rr = 1.8, readAt = 700_000 - 3 * 3_600_000, current = false)))
        spoken("3 h old").assertIsDisplayed()
        spoken("Warning").assertDoesNotExist() // An old reading keeps its outline, but not the light.
        shot("tyres-old")
    }

    @Test @Config(qualifiers = UPRIGHT) fun largeFont() {
        show(mock().with(tyres(rr = 1.8)), font = 2f)
        shot("tyres-large-font")
    }

    @Test @Config(qualifiers = UPRIGHT) fun noPanelWithoutSensors() {
        show(drive(20, SimScenario.TYRE_NOT_FITTED).ui)
        spoken("Tyres").assertDoesNotExist()
    }

    @Test @Config(qualifiers = "w390dp-h1500dp-xhdpi") fun carData() {
        var saved: Pair<Double?, Double?>? = null
        var confirmed: Boolean? = null
        var checks = 0
        val actions = MonitorActions(checkTyres = { checks++ }, setTyreLabels = { f, r -> saved = f to r }, setTyresConfirmed = { confirmed = it })
        show(drive(20).ui, Tab.DATA, actions = actions)
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Check again"))
        compose.onNodeWithText("Supported").assertExists()
        compose.onNodeWithText("Save").assertIsNotEnabled()
        compose.onNodeWithText("Front").performTextInput("2,3")
        compose.onNodeWithText("Rear").performTextInput("25")
        compose.onNodeWithText("From 1 to 5 bar").assertExists()
        compose.onNodeWithText("Save").assertIsNotEnabled()
        shot("tyres-car-data")
        compose.onNodeWithText("25").performTextInput("")
        assertNull(saved)
        compose.onNodeWithText("I checked these readings with a gauge").performClick()
        compose.onNodeWithText("Check again").performClick()
        assertEquals(true, confirmed)
        assertEquals(1, checks)
    }

    @Test fun labelsAcceptAComma() {
        assertEquals(2.3, readPressure("2,3")!!, 0.0)
        assertEquals(2.5, readPressure(" 2.5 ")!!, 0.0)
        for (wrong in listOf("", "x", "25", "0.2", "2.3.1")) assertNull(readPressure(wrong))
    }

    @Test @Config(qualifiers = "w390dp-h1700dp-xhdpi") fun debugCheck() {
        show(drive(20, SimScenario.TYRE_OTHER_FORMAT).ui, Tab.CONNECTION, Tool.DEBUG)
        compose.onNodeWithText("Check tyre pressure").assertIsEnabled()
        compose.onNodeWithText("Result: Supported", substring = true).assertExists()
        shot("tyres-debug")
    }
}
