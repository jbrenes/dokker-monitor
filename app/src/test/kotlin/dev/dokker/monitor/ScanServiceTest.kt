package dev.dokker.monitor

import android.content.Intent
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import dev.dokker.obd.EcuAddress
import dev.dokker.obd.Phase
import dev.dokker.obd.SimScenario
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import java.time.Duration

/** The scan goes on without a screen, and the notification can stop it. */
@RunWith(RobolectricTestRunner::class)
class ScanServiceTest {
    private val app = ApplicationProvider.getApplicationContext<DokkerApp>()
    private val engine = app.engine
    private fun letPass(seconds: Long) = repeat((seconds * 10).toInt()) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100)) }

    @Test fun scanOutlivesTheScreenAndStopsFromTheNotification() {
        engine.screenOpened()
        engine.connectSimulator(SimScenario.PARKED)
        letPass(12)
        assertEquals(Phase.CONNECTED, engine.ui.value.car.phase)
        engine.session!!.startScan(EcuAddress.ENGINE)
        val service = Robolectric.buildService(ScanService::class.java, Intent(app, ScanService::class.java)).create().startCommand(0, 1)
        assertNotNull(shadowOf(service.get()).lastForegroundNotification)
        engine.screenClosed()
        letPass(20)
        val scan = engine.ui.value.car.scan
        assertTrue(scan.scanning)
        assertTrue(scan.progress.getValue(EcuAddress.ENGINE).tested > 50)
        service.get().onStartCommand(Intent(ScanService.ACTION_STOP), 0, 2)
        letPass(5)
        assertTrue(shadowOf(service.get()).isStoppedBySelf)
        // Nobody needs the connection any more.
        assertEquals(Phase.IDLE, engine.ui.value.car.phase)
        service.destroy()
    }

    @Test fun closingTheScreenWithoutAScanDisconnects() {
        engine.screenOpened()
        engine.connectSimulator(SimScenario.NORMAL)
        letPass(12)
        assertTrue(engine.ui.value.car.live)
        engine.screenClosed()
        letPass(2)
        assertEquals(Phase.IDLE, engine.ui.value.car.phase)
        assertFalse(engine.ui.value.car.live)
    }
}
