package dev.dokker.obd

/** One complete message from one car computer, with the CAN framing removed. */
class EcuMessage(val ecu: String, val data: IntArray) {
    val hex: String get() = data.joinToString("") { "%02X".format(it) }
    override fun toString() = "$ecu:$hex"
}

sealed interface Reply {
    data class Data(val messages: List<EcuMessage>) : Reply
    /** A computer answered, but refused the request. */
    data class Refused(val ecu: String, val service: Int, val code: Int) : Reply {
        /** The computer needs more time. The real answer comes later. */
        val wait: Boolean get() = code == 0x78
    }
    /** Nobody answered this request. Usually the value is not supported. */
    data object NoData : Reply
    /** The adapter could not talk on the car's bus. */
    data class BusError(val text: String) : Reply
    /** The reply was damaged or not understood. */
    data class Garbled(val text: String) : Reply
}

/** Turns ELM327 text (headers on, CAN) into messages, joining multi-frame ISO-TP replies. */
object ReplyParser {
    private val busErrors = listOf("UNABLE TO CONNECT", "CAN ERROR", "BUS ERROR", "BUS INIT", "BUS BUSY", "FB ERROR")

    /** Splits a line into the sender and its bytes, or returns null if it is not a CAN frame. */
    fun frame(raw: String, headerDigits: Int): Pair<String, IntArray>? {
        val hex = raw.trim().uppercase().replace(" ", "")
        val payload = hex.drop(headerDigits)
        if (payload.length !in 2..16 || payload.length % 2 != 0 || !hex.all { it in "0123456789ABCDEF" }) return null
        return hex.take(headerDigits) to payload.chunked(2).map { it.toInt(16) }.toIntArray()
    }

    fun parse(lines: List<String>, headerDigits: Int): Reply {
        val frames = LinkedHashMap<String, MutableList<IntArray>>()
        var problem: String? = null
        var noData = false
        for (raw in lines) {
            val line = raw.trim().uppercase()
            if (line.isEmpty() || line.startsWith("SEARCHING")) continue
            busErrors.firstOrNull { it in line }?.let { return Reply.BusError(line) }
            if ("NO DATA" in line) {
                noData = true
                continue
            }
            val frame = frame(line, headerDigits)
            if (frame == null) problem = line else frames.getOrPut(frame.first) { mutableListOf() }.add(frame.second)
        }
        val all = frames.flatMap { (ecu, list) -> assemble(list).map { EcuMessage(ecu, it) } }.filter { it.data.isNotEmpty() }
        val (refusals, messages) = all.partition { it.data[0] == 0x7F }
        val refused = refusals.filter { it.data.size >= 3 }.map { Reply.Refused(it.ecu, it.data[1], it.data[2]) }
        return when {
            messages.isNotEmpty() -> Reply.Data(messages)
            problem != null -> Reply.Garbled(problem)
            refused.isNotEmpty() -> refused.firstOrNull { !it.wait } ?: refused.first()
            noData || frames.isEmpty() -> Reply.NoData
            else -> Reply.Garbled("incomplete reply")
        }
    }

    /** Joins the frames of one computer. A message with a missing frame is dropped, never guessed. */
    private fun assemble(frames: List<IntArray>): List<IntArray> {
        val done = mutableListOf<IntArray>()
        var pending = mutableListOf<Int>()
        var expected = 0
        var nextSequence = 0
        for (frame in frames) {
            when (frame[0] shr 4) {
                0 -> {
                    val length = frame[0] and 0x0F
                    if (length in 1..(frame.size - 1)) done += frame.copyOfRange(1, 1 + length)
                }
                1 -> if (frame.size == 8) {
                    expected = ((frame[0] and 0x0F) shl 8) or frame[1]
                    pending = frame.drop(2).toMutableList()
                    nextSequence = 1
                }
                2 -> if (expected > 0) {
                    if (frame[0] and 0x0F != nextSequence) {
                        expected = 0
                    } else {
                        pending += frame.drop(1)
                        nextSequence = (nextSequence + 1) and 0x0F
                        if (pending.size >= expected) {
                            done += pending.take(expected).toIntArray()
                            expected = 0
                        }
                    }
                }
            }
        }
        return done
    }
}
