package dev.dokker.monitor

import android.bluetooth.BluetoothDevice
import android.os.Build
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.dokker.obd.CarSession
import dev.dokker.obd.CarState
import dev.dokker.obd.ObdTransport
import dev.dokker.obd.SessionLog
import dev.dokker.obd.SimulatedElm327
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

data class MonitorUiState(val car: CarState = CarState(), val simulated: Boolean = false)

class MonitorViewModel : ViewModel() {
    private val mutableUi = MutableStateFlow(MonitorUiState())
    val ui: StateFlow<MonitorUiState> = mutableUi.asStateFlow()

    private val log = SessionLog()
    private var session: CarSession? = null
    private var job: Job? = null

    fun connectSimulator() = start(simulated = true) { SimulatedElm327() }

    fun connect(device: BluetoothDevice) = start(simulated = false) { BluetoothTransport(device) }

    private fun start(simulated: Boolean, transport: () -> ObdTransport) {
        val previous = job
        job = viewModelScope.launch {
            previous?.cancelAndJoin()
            log.clear()
            log.add("Dokker Monitor, Android ${Build.VERSION.RELEASE}" + if (simulated) ", SIMULATED CAR" else "")
            val current = CarSession(transport, log::add)
            session = current
            launch { current.state.collect { mutableUi.value = MonitorUiState(it, simulated) } }
            current.run()
        }
    }

    fun disconnect() {
        val previous = job
        job = viewModelScope.launch {
            previous?.cancelAndJoin()
            session = null
            mutableUi.value = MonitorUiState()
        }
    }

    fun readFaults() {
        session?.requestFaultScan()
    }

    fun logText(): String = log.text()
}
