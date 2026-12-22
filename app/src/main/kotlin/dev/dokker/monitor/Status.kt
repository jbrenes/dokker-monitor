package dev.dokker.monitor

import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.dokker.obd.AdapterStatus
import dev.dokker.obd.CarState
import dev.dokker.obd.CarStatus

/** An age such as "12 s", "4 min" or "3 h". */
fun age(ms: Long): String {
    val seconds = (ms / 1000).coerceAtLeast(0)
    return when {
        seconds < 120 -> "$seconds s"
        seconds < 120 * 60 -> "${seconds / 60} min"
        seconds < 48 * 3600 -> "${seconds / 3600} h"
        else -> "${seconds / 86_400} days"
    }
}

/** How long the car has been silent, or null if it never answered. */
fun CarState.silentFor(now: Long): Long? = lastEcuReplyAt?.let { now - it }

private fun AdapterStatus.label(long: Boolean) = when (this) {
    AdapterStatus.DISCONNECTED -> "Disconnected"
    AdapterStatus.CONNECTING -> "Connecting"
    AdapterStatus.CONNECTED -> "Connected"
    AdapterStatus.RECONNECTING -> "Reconnecting"
    AdapterStatus.FAILED -> "Failed"
}.let { if (long) "Adapter ${it.lowercase()}" else it }

private fun CarStatus.label(car: CarState, now: Long) = when (this) {
    CarStatus.NO_DATA -> "No data"
    CarStatus.SEARCHING -> "Searching"
    CarStatus.RECEIVING -> "Receiving data"
    CarStatus.STOPPED -> "Stopped answering" + (car.silentFor(now)?.let { " · ${age(it)}" } ?: "")
}

/** The two connection indicators and the simulated-car label. Shown at the top of every screen. */
@Composable
fun StatusBar(ui: MonitorUiState, wide: Boolean, modifier: Modifier = Modifier, end: @Composable RowScope.() -> Unit = {}) {
    val car = ui.car
    val colors = MaterialTheme.colorScheme
    var details by rememberSaveable { mutableStateOf(false) }
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        FlowRow(
            Modifier
                .weight(1f)
                .clickable(onClickLabel = "Show connection details", role = Role.Button) { details = true }
                .semantics(mergeDescendants = true) {}
                .heightIn(min = 48.dp)
                .padding(vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(if (wide) 24.dp else 16.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            val adapter = car.adapterStatus
            Indicator(
                R.drawable.ic_connect, adapter.label(wide),
                when (adapter) {
                    AdapterStatus.CONNECTED -> colors.primary
                    AdapterStatus.CONNECTING, AdapterStatus.RECONNECTING -> colors.tertiary
                    AdapterStatus.FAILED -> colors.error
                    AdapterStatus.DISCONNECTED -> colors.onSurfaceVariant
                },
                colored = adapter == AdapterStatus.FAILED,
            )
            val status = car.carStatus
            Indicator(
                if (status == CarStatus.RECEIVING || status == CarStatus.SEARCHING) R.drawable.ic_car else R.drawable.ic_car_off,
                status.label(car, ui.now),
                when (status) {
                    CarStatus.RECEIVING -> colors.primary
                    CarStatus.SEARCHING -> colors.tertiary
                    CarStatus.STOPPED -> colors.error
                    CarStatus.NO_DATA -> colors.onSurfaceVariant
                },
                colored = status == CarStatus.STOPPED,
            )
        }
        if (ui.simulated) SimulatedLabel()
        end()
    }
    if (details) StatusDetails(ui) { details = false }
}

@Composable
private fun Indicator(@DrawableRes icon: Int, label: String, color: Color, colored: Boolean) = Row(verticalAlignment = Alignment.CenterVertically) {
    Icon(painterResource(icon), contentDescription = null, tint = color, modifier = Modifier.size(20.dp))
    Text(
        label, Modifier.padding(start = 6.dp), color = if (colored) color else MaterialTheme.colorScheme.onSurface,
        style = MaterialTheme.typography.labelLarge.tabular(), maxLines = 1,
    )
}

@Composable
private fun SimulatedLabel() = Text(
    "Simulated car",
    color = MaterialTheme.colorScheme.onTertiaryContainer,
    style = MaterialTheme.typography.labelLarge,
    maxLines = 1,
    modifier = Modifier
        .padding(start = 8.dp)
        .background(MaterialTheme.colorScheme.tertiaryContainer, RoundedCornerShape(6.dp))
        .padding(horizontal = 10.dp, vertical = 3.dp),
)

@Composable
private fun StatusDetails(ui: MonitorUiState, onClose: () -> Unit) {
    val car = ui.car
    AlertDialog(
        onDismissRequest = onClose,
        confirmButton = { TextButton(onClick = onClose) { Text("Close") } },
        title = { Text("Connection details") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (ui.simulated) Text("This is the simulated car. The values are invented.")
                Fact("Last valid reply from the car", car.silentFor(ui.now)?.let { "${age(it)} ago" } ?: "None yet")
                Fact("Adapter", car.adapter.ifEmpty { "None yet" })
                Fact("Protocol", car.protocol.ifEmpty { "Not known yet" })
                Fact("Socket voltage", car.battery?.let { "%.1f V".format(it.value) + if (it.isOld(ui.now)) ", ${age(it.age(ui.now))} old" else "" } ?: "Not read yet")
                Fact(
                    "ECUs that answered",
                    car.ecuReplies.entries.sortedBy { it.key }.joinToString("\n") { (ecu, at) -> "$ecu, ${age(ui.now - at)} ago" }.ifEmpty { "None yet" },
                )
                Fact("Last error", car.lastError ?: "None")
            }
        },
    )
}

@Composable
private fun Fact(label: String, value: String) = Column(Modifier.semantics(mergeDescendants = true) {}) {
    Text(label, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
    Text(value, style = MaterialTheme.typography.bodyLarge.tabular(), color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.Medium)
}
