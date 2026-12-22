package dev.dokker.monitor

import androidx.activity.compose.BackHandler
import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import dev.dokker.obd.CarState
import dev.dokker.obd.Phase
import dev.dokker.obd.SimScenario

data class PairedDevice(val name: String, val address: String)

sealed interface BluetoothStatus {
    data object Unavailable : BluetoothStatus
    data object NeedsPermission : BluetoothStatus
    data object Off : BluetoothStatus
    data class Ready(val paired: List<PairedDevice>) : BluetoothStatus
}

class MonitorActions(
    val connectSimulator: (SimScenario) -> Unit = {},
    val connect: (address: String) -> Unit = {},
    val disconnect: () -> Unit = {},
    val readFaults: () -> Unit = {},
    val allowBluetooth: () -> Unit = {},
    val turnOnBluetooth: () -> Unit = {},
    val openBluetoothSettings: () -> Unit = {},
    val shareLog: () -> Unit = {},
    val log: LogSource = LogSource(),
    val clearLog: () -> Unit = {},
    val runPreset: (request: String) -> Unit = {},
    val setPaused: (Boolean) -> Unit = {},
)

enum class Tab(val label: String, @param:DrawableRes val icon: Int) {
    LIVE("Live", R.drawable.ic_live),
    FAULTS("Faults", R.drawable.ic_faults),
    DATA("Car data", R.drawable.ic_data),
    CONNECTION("Connection", R.drawable.ic_connect),
}

/** Screens opened from the Connection tab. */
enum class Tool(val label: String) { DEBUG("Debug") }

@Composable
fun MonitorApp(
    ui: MonitorUiState,
    bluetooth: BluetoothStatus,
    actions: MonitorActions,
    startTab: Tab = Tab.CONNECTION,
    startTool: Tool? = null,
) {
    var tab by rememberSaveable { mutableStateOf(startTab) }
    var tool by rememberSaveable { mutableStateOf(startTool) }
    var wasConnecting by rememberSaveable { mutableStateOf(false) }
    val car = ui.car
    LaunchedEffect(car.phase) {
        // Show the dashboard once a new connection succeeds, but not after an automatic reconnect.
        if (car.phase == Phase.CONNECTED && wasConnecting) tab = Tab.LIVE
        wasConnecting = car.phase == Phase.CONNECTING
    }
    val openTool = tool.takeIf { tab == Tab.CONNECTION }
    // Pausing is only for reading the log, so it never outlives the debug screen.
    LaunchedEffect(openTool, car.paused) { if (openTool != Tool.DEBUG && car.paused) actions.setPaused(false) }
    BackHandler(enabled = openTool != null) { tool = null }
    Scaffold(
        topBar = {
            Box(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.background).statusBarsPadding()) {
                StatusBar(ui, wide = LocalConfiguration.current.screenWidthDp >= 600, Modifier.padding(horizontal = 16.dp))
            }
        },
        bottomBar = {
            NavigationBar(containerColor = MaterialTheme.colorScheme.surfaceContainer) {
                for (item in Tab.entries) {
                    NavigationBarItem(
                        selected = tab == item,
                        onClick = {
                            if (tab == item) tool = null
                            tab = item
                        },
                        icon = { Icon(painterResource(item.icon), contentDescription = null) },
                        label = { Text(item.label) },
                    )
                }
            }
        },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            val goConnect = {
                tool = null
                tab = Tab.CONNECTION
            }
            when (tab) {
                Tab.LIVE -> if (car.hasData) LiveScreen(car, ui.now) else NotConnected("Live values appear here.", car, goConnect)
                Tab.FAULTS -> if (car.hasData) FaultsScreen(car, actions.readFaults) else NotConnected("Fault codes appear here.", car, goConnect)
                Tab.DATA -> if (car.hasData) DataScreen(car) else NotConnected("Everything your car can report appears here.", car, goConnect)
                Tab.CONNECTION -> when (openTool) {
                    null -> ConnectionScreen(ui, bluetooth, actions) { tool = it }
                    Tool.DEBUG -> ToolScreen(openTool, onBack = { tool = null }) { DebugScreen(ui, actions) }
                }
            }
        }
    }
}

@Composable
private fun ToolScreen(tool: Tool, onBack: () -> Unit, content: @Composable () -> Unit) = Column(Modifier.fillMaxSize()) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onBack) { Icon(painterResource(R.drawable.ic_back), contentDescription = "Back to Connection") }
        Text(tool.label, style = MaterialTheme.typography.headlineSmall)
    }
    content()
}

/** True once the car has been scanned. The last values stay visible after the link drops. */
val CarState.hasData get() = supported.isNotEmpty()
