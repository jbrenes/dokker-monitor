package dev.dokker.obd

import java.util.Locale

/** A Renault value (service 22) from the known list. [ecu] is the address it is asked on. */
data class RenaultValue(
    val ecu: EcuAddress,
    val id: String,
    val name: String,
    /** Position of the first byte used, counted after the identifier. */
    val first: Int,
    val bytes: Int,
    val mul: Double,
    val div: Double,
    val offset: Double,
    val unit: String,
    val decimals: Int,
) {
    val key: String get() = "${ecu.request}:$id"

    /** True when only the raw bytes can be shown, because the meaning of the bits is unclear. */
    val rawOnly: Boolean get() = mul == 0.0

    fun decode(data: IntArray): Double? {
        if (rawOnly || data.size < first + bytes) return null
        val raw = data.slice(first until first + bytes).fold(0) { acc, byte -> acc * 256 + byte }
        return raw * mul / div + offset
    }

    fun text(data: IntArray): String {
        val value = decode(data) ?: return "raw " + data.joinToString(" ") { "%02X".format(it) }
        return String.format(Locale.ROOT, "%.${decimals}f %s", value, unit).trim()
    }
}

object RenaultValues {
    const val FUEL_LEVEL = "743:2201"

    val all: List<RenaultValue> by lazy {
        resourceRows("/renault.csv", 10).map { c ->
            RenaultValue(
                ecu = EcuAddress.entries.first { it.request == c[0] }, id = c[1], name = c[2],
                first = c[3].toInt(), bytes = c[4].toInt(), mul = c[5].toDouble(), div = c[6].toDouble(),
                offset = c[7].toDouble(), unit = c[8], decimals = c[9].toInt(),
            )
        }
    }

    /** [ecu] may be a request or a reply address. */
    fun find(id: String, ecu: String? = null): RenaultValue? =
        all.firstOrNull { it.id == id && (ecu == null || ecu == it.ecu.request || ecu == it.ecu.reply) }
}
