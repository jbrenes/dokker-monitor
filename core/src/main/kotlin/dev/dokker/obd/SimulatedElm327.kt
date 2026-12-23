package dev.dokker.obd

import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/** What the simulated car does. Each one has its own VIN, so saved results never mix. */
enum class SimScenario(val label: String) {
    NORMAL("Normal drive"),
    PARKED("Parked, ignition on, engine off"),
    COOLANT_HIGH("Coolant above usual"),
    COOLANT_HOT("Coolant too hot"),
    CAR_STOPS("Car stops answering"),
    TYRE_LOW("One tyre low"),
    TYRE_FLAT("One tyre flat"),
    TYRE_HIGH("One tyre over-inflated"),
    TYRE_MISSING("One wheel without a reading"),
    TYRE_WAITING("Wheel sensors asleep"),
    TYRE_OTHER_FORMAT("Tyres in the newer format"),
    TYRE_NOT_FITTED("No wheel sensors"),
    TYRE_REFUSED("Tyre requests not available"),
    TYRE_BLOCKED("Tyre requests blocked for now"),
    TYRE_SILENT("Body computer silent"),
    TYRE_MALFORMED("Tyre reply not understood");

    /** Not a real vehicle number. */
    val vin: String get() = "UU1SAMPLE000000%02d".format(ordinal)
}

/**
 * A pretend adapter plugged into a pretend Dokker on a repeating drive. It answers the same text
 * commands as a real ELM327, so the rest of the app cannot tell the difference.
 *
 * The set of supported values copies a published scan of a 2015 Dacia Lodgy 1.5 dCi. The numbers
 * and fault codes are invented. They say nothing about a real car.
 */
