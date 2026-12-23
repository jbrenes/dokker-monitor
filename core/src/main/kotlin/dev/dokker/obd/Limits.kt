package dev.dokker.obd

import java.util.Locale

/** One row of limits.csv. */
data class Limit(
    val id: String,
    val group: String,
    val name: String,
    val source: String,
    val unit: String,
    val decimals: Int,
    val low: Double?,
    val high: Double?,
    val danger: Double?,
    val holdMs: Long,
    val margin: Double,
    val coldBelow: Boolean,
    val engineRunningOnly: Boolean,
    val chartMin: Double,
    val chartMax: Double,
    val note: String,
) {
    val pid: Int? get() = source.toIntOrNull(16).takeIf { source.length == 2 }
    val hasRange: Boolean get() = low != null && high != null

    fun format(value: Double): String = formatNumber(value, decimals)
}

/** Fixed decimals, and never "-0". */
fun formatNumber(value: Double, decimals: Int): String {
    val text = String.format(Locale.ROOT, "%.${decimals}f", value)
    return if (text.trimStart('-').all { it == '0' || it == '.' }) text.trimStart('-') else text
}

object Limits {
    const val COOLANT = "coolant"
    const val BATTERY = "battery"
    const val BOOST = "boost"

    val all: List<Limit> by lazy {
        resourceRows("/limits.csv", 16).map { c ->
            Limit(
                id = c[0], group = c[1], name = c[2], source = c[3], unit = c[4], decimals = c[5].toInt(),
                low = c[6].toDoubleOrNull(), high = c[7].toDoubleOrNull(), danger = c[8].toDoubleOrNull(),
                holdMs = c[9].toLong() * 1000, margin = c[10].toDouble(), coldBelow = c[11] == "warming",
                engineRunningOnly = c[12] == "running", chartMin = c[13].toDouble(), chartMax = c[14].toDouble(), note = c[15],
            )
        }
    }

    fun get(id: String): Limit = all.first { it.id == id }
}

/** A changed minimum, maximum and danger limit of one row. */
data class LimitValues(val low: Double, val high: Double, val danger: Double?)

val Limit.values: LimitValues? get() = if (hasRange) LimitValues(low!!, high!!, danger) else null

/** Why these limits cannot be used, or null if they can. The scale of the chart is the widest range that makes sense. */
fun Limit.problem(values: LimitValues): String? {
    val all = listOfNotNull(values.low, values.high, values.danger)
    return when {
        all.any { it !in chartMin..chartMax } -> "Use values from ${format(chartMin)} to ${format(chartMax)} $unit"
        values.low >= values.high -> "The minimum must be below the maximum"
        values.danger != null && values.danger <= values.high -> "The danger limit must be above the maximum"
        else -> null
    }
}

fun CarState.limit(id: String): Limit = limits.first { it.id == id }

enum class Level {
    /** No range, or the range does not apply now. */
    NOT_JUDGED,
    NORMAL,
    /** Below the usual range, but only because the engine is cold. */
    WARMING_UP,
    /** Outside the usual range, but not for long enough to matter. */
    OUTSIDE,
    ATTENTION,
    DANGER,
}

data class Judgement(
    val level: Level,
    val above: Boolean = false,
    /** Start of the present stretch outside the usual range. */
    val since: Long? = null,
    /** Time of the value that was judged. */
    val at: Long = 0,
)

object Judge {
    /** A pause longer than this hides what the value did, so the time outside the range starts again. */
    private const val GAP_MS = 60_000L

