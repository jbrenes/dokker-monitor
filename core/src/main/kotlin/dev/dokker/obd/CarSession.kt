package dev.dokker.obd

import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException

enum class Phase { IDLE, CONNECTING, CONNECTED, RECONNECTING, FAILED }

/** [stale] is true when the latest attempt to refresh the value failed. */
data class Reading(val value: Double, val history: List<Double>, val stale: Boolean = false)

data class CarState(
    val phase: Phase = Phase.IDLE,
    /** What is happening now, or why it failed. */
    val message: String = "",
    val adapter: String = "",
    val protocol: String = "",
    val vin: String? = null,
    val supported: Map<String, Set<Int>> = emptyMap(),
    val readings: Map<Int, Reading> = emptyMap(),
    val voltage: Double? = null,
    val faults: FaultReport? = null,
    val readingFaults: Boolean = false,
    /** False when the link works but the car went quiet, usually because the ignition is off. */
    val carAnswering: Boolean = true,
) {
    val supportedPids: Set<Int> get() = supported.values.flatten().toSortedSet()
    val live: Boolean get() = phase == Phase.CONNECTED && carAnswering
}

/** Connects, scans the car and keeps values fresh until [run] is cancelled or gives up. */
class CarSession(
    private val newTransport: () -> ObdTransport,
    private val log: (String) -> Unit = {},
    private val now: () -> Long = { System.nanoTime() / 1_000_000 },
) {
    private val mutableState = MutableStateFlow(CarState())
    val state: StateFlow<CarState> = mutableState.asStateFlow()

    /** Only ends the wait early. The request itself is [CarState.readingFaults]. */
    private val wake = Channel<Unit>(Channel.CONFLATED)

    fun requestFaultScan() {
        if (state.value.phase != Phase.CONNECTED) return
        mutableState.update { it.copy(readingFaults = true) }
        wake.trySend(Unit)
    }

    suspend fun run() {
        var attempt = 0
        var everConnected = false
        mutableState.value = CarState(Phase.CONNECTING, "Connecting to the adapter")
        while (true) {
            try {
                connectOnce {
                    everConnected = true
                    attempt = 0
                }
            } catch (e: IOException) {
                log("! ${e.message}")
                val message = e.message ?: "The connection failed."
                if (!everConnected || attempt == RETRY_DELAYS_MS.size) {
                    mutableState.update { it.copy(phase = Phase.FAILED, message = message, readingFaults = false) }
                    return
                }
                mutableState.update { it.copy(phase = Phase.RECONNECTING, message = "Connection lost. Reconnecting", readingFaults = false) }
                delay(RETRY_DELAYS_MS[attempt++])
            }
        }
    }

    private suspend fun connectOnce(onConnected: () -> Unit) {
        val link = newTransport()
        try {
            link.connect()
            val elm = Elm327(link, log)
            step("Finding the car")
            elm.initialise()
            val reader = ObdReader(elm)
            step("Checking what the car can report")
            val supported = reader.supportedPids()
            val vin = reader.vin()
            step("Reading fault codes")
            val faults = reader.faults()
            mutableState.update {
                it.copy(
                    phase = Phase.CONNECTED, message = "", adapter = elm.name, protocol = elm.protocol,
                    vin = vin, supported = supported, faults = faults, readingFaults = false,
                    carAnswering = true,
                )
            }
            onConnected()
            poll(elm, reader)
        } finally {
            withContext(NonCancellable) { link.close() }
        }
    }

    private fun step(message: String) = mutableState.update { it.copy(message = message) }

    /** Always asks for the value that is most overdue, so slow values still get their turn. */
    private suspend fun poll(elm: Elm327, reader: ObdReader): Nothing {
        val dueAt = state.value.supportedPids.mapNotNull { Pids.definitions[it] }.associateWithTo(LinkedHashMap()) { 0L }
        var voltageDueAt = 0L
        var failuresInARow = 0
        while (true) {
            if (state.value.readingFaults) {
                val faults = reader.faults()
                mutableState.update { it.copy(faults = faults, readingFaults = false) }
            }
            if (now() >= voltageDueAt) {
                val volts = elm.voltage()
                mutableState.update { it.copy(voltage = volts) }
                voltageDueAt = now() + Rate.SLOW.intervalMs
            }
            val next = dueAt.minByOrNull { it.value }
            val wait = minOf(next?.value ?: Long.MAX_VALUE, voltageDueAt) - now()
            if (wait > 0) {
                // Wake early if someone asks for fault codes.
                withTimeoutOrNull(wait) { wake.receive() }
                continue
            }
            val definition = next!!.key
            val value = reader.read(definition)
            dueAt[definition] = now() + definition.rate.intervalMs
            failuresInARow = if (value == null) failuresInARow + 1 else 0
            val answering = failuresInARow < QUIET_AFTER
            mutableState.update { it.withReading(definition.pid, value).copy(carAnswering = answering) }
            if (!answering) delay(QUIET_RETRY_MS)
        }
    }

    private fun CarState.withReading(pid: Int, value: Double?): CarState {
        val old = readings[pid]
        val updated = when {
            value != null -> Reading(value, (old?.history.orEmpty() + value).takeLast(HISTORY))
            old != null -> old.copy(stale = true)
            else -> return this
        }
        return copy(readings = readings + (pid to updated))
    }

    private companion object {
        val RETRY_DELAYS_MS = listOf(1_000L, 2_000L, 5_000L, 10_000L)
        const val HISTORY = 60
        const val QUIET_AFTER = 8
        const val QUIET_RETRY_MS = 1_000L
    }
}