class SimulatedElm327(
    private val latencyMs: Long = 45,
    private val scenario: SimScenario = SimScenario.NORMAL,
    private val now: () -> Long = { System.nanoTime() / 1_000_000 },
) : ObdTransport {
    private val channel = Channel<String>(Channel.UNLIMITED)
    override val incoming get() = channel

    private val startedAt = now()
    private var echo = true
    private var headers = false
    private var spaces = true
    private var lineFeeds = true
    private var target = EcuAddress.EVERYONE
    private var acceptOnly: String? = null
    private var flowHeader: String? = null
    private var flowData: String? = null
    private var ownFlowControl = false

    /** Set to false to act like a car with the ignition off. */
    var ignitionOn = true

    // Ways for tests to disturb the conversation.
    /** The adapter answers "?" to these. */
    val refusedCommands = mutableSetOf<String>()
    /** Replaces the socket voltage. */
    var voltage: Double? = null
    /** Replaces the vehicle speed. */
    var speed: Double? = null
    /** Request addresses that stay silent. */
    val silent = mutableSetOf<String>()
    /** Replaces one ECU's answer. An empty list is silence, null keeps the normal answer. */
    var intercept: (address: String, request: String) -> List<Int>? = { _, _ -> null }

    /** True when the adapter asks everyone and accepts every reply, as normal polling needs. */
    val restored: Boolean get() = target == EcuAddress.EVERYONE && acceptOnly == null && !ownFlowControl

    override suspend fun connect() = delay(latencyMs * 4)

    override suspend fun close() {
        channel.close()
    }

    override suspend fun write(text: String) {
        val command = text.trim().uppercase().replace(" ", "")
        delay(latencyMs)
        val lines = when {
            command in refusedCommands -> listOf("?")
            command.startsWith("AT") -> adapterReply(command.drop(2))
            else -> carReply(command)
        }
        // The adapter waits a little longer before it gives up on a reply.
        if (lines == NO_DATA) delay(latencyMs * 3)
        val end = if (lineFeeds) "\r\n" else "\r"
        val output = (if (echo) command + end else "") + lines.joinToString("") { it + end } + end + ">"
        if (command == "ATE0") echo = false
        // Real links split text anywhere, so the simulator does too.
        output.chunked(7).forEach { channel.trySend(it) }
    }

    private fun adapterReply(command: String): List<String> {
        when {
            command == "Z" -> {
                echo = true; headers = false; spaces = true; lineFeeds = true
                target = EcuAddress.EVERYONE; acceptOnly = null
                flowHeader = null; flowData = null; ownFlowControl = false
                return listOf("", "ELM327 v1.5 (simulated)")
            }
            command == "I" -> return listOf("ELM327 v1.5 (simulated)")
            command == "DPN" -> return listOf("6")
            command == "RV" -> return listOf("%.1fV".format(java.util.Locale.ROOT, voltage ?: if (ignitionOn && scenario != SimScenario.PARKED) 14.2 else 12.4))
            command == "E0" -> Unit
            command == "L0" -> lineFeeds = false
            command == "S0" -> spaces = false
            command == "H1" -> headers = true
            command == "SP0" || command == "SP6" -> Unit
            command.startsWith("SH") -> target = command.drop(2)
            command == "CRA" -> acceptOnly = null
            command.startsWith("CRA") -> acceptOnly = command.drop(3)
            command.startsWith("FCSH") -> flowHeader = command.drop(4)
            command.startsWith("FCSD") -> flowData = command.drop(4)
            command == "FCSM0" -> ownFlowControl = false
            // Same as the real chip: mode 1 is an error until the address and data are set.
            command == "FCSM1" -> if (flowHeader == null || flowData == null) return listOf("?") else ownFlowControl = true
            else -> return listOf("?")
        }
        return listOf("OK")
    }

    private fun carReply(command: String): List<String> {
        if (command.length % 2 != 0 || !command.all { it in "0123456789ABCDEF" }) return listOf("?")
        val stopped = scenario == SimScenario.CAR_STOPS && seconds() > STOPS_AFTER_S
        val address = if (target == EcuAddress.EVERYONE) EcuAddress.ENGINE.request else target
        if (!ignitionOn || stopped || address in silent) return NO_DATA
        val request = command.chunked(2).map { it.toInt(16) }
        val data = intercept(address, command) ?: when (address) {
            EcuAddress.ENGINE.request -> engine(request)
            EcuAddress.FUEL_LEVEL.request -> renault(EcuAddress.FUEL_LEVEL, request)
            EcuAddress.BODY.request -> bodyComputer(command)
            else -> null
        }
        if (data.isNullOrEmpty()) return NO_DATA
        val from = EcuAddress.entries.first { it.request == address }.reply
        // Without a filter, the adapter only listens to the standard replies, 7E8 to 7EF.
        if (if (acceptOnly == null) !from.startsWith("7E") else acceptOnly != from) return NO_DATA
        val frames = frames(data)
        val goAhead = if (ownFlowControl) flowHeader == address && flowData == "300000" else from.startsWith("7E")
        return (if (goAhead) frames else frames.take(1)).map { render(from, it) }
    }

    private fun engine(request: List<Int>): List<Int>? = when (request[0]) {
        0x01 -> request.getOrNull(1)?.let { pid -> liveData(pid)?.let { listOf(0x41, pid) + it } }
        0x03 -> listOf(0x43, 1, 0x04, 0x01) // P0401
        0x07 -> listOf(0x47, 1, 0x02, 0x99) // P0299
        0x09 -> if (request.getOrNull(1) == 0x02) listOf(0x49, 0x02, 0x01) + scenario.vin.map { it.code } else null
        0x22 -> renault(EcuAddress.ENGINE, request)
        else -> null
    }

    private val askedToWait = mutableSetOf<Int>()

    private fun renault(ecu: EcuAddress, request: List<Int>): List<Int> {
        if (request[0] != 0x22 || request.size != 3) return listOf(0x7F, request[0], 0x11)
        val id = request[1] * 256 + request[2]
        val car = drive(seconds())
        fun kelvin(celsius: Double) = word((celsius + 273) * 10)
        val data: List<Int>? = if (ecu == EcuAddress.ENGINE) when (id) {
            0x2001 -> kelvin(car.coolant)
            0x2003 -> word(car.rpm)
            0x2008 -> kelvin(38.0)
            0x2100 -> List(12) { it * 3 }
            0x222F -> listOf(if (seconds() % 10 < 2) 0x80 else 0x00)
            0x2432 -> kelvin(240 + car.load)
            0x2488 -> word(5400 + seconds())
            0x2542 -> word(32768 + car.load / 4)
            0x2010 -> return listOf(0x7F, 0x22, 0x33)
            0x2020 -> return listOf(0x7F, 0x22, 0x22)
            0x2030 -> if (askedToWait.add(id)) return listOf(0x7F, 0x22, 0x78) else listOf(0x55)
            else -> null
        } else when (id) {
            0x200C -> listOf(0, 0, 19 + 40)
            0x2201 -> word(3100.0) // Hundredths of a litre.
            0x2202 -> word(1843.0)
            else -> null
        }
        return if (data == null) listOf(0x7F, 0x22, 0x31) else listOf(0x62, request[1], request[2]) + data
    }

    private class Tyre(val bar: Double?, val state: Int)

    /** Front left, front right, rear left, rear right. */
    private fun tyres(): List<Tyre> {
        fun usual(wheel: Int) = Tyre(if (wheel < 2) 2.31 else 2.5, 0)
        return List(4) { wheel ->
            when {
                scenario == SimScenario.TYRE_WAITING && seconds() < SENSORS_WAKE_S -> Tyre(null, 1)
                scenario == SimScenario.TYRE_MISSING && wheel == 3 -> Tyre(null, 1)
                scenario == SimScenario.TYRE_LOW && wheel == 3 -> Tyre(1.8, 6)
                scenario == SimScenario.TYRE_FLAT && wheel == 1 -> Tyre(0.4, 4)
                scenario == SimScenario.TYRE_HIGH && wheel == 0 -> Tyre(3.1, 2)
                else -> usual(wheel)
            }
        }
    }

    private fun bodyComputer(command: String): List<Int>? {
        val refusal = { code: Int -> listOf(0x7F, command.take(2).toInt(16), code) }
        when (scenario) {
            SimScenario.TYRE_SILENT -> return null
            SimScenario.TYRE_REFUSED -> return refusal(if (command.startsWith("21")) 0x11 else 0x31)
            SimScenario.TYRE_BLOCKED -> return refusal(if (command.startsWith("21")) 0x7F else 0x33)
            SimScenario.TYRE_MALFORMED -> return listOf(0x61, 0x74, 0x01)
            else -> Unit
        }
        val otherFormat = scenario == SimScenario.TYRE_OTHER_FORMAT
        val fitted = scenario != SimScenario.TYRE_NOT_FITTED
        return when {
            command == "2171" && !otherFormat -> listOf(0x61, 0x71, if (fitted) 0x80 else 0x00) + List(12) { if (fitted) 0x10 + it else 0 }
            command == "2174" && !otherFormat && fitted -> {
                // This format lists the wheels backwards: rear right, rear left, front right, front left.
                val wheels = tyres().reversed()
                listOf(0x61, 0x74) + List(7) { 0 } + wheels.map { it.state shl 5 } + 0 +
                    wheels.map { it.bar?.let { bar -> (bar * 1000 / 13.725).roundToInt() } ?: 0xFF } + List(4) { 0 }
            }
            command.startsWith("22630") && otherFormat ->
                listOf(0x62, 0x63, command.last().digitToInt()) + word(tyres()[command.last().digitToInt()].bar!! * 1000 / 7.5)
            command.startsWith("22631") && otherFormat -> listOf(0x62, 0x63, 0x10 + command.last().digitToInt(), 48)
            else -> refusal(if (command.startsWith("21")) 0x12 else 0x31)
        }
    }

    /** Splits a reply into CAN frames in the same way as a car (ISO-TP). */
    private fun frames(data: List<Int>): List<List<Int>> {
        if (data.size <= 7) return listOf(pad(listOf(data.size) + data))
        val first = listOf(0x10 or (data.size shr 8), data.size and 0xFF) + data.take(6)
        return listOf(first) + data.drop(6).chunked(7).mapIndexed { i, part -> pad(listOf(0x20 or ((i + 1) and 0x0F)) + part) }
    }

    private fun pad(frame: List<Int>) = frame + List(8 - frame.size) { 0xAA }

    private fun render(from: String, frame: List<Int>): String {
        val parts = (if (headers) listOf(from) else emptyList()) + frame.map { "%02X".format(it) }
        return parts.joinToString(if (spaces) " " else "")
    }

    private fun seconds() = (now() - startedAt) / 1000.0

    private fun liveData(pid: Int): List<Int>? {
        if (pid != 0 && pid !in SUPPORTED) return null
        val car = drive(seconds())
        return when (pid) {
            0x00, 0x20 -> mask(pid)
            0x01 -> listOf(0x81, 0x00, 0x00, 0x00) // Engine light on, one stored code.
            0x04 -> byte(car.load * 2.55)
            0x05 -> byte(car.coolant + 40)
            0x0B -> byte(car.intakePressure)
            0x0C -> word(car.rpm * 4)
            0x0D -> byte(speed ?: car.speed)
            0x0F -> byte(24.0 + 40)
            0x10 -> word(car.airFlow * 100)
            0x11 -> byte(car.load * 2.0)
            0x21 -> word(12.0)
            0x23 -> word(car.railBar * 10)
            0x31 -> word(1843.0)
            else -> null
        }
    }

    private fun mask(block: Int): List<Int> {
        val bytes = IntArray(4)
        for (pid in SUPPORTED) {
            val bit = pid - block - 1
            if (bit in 0..31) bytes[bit / 8] = bytes[bit / 8] or (0x80 shr (bit % 8))
        }
        return bytes.toList()
    }

    private fun byte(value: Double) = listOf(value.roundToInt().coerceIn(0, 255))
    private fun word(value: Double) = value.roundToInt().coerceIn(0, 65535).let { listOf(it shr 8, it and 0xFF) }

    private class Car(
        val rpm: Double, val speed: Double, val load: Double, val coolant: Double,
        val intakePressure: Double, val airFlow: Double, val railBar: Double,
    )

    /** A 90-second loop: idle, accelerate, cruise, slow down. The engine warms up once. */
    private fun drive(seconds: Double): Car {
        if (scenario == SimScenario.PARKED) return Car(0.0, 0.0, 0.0, 41.0, 98.0, 0.0, 0.0)
        val t = seconds % 90
        val speed = when {
            t < 8 -> 0.0
            t < 38 -> 90 * (1 - exp(-(t - 8) / 12)) / (1 - exp(-30.0 / 12))
            t < 70 -> 90 + 3 * sin((t - 38) / 4)
            t < 86 -> max(0.0, 90 * (1 - (t - 70) / 16))
            else -> 0.0
        }
        val accelerating = t in 8.0..38.0
        val load = when {
            speed < 1 -> 18.0
            accelerating -> 88 - (t - 8) * 1.3
            t < 70 -> 38 + 6 * sin(t / 3)
            else -> 5.0
        }
        val rpmPerKmh = when {
            speed < 18 -> 125.0
            speed < 35 -> 66.0
            speed < 55 -> 43.0
            speed < 75 -> 32.0
            else -> 24.0
        }
        val rpm = max(820 + 12 * sin(seconds * 2), speed * rpmPerKmh)
        val boost = min(1.0, max(0.0, rpm - 1000) / 900) * load / 100 * 130
        val intakePressure = 100 + boost
        return Car(
            rpm = rpm,
            speed = speed,
            load = load,
            coolant = when (scenario) {
                SimScenario.COOLANT_HIGH -> min(106.0, 92 + seconds)
                SimScenario.COOLANT_HOT -> min(114.0, 92 + seconds)
                else -> 90 - 55 * exp(-seconds / 60)
            },
            intakePressure = intakePressure,
            // Air taken in by a 1.46-litre four-stroke at about 85% filling.
            airFlow = 1.461 / 2 * rpm / 60 * 0.85 * 1.2 * intakePressure / 100,
            railBar = 260 + (rpm - 800) * 0.35 + load * 5,
        )
    }

    companion object {
        val VIN = SimScenario.NORMAL.vin
        const val STOPS_AFTER_S = 20
        const val SENSORS_WAKE_S = 150
        private val NO_DATA = listOf("NO DATA")
        private val SUPPORTED = sortedSetOf(0x01, 0x04, 0x05, 0x0B, 0x0C, 0x0D, 0x0F, 0x10, 0x11, 0x20, 0x21, 0x23, 0x31)
    }
}
