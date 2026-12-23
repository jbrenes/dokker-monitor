package dev.dokker.monitor

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import dev.dokker.obd.Phase
import dev.dokker.obd.TyreStatus
import dev.dokker.obd.Tyres
import dev.dokker.obd.tyresOld
import java.text.DateFormat
import java.util.Date

/** The tyre part of Car data: what the check found, the label pressures and the gauge confirmation. */
@Composable
fun TyreSection(ui: MonitorUiState, actions: MonitorActions) = Column(Modifier.fillMaxWidth()) {
    val tyres = ui.car.tyres
    val connected = ui.car.phase == Phase.CONNECTED
    Text("Tyre pressure", style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(top = 28.dp).semantics { heading() })
    val result = tyres.result
    Text(
        when {
            tyres.checking -> "Checking"
            result != null -> result.label
            else -> "Not checked yet"
        },
        style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 8.dp),
    )
    if (!tyres.checking) result?.let { Note(it.explanation) }
    tyres.checkedAt?.let { Note("Checked on " + DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(it))) }
    tyres.rawReply?.let { SelectionContainer { Text(it, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall) } }
    if (tyres.panel && tyres.readAt != null) {
        val old = if (ui.car.tyresOld(ui.now)) " (${age(ui.now - tyres.readAt!!)} old)" else ""
        Text(tyres.spoken().replaceFirstChar { it.uppercase() } + old, Modifier.padding(vertical = 6.dp))
        Note("This is what the car reports. It may repeat an older reading after parking.")
    }
    OutlinedButton(onClick = actions.checkTyres, enabled = connected && !tyres.checking) { Text("Check again") }
    if (!tyres.panel) return@Column
    LabelPressures(tyres, actions)
    Row(
        Modifier.fillMaxWidth().padding(top = 8.dp).toggleable(tyres.confirmed, role = Role.Checkbox, onValueChange = actions.setTyresConfirmed).padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(tyres.confirmed, onCheckedChange = null)
        Column(Modifier.padding(start = 12.dp)) {
            Text("I checked these readings with a gauge")
            Text(
                "Compare all four wheels with cold tyres. Until then, the panel says \"Unconfirmed\".",
                color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium,
            )
        }
    }
}

/** Accepts a comma as well, because many keyboards only offer that. Null means that it is not a believable pressure. */
fun readPressure(text: String): Double? = text.trim().replace(',', '.').toDoubleOrNull()?.takeIf { it in Tyres.LABEL_RANGE }

@Composable
private fun LabelPressures(tyres: TyreStatus, actions: MonitorActions) {
    var front by rememberSaveable(tyres.frontLabel) { mutableStateOf(tyres.frontLabel?.toString().orEmpty()) }
    var rear by rememberSaveable(tyres.rearLabel) { mutableStateOf(tyres.rearLabel?.toString().orEmpty()) }
    val entered = readPressure(front) to readPressure(rear)
    Text("Pressures on the car's label", fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 16.dp))
    Note("In bar. The app uses them to notice a tyre that is low or over-inflated.")
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        PressureField("Front", front, Modifier.weight(1f)) { front = it }
        PressureField("Rear", rear, Modifier.weight(1f)) { rear = it }
    }
    val changed = entered != (tyres.frontLabel to tyres.rearLabel)
    OutlinedButton(
        onClick = { actions.setTyreLabels(entered.first, entered.second) },
        enabled = changed && entered.first != null && entered.second != null, modifier = Modifier.padding(top = 8.dp),
    ) { Text("Save") }
}

@Composable
private fun PressureField(label: String, value: String, modifier: Modifier, onChange: (String) -> Unit) {
    val wrong = value.isNotBlank() && readPressure(value) == null
    OutlinedTextField(
        value, onValueChange = { if (it.length <= 5) onChange(it) }, modifier, label = { Text(label) }, suffix = { Text("bar") }, singleLine = true, isError = wrong,
        supportingText = if (wrong) ({ Text("From 1 to 5 bar") }) else null,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Next),
    )
}

/** What each request of the last check returned, for the debug screen. */
@Composable
fun TyreCheckResult(tyres: TyreStatus) = Panel {
    Text("Tyre pressure check", style = MaterialTheme.typography.titleMedium)
    for (step in tyres.steps) Column(Modifier.padding(top = 10.dp)) {
        Text(step.request, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.SemiBold)
        Text(step.meaning, style = MaterialTheme.typography.bodyMedium)
        SelectionContainer { Text(step.lines.joinToString("\n").ifEmpty { "No reply" }, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodyMedium) }
        Text("Reply after ${step.responseMs} ms", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
    }
    Text(
        if (tyres.checking) "Checking" else "Result: " + tyres.lastCheck.orEmpty(),
        fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 12.dp),
    )
}
