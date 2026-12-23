package dev.dokker.obd

/** In the order of format B, which is also the order used everywhere in the app. */
enum class Wheel(val label: String) {
    FRONT_LEFT("front left"), FRONT_RIGHT("front right"), REAR_LEFT("rear left"), REAR_RIGHT("rear right");

    val front: Boolean get() = ordinal < 2
}

/** The two known ways a Renault body computer reports tyres. Neither is confirmed on the Dokker. */
enum class TyreFormat(val requests: List<String>, val reading: List<String>) {
    A(listOf("2171", "2174"), listOf("2174")),
    B((0..3).map { "22630$it" }, (0..3).map { "22630$it" }),
}

/** What the car itself says about a wheel. Only format A has this. */
enum class WheelState { OK, NO_INFORMATION, OVER_INFLATED, FLAT, LOW }

data class WheelReading(val bar: Double?, val state: WheelState? = null)

enum class TyreResult(val label: String, val explanation: String, val panel: Boolean, val checkAgain: Boolean) {
    SUPPORTED("Supported", "The car reports tyre pressures.", true, false),
    WAITING("Waiting for sensors", "The car has the requests, but no wheel has sent a reading yet.", true, true),
    NOT_FITTED("Not fitted", "The car says that it has no wheel sensors.", false, false),
    NOT_AVAILABLE("Not available", "The car refuses all the known tyre requests.", false, false),
    BLOCKED("Blocked for now", "The car knows the requests, but does not answer them now. The app tries again at the next connection.", false, true),
    UNKNOWN("Unknown", "The body computer did not answer. The app tries again at the next connection.", false, true),
    UNKNOWN_FORMAT("Unknown format", "The car answered in a way that the app does not understand. The reply is kept.", false, true),
}

enum class TyreLevel { NO_READING, NORMAL, LOW, OVER_INFLATED, FLAT }

/** The meaning of one reply. */
sealed interface TyreAnswer {
    data class Sensors(val fitted: Boolean) : TyreAnswer
    data class Pressures(val wheels: Map<Wheel, WheelReading>) : TyreAnswer
    data class Refused(val code: Int) : TyreAnswer
    data object Silent : TyreAnswer
    data class Strange(val why: String) : TyreAnswer
}

/** One request of a check, as shown on the debug screen. */
data class TyreStep(val request: String, val lines: List<String>, val responseMs: Long, val answer: TyreAnswer) {
    val meaning: String get() = Tyres.meaning(answer)
}

data class TyreFinding(val result: TyreResult, val format: TyreFormat? = null, val wheels: Map<Wheel, WheelReading> = emptyMap())

/** Everything the app knows about the tyres of this car. */
data class TyreStatus(
    val result: TyreResult? = null,
    /** Wall-clock time of the check. */
    val checkedAt: Long? = null,
    val format: TyreFormat? = null,
    /** The reply that was not understood. */
    val rawReply: String? = null,
    val wheels: Map<Wheel, WheelReading> = emptyMap(),
    /** On the session's clock. Negative if the reading is older than the session. */
    val readAt: Long? = null,
    /** False for a reading that was saved during an earlier connection. */
    val current: Boolean = false,
    /** From the label on the car, in bar. */
    val frontLabel: Double? = null,
    val rearLabel: Double? = null,
    /** The user compared the readings with a gauge. */
    val confirmed: Boolean = false,
    val checking: Boolean = false,
    val steps: List<TyreStep> = emptyList(),
    /** What the last check found. Unlike [result], it can be worse than what is already known. */
    val lastCheck: String? = null,
) {
    val panel: Boolean get() = result?.panel == true

    fun level(wheel: Wheel): TyreLevel =
        wheels[wheel]?.let { Tyres.judge(it, if (wheel.front) frontLabel else rearLabel) } ?: TyreLevel.NO_READING

    fun wheelsAt(level: TyreLevel): List<Wheel> = Wheel.entries.filter { level(it) == level }
}

