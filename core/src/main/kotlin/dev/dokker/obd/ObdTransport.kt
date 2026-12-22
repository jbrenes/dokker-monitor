package dev.dokker.obd

import kotlinx.coroutines.channels.ReceiveChannel
import java.io.IOException

/** A text link to an ELM327-style adapter: Bluetooth on a phone, or the simulator. */
interface ObdTransport {
    /** Text as it arrives. Chunks may split a reply anywhere. Closes when the link drops. */
    val incoming: ReceiveChannel<String>

    @Throws(IOException::class)
    suspend fun connect()

    @Throws(IOException::class)
    suspend fun write(text: String)

    suspend fun close()
}

/** The adapter link broke or the adapter stopped answering. */
open class AdapterException(message: String, cause: Throwable? = null) : IOException(message, cause)

/** The adapter works, but no car computer replied. */
class CarNotAnsweringException(message: String) : AdapterException(message)
