package dev.dokker.monitor

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.dokker.obd.Pids

private const val STATUS_PID = 0x01

@Composable
fun DataScreen(ui: MonitorUiState, actions: MonitorActions) {
    val car = ui.car
    val supported = car.supportedPids.filterNot(Pids::isSupportMask)
    val missing = Pids.definitions.values.filter { it.pid !in supported }
    LazyColumn(contentPadding = PaddingValues(16.dp), modifier = Modifier.fillMaxSize()) {
        item {
            Text("What the car reports", style = MaterialTheme.typography.headlineSmall)
            Text(
                "${supported.size} standard values. For fuel level, particulate filter data and other Renault-specific values, open Renault values on the Connection tab.",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 4.dp, bottom = 12.dp),
            )
        }
        items(supported) { pid ->
            val definition = Pids.definitions[pid]
            val reading = car.readings[pid]
            DataRow(
                pid = pid,
                name = definition?.name ?: if (pid == STATUS_PID) "Engine light and fault count" else "Not decoded by this app yet",
                value = when {
                    pid == STATUS_PID -> "see Faults"
                    definition == null -> ""
                    reading == null -> "–"
                    else -> "${definition.format(reading.value)} ${definition.unit}".trim()
                },
            )
        }
        item { TyreSection(ui, actions) }
        item {
            Text("Not reported by the car", style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(top = 28.dp, bottom = 8.dp))
        }
        items(missing, key = { "missing ${it.pid}" }) { DataRow(it.pid, it.name, "", muted = true) }
    }
}

@Composable
private fun DataRow(pid: Int, name: String, value: String, muted: Boolean = false) {
    val colors = MaterialTheme.colorScheme
    HorizontalDivider(color = colors.outlineVariant)
    Row(Modifier.fillMaxWidth().padding(vertical = 12.dp)) {
        Text("%02X".format(pid), Modifier.width(36.dp).alignByBaseline(), color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium.tabular())
        Text(name, Modifier.weight(1f).alignByBaseline(), color = if (muted) colors.onSurfaceVariant else colors.onSurface)
        Text(value, Modifier.padding(start = 12.dp).alignByBaseline(), fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.bodyLarge.tabular())
    }
}
