package dev.dokker.obd

import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException

/**
 * Connects, scans the car and keeps values fresh until [run] is cancelled or gives up.
 *
 * Everything that talks to the adapter runs in one loop, one task at a time, so two requests can
 * never overlap. The public functions only add to that queue.
 */
class CarSession(
    private val newTransport: () -> ObdTransport,
    private val log: (LogEntry) -> Unit = {},
    private val now: () -> Long = { System.nanoTime() / 1_000_000 },
    private val store: CarStore = CarStore(),
    /** The date and time, only for things that are saved. */
    private val wall: () -> Long = System::currentTimeMillis,
) {
    private val mutableState = MutableStateFlow(CarState())
    val state: StateFlow<CarState> = mutableState.asStateFlow()

    private sealed interface Task {
        data class Preset(val request: String) : Task
    }

    /** Saved facts about the connected car. */
    private var saved = store.car(null)
    private var engineOffSince: Long? = null

    private val tyres = TyreMonitor(
        state = { state.value }, update = { change -> mutableState.update { it.copy(tyres = change(it.tyres)) } }, now = now, wall = wall,
    )

    private val scanner = Scanner({ state.value.scan }, { change -> mutableState.update { it.copy(scan = change(it.scan)) } }, now)
    private var fuelDueAt = 0L

    private val tasks = Channel<Task>(Channel.UNLIMITED)

    /** Only ends a wait early. The work itself is in [tasks] or in the state. */
    private val wake = Channel<Unit>(Channel.CONFLATED)

    fun requestFaultScan() {
        if (state.value.phase != Phase.CONNECTED) return
        mutableState.update { it.copy(readingFaults = true) }
        wake.trySend(Unit)
    }

    /** Sends one request from presets.csv between two live values. */
    fun runPreset(request: String) {
        require(Presets.all.any { it.request == request }) { "Not a preset: $request" }
        val car = state.value
        if (car.phase != Phase.CONNECTED || car.preset?.running == true) return
        mutableState.update { it.copy(preset = PresetRun(request, running = true)) }
        add(Task.Preset(request))
    }

    fun setPaused(paused: Boolean) {
        mutableState.update { it.copy(paused = paused) }
        wake.trySend(Unit)
    }

    /** Checks again whether the car reports tyre pressures, whatever an earlier check found. */
    fun checkTyres() {
        if (state.value.phase != Phase.CONNECTED) return
        tyres.checkNow()
        wake.trySend(Unit)
    }

    /** The pressures from the label on the car, in bar. */
    fun setTyreLabels(front: Double?, rear: Double?) = tyres.setLabels(front, rear)

    fun setTyresConfirmed(confirmed: Boolean) = tyres.setConfirmed(confirmed)

    fun readKnownList() = whenConnected { scanner.readKnownList() }

    /** Tries every identifier from [first] to [last]. Forgets an earlier scan of this ECU. */
    fun startScan(ecu: EcuAddress, first: Int = 0, last: Int = 0xFFFF) = whenConnected { scanner.startOver(ecu, first, last) }

    fun resumeScan(ecu: EcuAddress) = whenConnected { scanner.resume(ecu) }

    fun stopScan() = scanner.stop()

    fun startReread(ecu: EcuAddress, id: Int) = whenConnected { scanner.startReread(ecu, id) }

    fun stopReread() = scanner.stopReread()

    /** The user compared a Renault value with the dashboard of this car. */
    fun setConfirmed(key: String, confirmed: Boolean) {
        scanner.setConfirmed(key, confirmed)
        fuelDueAt = 0
        if (key == RenaultValues.FUEL_LEVEL && !confirmed) mutableState.update { it.copy(fuel = null) }
        wake.trySend(Unit)
    }

    /** Changes the limits of one row for this car. Null goes back to limits.csv. */
    fun setLimits(id: String, values: LimitValues?) {
        val limit = Limits.get(id)
        require(limit.hasRange && (values == null || limit.problem(values) == null && (values.danger == null) == (limit.danger == null))) { "Limits not usable: $id $values" }
        saved["limit.$id"] = values?.let { listOfNotNull(it.low, it.high, it.danger).joinToString(" ") }
        mutableState.update { car ->
            val limits = car.limits.map { if (it.id == id) savedLimit(limit) else it }
            val value = car.reading(limit)?.value
            // Judge the value again from scratch, so that an old warning does not hang on.
            car.copy(limits = limits, judgements = car.judgements - id).let { if (value != null && car.live) it.judged(id, value) else it }
        }
    }

    private fun whenConnected(action: () -> Unit) {
        if (state.value.phase != Phase.CONNECTED) return
        action()
        wake.trySend(Unit)
    }

    private fun add(task: Task) {
        tasks.trySend(task)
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
                val message = e.message ?: "The connection failed."
                log(LogEntry(Direction.NOTE, "! $message", error = true))
                linkLost(message)
                if (!everConnected || attempt == RETRY_DELAYS_MS.size) {
                    mutableState.update { it.copy(phase = Phase.FAILED, message = message) }
                    return
                }
                mutableState.update { it.copy(phase = Phase.RECONNECTING, message = "Connection lost. Reconnecting") }
                delay(RETRY_DELAYS_MS[attempt++])
            }
        }
    }

    /** Work that was waiting or running cannot finish on a new link, so say so instead of leaving it hanging. */
    private fun linkLost(message: String) {
        while (tasks.tryReceive().isSuccess) Unit
        tyres.linkLost()
        scanner.linkLost()
        mutableState.update { car ->
            car.copy(
                adapterReady = false, carHeard = false, readingFaults = false, lastError = message,
                preset = car.preset?.let { if (it.running) it.copy(running = false, result = message) else it },
            )
        }
    }

    private suspend fun connectOnce(onConnected: () -> Unit): Unit = coroutineScope {
        val link = newTransport()
        val watcher = launch { watchAnswers() }
        try {
            link.connect()
            val elm = Elm327(link, ::record, now, ::ecuReplied)
            elm.reset()
            mutableState.update { it.copy(adapterReady = true, adapter = elm.name) }
            step("Finding the car")
            elm.findCar()
            val reader = ObdReader(elm)
            step("Checking what the car can report")
            val supported = reader.supportedPids()
            // Saved results belong to one car, so a missed VIN is worth a second try.
            val vin = reader.vin() ?: reader.vin()
            step("Reading fault codes")
            val faults = reader.faults()
            saved = store.car(vin)
            engineOffSince = null
            mutableState.update {
                it.copy(
                    outsideAir = savedOutsideAir(),
                    limits = Limits.all.map(::savedLimit),
                    phase = Phase.CONNECTED, message = "", protocol = elm.protocol,
                    vin = vin, supported = supported, faults = faults, readingFaults = false,
                )
            }
            tyres.connected(saved, carKnown = vin != null)
            scanner.connected(saved) { store.journal(vin, it) }
            fuelDueAt = 0
            onConnected()
            poll(elm, reader)
        } finally {
            watcher.cancel()
            withContext(NonCancellable) { link.close() }
        }
    }

    private fun step(message: String) = mutableState.update { it.copy(message = message) }

    private fun record(entry: LogEntry) {
        log(entry)
        if (entry.error) mutableState.update { it.copy(lastError = entry.explanation.ifEmpty { entry.text }) }
    }

    private fun ecuReplied(ecu: String) = mutableState.update {
        it.copy(ecuReplies = it.ecuReplies + (ecu to now()), carHeard = true, carAnswering = true)
    }

    /** Notices silence on its own, even while a request is still waiting for its reply. */
    private suspend fun watchAnswers() {
        while (true) {
            val last = state.value.lastEcuReplyAt
            val answering = last != null && now() - last < QUIET_AFTER_MS
            if (answering != state.value.carAnswering) mutableState.update { it.copy(carAnswering = answering) }
            delay(WATCH_MS)
        }
    }

    /** Runs waiting tasks first. Otherwise asks for the value that is most overdue, so slow values still get their turn. */
    private suspend fun poll(elm: Elm327, reader: ObdReader): Nothing {
        val dueAt = state.value.supportedPids.mapNotNull { Pids.definitions[it] }.associateWithTo(LinkedHashMap()) { 0L }
        var voltageDueAt = 0L
        while (true) {
            tasks.tryReceive().getOrNull()?.let { run(it, elm) }
            if (state.value.readingFaults) {
                val faults = reader.faults()
                mutableState.update { it.copy(faults = faults, readingFaults = false) }
            }
            if (!scanner.scanning) {
                tyres.skipWhileParked()
                if (tyres.dueAt() <= now()) tyres.work(elm)
                if (scanner.rereadDueAt <= now()) scanner.reread(elm)
                if (wantsFuel() && now() >= fuelDueAt) readFuel(elm)
            }
            if (scanner.wantsKnownList) scanner.knownList(elm)
            if (scanner.scanning) scanner.batch(
                elm, speed = { readNow(reader, Pids.SPEED) }, voltage = { readVoltage(elm) },
                interrupted = { state.value.readingFaults || state.value.preset?.running == true },
            )
            // Something has to be asked now and then, or silence would look like a car that stopped answering.
            val keepAliveAt = (state.value.lastEcuReplyAt ?: 0) + KEEP_ALIVE_MS
            if (state.value.paused && !scanner.scanning) {
                if (now() >= keepAliveAt) elm.query("0100")
                pauseUntil(maxOf(keepAliveAt, now() + if (state.value.carAnswering) IDLE_MS else QUIET_RETRY_MS))
                continue
            }
            if (now() >= voltageDueAt) {
                readVoltage(elm)
                voltageDueAt = now() + Rate.SLOW.intervalMs
            }
            val next = dueAt.minByOrNull { it.value }
            val nextAt = minOf(next?.value ?: Long.MAX_VALUE, voltageDueAt, minOf(keepAliveAt, tyres.dueAt()))
            if (nextAt > now()) {
                if (!scanner.scanning) pauseUntil(minOf(nextAt, scanner.rereadDueAt, if (wantsFuel()) fuelDueAt else Long.MAX_VALUE))
                continue
            }
            if (next == null || next.value > now()) {
                elm.query("0100")
            } else {
                val definition = next.key
                val value = reader.read(definition)
                dueAt[definition] = now() + definition.rate.intervalMs
                if (value != null) received(definition, value)
            }
            if (!state.value.carAnswering) pauseUntil(now() + QUIET_RETRY_MS)
        }
    }

    private suspend fun readVoltage(elm: Elm327): Double? = elm.voltage()?.also { volts ->
        mutableState.update { it.copy(battery = it.battery.with(volts, Rate.SLOW)).judged(Limits.BATTERY, volts) }
    }

    private suspend fun readNow(reader: ObdReader, pid: Int): Double? {
        val definition = Pids.definitions[pid]?.takeIf { pid in state.value.supportedPids } ?: return null
        return reader.read(definition)?.also { received(definition, it) }
    }

    private fun wantsFuel() = RenaultValues.FUEL_LEVEL in state.value.scan.confirmed && state.value.carAnswering && !state.value.paused

    private suspend fun readFuel(elm: Elm327) {
        val value = RenaultValues.all.first { it.key == RenaultValues.FUEL_LEVEL }
        fuelDueAt = now() + FUEL_EVERY_MS
        val reply = try {
            elm.withEcu(value.ecu) { elm.query("22" + value.id) }
        } catch (e: EcuSetupException) {
            return
        }
        val data = (reply as? Reply.Data)?.messages?.firstOrNull { it.ecu == value.ecu.reply }?.data ?: return
        val percent = data.takeIf { it.size > 3 && it[0] == 0x62 }?.let { value.decode(it.copyOfRange(3, it.size)) }?.takeIf { it in 0.0..110.0 } ?: return
        mutableState.update { it.copy(fuel = it.fuel?.next(percent, now()) ?: Reading.first(percent, now(), FUEL_EVERY_MS)) }
    }

    private fun received(definition: PidDefinition, value: Double) {
        mutableState.update { car ->
            val updated = car.copy(readings = car.readings + (definition.pid to car.readings[definition.pid].with(value, definition.rate)))
            Limits.all.firstOrNull { it.pid == definition.pid }?.let { updated.judged(it.id, value) } ?: updated
        }
        when (definition.pid) {
            Pids.RPM -> engineOffSince = if (value > 0) null else engineOffSince ?: now()
            Pids.OUTSIDE_PRESSURE -> if (value in OutsideAir.PLAUSIBLE) {
                mutableState.update { it.copy(outsideAir = OutsideAir(value, OutsideAir.Source.SENSOR)) }
            }
            Pids.INTAKE_PRESSURE -> learnOutsideAir(value)
        }
    }

    /** With the engine stopped, the intake holds plain outside air. */
    private fun learnOutsideAir(intake: Double) {
        val stopped = engineOffSince?.let { now() - it >= SETTLE_MS } == true
        if (!stopped || intake !in OutsideAir.PLAUSIBLE || state.value.outsideAir.source == OutsideAir.Source.SENSOR) return
        if (saved[OUTSIDE_AIR] != intake.toString()) saved[OUTSIDE_AIR] = intake.toString()
        mutableState.update { it.copy(outsideAir = OutsideAir(intake, OutsideAir.Source.ENGINE_OFF)) }
    }

    private fun savedOutsideAir(): OutsideAir =
        saved[OUTSIDE_AIR]?.toDoubleOrNull()?.let { OutsideAir(it, OutsideAir.Source.ENGINE_OFF) } ?: OutsideAir.ASSUMED

    private fun savedLimit(limit: Limit): Limit {
        val numbers = saved["limit." + limit.id]?.split(' ')?.map { it.toDoubleOrNull() } ?: return limit
        val values = LimitValues(numbers.getOrNull(0) ?: return limit, numbers.getOrNull(1) ?: return limit, numbers.getOrNull(2))
        return if (!limit.hasRange || limit.problem(values) != null) limit else limit.copy(low = values.low, high = values.high, danger = values.danger)
    }

    private fun CarState.judged(id: String, value: Double): CarState =
        copy(judgements = judgements + (id to Judge.next(limit(id), judgements[id], value, now(), engineRunning(now()))))

    /** Waits, but wakes early when there is something to do. */
    private suspend fun pauseUntil(time: Long) {
        val wait = time - now()
        if (wait > 0) withTimeoutOrNull(wait) { wake.receive() }
    }

    private suspend fun run(task: Task, elm: Elm327) = when (task) {
        is Task.Preset -> preset(task.request, elm)
    }

    private suspend fun preset(request: String, elm: Elm327) {
        val (exchange) = if (Explainer.isCarRequest(request)) elm.ask(request) else {
            val start = now()
            Exchange(request, elm.command(request), now() - start) to null
        }
        mutableState.update {
            it.copy(
                preset = PresetRun(
                    request, running = false, lines = exchange.lines, responseMs = exchange.responseMs,
                    result = Explainer.reply(request, exchange.lines, elm.headerDigits),
                ),
            )
        }
    }

    private fun Reading?.with(value: Double, rate: Rate): Reading =
        this?.next(value, now()) ?: Reading.first(value, now(), rate.intervalMs)

    private companion object {
        val RETRY_DELAYS_MS = listOf(1_000L, 2_000L, 5_000L, 10_000L)
        const val QUIET_AFTER_MS = 4_000L
        const val QUIET_RETRY_MS = 1_000L
        const val KEEP_ALIVE_MS = 2_500L
        const val WATCH_MS = 250L
        const val IDLE_MS = 100L
        const val FUEL_EVERY_MS = 60_000L
        const val SETTLE_MS = 2_000L
        const val OUTSIDE_AIR = "outsideAir"
    }
}