    fun next(limit: Limit, before: Judgement?, value: Double, at: Long, engineRunning: Boolean?): Judgement {
        val low = limit.low
        val high = limit.high
        if (low == null || high == null || (limit.engineRunningOnly && engineRunning != true)) return Judgement(Level.NOT_JUDGED, at = at)
        val previous = before?.takeIf { at - it.at <= GAP_MS }
        val warned = previous?.level == Level.ATTENTION || previous?.level == Level.DANGER

        val above = value > high || (warned && previous!!.above && value > high - limit.margin)
        val below = !above && (value < low || (warned && !previous!!.above && value < low + limit.margin))
        val since = previous?.since?.takeIf { previous.above == above } ?: at

        val danger = limit.danger
        if (danger != null && (value >= danger || (previous?.level == Level.DANGER && value > danger - 2 * limit.margin))) {
            return Judgement(Level.DANGER, above = true, since = since, at = at)
        }
        if (limit.coldBelow && !above) {
            // Once warm, a value that sits at the lower limit does not switch back and forth.
            val warm = value >= low || (previous?.level == Level.NORMAL && value >= low - limit.margin)
            return Judgement(if (warm) Level.NORMAL else Level.WARMING_UP, at = at)
        }
        if (!above && !below) return Judgement(Level.NORMAL, at = at)
        val level = if (warned || at - since >= limit.holdMs) Level.ATTENTION else Level.OUTSIDE
        return Judgement(level, above, since, at)
    }
}

/** The air pressure that boost is measured from. */
data class OutsideAir(val kPa: Double, val source: Source) {
    enum class Source { SENSOR, ENGINE_OFF, ASSUMED }

    val approximate: Boolean get() = source == Source.ASSUMED

    companion object {
        /** Air pressure at sea level on an average day. */
        val ASSUMED = OutsideAir(101.0, Source.ASSUMED)
        /** Anything else is not air pressure on a road. */
        val PLAUSIBLE = 60.0..110.0
    }
}

/** The one light shown on Driving, most important first. */
enum class WarningLight { STOPPED, COOLANT_HOT, TYRE_FLAT, TYRE_PRESSURE }

/** Intake pressure as boost in bar, with its trend. Null if the car does not report intake pressure. */
val CarState.boost: Reading?
    get() = readings[Pids.INTAKE_PRESSURE]?.let { intake ->
        fun bar(kPa: Double) = (kPa - outsideAir.kPa) / 100
        intake.copy(value = bar(intake.value), history = intake.history.map { it.copy(value = bar(it.value)) })
    }

/** True or false only if the engine speed is known now. */
fun CarState.engineRunning(now: Long): Boolean? = readings[Pids.RPM]?.takeIf { !it.isOld(now) }?.let { it.value > 0 }

/** True when a value cannot be trusted as current: it missed its updates, or nothing is arriving. */
fun CarState.isOld(reading: Reading, now: Long) = !live || reading.isOld(now)

fun CarState.reading(limit: Limit): Reading? = when (limit.source) {
    "socket" -> battery
    "boost" -> boost
    else -> limit.pid?.let { readings[it] }
}

/** Whether the car can report this at all, even if no value has arrived yet. */
fun CarState.supports(limit: Limit): Boolean = when (limit.source) {
    "socket" -> true
    "boost" -> Pids.INTAKE_PRESSURE in supportedPids
    else -> limit.pid in supportedPids
}

/** Silence only counts once the car has been seen, so a first connection is not a warning. */
fun CarState.warningLight(now: Long): WarningLight? {
    fun current(limit: String, level: Level) =
        judgements[limit]?.level == level && reading(limit(limit))?.let { !isOld(it, now) } == true
    return when {
        supported.isNotEmpty() && !live -> WarningLight.STOPPED
        current(Limits.COOLANT, Level.DANGER) -> WarningLight.COOLANT_HOT
        !tyres.panel || tyresOld(now) -> null
        tyres.wheelsAt(TyreLevel.FLAT).isNotEmpty() -> WarningLight.TYRE_FLAT
        (tyres.wheelsAt(TyreLevel.LOW) + tyres.wheelsAt(TyreLevel.OVER_INFLATED)).isNotEmpty() -> WarningLight.TYRE_PRESSURE
        else -> null
    }
}
