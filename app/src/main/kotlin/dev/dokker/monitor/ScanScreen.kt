package dev.dokker.monitor

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import dev.dokker.obd.EcuAddress
import dev.dokker.obd.Phase
import dev.dokker.obd.Reread
import dev.dokker.obd.ResultFilter
import dev.dokker.obd.SCANNABLE_ECUS
import dev.dokker.obd.ScanActivity
import dev.dokker.obd.ScanKind
import dev.dokker.obd.ScanProgress
import dev.dokker.obd.ScanResult
import dev.dokker.obd.ScanState
import java.util.Locale

fun percent(progress: ScanProgress): String = String.format(Locale.ROOT, "%.1f%%", progress.percent)

fun ScanState.found(ecu: EcuAddress) = results.count { it.ecu == ecu && it.kind == ScanKind.FOUND }

fun timeLeft(seconds: Long): String = when {
    seconds < 60 -> "less than 1 min"
    seconds < 3600 -> "${(seconds + 59) / 60} min"
    else -> "${seconds / 3600} h ${seconds % 3600 / 60} min"
}

/** Up to four hex digits, or null. */
fun readId(text: String): Int? = text.trim().takeIf { it.length in 1..4 }?.toIntOrNull(16)?.takeIf { it >= 0 }

@Composable
fun ScanScreen(ui: MonitorUiState, actions: MonitorActions) {
    val scan = ui.car.scan
    val idle = ui.car.phase == Phase.CONNECTED && scan.activity == ScanActivity.IDLE
    var filter by rememberSaveable { mutableStateOf(ResultFilter.ALL) }
    var open by rememberSaveable { mutableStateOf<String?>(null) }
    val shown = remember(scan.results, filter) { scan.results.filter(filter::accepts) }
    LazyColumn(contentPadding = PaddingValues(16.dp), modifier = Modifier.fillMaxSize()) {
        item {
            Note("These requests only read. The values come from a similar Dacia and are not confirmed on the Dokker.")
            if (ui.car.phase != Phase.CONNECTED) Note("Connect first. Saved results appear once the car is known.")
            Heading("Known list")
            Note("Asks for the values in the app's own list. Takes a few seconds.")
            Button(onClick = actions.readKnownList, enabled = idle) { Text(if (scan.activity == ScanActivity.KNOWN_LIST) "Reading" else "Read known list") }
        }
        item { FullScan(scan, idle, actions) }
        scan.message?.let { text -> item { Message(text, scan.problem) } }
        scan.reread?.let { item { RereadPanel(it, actions.stopReread) } }
        item {
            Heading("Results")
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (option in ResultFilter.entries) {
                    FilterChip(selected = option == filter, onClick = { filter = option }, label = { Text("${option.label} ${scan.results.count(option::accepts)}") })
                }
            }
            OutlinedButton(onClick = actions.exportCsv, enabled = scan.results.isNotEmpty()) { Text("Export as CSV") }
            if (shown.isEmpty()) Note(if (scan.results.isEmpty()) "Nothing yet." else "No results match this filter.")
        }
        items(shown, key = { "${it.ecu.request}:${it.idText}" }) { result ->
            val key = "${result.ecu.request}:${result.idText}"
            ResultRow(result, key in scan.confirmed, expanded = open == key, idle, actions) { open = if (open == key) null else key }
        }
    }
}

@Composable
private fun Heading(text: String) =
    Text(text, style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(top = 20.dp, bottom = 4.dp).semantics { heading() })

@Composable
private fun Message(text: String, problem: Boolean) {
    val colors = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().padding(top = 12.dp)
            .background(if (problem) colors.tertiaryContainer else colors.surfaceContainerHigh, RoundedCornerShape(12.dp)).padding(14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Symbol(if (problem) R.drawable.ic_warning else R.drawable.ic_check, if (problem) colors.tertiary else colors.primary, 22.dp)
        Text(text, Modifier.padding(start = 12.dp), color = if (problem) colors.onTertiaryContainer else colors.onSurface)
    }
}

