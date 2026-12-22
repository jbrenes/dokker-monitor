package dev.dokker.obd

/** Standard OBD2 questions, asked through an [Elm327]. */
class ObdReader(private val elm: Elm327) {

    /** Asks the car which service 01 values it has. The key is the computer's CAN ID. */
    suspend fun supportedPids(): Map<String, Set<Int>> {
        val found = sortedMapOf<String, MutableSet<Int>>()
        var block = 0x00
        while (block <= 0xE0) {
            val reply = elm.query("01%02X".format(block)) as? Reply.Data ?: break
            var more = false
            for (message in reply.messages) {
                val d = message.data
                if (d.size < 6 || d[0] != 0x41 || d[1] != block) continue
                val pids = found.getOrPut(message.ecu) { sortedSetOf() }
                for (bit in 0 until 32) {
                    if (d[2 + bit / 8] and (0x80 shr (bit % 8)) != 0) pids += block + bit + 1
                }
                if (block + 0x20 in pids) more = true
            }
            if (!more) break
            block += 0x20
        }
        return found
    }

    suspend fun read(definition: PidDefinition): Double? =
        raw(definition.pid)?.let(definition::decode)

    private suspend fun raw(pid: Int): IntArray? {
        val reply = elm.query("01%02X".format(pid)) as? Reply.Data ?: return null
        val matching = reply.messages.filter { it.data.size > 2 && it.data[0] == 0x41 && it.data[1] == pid }
        // If several computers answer, the engine's (7E8) is the one we want.
        val chosen = matching.firstOrNull { it.ecu == ENGINE_ECU } ?: matching.firstOrNull()
        return chosen?.data?.let { it.copyOfRange(2, it.size) }
    }

    suspend fun vin(): String? {
        val reply = elm.query("0902") as? Reply.Data ?: return null
        return reply.messages.firstOrNull { it.data.size > 3 && it.data[0] == 0x49 && it.data[1] == 0x02 }
            ?.data?.drop(3)?.filter { it in 0x20..0x7E }
            ?.joinToString("") { it.toChar().toString() }
            ?.trim()?.ifEmpty { null }
    }

    suspend fun faults(): FaultReport {
        val status = raw(0x01)
        return FaultReport(
            stored = codes("03", 0x43),
            pending = codes("07", 0x47),
            engineLightOn = status?.let { it[0] and 0x80 != 0 },
        )
    }

    private suspend fun codes(service: String, answer: Int): List<Dtc>? {
        val reply = elm.query(service) as? Reply.Data ?: return null
        val messages = reply.messages.filter { it.data[0] == answer }
        if (messages.isEmpty()) return null
        return messages.flatMap { message ->
            // On CAN: answer byte, number of codes, then two bytes for each code.
            message.data.drop(2).chunked(2)
                .filter { it.size == 2 && (it[0] != 0 || it[1] != 0) }
                .map { Dtc(Dtc.decode(it[0], it[1]), message.ecu) }
        }.distinct()
    }

    private companion object {
        const val ENGINE_ECU = "7E8"
    }
}
