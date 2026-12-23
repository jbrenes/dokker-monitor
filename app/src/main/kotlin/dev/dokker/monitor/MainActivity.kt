package dev.dokker.monitor

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalView
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.dokker.obd.Phase
import dev.dokker.obd.ScanCsv

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val model: MonitorViewModel = viewModel()
            val engine = model.engine
            val ui by model.ui.collectAsStateWithLifecycle()

            var bluetooth by remember { mutableStateOf<BluetoothStatus>(readBluetooth(this)) }
            LifecycleResumeEffect(Unit) {
                bluetooth = readBluetooth(this@MainActivity)
                onPauseOrDispose { }
            }
            val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
                bluetooth = readBluetooth(this)
                // After two refusals Android stops asking, so the settings page is the only way left.
                if (!granted && !shouldShowRequestPermissionRationale(Manifest.permission.BLUETOOTH_CONNECT)) {
                    startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
                }
            }
            val turnOn = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
                bluetooth = readBluetooth(this)
            }

            val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { target ->
                if (target != null) saveCsv(target, ScanCsv.text(ui.car.scan.results, ui.car.scan.confirmed))
            }
            val notifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
            // Without the permission the scan still runs. Only its notification stays hidden.
            val scanning = { start: () -> Unit ->
                if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                    notifications.launch(Manifest.permission.POST_NOTIFICATIONS)
                }
                start()
                if (engine.session?.state?.value?.scan?.scanning == true) ScanService.start(this)
            }

            val view = LocalView.current
            val keepOn = ui.car.phase == Phase.CONNECTED || ui.car.phase == Phase.RECONNECTING
            DisposableEffect(keepOn) {
                view.keepScreenOn = keepOn
                onDispose { view.keepScreenOn = false }
            }

            MonitorTheme {
                MonitorApp(
                    ui = ui,
                    bluetooth = bluetooth,
                    actions = MonitorActions(
                        connectSimulator = engine::connectSimulator,
                        connect = { address -> findDevice(this, address)?.let(engine::connect) },
                        disconnect = engine::disconnect,
                        readFaults = { engine.session?.requestFaultScan() },
                        allowBluetooth = {
                            if (Build.VERSION.SDK_INT >= 31) permission.launch(Manifest.permission.BLUETOOTH_CONNECT)
                        },
                        turnOnBluetooth = { turnOn.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE)) },
                        openBluetoothSettings = { startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS)) },
                        shareLog = { shareLog(engine.log.text()) },
                        log = model.logSource,
                        clearLog = engine.log::clear,
                        runPreset = { engine.session?.runPreset(it) },
                        setPaused = { engine.session?.setPaused(it) },
                        checkTyres = { engine.session?.checkTyres() },
                        setTyreLabels = { front, rear -> engine.session?.setTyreLabels(front, rear) },
                        setTyresConfirmed = { engine.session?.setTyresConfirmed(it) },
                        setLimits = { id, values -> engine.session?.setLimits(id, values) },
                        readKnownList = { engine.session?.readKnownList() },
                        startScan = { ecu, first, last -> scanning { engine.session?.startScan(ecu, first, last) } },
                        resumeScan = { ecu -> scanning { engine.session?.resumeScan(ecu) } },
                        stopScan = { engine.session?.stopScan() },
                        startReread = { ecu, id -> engine.session?.startReread(ecu, id) },
                        stopReread = { engine.session?.stopReread() },
                        setConfirmed = { key, confirmed -> engine.session?.setConfirmed(key, confirmed) },
                        exportCsv = { export.launch("dokker-renault-values.csv") },
                    ),
                )
            }
        }
    }

    private fun saveCsv(target: Uri, text: String) {
        val saved = runCatching { contentResolver.openOutputStream(target, "wt")!!.use { it.write(text.toByteArray()) } }.isSuccess
        Toast.makeText(this, if (saved) "Results saved" else "Could not save the file. Try another place.", Toast.LENGTH_LONG).show()
    }

    private fun shareLog(text: String) {
        val send = Intent(Intent.ACTION_SEND)
            .setType("text/plain")
            .putExtra(Intent.EXTRA_SUBJECT, "Dokker Monitor log")
            .putExtra(Intent.EXTRA_TEXT, text)
        startActivity(Intent.createChooser(send, null))
    }
}

private fun adapter(context: Context): BluetoothAdapter? =
    context.getSystemService(BluetoothManager::class.java)?.adapter

@SuppressLint("MissingPermission") // Checked on the first lines.
private fun readBluetooth(context: Context): BluetoothStatus {
    val adapter = adapter(context) ?: return BluetoothStatus.Unavailable
    if (Build.VERSION.SDK_INT >= 31 &&
        context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED
    ) return BluetoothStatus.NeedsPermission
    if (!adapter.isEnabled) return BluetoothStatus.Off
    return BluetoothStatus.Ready(
        adapter.bondedDevices.orEmpty()
            .filter { it.type != BluetoothDevice.DEVICE_TYPE_LE }
            .map { PairedDevice(it.name ?: it.address, it.address) }
            .sortedBy { it.name.lowercase() },
    )
}

private fun findDevice(context: Context, address: String): BluetoothDevice? =
    adapter(context)?.getRemoteDevice(address)
