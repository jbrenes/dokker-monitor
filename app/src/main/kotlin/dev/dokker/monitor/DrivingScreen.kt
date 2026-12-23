package dev.dokker.monitor

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import dev.dokker.obd.CarState
import dev.dokker.obd.Judgement
import dev.dokker.obd.Level
import dev.dokker.obd.Limits
import dev.dokker.obd.Pids
import dev.dokker.obd.Reading
import dev.dokker.obd.RenaultValues
import dev.dokker.obd.TyreLevel
import dev.dokker.obd.WarningLight
import dev.dokker.obd.boost
import dev.dokker.obd.engineRunning
import dev.dokker.obd.isOld
import dev.dokker.obd.limit
import dev.dokker.obd.supports
import dev.dokker.obd.warningLight
import kotlin.math.roundToInt

private const val MAX_RPM = 5000

/** A card and its share of a row when the phone is sideways. */
private class Slot(val weight: Float, val fullWidth: Boolean, val content: @Composable (Modifier) -> Unit)

@Composable
fun DrivingScreen(ui: MonitorUiState, sideways: Boolean) {
    val car = ui.car
    val light = car.warningLight(ui.now)
    val cards = slots(ui)
    BoxWithConstraints(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        val room = maxHeight
        val width = maxWidth
        val margin = if (sideways) 24.dp else 16.dp
        // Fills the screen when everything fits, and scrolls when it does not, for example with a large font.
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).heightIn(min = room).padding(start = margin, end = margin, bottom = 16.dp),
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            if (sideways) Sideways(ui, light, cards, room) else Upright(ui, light, cards, room, width)
        }
    }
}

@Composable
private fun Upright(ui: MonitorUiState, light: WarningLight?, cards: List<Slot>, room: Dp, width: Dp) {
    val car = ui.car
    // The more cards there are, the smaller the numbers above them.
    val rows = cards.count { it.fullWidth } + (cards.count { !it.fullWidth } + 1) / 2
    val speed = min(((room - (rows * 122).dp - 150.dp) * 0.85f).coerceIn(96.dp, 168.dp), width * 0.42f)
    Spacer(Modifier) // Free space above the speed too, not only below it.
    if (Pids.SPEED in car.supportedPids) {
        Speed(car, ui.now, speed, Modifier.fillMaxWidth().padding(top = 8.dp), centered = true)
    }
    Column(Modifier.padding(top = 4.dp, bottom = 16.dp)) {
        Row(Modifier.fillMaxWidth().heightIn(min = 64.dp), verticalAlignment = Alignment.CenterVertically) {
            Rpm(car, ui.now, 52.dp)
            Spacer(Modifier.weight(1f))
            light?.let { Lamp(it, ui, small = true) }
        }
        RevBar(car, ui.now)
    }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        val narrow = cards.filter { !it.fullWidth }.chunked(if (LocalDensity.current.fontScale > 1.3f) 1 else 2)
        val (first, last) = cards.filter { it.fullWidth }.let { it.take(1) to it.drop(1) }
        first.forEach { it.content(Modifier.fillMaxWidth().heightIn(min = 112.dp)) }
        narrow.forEach { CardRow(it, equal = true) }
        last.forEach { it.content(Modifier.fillMaxWidth().heightIn(min = 112.dp)) }
    }
}

@Composable
private fun Sideways(ui: MonitorUiState, light: WarningLight?, cards: List<Slot>, room: Dp) {
    val scale = (room / 340.dp).coerceIn(0.7f, 1.2f)
    RevBar(ui.car, ui.now)
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        // Equal sides keep the light in the middle, whatever the numbers are.
        Box(Modifier.weight(1f)) { if (Pids.SPEED in ui.car.supportedPids) Speed(ui.car, ui.now, 150.dp * scale, Modifier, centered = false) }
        light?.let { Lamp(it, ui, small = false) }
        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) { Rpm(ui.car, ui.now, 62.dp * scale) }
    }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        cards.chunked(if (LocalDensity.current.fontScale > 1.3f) 2 else 4).forEach { CardRow(it, equal = false) }
    }
}

@Composable
private fun CardRow(cards: List<Slot>, equal: Boolean) = Row(
    Modifier.fillMaxWidth().height(IntrinsicSize.Min).heightIn(min = 118.dp),
    horizontalArrangement = Arrangement.spacedBy(12.dp),
) {
    for (card in cards) card.content(Modifier.weight(if (equal) 1f else card.weight).fillMaxHeight())
}

