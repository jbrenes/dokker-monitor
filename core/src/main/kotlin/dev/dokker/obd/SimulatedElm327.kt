package dev.dokker.obd

import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * A pretend adapter plugged into a pretend Dokker on a repeating drive. It answers the same text
 * commands as a real ELM327, so the rest of the app cannot tell the difference.
 *
 * The set of supported values copies a published scan of a 2015 Dacia Lodgy 1.5 dCi. The numbers
 * and fault codes are invented. They say nothing about a real car.
 */
class SimulatedElm327(
    private val latencyMs: Long = 45,
    private val now: () -> Long = { System.nanoTime() / 1_000_000 },
) : ObdTransport {
    private val channel = Channel<String>(Channel.UNLIMITED)
    override val incoming get() = channel

    private val startedAt = now()
    private var echo = true
    private var headers = false
    private var spaces = true
    private var lineFeeds = true

    /** Set to false to act like a car with the ignition off. */
    var ignitionOn = true

    override suspend fun connect() = delay(latencyMs * 4)

    override suspend fun close() {
        channel.close()
    }

    override suspend fun write(text: String) {
        val command = text.trim().uppercase().replace(" ", "")
        delay(latencyMs)
        val lines = if (command.startsWith("AT")) adapterReply(command.drop(2)) else carReply(command)
        val end = if (lineFeeds) "\r\n" else "\r"
        val output = (if (echo) command + end else "") + lines.joinToString("") { it + end } + end + ">"
        if (command == "ATE0") echo = false
        // Real links split text anywhere, so the simulator does too.
        output.chunked(7).forEach { channel.trySend(it) }
    }

    private fun adapterReply(command: String): List<String> = when (command) {
        "Z" -> {
            echo = true; headers = false; spaces = true; lineFeeds = true
            listOf("", "ELM327 v1.5 (simulated)")
        }
        "I" -> listOf("ELM327 v1.5 (simulated)")
        "E0" -> listOf("OK")
        "L0" -> listOf("OK").also { lineFeeds = false }
        "S0" -> listOf("OK").also { spaces = false }
        "H1" -> listOf("OK").also { headers = true }
        "SP0", "SP6" -> listOf("OK")
        "DPN" -> listOf("6")
        "RV" -> listOf(if (ignitionOn) "14.2V" else "12.4V")
        else -> listOf("?")
    }

    private fun carReply(command: String): List<String> {
        if (command.length % 2 != 0 || !command.all { it in "0123456789ABCDEF" }) return listOf("?")
        if (!ignitionOn) return listOf("NO DATA")
        val request = command.chunked(2).map { it.toInt(16) }
        val data: List<Int> = when (request[0]) {
            0x01 -> request.getOrNull(1)?.let { pid -> liveData(pid)?.let { listOf(0x41, pid) + it } }
            0x03 -> listOf(0x43, 1, 0x04, 0x01) // P0401
            0x07 -> listOf(0x47, 1, 0x02, 0x99) // P0299
            0x09 -> if (request.getOrNull(1) == 0x02) listOf(0x49, 0x02, 0x01) + VIN.map { it.code } else null
            else -> null
        } ?: return listOf("NO DATA")
        return frames(data).map(::render)
    }

    /** Splits a reply into CAN frames in the same way as a car (ISO-TP). */
    private fun frames(data: List<Int>): List<List<Int>> {
        if (data.size <= 7) return listOf(pad(listOf(data.size) + data))
        val first = listOf(0x10 or (data.size shr 8), data.size and 0xFF) + data.take(6)
        return listOf(first) + data.drop(6).chunked(7).mapIndexed { i, part -> pad(listOf(0x20 or ((i + 1) and 0x0F)) + part) }
    }

    private fun pad(frame: List<Int>) = frame + List(8 - frame.size) { 0xAA }

    private fun render(frame: List<Int>): String {
        val parts = (if (headers) listOf("7E8") else emptyList()) + frame.map { "%02X".format(it) }
        return parts.joinToString(if (spaces) " " else "")
    }

    private fun liveData(pid: Int): List<Int>? {
        if (pid != 0 && pid !in SUPPORTED) return null
        val car = drive((now() - startedAt) / 1000.0)
        return when (pid) {
            0x00, 0x20 -> mask(pid)
            0x01 -> listOf(0x81, 0x00, 0x00, 0x00) // Engine light on, one stored code.
            0x04 -> byte(car.load * 2.55)
            0x05 -> byte(car.coolant + 40)
            0x0B -> byte(car.intakePressure)
            0x0C -> word(car.rpm * 4)
            0x0D -> byte(car.speed)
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
            coolant = 90 - 55 * exp(-seconds / 60),
            intakePressure = intakePressure,
            // Air taken in by a 1.46-litre four-stroke at about 85% filling.
            airFlow = 1.461 / 2 * rpm / 60 * 0.85 * 1.2 * intakePressure / 100,
            railBar = 260 + (rpm - 800) * 0.35 + load * 5,
        )
    }

    companion object {
        /** Not a real vehicle number. */
        const val VIN = "UU1SAMPLE00000000"
        private val SUPPORTED = sortedSetOf(0x01, 0x04, 0x05, 0x0B, 0x0C, 0x0D, 0x0F, 0x10, 0x11, 0x20, 0x21, 0x23, 0x31)
    }
}
