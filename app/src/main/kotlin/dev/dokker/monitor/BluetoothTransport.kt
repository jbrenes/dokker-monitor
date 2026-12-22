package dev.dokker.monitor

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothSocket
import dev.dokker.obd.AdapterException
import dev.dokker.obd.ObdTransport
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.UUID
import kotlin.concurrent.thread

/** Classic Bluetooth serial link to an adapter that is already paired in Android's settings. */
@SuppressLint("MissingPermission") // The screen asks first. A revoked permission is handled below.
class BluetoothTransport(private val device: BluetoothDevice) : ObdTransport {
    private val channel = Channel<String>(Channel.UNLIMITED)
    override val incoming get() = channel

    private var socket: BluetoothSocket? = null

    override suspend fun connect() {
        try {
            val open = try {
                open(device.createRfcommSocketToServiceRecord(SERIAL_PORT))
            } catch (e: IOException) {
                currentCoroutineContext().ensureActive()
                // Some low-cost adapters only accept an unauthenticated link.
                open(device.createInsecureRfcommSocketToServiceRecord(SERIAL_PORT))
            }
            socket = open
            startReading(open)
        } catch (e: IOException) {
            throw AdapterException("Could not reach the adapter. Check that it is plugged in, near the phone and not in use by another app.", e)
        } catch (e: SecurityException) {
            throw AdapterException("Android is blocking Bluetooth for this app. Allow \"Nearby devices\" in the app's settings.", e)
        }
    }

    /** BluetoothSocket.connect blocks and ignores coroutine cancellation, so closing it is the only way to stop it. */
    private suspend fun open(candidate: BluetoothSocket): BluetoothSocket = coroutineScope {
        var connected = false
        val closer = launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                awaitCancellation()
            } finally {
                if (!connected) runCatching { candidate.close() }
            }
        }
        withContext(Dispatchers.IO) { candidate.connect() }
        connected = true
        closer.cancel()
        candidate
    }

    private fun startReading(open: BluetoothSocket) {
        thread(name = "obd-reader", isDaemon = true) {
            val buffer = ByteArray(1024)
            try {
                while (true) {
                    val count = open.inputStream.read(buffer)
                    if (count < 0) break
                    channel.trySend(String(buffer, 0, count, Charsets.ISO_8859_1))
                }
                channel.close()
            } catch (e: IOException) {
                channel.close(e)
            }
        }
    }

    override suspend fun write(text: String) {
        val open = socket ?: throw AdapterException("The adapter is not connected.")
        try {
            withContext(Dispatchers.IO) {
                open.outputStream.write(text.toByteArray(Charsets.US_ASCII))
                open.outputStream.flush()
            }
        } catch (e: IOException) {
            throw AdapterException("The connection to the adapter was lost.", e)
        }
    }

    override suspend fun close() {
        withContext(Dispatchers.IO) { runCatching { socket?.close() } }
        channel.close()
    }

    private companion object {
        /** The standard Serial Port Profile, used by ELM327-style adapters. */
        val SERIAL_PORT: UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")
    }
}