/** Only what this car reports. The other cards take the space. */
@Composable
private fun slots(ui: MonitorUiState): List<Slot> {
    val car = ui.car
    return listOfNotNull(
        Slot(1.37f, true) { CoolantCard(car, ui.now, it) }.takeIf { car.supports(Limits.get(Limits.COOLANT)) },
        Slot(1f, false) { BoostCard(car, ui.now, it) }.takeIf { car.supports(Limits.get(Limits.BOOST)) },
        // Fuel takes the place of the battery, but only after the user confirmed the value on this car.
        if (RenaultValues.FUEL_LEVEL in car.scan.confirmed) Slot(0.95f, false) { FuelCard(car, ui.now, it) }
        else Slot(0.95f, false) { BatteryCard(car, ui.now, it) },
        Slot(1.53f, true) { TyreCard(car, ui.now, it) }.takeIf { car.tyres.panel },
    )
}

private fun CarState.old(reading: Reading?, now: Long) = reading != null && isOld(reading, now)

@Composable
private fun numberColor(old: Boolean) = cardColors(Alarm.NONE, old).number

@Composable
private fun Speed(car: CarState, now: Long, size: Dp, modifier: Modifier, centered: Boolean) {
    val reading = car.readings[Pids.SPEED]
    val old = car.old(reading, now)
    val text = reading?.value?.roundToInt()?.toString() ?: "–"
    Row(
        // Digits use only the middle of their line, so the empty space around them is given away.
        modifier.height(size * 0.88f).wrapContentHeight(unbounded = true)
            .clearAndSetSemantics { contentDescription = "Vehicle speed: $text km/h" + if (old) ", ${age(reading!!.age(now))} old" else "" },
        horizontalArrangement = if (centered) Arrangement.Center else Arrangement.Start,
    ) {
        ValueWithUnit(
            text, "km/h", fixedSize(size), fixedSize(size * 0.17f + 4.dp).copy(fontWeight = FontWeight.Normal),
            numberColor(old), MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** Engine speed to the nearest ten, so the last digit does not dance. */
private fun CarState.rpmText() = readings[Pids.RPM]?.let { "%,d".format(java.util.Locale.ROOT, (it.value / 10).roundToInt() * 10).replace(',', ' ') } ?: "–"

@Composable
private fun Rpm(car: CarState, now: Long, size: Dp) {
    if (Pids.RPM !in car.supportedPids) return
    val reading = car.readings[Pids.RPM]
    val old = car.old(reading, now)
    ValueWithUnit(
        car.rpmText(), "rpm", fixedSize(size), fixedSize(20.dp).copy(fontWeight = FontWeight.Normal),
        numberColor(old), MaterialTheme.colorScheme.onSurfaceVariant,
        Modifier.clearAndSetSemantics {
            contentDescription = "Engine speed: ${car.rpmText().replace(" ", "")} rpm" + if (old) ", ${age(reading!!.age(now))} old" else ""
        },
    )
}

/** Empty when the engine speed is not current. */
@Composable
private fun RevBar(car: CarState, now: Long) {
    if (Pids.RPM !in car.supportedPids) return
    val reading = car.readings[Pids.RPM]?.takeIf { !car.isOld(it, now) }
    val colors = MaterialTheme.colorScheme
    val measurer = rememberTextMeasurer()
    val bodyStyle = MaterialTheme.typography.bodySmall.tabular().copy(color = colors.onSurfaceVariant)
    // Eleven numbers do not fit next to each other at the largest font sizes.
    val density = LocalDensity.current
    val style = bodyStyle.copy(fontSize = bodyStyle.fontSize * (minOf(density.fontScale, 1.3f) / density.fontScale), lineHeight = bodyStyle.lineHeight * (minOf(density.fontScale, 1.3f) / density.fontScale))
    val labelHeight = with(LocalDensity.current) { style.lineHeight.toDp() }
    Canvas(Modifier.fillMaxWidth().height(32.dp + labelHeight).clearAndSetSemantics { }) {
        val bar = 20.dp.toPx()
        val corner = CornerRadius(4.dp.toPx())
        drawRoundRect(colors.outlineVariant, size = Size(size.width, bar), cornerRadius = corner)
        reading?.let {
            val filled = (it.value / MAX_RPM).coerceIn(0.0, 1.0).toFloat() * size.width
            if (filled > 0) drawRoundRect(colors.primary, size = Size(filled, bar), cornerRadius = corner)
        }
        val tick = 1.5.dp.toPx()
        for (step in 0..10) {
            val x = (size.width * step / 10).coerceIn(tick / 2, size.width - tick / 2)
            val whole = step % 2 == 0
            drawLine(colors.outline, Offset(x, bar + 4.dp.toPx()), Offset(x, bar + (if (whole) 12 else 8).dp.toPx()), tick)
            if (whole) {
                val label = measurer.measure("${step * MAX_RPM / 10}", style)
                val left = (x - label.size.width / 2f).coerceIn(0f, size.width - label.size.width)
                drawText(label, topLeft = Offset(left, bar + 12.dp.toPx()))
            }
        }
    }
}

/** The warning light. It has no sentence on screen, but TalkBack gets one. */
@Composable
private fun Lamp(light: WarningLight, ui: MonitorUiState, small: Boolean) {
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(if (small) 14.dp else 20.dp)
    val silent = age(ui.car.silentFor(ui.now) ?: 0)
    val big = if (small) 40.dp else 72.dp
    val base = Modifier.heightIn(min = if (small) 60.dp else 104.dp).widthIn(min = if (small) 104.dp else 150.dp)
    fun wheels(level: TyreLevel) = ui.car.tyres.wheelsAt(level).joinToString(" and ") { it.label }
    @Composable
    fun lit(danger: Boolean, spoken: String, content: @Composable () -> Unit) = Row(
        base.background(if (danger) colors.error else colors.tertiary, shape).padding(horizontal = 16.dp).clearAndSetSemantics { contentDescription = spoken },
        horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically,
    ) { content() }
    when (light) {
        WarningLight.STOPPED -> Row(
            base.border(3.dp, colors.error, shape).padding(horizontal = 14.dp)
                .clearAndSetSemantics { contentDescription = "Warning: no data from the car for $silent" },
            horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically,
        ) {
            Symbol(R.drawable.ic_car_off, colors.error, big)
            Column(Modifier.padding(start = 10.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Symbol(R.drawable.ic_clock, colors.error, if (small) 20.dp else 36.dp)
                Text(silent, color = colors.error, style = fixedSize(if (small) 16.dp else 20.dp), maxLines = 1)
            }
        }
        WarningLight.COOLANT_HOT -> lit(true, "Warning: coolant too hot") {
            Symbol(R.drawable.ic_thermometer, colors.onError, big)
            Symbol(R.drawable.ic_warning, colors.onError, big * 0.6f, Modifier.padding(start = 8.dp))
        }
        WarningLight.TYRE_FLAT -> lit(true, "Warning: ${wheels(TyreLevel.FLAT)} tyre flat") {
            Symbol(R.drawable.ic_tyre, colors.onError, big)
            Symbol(R.drawable.ic_warning, colors.onError, big * 0.6f, Modifier.padding(start = 8.dp))
        }
        // The symbol has its own exclamation mark.
        WarningLight.TYRE_PRESSURE -> {
            val parts = listOf(TyreLevel.LOW, TyreLevel.OVER_INFLATED).filter { ui.car.tyres.wheelsAt(it).isNotEmpty() }
            lit(false, "Warning: " + parts.joinToString { "${wheels(it)} tyre ${it.label()}" }) { Symbol(R.drawable.ic_tyre, colors.onTertiary, big) }
        }
    }
}

private fun Judgement?.alarm() = when (this?.level) {
    Level.DANGER -> Alarm.DANGER
    Level.ATTENTION -> Alarm.ATTENTION
    else -> Alarm.NONE
}

@Composable
private fun CoolantCard(car: CarState, now: Long, modifier: Modifier) {
    val limit = car.limit(Limits.COOLANT)
    val reading = car.readings[Pids.COOLANT]
    val old = car.old(reading, now)
    val judged = car.judgements[limit.id]
    val value = reading?.let { limit.format(it.value) } ?: "–"
    val status = when {
        reading == null -> "No reading yet"
        old -> "${age(reading.age(now))} old"
        else -> when (judged?.level) {
            Level.WARMING_UP -> "Warming up"
            Level.OUTSIDE, Level.ATTENTION -> "Above usual"
            Level.DANGER -> "Too hot"
            else -> "Normal"
        }
    }
    DashboardCard("Coolant", "Coolant: $value ${limit.unit}, $status", judged.alarm(), old, modifier) { colors ->
        Row(verticalAlignment = Alignment.CenterVertically) {
            CardNumber(value, limit.unit, colors, Modifier.weight(1f))
            if (reading != null && !old) UsualRangeGauge(reading.value, limit.chartMin, limit.chartMax, limit.low!!, limit.high!!, colors, judged.alarm() != Alarm.NONE)
        }
        CardStatus(status, colors)
    }
}

/** A small scale with the usual range marked and a pointer at the value. */
@Composable
private fun UsualRangeGauge(value: Double, min: Double, max: Double, low: Double, high: Double, colors: CardColors, alarm: Boolean) {
    val track = if (alarm) colors.accent.copy(alpha = 0.25f) else MaterialTheme.colorScheme.outlineVariant
    val range = if (alarm) colors.accent.copy(alpha = 0.6f) else MaterialTheme.colorScheme.primary.copy(alpha = 0.75f)
    val wide = if (androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp >= 600) 68.dp else 100.dp
    Canvas(Modifier.width(wide).height(24.dp)) {
        fun x(v: Double) = ((v - min) / (max - min)).coerceIn(0.0, 1.0).toFloat() * size.width
        val thick = 8.dp.toPx()
        val top = (size.height - thick) / 2
        drawRoundRect(track, Offset(0f, top), Size(size.width, thick), CornerRadius(thick / 2))
        drawRect(range, Offset(x(low), top), Size(x(high) - x(low), thick))
        val pointer = 6.dp.toPx()
        drawRoundRect(colors.number, Offset(x(value).coerceIn(pointer / 2, size.width - pointer / 2) - pointer / 2, 0f), Size(pointer, size.height), CornerRadius(pointer / 2))
    }
}

@Composable
private fun BoostCard(car: CarState, now: Long, modifier: Modifier) {
    val limit = Limits.get(Limits.BOOST)
    val reading = car.boost
    val old = car.old(reading, now)
    val value = reading?.let { limit.format(it.value) } ?: "–"
    val status = when {
        reading == null -> "No reading yet"
        old -> "${age(reading.age(now))} old"
        car.outsideAir.approximate -> "Approx."
        else -> "Above outside air"
    }
    DashboardCard("Turbo boost", "Turbo boost: $value bar, $status", Alarm.NONE, old, modifier) { colors ->
        CardNumber(value, limit.unit, colors)
        CardStatus(status, colors)
    }
}

@Composable
private fun FuelCard(car: CarState, now: Long, modifier: Modifier) {
    val reading = car.fuel
    val old = car.old(reading, now)
    val value = reading?.value?.roundToInt()?.toString() ?: "–"
    val status = when {
        reading == null -> "No reading yet"
        old -> "${age(reading.age(now))} old"
        else -> "Of a full tank"
    }
    DashboardCard("Fuel", "Fuel: $value %, $status", Alarm.NONE, old, modifier) { colors ->
        CardNumber(value, "%", colors)
        CardStatus(status, colors)
    }
}

@Composable
private fun BatteryCard(car: CarState, now: Long, modifier: Modifier) {
    val limit = Limits.get(Limits.BATTERY)
    val reading = car.battery
    val old = car.old(reading, now)
    val judged = car.judgements[limit.id]
    val value = reading?.let { limit.format(it.value) } ?: "–"
    val status = when {
        reading == null -> "No reading yet"
        old -> "${age(reading.age(now))} old"
        judged?.level == Level.NORMAL -> "Charging"
        judged?.level == Level.OUTSIDE || judged?.level == Level.ATTENTION -> if (judged.above) "Above usual" else "Below usual"
        car.engineRunning(now) == false -> "Engine off"
        else -> "At the socket"
    }
    DashboardCard("Battery", "Battery: $value V, $status", judged.alarm(), old, modifier) { colors ->
        CardNumber(value, limit.unit, colors)
        CardStatus(status, colors)
    }
}