@Composable
private fun FullScan(scan: ScanState, idle: Boolean, actions: MonitorActions) = Column {
    var ecu by rememberSaveable { mutableStateOf(scan.ecu) }
    var from by rememberSaveable { mutableStateOf("0000") }
    var to by rememberSaveable { mutableStateOf("FFFF") }
    var asking by rememberSaveable { mutableStateOf(false) }
    val shownEcu = if (scan.scanning) scan.ecu else ecu
    val progress = scan.progress[shownEcu]
    Heading("Full scan")
    Note("Tries every identifier on one ECU. The whole range can take 1 to 2 hours. You can stop at any time and resume later, and it goes on with the screen off.")
    Note("Park the car first. The scan pauses if the car moves or the battery stays below 12 V. Live values are slow during a scan.")
    if (!scan.scanning) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (option in SCANNABLE_ECUS) {
            FilterChip(selected = option == ecu, onClick = { ecu = option }, label = { Text("${option.request} ${option.label}") })
        }
    }
    if (progress != null) Progress(scan, shownEcu, progress)
    if (scan.scanning) {
        Button(onClick = actions.stopScan, enabled = scan.activity == ScanActivity.FULL_SCAN) { Text(if (scan.activity == ScanActivity.STOPPING) "Stopping" else "Stop") }
        return@Column
    }
    val first = readId(from)
    val last = readId(to)
    val valid = first != null && last != null && first <= last
    val canResume = progress != null && !progress.finished
    if (canResume) Button(onClick = { actions.resumeScan(ecu) }, enabled = idle) { Text("Resume") }
    Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        IdField("From", from, first == null, Modifier.weight(1f)) { from = it }
        IdField("To", to, last == null || !valid && first != null, Modifier.weight(1f)) { to = it }
    }
    val label = if (progress == null) "Start" else "Start over"
    Row(Modifier.padding(top = 8.dp)) {
        if (canResume) OutlinedButton(onClick = { asking = true }, enabled = idle && valid) { Text(label) }
        else Button(onClick = { asking = true }, enabled = idle && valid) { Text(label) }
    }
    if (asking) AlertDialog(
        onDismissRequest = { asking = false },
        title = { Text(if (progress == null) "Is the car parked?" else "Start over?") },
        text = {
            Text(
                (if (progress == null) "" else "This deletes the saved progress and results of ${ecu.request}. ") +
                    "Only scan with the car parked and the ignition on.",
            )
        },
        confirmButton = {
            TextButton(onClick = {
                asking = false
                if (first != null && last != null) actions.startScan(ecu, first, last)
            }) { Text(if (progress == null) "Start" else "Delete and start over") }
        },
        dismissButton = { TextButton(onClick = { asking = false }) { Text("Cancel") } },
    )
}

@Composable
private fun IdField(label: String, value: String, wrong: Boolean, modifier: Modifier, onChange: (String) -> Unit) = OutlinedTextField(
    value, onValueChange = { text -> if (text.length <= 4) onChange(text.uppercase()) }, modifier, label = { Text(label) }, singleLine = true, isError = wrong,
    textStyle = MaterialTheme.typography.bodyLarge.copy(fontFamily = FontFamily.Monospace),
    keyboardOptions = KeyboardOptions(KeyboardCapitalization.Characters, autoCorrectEnabled = false, keyboardType = KeyboardType.Ascii),
)

@Composable
private fun Progress(scan: ScanState, ecu: EcuAddress, progress: ScanProgress) = Panel {
    val style = MaterialTheme.typography.bodyMedium.tabular()
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Row {
        Text("ECU ${ecu.request}, %04X to %04X".format(progress.first, progress.last), Modifier.weight(1f), style = style)
        Text(if (progress.finished) "Complete" else percent(progress), style = style, fontWeight = FontWeight.SemiBold)
    }
    LinearProgressIndicator(
        progress = { (progress.percent / 100).toFloat() }, modifier = Modifier.fillMaxWidth().padding(vertical = 10.dp),
        color = MaterialTheme.colorScheme.primary, trackColor = MaterialTheme.colorScheme.outlineVariant,
    )
    Text("${scan.found(ecu)} found" + if (scan.scanning) ", now at %04X".format(scan.currentId ?: progress.next) else "", style = style)
    if (scan.scanning) {
        val speed = scan.speed?.let { String.format(Locale.ROOT, "%.0f per second", it) } ?: "Measuring the speed"
        Text(speed + (scan.secondsLeft?.let { ", ${timeLeft(it)} left" } ?: ""), color = muted, style = style)
    } else if (!progress.finished) {
        Text("Next: %04X".format(progress.next), color = muted, style = style)
    }
}

