package dev.dokker.monitor

import androidx.annotation.DrawableRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.dokker.obd.CarState
import dev.dokker.obd.Level
import dev.dokker.obd.Limit
import dev.dokker.obd.Limits
import dev.dokker.obd.OutsideAir
import dev.dokker.obd.Reading
import dev.dokker.obd.Sample
import dev.dokker.obd.engineRunning
import dev.dokker.obd.isOld
import dev.dokker.obd.reading
import dev.dokker.obd.supports

private enum class Group(val id: String, val title: String, @param:DrawableRes val icon: Int) {
    COOLING("Cooling", "Cooling", R.drawable.ic_thermometer),
    AIR("Air", "Air and turbo", R.drawable.ic_wind),
    FUEL("Fuel", "Fuel", R.drawable.ic_drop),
    ELECTRICAL("Electrical", "Electrical", R.drawable.ic_battery),
}

private enum class Health { USUAL, ATTENTION, DANGER, UNKNOWN }

private fun CarState.level(limit: Limit, now: Long): Level? =
    reading(limit)?.takeIf { !isOld(it, now) }?.let { judgements[limit.id]?.level }

/** The worst value decides. A check mark needs a current value inside its range. */
private fun CarState.health(rows: List<Limit>, now: Long): Health {
    val levels = rows.map { level(it, now) }
    return when {
        Level.DANGER in levels -> Health.DANGER
        Level.ATTENTION in levels -> Health.ATTENTION
        rows.zip(levels).any { (limit, level) -> limit.hasRange && level != Level.NORMAL } || Level.NORMAL !in levels -> Health.UNKNOWN
        else -> Health.USUAL
    }
}

@Composable
fun HealthScreen(ui: MonitorUiState) {
    val car = ui.car
    val rows = car.limits.filter { car.supports(it) }.groupBy { it.group }
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Group.entries.chunked(if (LocalDensity.current.fontScale > 1.3f) 2 else 4).forEach { part ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (group in part) IndicatorTile(group, car.health(rows[group.id].orEmpty(), ui.now), Modifier.weight(1f))
            }
        }
        Row(Modifier.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(22.dp, 12.dp).background(MaterialTheme.colorScheme.secondaryContainer, RoundedCornerShape(2.dp)))
            Text(
                "Usual range. Charts show the last 10 minutes.", Modifier.padding(start = 8.dp),
                color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium,
            )
        }
        for (group in Group.entries) rows[group.id]?.let { GroupCard(group, it, car, ui.now) }
        Text(
            "The usual ranges are starting guesses, not Renault figures. You can change them in Car data.",
            color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall,
        )
    }
}

@Composable
private fun IndicatorTile(group: Group, health: Health, modifier: Modifier) {
    val c = MaterialTheme.colorScheme
    val lit = health == Health.ATTENTION || health == Health.DANGER
    val background = when (health) {
        Health.ATTENTION -> c.tertiary
        Health.DANGER -> c.error
        else -> c.surfaceContainerHigh
    }
    val tint = when (health) {
        Health.USUAL -> c.primary
        Health.ATTENTION -> c.onTertiary
        Health.DANGER -> c.onError
        Health.UNKNOWN -> c.onSurfaceVariant
    }
    val shape = RoundedCornerShape(12.dp)
    Column(
        modifier
            .background(background, shape)
            .then(if (lit) Modifier else Modifier.border(1.dp, c.outlineVariant, shape))
            .heightIn(min = 80.dp)
            .padding(4.dp)
            .clearAndSetSemantics {
                contentDescription = "${group.id}: " + when (health) {
                    Health.USUAL -> "in the usual range"
                    Health.ATTENTION -> "needs attention"
                    Health.DANGER -> "danger"
                    Health.UNKNOWN -> "cannot be judged now"
                }
            },
        verticalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Symbol(group.icon, tint, 28.dp)
            if (lit) Symbol(R.drawable.ic_warning, tint, 18.dp, Modifier.padding(start = 4.dp))
            if (health == Health.USUAL) Symbol(R.drawable.ic_check, tint, 18.dp, Modifier.padding(start = 4.dp))
        }
        Text(group.id, color = if (health == Health.USUAL) c.onSurface else tint, style = MaterialTheme.typography.labelMedium, maxLines = 1)
    }
}

@Composable
private fun GroupCard(group: Group, rows: List<Limit>, car: CarState, now: Long) {
    Text(group.title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 8.dp).semantics { heading() })
    val c = MaterialTheme.colorScheme
    // An affected value gets a card of its own, so that only that value is highlighted.
    val affected = rows.filter { car.judgements[it.id]?.level in setOf(Level.ATTENTION, Level.DANGER) }
    for (limit in affected) ValueRow(limit, car, now, Modifier.fillMaxWidth(), highlighted = true)
    val others = rows - affected.toSet()
    if (others.isNotEmpty()) Column(Modifier.fillMaxWidth().background(c.surfaceContainerHigh, RoundedCornerShape(12.dp)).padding(horizontal = 14.dp)) {
        others.forEachIndexed { i, limit ->
            if (i > 0) HorizontalDivider(color = c.outlineVariant)
            ValueRow(limit, car, now, Modifier.fillMaxWidth(), highlighted = false)
        }
    }
}

