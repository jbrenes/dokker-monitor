package dev.dokker.monitor

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.dp
import dev.dokker.obd.CarState
import dev.dokker.obd.Pids
import dev.dokker.obd.Reading
import dev.dokker.obd.isOld

private class Value(val title: String, val text: String, val unit: String, val reading: Reading?)

/** Everything the car reports, in cards of the same style as Driving. */
@Composable
fun LiveScreen(car: CarState, now: Long) {
    val first = listOf(Pids.SPEED, Pids.RPM)
    val known = car.supportedPids.mapNotNull { Pids.definitions[it] }.sortedBy { first.indexOf(it.pid).takeIf { i -> i >= 0 } ?: first.size }
    val values = known.map { definition ->
        val reading = car.readings[definition.pid]
        Value(definition.name, reading?.let { definition.format(it.value) } ?: "–", definition.unit, reading)
    } + listOfNotNull(car.battery?.let { Value("Battery at socket", "%.1f".format(it.value), "V", it) })
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val narrowest = 150.dp * (LocalDensity.current.fontScale * 0.8f).coerceAtLeast(1f)
        val columns = ((maxWidth - 32.dp + CARD_GAP) / (narrowest + CARD_GAP)).toInt().coerceAtLeast(1)
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(CARD_GAP)) {
            for (row in values.chunked(columns)) Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(CARD_GAP)) {
                for (value in row) ValueCard(value, value.reading != null && car.isOld(value.reading, now), Modifier.weight(1f).fillMaxHeight())
                repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

@Composable
private fun ValueCard(value: Value, old: Boolean, modifier: Modifier) {
    val colors = cardColors(Alarm.NONE, old)
    Column(
        modifier.card(colors).padding(horizontal = CARD_PADDING, vertical = 12.dp)
            .clearAndSetSemantics { contentDescription = "${value.title}: ${value.text} ${value.unit}" },
        verticalArrangement = Arrangement.SpaceBetween,
    ) {
        CardTitle(value.title, colors, maxLines = 2)
        Column {
            CardNumber(value.text, value.unit, colors, size = MANY_CARDS_NUMBER)
            Trend(value.reading?.history.orEmpty().map { it.value }, colors.accent)
        }
    }
}

/** Recent values, scaled to their own range. Flat lines stay flat. */
@Composable
private fun Trend(history: List<Double>, color: Color) {
    Canvas(Modifier.fillMaxWidth().padding(top = 6.dp).height(24.dp)) {
        if (history.size < 2) return@Canvas
        val low = history.min()
        val range = history.max() - low
        val path = Path()
        history.forEachIndexed { i, value ->
            val x = size.width * i / (history.size - 1)
            val y = if (range == 0.0) size.height / 2 else (size.height * (1 - (value - low) / range)).toFloat()
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        drawPath(path, color, style = Stroke(1.5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}
