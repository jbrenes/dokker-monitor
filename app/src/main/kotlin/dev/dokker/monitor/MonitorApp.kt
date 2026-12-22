package dev.dokker.monitor

import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import dev.dokker.obd.CarState
import dev.dokker.obd.Phase

data class PairedDevice(val name: String, val address: String)

sealed interface BluetoothStatus {
    data object Unavailable : BluetoothStatus
    data object NeedsPermission : BluetoothStatus
    data object Off : BluetoothStatus
    data class Ready(val paired: List<PairedDevice>) : BluetoothStatus
}

class MonitorActions(
    val connectSimulator: () -> Unit = {},
    val connect: (address: String) -> Unit = {},
    val disconnect: () -> Unit = {},
    val readFaults: () -> Unit = {},
    val allowBluetooth: () -> Unit = {},
    val turnOnBluetooth: () -> Unit = {},
    val openBluetoothSettings: () -> Unit = {},
    val shareLog: () -> Unit = {},
)

enum class Tab(val label: String, @param:DrawableRes val icon: Int) {
    LIVE("Live", R.drawable.ic_live),
    FAULTS("Faults", R.drawable.ic_faults),
    DATA("Car data", R.drawable.ic_data),
    CONNECTION("Connection", R.drawable.ic_connect),
}

@Composable
fun MonitorApp(
    ui: MonitorUiState,
    bluetooth: BluetoothStatus,
    actions: MonitorActions,
    startTab: Tab = Tab.CONNECTION,
) {
    var tab by rememberSaveable { mutableStateOf(startTab) }
    var wasConnecting by rememberSaveable { mutableStateOf(false) }
    val car = ui.car
    LaunchedEffect(car.phase) {
        // Show the dashboard once a new connection succeeds, but not after an automatic reconnect.
        if (car.phase == Phase.CONNECTED && wasConnecting) tab = Tab.LIVE
        wasConnecting = car.phase == Phase.CONNECTING
    }
    Scaffold(
        topBar = { Notices(ui) },
        bottomBar = {
            NavigationBar(containerColor = MaterialTheme.colorScheme.surfaceContainer) {
                for (item in Tab.entries) {
                    NavigationBarItem(
                        selected = tab == item,
                        onClick = { tab = item },
                        icon = { Icon(painterResource(item.icon), contentDescription = null) },
                        label = { Text(item.label) },
                    )
                }
            }
        },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            val goConnect = { tab = Tab.CONNECTION }
            when (tab) {
                Tab.LIVE -> if (car.hasData) LiveScreen(car) else NotConnected("Live values appear here.", car, goConnect)
                Tab.FAULTS -> if (car.hasData) FaultsScreen(car, actions.readFaults) else NotConnected("Fault codes appear here.", car, goConnect)
                Tab.DATA -> if (car.hasData) DataScreen(car) else NotConnected("Everything your car can report appears here.", car, goConnect)
                Tab.CONNECTION -> ConnectionScreen(ui, bluetooth, actions)
            }
        }
    }
}

/** True once the car has been scanned. The last values stay visible after the link drops. */
private val CarState.hasData get() = supported.isNotEmpty()

/** Messages that matter on every tab. */
@Composable
private fun Notices(ui: MonitorUiState) {
    val car = ui.car
    Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.background).statusBarsPadding()) {
        if (ui.simulated && car.phase != Phase.IDLE) {
            Notice("Simulated car. These values are invented.")
        }
        when {
            car.phase == Phase.RECONNECTING -> Notice("${car.message}. Values are not updating.", urgent = true)
            car.phase == Phase.FAILED && car.supported.isNotEmpty() -> Notice("Disconnected. Values are not updating.", urgent = true)
            car.phase == Phase.CONNECTED && !car.carAnswering -> Notice("The car stopped answering. Is the ignition on?", urgent = true)
        }
    }
}

@Composable
private fun Notice(text: String, urgent: Boolean = false) {
    val colors = MaterialTheme.colorScheme
    Text(
        text,
        color = if (urgent) colors.onError else colors.onTertiaryContainer,
        style = MaterialTheme.typography.labelLarge,
        modifier = Modifier
            .fillMaxWidth()
            .background(if (urgent) colors.error else colors.tertiaryContainer)
            .padding(horizontal = 16.dp, vertical = 8.dp),
    )
}
