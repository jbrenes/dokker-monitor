package dev.dokker.monitor

import androidx.activity.compose.BackHandler
import androidx.annotation.DrawableRes
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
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
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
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
import dev.dokker.obd.EcuAddress
import dev.dokker.obd.LimitValues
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
    val checkTyres: () -> Unit = {},
    val setTyreLabels: (front: Double?, rear: Double?) -> Unit = { _, _ -> },
    val setTyresConfirmed: (Boolean) -> Unit = {},
    val setLimits: (id: String, values: LimitValues?) -> Unit = { _, _ -> },
    val readKnownList: () -> Unit = {},
    val startScan: (ecu: EcuAddress, first: Int, last: Int) -> Unit = { _, _, _ -> },
    val resumeScan: (EcuAddress) -> Unit = {},
    val stopScan: () -> Unit = {},
    val startReread: (ecu: EcuAddress, id: Int) -> Unit = { _, _ -> },
    val stopReread: () -> Unit = {},
    val setConfirmed: (key: String, confirmed: Boolean) -> Unit = { _, _ -> },
    val exportCsv: () -> Unit = {},
)

enum class Tab(val label: String, @param:DrawableRes val icon: Int) {
    LIVE("Live", R.drawable.ic_live),
    FAULTS("Faults", R.drawable.ic_faults),
    DATA("Car data", R.drawable.ic_data),
    CONNECTION("Connection", R.drawable.ic_connect),
}

/** The views on the Live tab. */
enum class LiveView(val label: String) { DRIVING("Driving"), HEALTH("Engine health"), ALL("All values") }

/** Screens opened from the Connection tab. */
enum class Tool(val label: String) { DEBUG("Debug"), SCAN("Renault scan") }

@Composable
fun MonitorApp(
    ui: MonitorUiState,
    bluetooth: BluetoothStatus,
    actions: MonitorActions,
    startTab: Tab = Tab.CONNECTION,
    startTool: Tool? = null,
    startView: LiveView = LiveView.DRIVING,
) {
    var tab by rememberSaveable { mutableStateOf(startTab) }
    var tool by rememberSaveable { mutableStateOf(startTool) }
    var view by rememberSaveable { mutableStateOf(startView) }
    // The X on the full-screen view brings the tabs back until the phone is turned or Driving is chosen again.
    val sideways = LocalConfiguration.current.let { it.screenWidthDp > it.screenHeightDp }
    var fullScreen by rememberSaveable(sideways) { mutableStateOf(true) }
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
    LaunchedEffect(openTool, car.scan.reread != null) { if (openTool != Tool.SCAN && car.scan.reread != null) actions.stopReread() }
    BackHandler(enabled = openTool != null) { tool = null }
    val driving = tab == Tab.LIVE && view == LiveView.DRIVING && car.hasData
    val alone = driving && sideways && fullScreen
    BackHandler(enabled = alone) { fullScreen = false }
    // Driving is always dark. Everything else follows the phone.
    val scheme = MaterialTheme.colorScheme
    SystemBars(hidden = alone, dark = driving || scheme.background.luminance() < 0.5f)
    MaterialTheme(colorScheme = if (driving) Dark else scheme) { Scaffold(
        topBar = {
            Box(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.background).statusBarsPadding()) {
                StatusBar(ui, wide = LocalConfiguration.current.screenWidthDp >= 600, Modifier.displayCutoutPadding().padding(horizontal = if (alone) 24.dp else 16.dp)) {
                    if (alone) IconButton(onClick = { fullScreen = false }, Modifier.padding(start = 16.dp)) {
                        Icon(painterResource(R.drawable.ic_close), contentDescription = "Leave full screen", tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        },
        bottomBar = {
            // Four labels in a row have no room for the largest font sizes.
            if (!alone) LimitedFont { NavigationBar(containerColor = MaterialTheme.colorScheme.surfaceContainer) {
                for (item in Tab.entries) {
                    NavigationBarItem(
                        selected = tab == item,
                        onClick = {
                            if (tab == item) tool = null
                            tab = item
                        },
                        icon = { Icon(painterResource(item.icon), contentDescription = null) },
                        label = { Text(item.label) },
                        colors = NavigationBarItemDefaults.colors(
                            selectedTextColor = MaterialTheme.colorScheme.onSurface,
                            selectedIconColor = MaterialTheme.colorScheme.onSecondaryContainer,
                            indicatorColor = MaterialTheme.colorScheme.secondaryContainer,
                        ),
                    )
                }
            } }
        },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            val goConnect = {
                tool = null
                tab = Tab.CONNECTION
            }
            when (tab) {
                Tab.LIVE -> if (car.hasData) Column {
                    if (!alone) ViewSwitch(view) {
                        view = it
                        fullScreen = true
                    }
                    when (view) {
                        LiveView.DRIVING -> DrivingScreen(ui, sideways)
                        LiveView.HEALTH -> HealthScreen(ui)
                        LiveView.ALL -> LiveScreen(car, ui.now)
                    }
                } else NotConnected("Live values appear here.", car, goConnect)
                Tab.FAULTS -> if (car.hasData) FaultsScreen(car, actions.readFaults) else NotConnected("Fault codes appear here.", car, goConnect)
                Tab.DATA -> if (car.hasData) DataScreen(ui, actions) else NotConnected("Everything your car can report appears here.", car, goConnect)
                Tab.CONNECTION -> when (openTool) {
                    null -> ConnectionScreen(ui, bluetooth, actions) { tool = it }
                    Tool.DEBUG -> ToolScreen(openTool, onBack = { tool = null }) { DebugScreen(ui, actions) }
                    Tool.SCAN -> ToolScreen(openTool, onBack = { tool = null }) { ScanScreen(ui, actions) }
                }
            }
        }
    } }
}

/** Hides the phone's own bars on the full-screen view, and keeps their icons readable on the others. */
@Composable
private fun SystemBars(hidden: Boolean, dark: Boolean) {
    val view = LocalView.current
    val window = LocalActivity.current?.window ?: return
    DisposableEffect(window, hidden, dark) {
        val bars = WindowCompat.getInsetsController(window, view)
        bars.isAppearanceLightStatusBars = !dark
        bars.isAppearanceLightNavigationBars = !dark
        bars.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        if (hidden) bars.hide(WindowInsetsCompat.Type.systemBars()) else bars.show(WindowInsetsCompat.Type.systemBars())
        onDispose { }
    }
}

@Composable
private fun LimitedFont(content: @Composable () -> Unit) {
    val density = LocalDensity.current
    CompositionLocalProvider(LocalDensity provides Density(density.density, minOf(density.fontScale, 1.3f)), content = content)
}

@Composable
private fun ViewSwitch(selected: LiveView, onSelect: (LiveView) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(8.dp)
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp).background(colors.surfaceContainer, shape).height(IntrinsicSize.Min).selectableGroup()) {
        for (view in LiveView.entries) {
            val on = view == selected
            Text(
                view.label,
                textAlign = TextAlign.Center,
                color = if (on) colors.onSecondaryContainer else colors.onSurfaceVariant,
                style = MaterialTheme.typography.labelLarge,
                modifier = Modifier
                    .weight(1f)
                    .clip(shape)
                    .background(if (on) colors.secondaryContainer else Color.Transparent)
                    .selectable(on, role = Role.Tab) { onSelect(view) }
                    .heightIn(min = 44.dp)
                    .fillMaxHeight()
                    .wrapContentHeight()
                    .padding(horizontal = 4.dp, vertical = 6.dp),
            )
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
