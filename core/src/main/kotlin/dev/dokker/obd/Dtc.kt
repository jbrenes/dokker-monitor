package dev.dokker.obd

/** A fault code, such as P0299, and the computer that reported it. */
data class Dtc(val code: String, val ecu: String) {
    val description: String? get() = descriptions[code]

    companion object {
        private val descriptions: Map<String, String> by lazy {
            resourceRows("/dtcs.csv", 2).associate { it[0] to it[1] }
        }

        fun decode(high: Int, low: Int): String =
            "PCBU"[high shr 6].toString() + ((high shr 4) and 0x03) + "%X%02X".format(high and 0x0F, low)
    }
}

/** A null list means the car did not answer that question, which is not the same as "no faults". */
data class FaultReport(
    val stored: List<Dtc>?,
    val pending: List<Dtc>?,
    val engineLightOn: Boolean?,
)
