package dev.dokker.monitor

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.selection.toggleable
import dev.dokker.obd.Direction
import dev.dokker.obd.LogEntry
import dev.dokker.obd.LogFilter
import dev.dokker.obd.Phase
import dev.dokker.obd.PresetRun
import dev.dokker.obd.Presets
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** What the log screen needs. The log itself is not part of the UI state, because it changes many times a second. */
class LogSource(val lastId: () -> Long = { 0 }, val entries: () -> List<LogEntry> = { emptyList() })

@Composable
fun DebugScreen(ui: MonitorUiState, actions: MonitorActions) {
    val connected = ui.car.phase == Phase.CONNECTED
    var filter by rememberSaveable { mutableStateOf(LogFilter.ALL) }
    var frozen by rememberSaveable { mutableStateOf(false) }
    var entries by remember { mutableStateOf(actions.log.entries()) }
    var shownId by remember { mutableLongStateOf(-1L) }
    LaunchedEffect(frozen) {
        while (!frozen) {
            val latest = actions.log.lastId()
            if (latest != shownId) {
                shownId = latest
                entries = actions.log.entries()
            }
            delay(300)
        }
    }
    val shown = remember(entries, filter) { LogFilter.apply(entries, filter).asReversed() }
    LazyColumn(contentPadding = PaddingValues(16.dp), modifier = Modifier.fillMaxSize()) {
        item { Requests(ui, connected, actions) }
        item {
            Text("Live exchange", style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(top = 28.dp))
            Note(
                "Newest first. This is the conversation between the app, the adapter and the ECUs it asks. " +
                    "It is not all the traffic on the car's CAN bus. The adapter does not show the rest.",
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { frozen = !frozen }) { Text(if (frozen) "Continue" else "Pause") }
                OutlinedButton(onClick = {
                    actions.clearLog()
                    entries = emptyList()
                }) { Text("Clear") }
                ShareLogButton(actions.shareLog)
            }
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (option in LogFilter.options(entries)) {
                    FilterChip(selected = option == filter, onClick = { filter = option }, label = { Text(LogFilter.label(option)) })
                }
            }
        }
        if (shown.isEmpty()) item { Note(if (entries.isEmpty()) "Nothing yet. Connect to see the conversation." else "No lines match this filter.") }
        items(shown, key = { it.id }) { LogLine(it) }
    }
}

@Composable
private fun Requests(ui: MonitorUiState, connected: Boolean, actions: MonitorActions) = Column {
    val run = ui.car.preset
    Note(if (connected) "Each button sends one read-only request." else "Connect first. The requests need a working adapter.")
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (preset in Presets.all) {
            OutlinedButton(onClick = { actions.runPreset(preset.request) }, enabled = connected && run?.running != true) {
                Text(preset.request, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.SemiBold)
                Text("  ${preset.label}")
            }
        }
        OutlinedButton(onClick = actions.checkTyres, enabled = connected && !ui.car.tyres.checking) { Text("Check tyre pressure") }
    }
    Row(
        Modifier
            .fillMaxWidth()
            .toggleable(ui.car.paused, enabled = connected, role = Role.Switch, onValueChange = actions.setPaused)
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text("Pause live values")
            Text(
                "Keeps the log readable. One short check every few seconds still shows whether the car answers. Live values continue when you leave this screen.",
                color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium,
            )
        }
        Switch(ui.car.paused, onCheckedChange = null, enabled = connected)
    }
    run?.let { PresetResult(it) }
    if (ui.car.tyres.steps.isNotEmpty() || ui.car.tyres.lastCheck != null) TyreCheckResult(ui.car.tyres)
}

@Composable
private fun PresetResult(run: PresetRun) = Panel {
    Text(run.request, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.SemiBold)
    if (run.running) {
        Text("Waiting for the reply")
        return@Panel
    }
    Text(run.result, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(vertical = 4.dp))
    SelectionContainer { Text(run.lines.joinToString("\n").ifEmpty { "No reply" }, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodyMedium) }
    run.responseMs?.let { Text("Reply after $it ms", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium) }
}

@Composable
fun Panel(modifier: Modifier = Modifier, content: @Composable () -> Unit) = Column(
    modifier
        .fillMaxWidth()
        .padding(vertical = 8.dp)
        .background(MaterialTheme.colorScheme.surfaceContainerHigh, RoundedCornerShape(12.dp))
        .padding(14.dp),
) { content() }

@Composable
fun Note(text: String) = Text(
    text,
    color = MaterialTheme.colorScheme.onSurfaceVariant,
    style = MaterialTheme.typography.bodyMedium,
    modifier = Modifier.padding(vertical = 6.dp),
)

private val clock = SimpleDateFormat("HH:mm:ss.SSS", Locale.ROOT)

@Composable
private fun LogLine(entry: LogEntry) {
    val colors = MaterialTheme.colorScheme
    HorizontalDivider(color = colors.outlineVariant)
    Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        val who = when (entry.direction) {
            Direction.SENT -> if (entry.toCar) "App → car" else "App → adapter"
            Direction.RECEIVED -> "${entry.ecu ?: "Adapter"} → app"
            Direction.NOTE -> "Note"
        }
        Row {
            Text(who, Modifier.weight(1f), color = if (entry.toCar) colors.primary else colors.onSurfaceVariant, style = MaterialTheme.typography.labelMedium)
            Text(
                listOfNotNull(entry.responseMs?.let { "$it ms" }, clock.format(Date(entry.at))).joinToString("  "),
                color = colors.onSurfaceVariant, style = MaterialTheme.typography.labelMedium.tabular(),
            )
        }
        Text(entry.text, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodyMedium)
        if (entry.explanation.isNotEmpty()) {
            Text((if (entry.error) "Problem. " else "") + entry.explanation, color = if (entry.error) colors.error else colors.onSurface, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

/** Always warns first: the log holds the car's VIN. */
@Composable
fun ShareLogButton(share: () -> Unit) {
    var asking by rememberSaveable { mutableStateOf(false) }
    OutlinedButton(onClick = { asking = true }) { Text("Share log") }
    if (asking) AlertDialog(
        onDismissRequest = { asking = false },
        title = { Text("Share the log?") },
        text = { Text("The log can contain your car's vehicle number (VIN), which identifies the car. Only share it with people you trust.") },
        confirmButton = {
            TextButton(onClick = {
                asking = false
                share()
            }) { Text("Share") }
        },
        dismissButton = { TextButton(onClick = { asking = false }) { Text("Cancel") } },
    )
}