@Composable
private fun ResultRow(result: ScanResult, confirmed: Boolean, expanded: Boolean, idle: Boolean, actions: MonitorActions, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val known = result.known
    HorizontalDivider(color = colors.outlineVariant)
    Column(Modifier.fillMaxWidth().clickable(onClickLabel = if (expanded) "Hide options" else "Show options", onClick = onClick).padding(vertical = 10.dp)) {
        Row {
            Text(result.idText, Modifier.alignByBaseline(), fontFamily = FontFamily.Monospace, fontWeight = FontWeight.SemiBold)
            Text(known?.name ?: if (result.kind == ScanKind.FOUND) "Unknown value" else result.kind.label, Modifier.weight(1f).padding(horizontal = 12.dp).alignByBaseline())
            if (known != null) Text(result.value ?: result.kind.label, Modifier.alignByBaseline(), fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.bodyLarge.tabular())
        }
        val details = listOfNotNull(
            "ECU ${result.ecu.request}", result.raw.ifEmpty { null }, result.code?.let { "code %02X".format(it) },
            known?.let { if (confirmed) "Confirmed on this car" else "Unconfirmed" },
        )
        Text(details.joinToString("  ·  "), color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace))
    }
    if (!expanded) return
    Column(Modifier.padding(bottom = 10.dp)) {
        if (known != null && result.kind == ScanKind.FOUND) Row(
            Modifier.fillMaxWidth().toggleable(confirmed, role = Role.Checkbox) { actions.setConfirmed(known.key, it) }.padding(vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Checkbox(confirmed, onCheckedChange = null)
            Text("I compared this value with the car and it is right", Modifier.padding(start = 12.dp))
        }
        OutlinedButton(onClick = { actions.startReread(result.ecu, result.id) }, enabled = idle) { Text("Re-read repeatedly") }
    }
}

/** A byte that just changed is inverted. One that changed earlier keeps an outline. */
@Composable
private fun RereadPanel(reread: Reread, onStop: () -> Unit) = Panel {
    val colors = MaterialTheme.colorScheme
    val name = ScanResult(reread.ecu, reread.id, ScanKind.FOUND, reread.data)
    Text("Re-reading ${name.idText} on ${reread.ecu.request}", style = MaterialTheme.typography.titleMedium)
    if (reread.count > 0) FlowRow(
        Modifier.padding(vertical = 10.dp).clearAndSetSemantics {
            contentDescription = "Bytes: ${name.raw}. " + if (reread.changedNow.isEmpty()) "No change" else "Changed: " + reread.changedNow.joinToString { "byte ${it + 1}" }
        },
        horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        reread.data.forEachIndexed { i, byte ->
            val shape = RoundedCornerShape(6.dp)
            val now = i in reread.changedNow
            Text(
                "%02X".format(byte), fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.titleMedium,
                color = if (now) colors.onPrimary else colors.onSurface,
                modifier = Modifier.background(if (now) colors.primary else Color.Transparent, shape)
                    .border(1.5.dp, if (i in reread.changedEver) colors.primary else Color.Transparent, shape).padding(horizontal = 7.dp, vertical = 3.dp),
            )
        }
    }
    name.value?.let { Text("${name.known?.name}: $it") }
    Note((reread.problem?.let { "$it. " } ?: "") + "Read ${reread.count} times. Bytes that change are marked.")
    OutlinedButton(onClick = onStop) { Text("Stop re-reading") }
}
