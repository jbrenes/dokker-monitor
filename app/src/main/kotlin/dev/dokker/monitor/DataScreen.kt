package dev.dokker.monitor

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import dev.dokker.obd.CarState
import dev.dokker.obd.Limit
import dev.dokker.obd.LimitValues
import dev.dokker.obd.Limits
import dev.dokker.obd.Pids
import dev.dokker.obd.problem
import dev.dokker.obd.supports
import dev.dokker.obd.values

/** What the car is and how the app judges it. The live numbers are on the Live tab. */
@Composable
fun DataScreen(ui: MonitorUiState, actions: MonitorActions) {
    val car = ui.car
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) {
        Text("This car", style = MaterialTheme.typography.headlineSmall, modifier = Modifier.padding(bottom = 16.dp).semantics { heading() })
        Detail("Vehicle number (VIN)", car.vin ?: "Not reported")
        Detail("Car connection", car.protocol)
        Detail("Computers answering", car.supported.keys.joinToString().ifEmpty { "None" })
        ReportedValues(car)

        Text("Limits", style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(top = 28.dp).semantics { heading() })
        Note("A value outside its minimum and maximum for one minute needs attention. The defaults are starting guesses, not Renault figures.")
        for (limit in car.limits) if (limit.hasRange && car.supports(limit)) LimitEditor(limit, actions)
        TyreSection(ui, actions)
    }
}

/** Names only. The numbers would repeat the Live tab. */
@Composable
private fun ReportedValues(car: CarState) {
    var open by rememberSaveable { mutableStateOf(false) }
    val (reported, missing) = Pids.definitions.values.partition { it.pid in car.supportedPids }
    Detail("Standard values", "${reported.size} reported, ${missing.size} not reported")
    if (open) {
        Text("Reported", fontWeight = FontWeight.SemiBold)
        Note(reported.joinToString { it.name })
        Text("Not reported", fontWeight = FontWeight.SemiBold)
        Note(missing.joinToString { it.name })
    }
    TextButton(onClick = { open = !open }) { Text(if (open) "Hide list" else "Show list") }
}

/** Accepts a comma as well, because many keyboards only offer that. */
fun readNumber(text: String): Double? = text.trim().replace(',', '.').toDoubleOrNull()?.takeIf { it.isFinite() }

@Composable
private fun LimitEditor(limit: Limit, actions: MonitorActions) = Column {
    val now = limit.values!!
    fun text(value: Double?) = value?.toBigDecimal()?.stripTrailingZeros()?.toPlainString().orEmpty()
    var low by rememberSaveable(now) { mutableStateOf(text(now.low)) }
    var high by rememberSaveable(now) { mutableStateOf(text(now.high)) }
    var danger by rememberSaveable(now) { mutableStateOf(text(now.danger)) }
    val numbers = listOfNotNull(readNumber(low), readNumber(high), readNumber(danger).takeIf { now.danger != null })
    val entered = if (numbers.size == (if (now.danger == null) 2 else 3)) LimitValues(numbers[0], numbers[1], numbers.getOrNull(2)) else null
    val problem = if (entered == null) "Enter a number in every field" else limit.problem(entered)
    Text("${limit.name} (${limit.unit})", fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 12.dp, bottom = 4.dp))
    if (limit.engineRunningOnly) Note("Only judged while the engine runs.")
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        LimitField("Minimum", low, problem != null, Modifier.weight(1f)) { low = it }
        LimitField("Maximum", high, problem != null, Modifier.weight(1f)) { high = it }
        if (now.danger != null) LimitField("Danger", danger, problem != null, Modifier.weight(1f)) { danger = it }
    }
    problem?.let { Text(it, Modifier.padding(top = 4.dp), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium) }
    Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        OutlinedButton(onClick = { actions.setLimits(limit.id, entered) }, enabled = problem == null && entered != now) { Text("Save ${limit.name.lowercase()}") }
        if (now != Limits.get(limit.id).values) TextButton(onClick = { actions.setLimits(limit.id, null) }) { Text("Use defaults") }
    }
}

@Composable
private fun LimitField(label: String, value: String, wrong: Boolean, modifier: Modifier, onChange: (String) -> Unit) = OutlinedTextField(
    value, onValueChange = { if (it.length <= 6) onChange(it) }, modifier, label = { Text(label, maxLines = 1) }, singleLine = true, isError = wrong,
    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Next),
)
