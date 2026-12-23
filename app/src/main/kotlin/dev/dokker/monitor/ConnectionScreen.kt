package dev.dokker.monitor

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import dev.dokker.obd.CarState
import dev.dokker.obd.Phase
import dev.dokker.obd.SimScenario

/** Digits of equal width, so changing numbers do not jump around. */
fun TextStyle.tabular() = copy(fontFeatureSettings = "tnum")

@Composable
fun ConnectionScreen(ui: MonitorUiState, bluetooth: BluetoothStatus, actions: MonitorActions, openTool: (Tool) -> Unit) {
    val car = ui.car
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) {
        Tools(openTool)
        when (car.phase) {
            Phase.CONNECTED -> Connected(car, actions)
            Phase.CONNECTING, Phase.RECONNECTING -> Connecting(car, actions)
            Phase.IDLE, Phase.FAILED -> Choose(car, bluetooth, actions)
        }
        Version()
    }
}

@Composable
private fun Connected(car: CarState, actions: MonitorActions) {
    Text("This car", style = MaterialTheme.typography.headlineSmall, modifier = Modifier.padding(bottom = 16.dp))
    Detail("Adapter", car.adapter)
    Detail("Car connection", car.protocol)
    Detail("Vehicle number (VIN)", car.vin ?: "Not reported")
    Detail("Computers answering", car.supported.keys.joinToString().ifEmpty { "None" })
    Row(Modifier.padding(top = 24.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Button(onClick = actions.disconnect) { Text("Disconnect") }
        ShareLogButton(actions.shareLog)
    }
}

@Composable
private fun Detail(label: String, value: String) {
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    Column(Modifier.fillMaxWidth().padding(vertical = 12.dp)) {
        Text(label, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
        Text(value, style = MaterialTheme.typography.bodyLarge)
    }
}

@Composable
private fun Connecting(car: CarState, actions: MonitorActions) {
    Row(Modifier.padding(vertical = 24.dp), verticalAlignment = Alignment.CenterVertically) {
        CircularProgressIndicator(Modifier.size(28.dp), strokeWidth = 3.dp)
        Text(car.message, Modifier.padding(start = 16.dp), style = MaterialTheme.typography.titleMedium)
    }
    OutlinedButton(onClick = actions.disconnect) { Text("Cancel") }
}

@Composable
private fun Choose(car: CarState, bluetooth: BluetoothStatus, actions: MonitorActions) {
    val colors = MaterialTheme.colorScheme
    if (car.phase == Phase.FAILED) {
        Text("What went wrong", style = MaterialTheme.typography.headlineSmall, color = colors.error)
        Text(car.message, Modifier.padding(top = 4.dp))
        Column(Modifier.padding(top = 8.dp, bottom = 16.dp)) { ShareLogButton(actions.shareLog) }
    }
    Text("Your adapter", style = MaterialTheme.typography.headlineSmall)
    when (bluetooth) {
        BluetoothStatus.Unavailable -> Hint("This device has no Bluetooth, so only the simulated car works here.")
        BluetoothStatus.NeedsPermission -> {
            Hint("Android needs your permission before the app can use a Bluetooth adapter.")
            Button(onClick = actions.allowBluetooth) { Text("Allow Bluetooth") }
        }
        BluetoothStatus.Off -> {
            Hint("Bluetooth is off.")
            Button(onClick = actions.turnOnBluetooth) { Text("Turn on Bluetooth") }
        }
        is BluetoothStatus.Ready -> Paired(bluetooth.paired, actions)
    }
    HorizontalDivider(Modifier.padding(vertical = 24.dp), color = colors.outlineVariant)
    Text("No adapter yet?", style = MaterialTheme.typography.titleLarge)
    Hint("Try the app with a simulated Dokker on a short drive.")
    Simulator(actions)
}

@Composable
private fun Simulator(actions: MonitorActions) {
    var scenario by rememberSaveable { mutableStateOf(SimScenario.NORMAL) }
    var choosing by remember { mutableStateOf(false) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("Situation:", color = MaterialTheme.colorScheme.onSurfaceVariant)
        Box {
            TextButton(onClick = { choosing = true }) { Text(scenario.label) }
            DropdownMenu(expanded = choosing, onDismissRequest = { choosing = false }) {
                for (option in SimScenario.entries) DropdownMenuItem(
                    text = { Text(option.label) },
                    onClick = {
                        scenario = option
                        choosing = false
                    },
                )
            }
        }
    }
    Button(onClick = { actions.connectSimulator(scenario) }) { Text("Start simulated car") }
}

/** Screens for testing the connection and the car. At the top, so that nobody has to scroll to find them. */
@Composable
private fun Tools(open: (Tool) -> Unit) = FlowRow(Modifier.padding(bottom = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
    for (tool in Tool.entries) OutlinedButton(onClick = { open(tool) }) { Text(tool.label) }
}

/** Tells builds apart when something looks different from what is expected. */
@Composable
private fun Version() {
    val context = LocalContext.current
    val name = remember { context.packageManager.getPackageInfo(context.packageName, 0).versionName }
    Text("Dokker Monitor $name", Modifier.padding(top = 24.dp), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
}

@Composable
private fun Paired(paired: List<PairedDevice>, actions: MonitorActions) {
    Hint(
        if (paired.isEmpty()) "Plug the adapter into the car, turn the ignition on, and pair it in Android's Bluetooth settings. Then come back here."
        else "Turn the ignition on, then choose your adapter.",
    )
    for (device in paired) {
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(device.name, Modifier.weight(1f).padding(end = 12.dp), style = MaterialTheme.typography.bodyLarge)
            Button(onClick = { actions.connect(device.address) }) { Text("Connect") }
        }
    }
    OutlinedButton(onClick = actions.openBluetoothSettings, modifier = Modifier.padding(top = 8.dp)) { Text("Open Bluetooth settings") }
    Hint("Bluetooth Low Energy adapters, such as the OBDLink CX, are not supported yet.")
}

@Composable
private fun Hint(text: String) = Text(
    text,
    color = MaterialTheme.colorScheme.onSurfaceVariant,
    modifier = Modifier.padding(top = 4.dp, bottom = 12.dp),
)

@Composable
fun NotConnected(what: String, car: CarState, onConnect: () -> Unit) {
    Column(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
        val busy = car.phase == Phase.CONNECTING
        Text(if (busy) car.message else what, style = MaterialTheme.typography.titleMedium)
        Button(onClick = onConnect, modifier = Modifier.padding(top = 16.dp)) { Text(if (busy) "Show connection" else "Connect") }
    }
}
