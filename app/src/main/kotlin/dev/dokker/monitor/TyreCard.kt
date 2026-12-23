package dev.dokker.monitor

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.dokker.obd.CarState
import dev.dokker.obd.TyreLevel
import dev.dokker.obd.TyreResult
import dev.dokker.obd.TyreStatus
import dev.dokker.obd.Tyres
import dev.dokker.obd.Wheel
import dev.dokker.obd.tyresOld

private val WARNED = setOf(TyreLevel.LOW, TyreLevel.OVER_INFLATED, TyreLevel.FLAT)

private fun TyreStatus.alarm() = when {
    wheelsAt(TyreLevel.FLAT).isNotEmpty() -> Alarm.DANGER
    WARNED.any { wheelsAt(it).isNotEmpty() } -> Alarm.ATTENTION
    else -> Alarm.NONE
}

fun TyreLevel.label() = when (this) {
    TyreLevel.NO_READING -> "no reading"
    TyreLevel.NORMAL -> ""
    TyreLevel.LOW -> "low"
    TyreLevel.OVER_INFLATED -> "over-inflated"
    TyreLevel.FLAT -> "flat"
}

fun TyreStatus.spoken(): String = Wheel.entries.joinToString { wheel ->
    val level = level(wheel)
    val pressure = wheels[wheel]?.bar?.let { " " + Tyres.format(it) + " bar" }.orEmpty()
    wheel.label + pressure + (if (level.label().isEmpty()) "" else " " + level.label())
}

/** The car from above with the pressure next to each wheel. */
@Composable
fun TyreCard(car: CarState, now: Long, modifier: Modifier) {
    val tyres = car.tyres
    val known = tyres.wheels.values.any { it.bar != null || it.state != null }
    if (tyres.result == TyreResult.WAITING && !known || !known) {
        val text = if (tyres.result == TyreResult.WAITING) "Waiting for sensors. Drive for a few minutes." else "No reading yet"
        DashboardCard("Tyres", "Tyres: $text", Alarm.NONE, false, modifier) { colors ->
            Row(Modifier.padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                CarFromAbove(tyres, colors, known = false)
                Text(text, Modifier.padding(start = 14.dp), color = colors.number, style = MaterialTheme.typography.bodyLarge)
            }
        }
        return
    }
    val old = car.tyresOld(now)
    val alarm = tyres.alarm()
    // Whether the numbers are right matters less than how old they are, and there is room for one of them.
    val corner = when {
        old -> tyres.readAt?.let { "${age(now - it)} old" }
        !tyres.confirmed -> "Unconfirmed"
        else -> null
    }
    val spoken = "Tyres: ${tyres.spoken()}" + (corner?.let { ". $it" } ?: "")
    DashboardCard("Tyres (bar)", spoken, alarm, old, modifier, corner) { colors ->
        Row(
            Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Pressure(tyres, Wheel.FRONT_LEFT, colors)
                Pressure(tyres, Wheel.REAR_LEFT, colors)
            }
            CarFromAbove(tyres, colors, known = true)
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Pressure(tyres, Wheel.FRONT_RIGHT, colors)
                Pressure(tyres, Wheel.REAR_RIGHT, colors)
            }
        }
    }
}

/** The number of an affected wheel is inverted, so it stands out from the other three without color. */
@Composable
private fun Pressure(tyres: TyreStatus, wheel: Wheel, colors: CardColors) {
    val marked = tyres.level(wheel) in WARNED
    val shape = RoundedCornerShape(6.dp)
    Box(
        Modifier.background(if (marked) colors.number else Color.Transparent, shape).padding(horizontal = 8.dp).widthIn(min = 40.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            Tyres.format(tyres.wheels[wheel]?.bar), color = if (marked) colors.background else colors.number, maxLines = 1, softWrap = false,
            style = MaterialTheme.typography.headlineMedium.tabular().copy(fontSize = 28.sp, lineHeight = 33.sp, letterSpacing = 0.sp, fontWeight = FontWeight.SemiBold),
        )
    }
}

@Composable
private fun CarFromAbove(tyres: TyreStatus, colors: CardColors, known: Boolean) {
    val anyMarked = Wheel.entries.any { tyres.level(it) in WARNED }
    Canvas(Modifier.size(50.dp, 66.dp)) {
        val line = Stroke(2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
        val body = Size(32.dp.toPx(), 64.dp.toPx())
        val left = (size.width - body.width) / 2
        val top = (size.height - body.height) / 2
        drawRoundRect(colors.text, Offset(left, top), body, CornerRadius(8.dp.toPx()), style = line)
        // The windscreen shows which end is the front.
        val glass = Path().apply {
            moveTo(left + 5.dp.toPx(), top + 19.dp.toPx())
            quadraticTo(left + body.width / 2, top + 14.dp.toPx(), left + body.width - 5.dp.toPx(), top + 19.dp.toPx())
            lineTo(left + body.width - 8.dp.toPx(), top + 27.dp.toPx())
            lineTo(left + 8.dp.toPx(), top + 27.dp.toPx())
            close()
        }
        drawPath(glass, colors.text, style = line)
        val back = top + body.height - 7.dp.toPx()
        drawLine(colors.text, Offset(left + 6.dp.toPx(), back), Offset(left + body.width - 6.dp.toPx(), back), 2.dp.toPx(), StrokeCap.Round)
        val tyre = Size(7.dp.toPx(), 15.dp.toPx())
        for (wheel in Wheel.entries) {
            val x = if (wheel.ordinal % 2 == 0) 0f else size.width - tyre.width
            val y = top + (if (wheel.front) 9 else 42).dp.toPx()
            val level = tyres.level(wheel)
            val round = CornerRadius(2.5.dp.toPx())
            if (!known || level == TyreLevel.NO_READING) {
                val thin = 1.5.dp.toPx()
                drawRoundRect(colors.text, Offset(x + thin / 2, y + thin / 2), Size(tyre.width - thin, tyre.height - thin), round, style = Stroke(thin))
            } else {
                drawRoundRect(colors.accent.copy(alpha = if (anyMarked && level !in WARNED) 0.4f else 1f), Offset(x, y), tyre, round)
            }
        }
    }
}
