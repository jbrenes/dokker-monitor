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

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val model: MonitorViewModel = viewModel()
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
                        connectSimulator = model::connectSimulator,
                        connect = { address -> findDevice(this, address)?.let(model::connect) },
                        disconnect = model::disconnect,
                        readFaults = model::readFaults,
                        allowBluetooth = {
                            if (Build.VERSION.SDK_INT >= 31) permission.launch(Manifest.permission.BLUETOOTH_CONNECT)
                        },
                        turnOnBluetooth = { turnOn.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE)) },
                        openBluetoothSettings = { startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS)) },
                        shareLog = { shareLog(model.logText()) },
                        log = model.logSource,
                        clearLog = model::clearLog,
                        runPreset = model::runPreset,
                        setPaused = model::setPaused,
                        checkTyres = model::checkTyres,
                        setTyreLabels = model::setTyreLabels,
                        setTyresConfirmed = model::setTyresConfirmed,
                    ),
                )
            }
        }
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
