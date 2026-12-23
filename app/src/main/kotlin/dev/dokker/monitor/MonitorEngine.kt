package dev.dokker.monitor

import android.app.Application
import android.bluetooth.BluetoothDevice
import android.os.Build
import android.os.SystemClock
import dev.dokker.obd.CarSession
import dev.dokker.obd.CarStore
import dev.dokker.obd.ObdTransport
import dev.dokker.obd.SessionLog
import dev.dokker.obd.SimScenario
import dev.dokker.obd.SimulatedElm327
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File

/** Keeps one engine for the whole process, so that a scan goes on when the screen is closed. */
class DokkerApp : Application() {
    val engine: MonitorEngine by lazy { MonitorEngine(File(filesDir, "cars"), CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)) }
}

/** The connection to the car. The screens and the scan notification both look at this one. */
class MonitorEngine(
    folder: File,
    private val scope: CoroutineScope,
    // Keeps counting while the phone sleeps, unlike System.nanoTime.
    val clock: () -> Long = SystemClock::elapsedRealtime,
) {
    private val mutableUi = MutableStateFlow(MonitorUiState(now = clock()))
    val ui: StateFlow<MonitorUiState> = mutableUi.asStateFlow()

    val log = SessionLog()
    private val store = CarStore(folder)
    private var job: Job? = null
    private var screenOpen = false

    var session: CarSession? = null
        private set

    fun connectSimulator(scenario: SimScenario) = start(simulated = true) { SimulatedElm327(scenario = scenario, now = clock) }

    fun connect(device: BluetoothDevice) = start(simulated = false) { BluetoothTransport(device) }

    private fun start(simulated: Boolean, transport: () -> ObdTransport) {
        val previous = job
        job = scope.launch {
            previous?.cancelAndJoin()
            log.clear()
            log.add("Dokker Monitor, Android ${Build.VERSION.RELEASE}" + if (simulated) ", SIMULATED CAR" else "")
            val current = CarSession(transport, log::add, clock, store)
            session = current
            launch {
                current.state.collect {
                    mutableUi.value = MonitorUiState(it, simulated, clock())
                    closeIfUnused()
                }
            }
            current.run()
        }
    }

    fun disconnect() {
        val previous = job
        job = scope.launch {
            previous?.cancelAndJoin()
            session = null
            mutableUi.value = MonitorUiState(now = clock())
        }
    }

    fun screenOpened() {
        screenOpen = true
    }

    /** Without a screen, only a scan is a reason to stay connected. */
    fun screenClosed() {
        screenOpen = false
        closeIfUnused()
    }

    private fun closeIfUnused() {
        if (!screenOpen && session != null && !ui.value.car.scan.scanning) {
            session = null
            disconnect()
        }
    }
}
