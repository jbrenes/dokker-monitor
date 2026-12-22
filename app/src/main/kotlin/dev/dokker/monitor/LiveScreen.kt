package dev.dokker.monitor

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.dokker.obd.CarState
import dev.dokker.obd.PidDefinition
import dev.dokker.obd.Pids
import dev.dokker.obd.Reading

private const val STALE_ALPHA = 0.45f

@Composable
fun LiveScreen(car: CarState, now: Long) {
    val known = car.supportedPids.mapNotNull { Pids.definitions[it] }
    val (gauges, tiles) = known.partition { it.pid == Pids.SPEED || it.pid == Pids.RPM }
    LazyVerticalGrid(
        columns = GridCells.Adaptive(150.dp),
        contentPadding = PaddingValues(16.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier.fillMaxSize(),
    ) {
        if (gauges.isNotEmpty()) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                Row(horizontalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterHorizontally)) {
                    for (definition in gauges.sortedByDescending { it.pid }) {
                        Gauge(definition, car.readings[definition.pid], now, car.live, Modifier.weight(1f, fill = false).widthIn(max = 220.dp))
                    }
                }
            }
        }
        items(tiles, key = { it.pid }) { ValueTile(it.name, it, car.readings[it.pid], now, car.live) }
        car.battery?.let { battery ->
            item { Tile("Battery at the socket", "%.1f".format(battery.value), "V", dimmed = !car.live || battery.isOld(now), history = battery.history.map { it.value }) }
        }
    }
}

@Composable
private fun Gauge(definition: PidDefinition, reading: Reading?, now: Long, live: Boolean, modifier: Modifier) {
    val colors = MaterialTheme.colorScheme
    val text = reading?.let { definition.format(it.value) } ?: "–"
    val fraction = reading?.let { ((it.value - definition.min) / (definition.max - definition.min)).coerceIn(0.0, 1.0).toFloat() } ?: 0f
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .aspectRatio(1.1f)
            .alpha(if (live && reading?.isOld(now) != true) 1f else STALE_ALPHA)
            .clearAndSetSemantics { contentDescription = "${definition.name}: $text ${definition.unit}" },
    ) {
        Canvas(Modifier.fillMaxSize().padding(8.dp)) {
            val width = 12.dp.toPx()
            val side = size.width - width
            val stroke = Stroke(width, cap = StrokeCap.Round)
            fun arc(color: Color, sweep: Float) =
                drawArc(color, 150f, sweep, false, Offset(width / 2, width / 2), Size(side, side), style = stroke)
            arc(colors.outlineVariant, 240f)
            if (fraction > 0.005f) arc(colors.primary, 240f * fraction)
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(text, fontSize = 40.sp, fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.displaySmall.tabular())
            Text(definition.unit, color = colors.onSurfaceVariant, style = MaterialTheme.typography.titleSmall)
        }
    }
}

@Composable
private fun ValueTile(title: String, definition: PidDefinition, reading: Reading?, now: Long, live: Boolean) {
    Tile(
        title = title,
        value = reading?.let { definition.format(it.value) } ?: "–",
        unit = definition.unit,
        dimmed = !live || reading?.isOld(now) == true,
        history = reading?.history.orEmpty().map { it.value },
    )
}

@Composable
private fun Tile(title: String, value: String, unit: String, dimmed: Boolean, history: List<Double> = emptyList()) {
    val colors = MaterialTheme.colorScheme
    Column(
        Modifier
            .fillMaxWidth()
            .background(colors.surfaceContainerHigh, RoundedCornerShape(12.dp))
            .padding(horizontal = 14.dp, vertical = 12.dp)
            .alpha(if (dimmed) STALE_ALPHA else 1f)
            .clearAndSetSemantics { contentDescription = "$title: $value $unit" },
    ) {
        Text(title, color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium, minLines = 2, maxLines = 2)
        Row {
            Text(value, Modifier.alignByBaseline(), fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.headlineMedium.tabular())
            Text(" $unit", Modifier.alignByBaseline(), color = colors.onSurfaceVariant, style = MaterialTheme.typography.titleSmall)
        }
        Trend(history, colors.primary)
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
