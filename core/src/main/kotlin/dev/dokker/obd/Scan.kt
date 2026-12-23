package dev.dokker.obd

import java.io.IOException

enum class ScanActivity { IDLE, KNOWN_LIST, FULL_SCAN, STOPPING }

/** One identifier that is read again and again, to see what it measures. */
data class Reread(
    val ecu: EcuAddress, val id: Int, val data: List<Int> = emptyList(),
    /** Positions that changed in the latest reading. */
    val changedNow: Set<Int> = emptySet(),
    val changedEver: Set<Int> = emptySet(),
    val count: Int = 0,
    val problem: String? = null,
)

data class ScanState(
    val activity: ScanActivity = ScanActivity.IDLE,
    /** The ECU of the running or latest full scan. */
    val ecu: EcuAddress = EcuAddress.ENGINE,
    val progress: Map<EcuAddress, ScanProgress> = emptyMap(),
    val currentId: Int? = null,
    /** Identifiers per second in this run. */
    val speed: Double? = null,
    val results: List<ScanResult> = emptyList(),
    /** Why the scan stopped, or what it found. */
    val message: String? = null,
    /** The scan stopped by itself for a reason that the user should see. */
    val problem: Boolean = false,
    val reread: Reread? = null,
    /** Keys of the Renault values that the user checked on this car, such as "743:2201". */
    val confirmed: Set<String> = emptySet(),
) {
    val scanning: Boolean get() = activity == ScanActivity.FULL_SCAN || activity == ScanActivity.STOPPING

    val secondsLeft: Long? get() {
        val left = progress[ecu]?.let { it.last - it.next + 1 } ?: return null
        return speed?.takeIf { it > 0 }?.let { (left / it).toLong() }
    }
}

enum class ResultFilter(val label: String) {
    ALL("All"), KNOWN("Known"), UNKNOWN("Unknown"), LOCKED("Locked");

    fun accepts(result: ScanResult) = when (this) {
        ALL -> true
        KNOWN -> result.known != null
        UNKNOWN -> result.known == null && result.kind == ScanKind.FOUND
        LOCKED -> result.kind == ScanKind.LOCKED
    }
}

/**
 * Reads Renault values with service 22: the known list, or every identifier in a range. A full scan
 * runs in batches of a few seconds. Between them, the adapter goes back to normal and the car is
 * checked. An identifier only counts as tested once it is certain that the ECU was listening.
 */