fun CarState.tyresOld(now: Long): Boolean =
    tyres.readAt == null || !tyres.current || !live || now - tyres.readAt > 3 * Tyres.readEveryMs

object Tyres {
    private val settings: Map<String, Double> by lazy { resourceRows("/tyres.csv", 3).associate { it[0] to it[1].toDouble() } }
    private fun setting(key: String) = settings.getValue(key)

    val readEveryMs: Long get() = setting("read_every_s").toLong() * 1000
    val retryWaitingMs: Long get() = setting("retry_waiting_s").toLong() * 1000

    /** Pressures that make sense on a label. */
    val LABEL_RANGE = 1.0..5.0

    /** Half of the smallest step that is shown, so that 1.84 is not "20% below 2.3" only on paper. */
    private const val ROUNDING = 0.005

    fun judge(wheel: WheelReading, label: Double?): TyreLevel {
        val bar = wheel.bar
        return when {
            wheel.state == WheelState.FLAT || (bar != null && bar < setting("flat_bar")) -> TyreLevel.FLAT
            wheel.state == WheelState.LOW || (bar != null && label != null && bar <= label * (1 - setting("low_percent") / 100) + ROUNDING) -> TyreLevel.LOW
            wheel.state == WheelState.OVER_INFLATED || (bar != null && label != null && bar >= label * (1 + setting("high_percent") / 100) - ROUNDING) -> TyreLevel.OVER_INFLATED
            bar == null -> TyreLevel.NO_READING
            else -> TyreLevel.NORMAL
        }
    }

    fun decode(request: String, reply: Reply): TyreAnswer = when (reply) {
        is Reply.Data -> reply.messages.firstOrNull { it.ecu == EcuAddress.BODY.reply }?.let { decode(request, it.data) }
            ?: TyreAnswer.Strange("another ECU answered")
        is Reply.Refused -> if (reply.wait) TyreAnswer.Silent else TyreAnswer.Refused(reply.code)
        Reply.NoData, is Reply.BusError -> TyreAnswer.Silent
        is Reply.Garbled -> TyreAnswer.Strange("damaged or incomplete reply")
    }

    /** Bytes are counted from the service, as in the README. */
    fun decode(request: String, d: IntArray): TyreAnswer {
        val head = request.chunked(2).map { it.toInt(16) }.let { listOf(it[0] + 0x40) + it.drop(1) }
        if (d.take(head.size) != head) return TyreAnswer.Strange("answer to another request")
        return when (request) {
            "2171" -> if (d.size < 15) TyreAnswer.Strange("wrong length, ${d.size} bytes") else TyreAnswer.Sensors(d[2] and 0x80 != 0)
            "2174" -> if (d.size < 18) TyreAnswer.Strange("wrong length, ${d.size} bytes") else {
                // Format A lists the wheels backwards: rear right, rear left, front right, front left.
                TyreAnswer.Pressures(Wheel.entries.associateWith { formatA(state = d[12 - it.ordinal] shr 5, pressure = d[17 - it.ordinal]) })
            }
            in TyreFormat.B.requests -> if (d.size != 5) TyreAnswer.Strange("wrong length, ${d.size} bytes") else {
                val mbar = (256 * d[3] + d[4]) * 7.5
                TyreAnswer.Pressures(mapOf(Wheel.entries[d[2]] to WheelReading(if (mbar >= 7672) null else mbar / 1000)))
            }
            else -> TyreAnswer.Strange("not a tyre request")
        }
    }

    private fun formatA(state: Int, pressure: Int): WheelReading {
        val meaning = when (state) {
            0 -> WheelState.OK
            1 -> WheelState.NO_INFORMATION
            2 -> WheelState.OVER_INFLATED
            4, 5 -> WheelState.FLAT
            6 -> WheelState.LOW
            else -> null
        }
        return WheelReading(if (pressure == 0xFF || meaning == WheelState.NO_INFORMATION) null else pressure * 13.725 / 1000, meaning)
    }

