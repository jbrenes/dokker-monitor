package dev.dokker.obd

import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.ClosedReceiveChannelException
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException

/** The adapter would not switch to one ECU. Nothing was asked. */
class EcuSetupException(message: String) : Exception(message)

/** The raw lines of one reply and how long it took. */
data class Exchange(val request: String, val lines: List<String>, val responseMs: Long)

/** Speaks to the adapter, one command at a time. Not safe to call from two coroutines at once. */
class Elm327(
    private val link: ObdTransport,
    private val log: (LogEntry) -> Unit = {},
    private val now: () -> Long = { System.nanoTime() / 1_000_000 },
    /** Called for every valid reply from a car computer, refusals included. */
    private val onEcuReply: (ecu: String) -> Unit = {},
) {
    private val guard = ReadOnlyGuard()

    /** True while a command has been sent and its ">" has not arrived. */
    private var awaitingPrompt = false
    private var broken = false
    private var protocolCommand = "ATSP6"

    var headerDigits = 3
        private set
    var name: String = "Unknown adapter"
        private set
    var protocol: String = ""
        private set

    /** One ECU can only be asked by its 11-bit address. */
    val canAskOneEcu: Boolean get() = headerDigits == 3

    /** Resets the adapter and finds the car. Throws if either does not answer. */
    suspend fun initialise() {
        reset()
        findCar()
    }

    /** Puts the adapter in a known state. This also makes it ask every ECU again. */
    suspend fun reset() {
        var lines = emptyList<String>()
        for (attempt in 1..RESET_ATTEMPTS) {
            lines = command("ATZ")
            if (ReadOnlyGuard.resetWorked(lines)) break
        }
        if (!ReadOnlyGuard.resetWorked(lines)) throw broken("The adapter did not accept a reset. Unplug it, plug it back in and try again.")
        name = lines.last { it.isNotBlank() }
        // Echo off, line feeds off, spaces off, headers on so each computer can be told apart.
        for (setting in listOf("ATE0", "ATL0", "ATS0", "ATH1")) command(setting)
    }

    suspend fun findCar() {
        // The 1.5 dCi is listed as CAN 11-bit 500 kbit/s. Fall back to the adapter's own search.
        protocolCommand = "ATSP6"
        command(protocolCommand)
        var reply = query("0100", SEARCH_TIMEOUT_MS)
        if (reply is Reply.Data) {
            detectProtocol()
        } else {
            protocolCommand = "ATSP0"
            command(protocolCommand)
            // The search may settle on 29-bit CAN, so learn the protocol before reading headers.
            val lines = command("0100", SEARCH_TIMEOUT_MS)
            detectProtocol()
            reply = parse(lines)
        }
        if (reply !is Reply.Data) throw CarNotAnsweringException(NOT_ANSWERING)
    }

    private suspend fun detectProtocol() {
        val id = command("ATDPN").firstOrNull { it.isNotBlank() }?.trim()?.removePrefix("A").orEmpty()
        if (id == "0" || id == "") throw CarNotAnsweringException(NOT_ANSWERING)
        protocol = Explainer.protocol(id)
            ?: throw CarNotAnsweringException("The car uses an older protocol (number $id) that this app does not read yet.")
        headerDigits = if (id == "7" || id == "9") 8 else 3
    }

    private fun parse(lines: List<String>): Reply {
        val reply = ReplyParser.parse(lines, headerDigits)
        when (reply) {
            is Reply.Data -> reply.messages.map { it.ecu }.distinct().forEach(onEcuReply)
            is Reply.Refused -> onEcuReply(reply.ecu)
            else -> Unit
        }
        return reply
    }

    suspend fun query(request: String, timeoutMs: Long = REPLY_TIMEOUT_MS): Reply = ask(request, timeoutMs).second

    /** Asks the car and keeps the raw text. If the ECU says "wait", asks again until the final answer arrives. */
    suspend fun ask(request: String, timeoutMs: Long = REPLY_TIMEOUT_MS): Pair<Exchange, Reply> {
        val start = now()
        var lines = command(request, timeoutMs)
        var reply = parse(lines)
        var tries = 0
        // The adapter stops listening after a short while, so a late answer has to be asked for again.
        while (reply is Reply.Refused && reply.wait && tries++ < WAIT_TRIES) {
            delay(WAIT_MS)
            lines = command(request, timeoutMs)
            reply = parse(lines)
        }
        return Exchange(request, lines, now() - start) to reply
    }

    /** Battery voltage measured by the adapter at the socket. */
    suspend fun voltage(): Double? =
        command("ATRV").firstNotNullOfOrNull { it.trim().removeSuffix("V").toDoubleOrNull() }

    /**
     * Talks to one ECU, then always goes back to asking everyone, also after an error or a
     * cancellation. If the adapter refuses to go back, it is reset.
     */
    suspend fun <T> withEcu(ecu: EcuAddress, block: suspend () -> T): T {
        if (!canAskOneEcu) throw EcuSetupException("This car uses long addresses, so one ECU cannot be asked.")
        try {
            for (setting in ecu.setup) {
                if (!accepted(setting)) throw EcuSetupException("The adapter does not accept $setting.")
            }
            return block()
        } finally {
            if (!broken) withContext(NonCancellable) { restore() }
        }
    }

    private suspend fun restore() {
        val results = EcuAddress.restore.map { accepted(it) }
        if (results.all { it }) return
        log(LogEntry(Direction.NOTE, "! The adapter did not restore its settings. Resetting it.", error = true))
        reset()
        command(protocolCommand)
    }

    private suspend fun accepted(command: String) = command(command).any { it == "OK" }

    /** Sends one command and returns the lines before the ">" prompt. */
    suspend fun command(command: String, timeoutMs: Long = REPLY_TIMEOUT_MS): List<String> {
        // A cancelled command still gets its reply. Let it finish, or it would be taken for the next answer.
        if (awaitingPrompt) collect(REPLY_TIMEOUT_MS)
        guard.check(command)
        while (link.incoming.tryReceive().isSuccess) Unit
        val toCar = Explainer.isCarRequest(command)
        log(LogEntry(Direction.SENT, command, toCar, explanation = Explainer.command(command)))
        guard.sending(command)
        val start = now()
        awaitingPrompt = true
        try {
            // Never stop halfway: a cut-off command would leave the adapter in an unknown state.
            withContext(NonCancellable) { link.write(command + "\r") }
        } catch (e: IOException) {
            broken = true
            throw e
        }
        val lines = collect(timeoutMs)
            .replace("\u0000", "")
            .split('\r', '\n')
            .map { it.trim() }
            .filter { it.isNotEmpty() && it != command }
        guard.answered(command, lines)
        record(command, toCar, lines, now() - start)
        // After a power dip the adapter restarts and forgets every setting, so start again from the top.
        if (lines.any { "LV RESET" in it } || (command != "ATZ" && command != "ATI" && lines.any { it.startsWith("ELM327") })) {
            throw broken("The adapter restarted by itself.")
        }
        return lines
    }

    private suspend fun collect(timeoutMs: Long): String {
        val buffer = StringBuilder()
        val finished = withTimeoutOrNull(timeoutMs) {
            while ('>' !in buffer) buffer.append(receive())
            awaitingPrompt = false
            true
        }
        // A late reply would be mistaken for the answer to the next command, so drop the link instead.
        if (finished == null) throw broken("The adapter stopped answering.")
        return buffer.substring(0, buffer.indexOf(">"))
    }

    private fun record(command: String, toCar: Boolean, lines: List<String>, ms: Long) {
        val meanings = Explainer.lines(command, lines, headerDigits)
        lines.forEachIndexed { i, line ->
            val frame = if (toCar) ReplyParser.frame(line, headerDigits) else null
            val refused = frame != null && frame.second.size > 3 && frame.second[0] shr 4 == 0 && frame.second[1] == 0x7F
            log(
                LogEntry(
                    Direction.RECEIVED, line, toCar, ecu = frame?.first,
                    responseMs = ms.takeIf { i == lines.lastIndex }, explanation = meanings[i],
                    error = refused || (toCar && frame == null && !line.startsWith("SEARCHING")) || line == "?",
                ),
            )
        }
    }

    private suspend fun receive(): String = try {
        link.incoming.receive()
    } catch (e: ClosedReceiveChannelException) {
        throw broken("The connection to the adapter was lost.", e)
    } catch (e: IOException) {
        throw broken("The connection to the adapter was lost.", e)
    }

    private fun broken(message: String, cause: Throwable? = null): AdapterException {
        broken = true
        return AdapterException(message, cause)
    }

    private companion object {
        const val REPLY_TIMEOUT_MS = 5_000L
        const val SEARCH_TIMEOUT_MS = 20_000L
        const val RESET_ATTEMPTS = 3
        const val WAIT_TRIES = 4
        const val WAIT_MS = 500L
        const val NOT_ANSWERING = "The adapter works, but the car is not answering. Turn the ignition on and try again."
    }
}