internal class Scanner(
    private val state: () -> ScanState,
    private val update: ((ScanState) -> ScanState) -> Unit,
    private val now: () -> Long,
) {
    private var saved = CarFile(null)
    private var journals: Map<EcuAddress, ScanJournal> = emptyMap()
    private val knownReads = LinkedHashMap<String, ScanResult>()

    private var knownWanted = false
    private var stopWanted = false
    private var rereadAt = 0L

    /** The state of the running full scan. */
    private class Run(val ecu: EcuAddress, val journal: ScanJournal, val startedAt: Long, var cursor: Int) {
        /** Everything before this has certainly been tested. */
        var certain = cursor
        val fresh = mutableListOf<ScanResult>()
        var tested = 0
        /** An identifier that gets an answer, so silence can be told from a dead ECU. */
        var probe: Int? = null
        var retries: ArrayDeque<Int>? = null
        var lowVoltage = 0
    }

    private var run: Run? = null

    val scanning: Boolean get() = run != null
    val rereading: Boolean get() = state().reread != null
    val rereadDueAt: Long get() = if (rereading && !scanning) rereadAt else Long.MAX_VALUE
    val wantsKnownList: Boolean get() = knownWanted && !scanning

    fun connected(file: CarFile, journal: (EcuAddress) -> ScanJournal) {
        saved = file
        journals = SCANNABLE.associateWith(journal)
        knownReads.clear()
        for (value in RenaultValues.all) {
            val data = file["known." + value.key]?.chunked(2)?.filter { it.isNotEmpty() }?.map { it.toInt(16) } ?: continue
            knownReads[value.key] = ScanResult(value.ecu, value.id.toInt(16), ScanKind.FOUND, data)
        }
        update {
            it.copy(
                confirmed = file["confirmed"]?.split(' ')?.filter(String::isNotEmpty)?.toSet().orEmpty(),
                progress = journals.mapNotNull { (ecu, journal) -> journal.progress?.let { p -> ecu to p } }.toMap(),
                results = allResults(),
            )
        }
    }

    /** The replies that arrived are safe. Everything after them is asked again when the user resumes. */
    fun linkLost() {
        val wasBusy = scanning || state().activity != ScanActivity.IDLE
        run?.let(::commit)
        run = null
        knownWanted = false
        stopWanted = false
        update {
            it.copy(
                activity = ScanActivity.IDLE, currentId = null, reread = null,
                message = if (wasBusy) "The connection was lost. The progress is saved. Resume when the car is connected again." else it.message,
                problem = wasBusy || it.problem,
            )
        }
    }

    // What the user can do.

    fun readKnownList() {
        if (state().activity != ScanActivity.IDLE) return
        knownWanted = true
        update { it.copy(activity = ScanActivity.KNOWN_LIST, message = null, problem = false, reread = null) }
    }

    fun startOver(ecu: EcuAddress, first: Int, last: Int) {
        require(ecu in SCANNABLE && first in 0..last && last <= 0xFFFF)
        val journal = journals[ecu] ?: return
        if (state().activity != ScanActivity.IDLE) return
        journal.start(first, last)
        begin(ecu, journal)
    }

    fun resume(ecu: EcuAddress) {
        val journal = journals[ecu] ?: return
        if (state().activity != ScanActivity.IDLE || journal.progress?.finished != false) return
        begin(ecu, journal)
    }

    private fun begin(ecu: EcuAddress, journal: ScanJournal) {
        stopWanted = false
        run = Run(ecu, journal, now(), journal.progress!!.next)
        update { it.copy(activity = ScanActivity.FULL_SCAN, ecu = ecu, message = null, problem = false, speed = null, reread = null) }
        publish()
    }

    fun stop() {
        if (!scanning) return
        stopWanted = true
        update { it.copy(activity = ScanActivity.STOPPING) }
    }

    fun setConfirmed(key: String, confirmed: Boolean) {
        val keys = if (confirmed) state().confirmed + key else state().confirmed - key
        saved["confirmed"] = keys.joinToString(" ")
        update { it.copy(confirmed = keys) }
    }

    fun startReread(ecu: EcuAddress, id: Int) {
        if (state().activity != ScanActivity.IDLE || ecu !in SCANNABLE) return
        rereadAt = 0
        update { it.copy(reread = Reread(ecu, id)) }
    }

    fun stopReread() = update { it.copy(reread = null) }

    // The work. Only called from the session's loop.

    private suspend fun test(elm: Elm327, ecu: EcuAddress, id: Int): Outcome {
        var outcome = ask(elm, ecu, id)
        if (outcome == Outcome.Silent || (outcome as? Outcome.Known)?.result?.kind == ScanKind.UNCLEAR) outcome = ask(elm, ecu, id)
        return outcome
    }

    private sealed interface Outcome {
        data class Known(val result: ScanResult) : Outcome
        data object Silent : Outcome
        /** The whole service is refused, so going on makes no sense. */
        data class ServiceRefused(val code: Int) : Outcome
    }

    private suspend fun ask(elm: Elm327, ecu: EcuAddress, id: Int): Outcome {
        fun result(kind: ScanKind, data: List<Int> = emptyList(), code: Int? = null) = Outcome.Known(ScanResult(ecu, id, kind, data, code))
        return when (val reply = elm.query("22%04X".format(id))) {
            is Reply.Data -> {
                val d = reply.messages.firstOrNull { it.ecu == ecu.reply }?.data
                val fits = d != null && d.size >= 3 && d[0] == 0x62 && d[1] * 256 + d[2] == id
                if (fits) result(ScanKind.FOUND, d!!.drop(3)) else result(ScanKind.UNCLEAR)
            }
            is Reply.Refused -> when (reply.code) {
                0x31 -> result(ScanKind.MISSING)
                0x33 -> result(ScanKind.LOCKED, code = reply.code)
                0x21, 0x22, 0x78 -> result(ScanKind.LATER, code = reply.code)
                0x11, 0x7F -> Outcome.ServiceRefused(reply.code)
                else -> result(ScanKind.REFUSED, code = reply.code)
            }
            Reply.NoData, is Reply.BusError -> Outcome.Silent
            is Reply.Garbled -> result(ScanKind.UNCLEAR)
        }
    }

    private fun serviceRefused(ecu: EcuAddress, code: Int) =
        "The ECU at ${ecu.request} refuses service 22 now (code %02X: ${Explainer.refusal(code).lowercase()}). ".format(code) +
            "It may only answer in another state, for example with the engine on or off. The app does not try to get around this."

    /** Reads every value of the known list. Takes a few seconds. */
    suspend fun knownList(elm: Elm327) {
        knownWanted = false
        val problems = mutableListOf<String>()
        var count = 0
        for ((ecu, values) in RenaultValues.all.groupBy { it.ecu }) {
            try {
                elm.withEcu(ecu) {
                    for (value in values) {
                        when (val outcome = test(elm, ecu, value.id.toInt(16))) {
                            is Outcome.Known -> {
                                knownReads[value.key] = outcome.result
                                if (outcome.result.kind == ScanKind.FOUND) {
                                    count++
                                    saved["known." + value.key] = outcome.result.data.joinToString("") { "%02X".format(it) }
                                }
                            }
                            // Silence says nothing about the value, so an older reading stays.
                            Outcome.Silent -> Unit
                            is Outcome.ServiceRefused -> {
                                problems += serviceRefused(ecu, outcome.code)
                                break
                            }
                        }
                    }
                }
            } catch (e: EcuSetupException) {
                problems += e.message.orEmpty()
            }
        }
        update {
            it.copy(
                activity = ScanActivity.IDLE, results = allResults(), problem = problems.isNotEmpty(),
                message = (listOf("$count of ${RenaultValues.all.size} known values answered.") + problems).joinToString("\n"),
            )
        }
    }

    /** One batch of a full scan, after checking that the car is parked and the battery is fine. */
    suspend fun batch(elm: Elm327, speed: suspend () -> Double?, voltage: suspend () -> Double?, interrupted: () -> Boolean) {
        val scan = run ?: return
        if (stopWanted) return end("Stopped. Resume continues where it left off.", problem = false)
        unsafe(scan, speed, voltage)?.let { return end(it, problem = true) }
        var ending: Pair<String, Boolean>? = null
        try {
            elm.withEcu(scan.ecu) { ending = ids(scan, elm, interrupted) }
        } catch (e: EcuSetupException) {
            ending = e.message.orEmpty() to true
        } catch (e: IOException) {
            // Do not leave this to linkLost alone: the session may be cancelled before it gets there.
            commit(scan)
            throw e
        }
        commit(scan)
        ending?.let { (text, problem) -> end(text, problem) }
    }

    private suspend fun unsafe(scan: Run, speed: suspend () -> Double?, voltage: suspend () -> Double?): String? {
        val moving = speed() ?: speed()
            ?: return "The car does not report its speed now, so the app cannot check that it is parked. Turn the ignition on, then resume."
        if (moving > 0) return "The car is moving, so the scan is paused. Park first, then resume."
        val volts = voltage()
        scan.lowVoltage = if (volts == null || volts < LOWEST_VOLTAGE) scan.lowVoltage + 1 else 0
        if (scan.lowVoltage < LOW_TIMES) return null
        return if (volts == null) "The adapter does not report the voltage, so the app cannot watch the battery. The scan is paused."
        else "The battery stays below 12 V ($volts V), so the scan is paused. Start the engine or charge the battery, then resume."
    }

    /** Returns why the scan ended, or null to go on with another batch. */
    private suspend fun ids(scan: Run, elm: Elm327, interrupted: () -> Boolean): Pair<String, Boolean>? {
        val last = scan.journal.progress!!.last
        if (scan.probe == null) findProbe(scan, elm)?.let { return it to true }
        val until = now() + BATCH_MS
        while (now() < until && !stopWanted && !interrupted()) {
            if (scan.cursor > last) break
            val id = scan.cursor
            update { it.copy(currentId = id) }
            when (val outcome = test(elm, scan.ecu, id)) {
                is Outcome.Known -> {
                    scan.cursor++
                    scan.tested++
                    scan.certain = scan.cursor // It answers, so it also heard the questions before this one.
                    if (outcome.result.kind != ScanKind.MISSING) scan.fresh += outcome.result
                    if (outcome.result.kind != ScanKind.UNCLEAR) scan.probe = id
                }
                Outcome.Silent -> {
                    scan.cursor++
                    scan.tested++
                    if (scan.cursor - scan.certain >= SILENT_IN_A_ROW) stillThere(scan, elm)?.let { return it to true }
                }
                is Outcome.ServiceRefused -> return serviceRefused(scan.ecu, outcome.code) to true
            }
        }
        if (stopWanted) return "Stopped. Resume continues where it left off." to false
        stillThere(scan, elm)?.let { return it to true }
        if (scan.cursor <= last) return null
        // Everything was asked once. Give "conditions not right" one more chance.
        val retries = scan.retries ?: ArrayDeque((scan.journal.results + scan.fresh).filter { it.kind == ScanKind.LATER }.map { it.id }.distinct()).also { scan.retries = it }
        while (retries.isNotEmpty() && now() < until && !stopWanted && !interrupted()) {
            val id = retries.first()
            update { it.copy(currentId = id) }
            when (val outcome = test(elm, scan.ecu, id)) {
                is Outcome.Known -> scan.fresh += outcome.result
                Outcome.Silent -> Unit
                is Outcome.ServiceRefused -> return serviceRefused(scan.ecu, outcome.code) to true
            }
            retries.removeFirst()
        }
        if (stopWanted) return "Stopped. Resume continues where it left off." to false
        return if (retries.isEmpty()) DONE to false else null
    }

    private suspend fun findProbe(scan: Run, elm: Elm327): String? {
        val candidates = RenaultValues.all.filter { it.ecu == scan.ecu }.map { it.id.toInt(16) } + listOf(scan.cursor, 0xF190)
        for (id in candidates) when (val outcome = ask(elm, scan.ecu, id)) {
            is Outcome.Known -> if (outcome.result.kind != ScanKind.UNCLEAR) {
                scan.probe = id
                return null
            }
            is Outcome.ServiceRefused -> return serviceRefused(scan.ecu, outcome.code)
            Outcome.Silent -> Unit
        }
        return "The ECU at ${scan.ecu.request} does not answer. It may be on another bus, asleep or not in this car. Nothing was marked as tested."
    }

    /** After silence: is the ECU still listening? If not, the silent identifiers have to be asked again. */
    private suspend fun stillThere(scan: Run, elm: Elm327): String? {
        if (scan.certain == scan.cursor) return null
        if (test(elm, scan.ecu, scan.probe!!) is Outcome.Known) {
            scan.certain = scan.cursor
            return null
        }
        scan.cursor = scan.certain
        return "The ECU at ${scan.ecu.request} stopped answering. Check that the ignition is on, then resume. The unanswered identifiers will be asked again."
    }

    private fun commit(scan: Run) {
        if (scan.fresh.isEmpty() && scan.journal.progress!!.next == scan.certain) return
        // The reply to an identifier after a silent one is only kept together with the silent one.
        scan.journal.add(scan.fresh.toList(), scan.certain)
        scan.fresh.clear()
        publish()
    }

    private fun publish() {
        val scan = run ?: return
        val seconds = (now() - scan.startedAt) / 1000.0
        update {
            it.copy(
                progress = it.progress + (scan.ecu to scan.journal.progress!!), results = allResults(),
                speed = if (seconds > 0 && scan.tested > 0) scan.tested / seconds else it.speed,
            )
        }
    }

    private fun end(text: String, problem: Boolean) {
        val scan = run ?: return
        if (text === DONE) scan.journal.add(emptyList(), scan.certain, finished = true)
        publish()
        run = null
        stopWanted = false
        val found = scan.journal.results.count { it.kind == ScanKind.FOUND }
        update { it.copy(activity = ScanActivity.IDLE, currentId = null, message = if (text === DONE) "$DONE $found values found." else text, problem = problem) }
    }

    private fun allResults(): List<ScanResult> {
        val all = LinkedHashMap<Pair<EcuAddress, Int>, ScanResult>()
        for (journal in journals.values) for (result in journal.results) all[result.ecu to result.id] = result
        for (result in knownReads.values) all[result.ecu to result.id] = result
        return all.values.sortedWith(compareBy({ it.ecu }, { it.id }))
    }

    suspend fun reread(elm: Elm327) {
        val before = state().reread ?: return
        val outcome = try {
            elm.withEcu(before.ecu) { test(elm, before.ecu, before.id) }
        } catch (e: EcuSetupException) {
            null
        }
        rereadAt = now() + REREAD_MS
        val result = (outcome as? Outcome.Known)?.result
        update { current ->
            val reread = current.reread?.takeIf { it.ecu == before.ecu && it.id == before.id } ?: return@update current
            val data = result?.takeIf { it.kind == ScanKind.FOUND }?.data
                ?: return@update current.copy(reread = reread.copy(problem = result?.kind?.label ?: "No answer"))
            val changed = if (reread.count == 0) emptySet() else (0 until maxOf(data.size, reread.data.size)).filter { data.getOrNull(it) != reread.data.getOrNull(it) }.toSet()
            current.copy(reread = reread.copy(data = data, changedNow = changed, changedEver = reread.changedEver + changed, count = reread.count + 1, problem = null))
        }
    }

    companion object {
        /** The body computer is left out on purpose. */
        val SCANNABLE = listOf(EcuAddress.ENGINE, EcuAddress.FUEL_LEVEL)
        private const val BATCH_MS = 5_000L
        private const val SILENT_IN_A_ROW = 5
        private const val LOWEST_VOLTAGE = 12.0
        private const val LOW_TIMES = 3
        private const val REREAD_MS = 700L
        private const val DONE = "The scan is complete."
    }
}

val SCANNABLE_ECUS: List<EcuAddress> get() = Scanner.SCANNABLE