    private fun believable(wheels: Map<Wheel, WheelReading>, format: TyreFormat): Boolean {
        val range = setting("min_bar")..setting(if (format == TyreFormat.A) "max_bar_a" else "max_bar_b")
        return wheels.values.any { it.bar != null && it.bar in range }
    }

    /** The wheels in these answers, or null if there is no believable pressure among them. */
    fun pressures(steps: List<TyreStep>, format: TyreFormat): Map<Wheel, WheelReading>? {
        val found = wheels(steps, format)
        return if (!believable(found, format)) null else found.mapValues { (_, wheel) ->
            // One impossible value among good ones is no reading.
            if (format == TyreFormat.B && wheel.bar != null && wheel.bar > setting("max_bar_b")) WheelReading(null) else wheel
        }
    }

    private fun wheels(steps: List<TyreStep>, format: TyreFormat): Map<Wheel, WheelReading> = steps
        .filter { it.request in format.requests }.map { it.answer }.filterIsInstance<TyreAnswer.Pressures>()
        .fold(emptyMap()) { all, answer -> all + answer.wheels }

    /** After format A: is format B still worth a try? */
    fun needsFormatB(steps: List<TyreStep>): Boolean {
        if (pressures(steps, TyreFormat.A) != null) return false
        val asleep = wheels(steps, TyreFormat.A).let { it.isNotEmpty() && it.values.all { wheel -> wheel.bar == null } }
        return !(asleep && steps.any { it.answer == TyreAnswer.Sensors(true) })
    }

    private val notAvailable = setOf(0x11, 0x12, 0x31)

    fun conclude(steps: List<TyreStep>): TyreFinding {
        for (format in TyreFormat.entries) pressures(steps, format)?.let { return TyreFinding(TyreResult.SUPPORTED, format, it) }
        val answers = steps.map { it.answer }
        if (TyreAnswer.Sensors(false) in answers) return TyreFinding(TyreResult.NOT_FITTED)
        val asleep = TyreFormat.entries.firstOrNull { format ->
            wheels(steps, format).let { it.isNotEmpty() && it.values.all { wheel -> wheel.bar == null } }
        }
        if (asleep != null) return TyreFinding(TyreResult.WAITING, asleep)
        val result = when {
            answers.any { it is TyreAnswer.Refused && it.code !in notAvailable } -> TyreResult.BLOCKED
            answers.any { it is TyreAnswer.Strange || it is TyreAnswer.Pressures } -> TyreResult.UNKNOWN_FORMAT
            answers.any { it is TyreAnswer.Silent } -> TyreResult.UNKNOWN
            answers.isNotEmpty() && answers.all { it is TyreAnswer.Refused } -> TyreResult.NOT_AVAILABLE
            // The car says that it has sensors, but every way to read them was refused.
            else -> TyreResult.UNKNOWN_FORMAT
        }
        return TyreFinding(result)
    }

    fun format(bar: Double?): String = bar?.let { formatNumber(it, 1) } ?: "–"

    fun meaning(answer: TyreAnswer): String = when (answer) {
        is TyreAnswer.Sensors -> if (answer.fitted) "The car has wheel sensors" else "The car has no wheel sensors"
        is TyreAnswer.Pressures -> "Tyres: " + answer.wheels.entries.joinToString { (wheel, reading) ->
            val state = when (reading.state) {
                WheelState.OVER_INFLATED -> ", over-inflated"
                WheelState.FLAT -> ", flat"
                WheelState.LOW -> ", low"
                else -> ""
            }
            "${wheel.label} " + (reading.bar?.let { formatNumber(it, 2) + " bar" } ?: "no reading") + state
        }
        is TyreAnswer.Refused -> Explainer.refusal(answer.code) + " (code %02X)".format(answer.code)
        TyreAnswer.Silent -> "Nothing answered in time"
        is TyreAnswer.Strange -> "Not understood: ${answer.why}"
    }
}

/**
 * Checks once per car whether it reports tyre pressures, and then keeps them up to date. It works
 * in short pieces between live values, because the car cannot answer both at the same time.
 */
