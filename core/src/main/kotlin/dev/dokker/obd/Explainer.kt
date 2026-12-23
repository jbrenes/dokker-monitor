package dev.dokker.obd

/** Puts raw commands and replies into plain words for the debug screen. */
object Explainer {
    private val refusals: Map<Int, String> by lazy {
        resourceRows("/refusals.csv", 2).associate { it[0].toInt(16) to it[1] }
    }
    private val commands: Map<String, String> by lazy {
        resourceRows("/commands.csv", 2).associate { it[0] to it[1] }
    }

    fun refusal(code: Int): String = refusals[code] ?: "Refused with code %02X".format(code)

    fun isCarRequest(command: String) = !command.startsWith("AT")

    fun protocol(id: String): String? = when (id.trim().removePrefix("A")) {
        "6" -> "CAN 11-bit, 500 kbit/s"
        "7" -> "CAN 29-bit, 500 kbit/s"
        "8" -> "CAN 11-bit, 250 kbit/s"
        "9" -> "CAN 29-bit, 250 kbit/s"
        else -> null
    }

    fun command(command: String): String {
        commands[command]?.let { return it }
        return when {
            command.startsWith("ATSH") -> "Adapter: ask only the ECU at ${command.drop(4)}"
            command.startsWith("ATCRA") -> "Adapter: accept replies only from ${command.drop(5)}"
            command.startsWith("ATFCSH") -> "Adapter: tell ${command.drop(6)} to go ahead with long replies"
            command.startsWith("AT") -> "Adapter setting"
            command.startsWith("01") && command.length == 4 -> {
                val pid = command.drop(2).toInt(16)
                "Ask for " + (Pids.definitions[pid]?.name?.lowercase() ?: if (Pids.isSupportMask(pid)) "the list of supported values" else "value ${command.drop(2)}")
            }
            command == "2171" -> "Ask whether the car has wheel sensors"
            command == "2174" || command in TyreFormat.B.requests -> "Ask for tyre pressure"
            command.startsWith("22") -> "Ask for Renault value ${command.drop(2)}" + (RenaultValues.find(command.drop(2))?.let { ": ${it.name.lowercase()}" } ?: "")
            else -> "Ask the car"
        }
    }

    /** One explanation per line of the reply. The last line of a long reply carries the decoded result. */
    fun lines(command: String, lines: List<String>, headerDigits: Int): List<String> {
        val meaning = reply(command, lines, headerDigits)
        if (!isCarRequest(command)) return lines.map { if (it == "OK") "Done" else meaning }
        val frames = lines.map { ReplyParser.frame(it, headerDigits) }
        if (lines.size == 1 || frames.any { it == null }) return lines.map { meaning }
        return lines.mapIndexed { i, _ ->
            val (ecu, bytes) = frames[i]!!
            when (bytes[0] shr 4) {
                0 -> reply(command, listOf(lines[i]), headerDigits)
                1 -> "$ecu: first piece of a long reply"
                else -> if (frames.drop(i + 1).none { it!!.first == ecu }) {
                    reply(command, lines.filterIndexed { n, _ -> frames[n]!!.first == ecu }, headerDigits)
                } else "$ecu: next piece"
            }
        }
    }

    fun reply(command: String, lines: List<String>, headerDigits: Int): String {
        if (!isCarRequest(command)) return adapterReply(command, lines)
        return when (val reply = ReplyParser.parse(lines, headerDigits)) {
            is Reply.Data -> reply.messages.joinToString("\n") { "${it.ecu}: ${message(it)}" }
            is Reply.Refused -> "${reply.ecu}: ${refusal(reply.code)}"
            Reply.NoData -> "Nothing answered in time"
            is Reply.BusError -> "The adapter could not use the car's bus"
            is Reply.Garbled -> "Damaged or incomplete reply"
        }
    }

    private fun adapterReply(command: String, lines: List<String>): String {
        val text = lines.lastOrNull { it.isNotBlank() } ?: return "No text"
        return when {
            text == "?" -> "The adapter does not know this command"
            command == "ATDPN" -> "Protocol: " + (protocol(text) ?: if (text.removePrefix("A") == "0") "not chosen yet" else "number $text")
            command == "ATRV" -> "Socket voltage: $text"
            command == "ATI" || command == "ATZ" -> "Adapter: $text"
            else -> text
        }
    }

    fun message(message: EcuMessage): String {
        val d = message.data
        // The whole reply tells more than its first bytes, so this only covers complete ones.
        if (message.ecu == EcuAddress.BODY.reply && d.size > 2) tyreRequest(d)?.let { return Tyres.meaning(Tyres.decode(it, d)) }
        return when (d[0]) {
            0x41 -> liveValue(d)
            0x43 -> "stored faults: " + codes(d)
            0x47 -> "pending faults: " + codes(d)
            0x49 -> if (d.size > 3 && d[1] == 2) "VIN " + d.drop(3).filter { it in 0x20..0x7E }.map { it.toChar() }.joinToString("") else "vehicle information"
            0x61 -> "Renault block %02X, ".format(d.getOrElse(1) { 0 }) + "${d.size - 2} bytes"
            0x62 -> renault(message)
            0x7F -> refusal(d.getOrElse(2) { 0 })
            else -> "${d.size} bytes"
        }
    }

    private fun tyreRequest(d: IntArray): String? = when {
        d[0] == 0x61 -> "21%02X".format(d[1])
        d[0] == 0x62 -> "22%02X%02X".format(d[1], d[2])
        else -> null
    }?.takeIf { request -> TyreFormat.entries.any { request in it.requests } }

    private fun renault(message: EcuMessage): String {
        val d = message.data
        if (d.size < 3) return "too short"
        val id = "%02X%02X".format(d[1], d[2])
        val known = RenaultValues.find(id, message.ecu) ?: return "Renault value $id, not decoded"
        return "${known.name}: ${known.text(d.copyOfRange(3, d.size))} (unconfirmed)"
    }

    private fun liveValue(d: IntArray): String {
        if (d.size < 3) return "too short"
        val data = d.copyOfRange(2, d.size)
        if (Pids.isSupportMask(d[1])) {
            val pids = Pids.maskBits(d[1], data)
            return "supports ${pids.size} values: " + pids.joinToString(" ") { "%02X".format(it) }
        }
        if (d[1] == 0x01) return "engine light ${if (data[0] and 0x80 != 0) "on" else "off"}, ${data[0] and 0x7F} stored faults"
        val definition = Pids.definitions[d[1]] ?: return "value %02X, not decoded".format(d[1])
        val value = definition.decode(data) ?: return "too short"
        return "${definition.format(value)} ${definition.unit}".trim()
    }

    private fun codes(d: IntArray): String =
        Dtc.decodeAll(d).ifEmpty { listOf("none") }.joinToString()
}
