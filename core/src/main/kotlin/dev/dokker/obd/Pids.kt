package dev.dokker.obd

import java.util.Locale

enum class Rate(val intervalMs: Long) { FAST(250), NORMAL(2_000), SLOW(15_000) }

data class PidDefinition(
    val pid: Int,
    val name: String,
    val bytes: Int,
    val mul: Double,
    val div: Double,
    val offset: Double,
    val unit: String,
    val decimals: Int,
    val min: Double,
    val max: Double,
    val rate: Rate,
) {
    /** [data] holds the bytes after the "41 PID" prefix. Null if the reply is too short. */
    fun decode(data: IntArray): Double? {
        if (data.size < bytes) return null
        val raw = data.take(bytes).fold(0) { acc, byte -> acc * 256 + byte }
        return raw * mul / div + offset
    }

    fun format(value: Double): String {
        val text = String.format(Locale.ROOT, "%.${decimals}f", value)
        return if (text.trimStart('-').all { it == '0' || it == '.' }) text.trimStart('-') else text
    }
}

object Pids {
    const val LOAD = 0x04
    const val COOLANT = 0x05
    const val INTAKE_PRESSURE = 0x0B
    const val RPM = 0x0C
    const val SPEED = 0x0D

    val definitions: Map<Int, PidDefinition> by lazy {
        resourceRows("/pids.csv", 11).map { c ->
            PidDefinition(
                pid = c[0].toInt(16), name = c[1], bytes = c[2].toInt(),
                mul = c[3].toDouble(), div = c[4].toDouble(), offset = c[5].toDouble(),
                unit = c[6], decimals = c[7].toInt(), min = c[8].toDouble(), max = c[9].toDouble(),
                rate = Rate.valueOf(c[10].uppercase()),
            )
        }.associateBy { it.pid }
    }

    /** The PIDs marked in the four data bytes of a "which values exist" answer. */
    fun maskBits(block: Int, data: IntArray): List<Int> =
        (0 until minOf(32, data.size * 8)).filter { data[it / 8] and (0x80 shr (it % 8)) != 0 }.map { block + it + 1 }

    /** PIDs that only say which other PIDs exist. */
    fun isSupportMask(pid: Int) = pid % 0x20 == 0
}

internal fun resourceRows(path: String, columns: Int): List<List<String>> =
    Pids::class.java.getResourceAsStream(path)!!.bufferedReader(Charsets.UTF_8).useLines { lines ->
        lines.filter { it.isNotBlank() && !it.startsWith("#") }
            .map { line -> line.split(",", limit = columns).also { require(it.size == columns) { "Bad row: $line" } } }
            .toList()
    }