@Composable
private fun ValueRow(limit: Limit, car: CarState, now: Long, modifier: Modifier, highlighted: Boolean) {
    val c = MaterialTheme.colorScheme
    val reading = car.reading(limit)
    val old = reading != null && car.isOld(reading, now)
    val danger = car.judgements[limit.id]?.level == Level.DANGER
    val solid = highlighted && danger && !old
    val colors = when {
        old || !highlighted -> cardColors(Alarm.NONE, old)
        danger -> cardColors(Alarm.DANGER, false)
        else -> CardColors(c.tertiaryContainer, c.tertiary, c.tertiary, c.tertiary, c.tertiary)
    }
    val value = reading?.let { limit.format(it.value) } ?: "–"
    val status = status(limit, car, reading, old, now)
    val shape = RoundedCornerShape(12.dp)
    val frame = if (!highlighted) Modifier else Modifier
        .background(if (old) c.surfaceContainerHigh else colors.background, shape)
        .border(BorderStroke(2.dp, if (danger) c.error else c.tertiary), shape)
        .padding(horizontal = 14.dp)
    Row(
        modifier.then(frame).padding(vertical = 12.dp).clearAndSetSemantics { contentDescription = "${limit.name}: $value ${limit.unit}. $status" },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(limit.name, color = if (solid) colors.text else c.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
            ValueWithUnit(
                value, limit.unit, MaterialTheme.typography.headlineMedium.tabular().copy(fontSize = 26.sp, lineHeight = 30.sp, fontWeight = FontWeight.SemiBold),
                MaterialTheme.typography.bodyMedium, colors.number, colors.text,
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (highlighted) Symbol(R.drawable.ic_warning, if (old) (if (danger) c.error else c.tertiary) else colors.accent, 16.dp, Modifier.padding(end = 4.dp))
                Text(status, color = colors.text, style = MaterialTheme.typography.bodySmall.tabular())
            }
        }
        val range = if (highlighted && !old) (if (solid) c.onError.copy(alpha = 0.2f) else c.secondaryContainer) else c.secondaryContainer
        TrendChart(limit, reading, now, if (old) colors.number else colors.accent, range, if (highlighted && !old) colors.background else c.surfaceContainerHigh)
    }
}

private fun status(limit: Limit, car: CarState, reading: Reading?, old: Boolean, now: Long): String {
    if (reading == null) return "No reading yet"
    if (old) return "No reply for ${age(reading.age(now))}"
    val judged = car.judgements[limit.id]
    val usual = if (limit.hasRange) "Usual ${limit.format(limit.low!!)}–${limit.format(limit.high!!)}" else ""
    return when (judged?.level) {
        Level.WARMING_UP -> "Warming up. $usual"
        Level.DANGER -> "Too hot. The limit is ${limit.format(limit.danger!!)}"
        Level.OUTSIDE, Level.ATTENTION -> {
            val side = if (judged.above) "Above ${limit.format(limit.high!!)}" else "Below ${limit.format(limit.low!!)}"
            "$side for ${age(now - (judged.since ?: now))}"
        }
        Level.NORMAL -> usual
        else -> when {
            limit.id == Limits.BOOST && car.outsideAir.source == OutsideAir.Source.ASSUMED -> "${limit.note}. Approx."
            !limit.hasRange -> limit.note
            car.engineRunning(now) == false -> "Not judged with the engine off"
            else -> "Not judged: engine speed unknown"
        }
    }
}

/** The points to join, split where data is missing so that a gap stays a gap. */
fun segments(reading: Reading, now: Long): List<List<Sample>> {
    val points = reading.history.filter { now - it.at <= Reading.KEEP_MS }.toMutableList()
    if (points.lastOrNull()?.at?.let { it < reading.at } == true) points += Sample(reading.at, reading.value)
    val longest = Reading.oldAfter(reading.intervalMs) + Reading.THIN_MS
    val parts = mutableListOf<MutableList<Sample>>()
    for (point in points) {
        if (parts.isEmpty() || point.at - parts.last().last().at > longest) parts += mutableListOf<Sample>()
        parts.last() += point
    }
    return parts
}

/** The last ten minutes on a fixed scale. Every chart ends now, so they can be compared. */
@Composable
private fun TrendChart(limit: Limit, reading: Reading?, now: Long, line: Color, range: Color, behind: Color) {
    Canvas(Modifier.width(132.dp).height(52.dp)) {
        val inset = 5.dp.toPx()
        val width = size.width - inset
        fun x(at: Long) = (width * (1 - (now - at).toFloat() / Reading.KEEP_MS)).coerceIn(0f, width)
        fun y(value: Double) = inset + (size.height - 2 * inset) * (1 - ((value - limit.chartMin) / (limit.chartMax - limit.chartMin)).coerceIn(0.0, 1.0)).toFloat()
        if (limit.hasRange) drawRoundRect(range, Offset(0f, y(limit.high!!)), Size(size.width, y(limit.low!!) - y(limit.high!!)), CornerRadius(2.dp.toPx()))
        if (reading == null) return@Canvas
        val stroke = Stroke(1.75.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
        for (part in segments(reading, now)) {
            val path = Path()
            part.forEachIndexed { i, point -> if (i == 0) path.moveTo(x(point.at), y(point.value)) else path.lineTo(x(point.at), y(point.value)) }
            if (part.size == 1) drawCircle(line, 1.dp.toPx(), Offset(x(part[0].at), y(part[0].value))) else drawPath(path, line, style = stroke)
        }
        if (now - reading.at <= Reading.KEEP_MS) {
            val end = Offset(x(reading.at), y(reading.value))
            drawCircle(behind, 5.dp.toPx(), end)
            drawCircle(line, 3.dp.toPx(), end)
        }
    }
}
