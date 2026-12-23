package dev.dokker.monitor

import android.app.Application
import android.bluetooth.BluetoothDevice
import android.os.Build
import android.os.SystemClock
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import dev.dokker.obd.CarSession
import dev.dokker.obd.CarState
import dev.dokker.obd.CarStore
import dev.dokker.obd.ObdTransport
import dev.dokker.obd.SessionLog
import dev.dokker.obd.SimScenario
import dev.dokker.obd.SimulatedElm327
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File

/** [now] is on the same clock as the times in [car]. It moves on its own, so ages keep counting in silence. */
data class MonitorUiState(val car: CarState = CarState(), val simulated: Boolean = false, val now: Long = 0)

class MonitorViewModel(app: Application) : AndroidViewModel(app) {
    // Keeps counting while the phone sleeps, unlike System.nanoTime.
    private val clock = SystemClock::elapsedRealtime
    private val mutableUi = MutableStateFlow(MonitorUiState(now = clock()))
    val ui: StateFlow<MonitorUiState> = mutableUi.asStateFlow()

    private val store = CarStore(File(app.filesDir, "cars"))
    private val log = SessionLog()
    val logSource = LogSource({ log.lastId }, log::entries)
    private var session: CarSession? = null
    private var job: Job? = null

    init {
        viewModelScope.launch {
            while (true) {
                mutableUi.update { it.copy(now = clock()) }
                delay(TICK_MS)
            }
        }
    }

    fun connectSimulator(scenario: SimScenario) = start(simulated = true) { SimulatedElm327(scenario = scenario, now = clock) }

    fun connect(device: BluetoothDevice) = start(simulated = false) { BluetoothTransport(device) }

    private fun start(simulated: Boolean, transport: () -> ObdTransport) {
        val previous = job
        job = viewModelScope.launch {
            previous?.cancelAndJoin()
            log.clear()
            log.add("Dokker Monitor, Android ${Build.VERSION.RELEASE}" + if (simulated) ", SIMULATED CAR" else "")
            val current = CarSession(transport, log::add, clock, store)
            session = current
            launch { current.state.collect { mutableUi.value = MonitorUiState(it, simulated, clock()) } }
            current.run()
        }
    }

    fun disconnect() {
        val previous = job
        job = viewModelScope.launch {
            previous?.cancelAndJoin()
            session = null
            mutableUi.value = MonitorUiState(now = clock())
        }
    }

    fun readFaults() {
        session?.requestFaultScan()
    }

    fun runPreset(request: String) {
        session?.runPreset(request)
    }

    fun setPaused(paused: Boolean) {
        session?.setPaused(paused)
    }

    fun checkTyres() {
        session?.checkTyres()
    }

    fun setTyreLabels(front: Double?, rear: Double?) {
        session?.setTyreLabels(front, rear)
    }

    fun setTyresConfirmed(confirmed: Boolean) {
        session?.setTyresConfirmed(confirmed)
    }

    fun clearLog() = log.clear()

    fun logText(): String = log.text()

    private companion object {
        const val TICK_MS = 250L
    }
}