internal class TyreMonitor(
    private val state: () -> CarState,
    private val update: ((TyreStatus) -> TyreStatus) -> Unit,
    private val now: () -> Long,
    private val wall: () -> Long,
) {
    private var saved = CarFile(null)
    private var dueAt = Long.MAX_VALUE
    private var checkNeeded = false
    private var onDemand = false

    /** The answers to format A, while format B still has to be tried. */
    private var firstHalf: List<TyreStep>? = null
    private var working = false
    private var linksLost = 0

    fun connected(file: CarFile, carKnown: Boolean) {
        saved = file
        val result = file["tyreResult"]?.let { name -> TyreResult.entries.firstOrNull { it.name == name } }
        val format = file["tyreFormat"]?.let { name -> TyreFormat.entries.firstOrNull { it.name == name } }
        val previous = state().tyres
        update {
            TyreStatus(
                result = result, checkedAt = file["tyreCheckedAt"]?.toLongOrNull(), format = format, rawReply = file["tyreRawReply"],
                wheels = file["tyreWheels"]?.let(::readWheels).orEmpty(),
                readAt = file["tyreReadAt"]?.toLongOrNull()?.let { now() - (wall() - it).coerceAtLeast(0) },
                frontLabel = file["tyreFrontLabel"]?.toDoubleOrNull(), rearLabel = file["tyreRearLabel"]?.toDoubleOrNull(),
                confirmed = file["tyreConfirmed"] == "true",
                steps = previous.steps, lastCheck = previous.lastCheck,
            )
        }
        // Without a VIN, a saved "no" could belong to another car.
        checkNeeded = result == null || result.checkAgain || format == null && result.panel || (!carKnown && !result.panel)
        // If the link broke more than once during these requests, they may be the reason. Then only on demand.
        if (linksLost >= 2) checkNeeded = false
        dueAt = if (checkNeeded || result?.panel == true) now() + START_AFTER_MS else Long.MAX_VALUE
    }

    fun linkLost() {
        if (working) linksLost++
        working = false
        firstHalf = null
        onDemand = false
        dueAt = Long.MAX_VALUE
        update { it.copy(checking = false, current = false) }
    }

    fun checkNow() {
        if (state().tyres.checking && onDemand) return
        onDemand = true
        firstHalf = null
        checkNeeded = true
        dueAt = now()
        update { it.copy(checking = true, steps = emptyList(), lastCheck = null) }
    }

    /** When [work] should be called. Without an answering car, only a check that the user asked for makes sense. */
    fun dueAt(): Long = if (onDemand || (state().carAnswering && !state().paused)) dueAt else Long.MAX_VALUE

    suspend fun work(elm: Elm327) {
        working = true
        if (checkNeeded) check(elm) else read(elm)
        working = false
    }

    private suspend fun ask(elm: Elm327, requests: List<String>): List<TyreStep> = elm.withEcu(EcuAddress.BODY) {
        requests.map { request ->
            val (exchange, reply) = elm.ask(request)
            TyreStep(request, exchange.lines, exchange.responseMs, Tyres.decode(request, reply))
        }
    }

    private suspend fun check(elm: Elm327) {
        val before = firstHalf
        update { it.copy(checking = true) }
        val steps = try {
            before.orEmpty() + ask(elm, if (before == null) TyreFormat.A.requests else TyreFormat.B.requests)
        } catch (e: EcuSetupException) {
            finish(null, before.orEmpty(), e.message.orEmpty())
            return
        }
        update { it.copy(steps = steps) }
        if (before == null && Tyres.needsFormatB(steps)) {
            firstHalf = steps
            dueAt = now() + BETWEEN_HALVES_MS
            return
        }
        val finding = Tyres.conclude(steps)
        finish(finding, steps, finding.result.label + ". " + finding.result.explanation)
    }

    private fun finish(finding: TyreFinding?, steps: List<TyreStep>, text: String) {
        firstHalf = null
        checkNeeded = false
        onDemand = false
        val known = state().tyres.result
        // A car that has shown pressures keeps its panel when it is only silent or asleep.
        val keep = finding == null || (known == TyreResult.SUPPORTED && finding.result.checkAgain)
        if (!keep) {
            val raw = if (finding!!.result == TyreResult.UNKNOWN_FORMAT) steps.joinToString("\n") { "${it.request}: ${it.lines.joinToString(" ")}" } else null
            val at = wall()
            val sameFormat = state().tyres.format.let { it == null || finding.format == null || it == finding.format }
            saved.update(
                mapOf(
                    "tyreResult" to finding.result.name, "tyreCheckedAt" to at.toString(), "tyreFormat" to finding.format?.name,
                    "tyreRawReply" to raw,
                ),
            )
            update { it.copy(result = finding.result, checkedAt = at, format = finding.format, rawReply = raw) }
            if (!sameFormat) setConfirmed(false)
        }
        if (finding?.result == TyreResult.SUPPORTED) store(finding.wheels)
        update { it.copy(checking = false, lastCheck = text) }
        plan()
    }

    private suspend fun read(elm: Elm327) {
        val format = state().tyres.format
        if (format == null) {
            dueAt = Long.MAX_VALUE
            return
        }
        try {
            Tyres.pressures(ask(elm, format.reading), format)?.let { wheels ->
                if (state().tyres.result != TyreResult.SUPPORTED) {
                    saved["tyreResult"] = TyreResult.SUPPORTED.name
                    update { it.copy(result = TyreResult.SUPPORTED) }
                }
                store(wheels)
            }
        } catch (e: EcuSetupException) {
            // The adapter refused, and the next try may work. The panel turns gray by itself.
        }
        plan()
    }

    private fun plan() {
        dueAt = when (state().tyres.result) {
            TyreResult.SUPPORTED -> now() + Tyres.readEveryMs
            TyreResult.WAITING -> now() + Tyres.retryWaitingMs
            else -> Long.MAX_VALUE
        }
    }

    /** Sensors only wake up when the wheels turn, so there is no point in asking a parked car again. */
    fun skipWhileParked() {
        val speed = state().readings[Pids.SPEED]?.takeIf { !it.isOld(now()) }?.value
        if (state().tyres.result == TyreResult.WAITING && !checkNeeded && dueAt <= now() && speed == 0.0) dueAt = now() + PARKED_RETRY_MS
    }

    private fun store(wheels: Map<Wheel, WheelReading>) {
        saved.update(mapOf("tyreReadAt" to wall().toString(), "tyreWheels" to writeWheels(wheels)))
        update { it.copy(wheels = wheels, readAt = now(), current = true) }
    }

    fun setLabels(front: Double?, rear: Double?) {
        saved.update(mapOf("tyreFrontLabel" to front?.toString(), "tyreRearLabel" to rear?.toString()))
        update { it.copy(frontLabel = front, rearLabel = rear) }
    }

    fun setConfirmed(confirmed: Boolean) {
        saved["tyreConfirmed"] = confirmed.toString()
        update { it.copy(confirmed = confirmed) }
    }

    companion object {
        /** Lets the live values appear first. */
        private const val START_AFTER_MS = 2_000L
        private const val BETWEEN_HALVES_MS = 1_000L
        private const val PARKED_RETRY_MS = 5_000L

        fun writeWheels(wheels: Map<Wheel, WheelReading>) =
            Wheel.entries.joinToString(";") { wheel -> wheels[wheel]?.let { "${it.bar ?: ""}/${it.state ?: ""}" } ?: "/" }

        fun readWheels(text: String): Map<Wheel, WheelReading> {
            val parts = text.split(";")
            if (parts.size != 4) return emptyMap()
            return Wheel.entries.associateWith { wheel ->
                val (bar, state) = parts[wheel.ordinal].split("/", limit = 2).let { it[0] to it.getOrElse(1) { "" } }
                WheelReading(bar.toDoubleOrNull(), WheelState.entries.firstOrNull { it.name == state })
            }
        }
    }
}
