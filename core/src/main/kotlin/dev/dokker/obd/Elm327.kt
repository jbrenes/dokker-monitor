package dev.dokker.obd

import kotlinx.coroutines.channels.ClosedReceiveChannelException
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException

/** Speaks to the adapter, one command at a time. Not safe to call from two coroutines at once. */
class Elm327(private val link: ObdTransport, private val log: (String) -> Unit = {}) {
    private var headerDigits = 3

    var name: String = "Unknown adapter"
        private set
    var protocol: String = ""
        private set

    /** Resets the adapter and finds the car. Throws if either does not answer. */
    suspend fun initialise() {
        name = command("ATZ").lastOrNull { it.isNotBlank() } ?: name
        // Echo off, line feeds off, spaces off, headers on so each computer can be told apart.
        for (setting in listOf("ATE0", "ATL0", "ATS0", "ATH1")) command(setting)

        // The 1.5 dCi is listed as CAN 11-bit 500 kbit/s. Fall back to the adapter's own search.
        command("ATSP6")
        var reply = query("0100", SEARCH_TIMEOUT_MS)
        if (reply !is Reply.Data) {
            command("ATSP0")
            // The search may settle on 29-bit CAN, so learn the protocol before reading headers.
            val lines = command("0100", SEARCH_TIMEOUT_MS)
            detectProtocol()
            reply = ReplyParser.parse(lines, headerDigits)
        } else {
            detectProtocol()
        }
        if (reply !is Reply.Data) {
            throw CarNotAnsweringException("The adapter works, but the car is not answering. Turn the ignition on and try again.")
        }
    }

    private suspend fun detectProtocol() {
        val id = command("ATDPN").firstOrNull { it.isNotBlank() }?.trim()?.removePrefix("A").orEmpty()
        val (label, digits) = when (id) {
            "6" -> "CAN 11-bit, 500 kbit/s" to 3
            "7" -> "CAN 29-bit, 500 kbit/s" to 8
            "8" -> "CAN 11-bit, 250 kbit/s" to 3
            "9" -> "CAN 29-bit, 250 kbit/s" to 8
            "0", "" -> throw CarNotAnsweringException("The adapter works, but the car is not answering. Turn the ignition on and try again.")
            else -> throw CarNotAnsweringException("The car uses an older protocol (number $id) that this app does not read yet.")
        }
        protocol = label
        headerDigits = digits
    }

    suspend fun query(request: String, timeoutMs: Long = REPLY_TIMEOUT_MS): Reply =
        ReplyParser.parse(command(request, timeoutMs), headerDigits)

    /** Battery voltage measured by the adapter at the socket. */
    suspend fun voltage(): Double? =
        command("ATRV").firstNotNullOfOrNull { it.trim().removeSuffix("V").toDoubleOrNull() }

    /** Sends one command and returns the lines before the ">" prompt. */
    suspend fun command(command: String, timeoutMs: Long = REPLY_TIMEOUT_MS): List<String> {
        ReadOnlyGuard.check(command)
        while (link.incoming.tryReceive().isSuccess) Unit
        log("> $command")
        link.write(command + "\r")
        val buffer = StringBuilder()
        val finished = withTimeoutOrNull(timeoutMs) {
            while ('>' !in buffer) {
                buffer.append(receive())
            }
            true
        }
        // A late reply would be mistaken for the answer to the next command, so drop the link instead.
        if (finished == null) throw AdapterException("The adapter stopped answering.")
        val lines = buffer.substring(0, buffer.indexOf(">"))
            .replace("\u0000", "")
            .split('\r', '\n')
            .map { it.trim() }
            .filter { it.isNotEmpty() && it != command }
        lines.forEach { log("< $it") }
        return lines
    }

    private suspend fun receive(): String = try {
        link.incoming.receive()
    } catch (e: ClosedReceiveChannelException) {
        throw AdapterException("The connection to the adapter was lost.", e)
    } catch (e: IOException) {
        throw AdapterException("The connection to the adapter was lost.", e)
    }

    private companion object {
        const val REPLY_TIMEOUT_MS = 5_000L
        const val SEARCH_TIMEOUT_MS = 20_000L
    }
}
