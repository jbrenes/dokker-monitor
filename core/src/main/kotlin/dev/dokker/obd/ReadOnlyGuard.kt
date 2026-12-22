package dev.dokker.obd

/**
 * The only gate between the app and the car. Every command passes through [check], so a
 * bug elsewhere cannot clear codes, write settings, drive a component or reset a computer.
 */
object ReadOnlyGuard {
    private val readServices = setOf("01", "02", "03", "07", "09")

    /** Adapter settings. These stay in the adapter and are not sent to the car. */
    private val adapterCommands =
        setOf("ATZ", "ATE0", "ATL0", "ATS0", "ATH1", "ATSP0", "ATSP6", "ATDPN", "ATRV", "ATI")

    fun check(command: String) {
        val allowed = command in adapterCommands ||
            (command.length % 2 == 0 && command.all { it in "0123456789ABCDEF" } && command.take(2) in readServices)
        require(allowed) { "Blocked: \"$command\" is not a read-only command" }
    }
}
