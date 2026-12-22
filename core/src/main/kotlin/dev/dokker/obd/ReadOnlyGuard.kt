package dev.dokker.obd

/** The only car addresses this app may use, with the address each one replies on. */
enum class EcuAddress(val request: String, val reply: String, val label: String) {
    ENGINE("7E0", "7E8", "Engine"),
    FUEL_LEVEL("743", "763", "Fuel level"),
    BODY("745", "765", "Body computer");

    /** Order matters: the ELM327 data sheet says ATFCSM1 fails unless the address and data are set first. */
    val setup: List<String>
        get() = listOf("ATSH$request", "ATCRA$reply", "ATFCSH$request", "ATFCSD300000", "ATFCSM1")

    companion object {
        const val EVERYONE = "7DF"
        val restore = listOf("ATCRA", "ATFCSM0", "ATSH$EVERYONE")
    }
}

/**
 * The only gate between the app and the car. Every command passes through [check], so a
 * bug elsewhere cannot clear codes, write settings, drive a component or reset a computer.
 *
 * What is allowed depends on the selected address, so the guard follows every ATSH and ATZ.
 * These lists are in code on purpose: editing a data file must not be able to widen them.
 */
class ReadOnlyGuard {
    /** The selected address. Null means unknown, and then nothing may be sent to the car. */
    var address: String? = null
        private set

    fun check(command: String) {
        val allowed = command in adapterCommands || (isHex(command) && allowedForCar(command))
        require(allowed) { "Blocked: \"$command\" is not a read-only command for address ${address ?: "unknown"}" }
    }

    /** Call just before sending. Until the adapter confirms a new address, it is unknown. */
    fun sending(command: String) {
        if (command == "ATZ" || command in addressCommands) address = null
    }

    /** Call with the adapter's reply. */
    fun answered(command: String, lines: List<String>) {
        when {
            command == "ATZ" -> if (resetWorked(lines)) address = EcuAddress.EVERYONE
            command in addressCommands -> if (lines.any { it == "OK" }) address = command.removePrefix("ATSH")
        }
    }

    private fun allowedForCar(command: String): Boolean = when (address) {
        EcuAddress.EVERYONE -> command.length % 2 == 0 && command.take(2) in standardServices
        EcuAddress.ENGINE.request, EcuAddress.FUEL_LEVEL.request -> command.length == 6 && command.startsWith("22")
        EcuAddress.BODY.request -> command in tyreRequests
        else -> false
    }

    companion object {
        private val standardServices = setOf("01", "02", "03", "07", "09")

        private val tyreRequests =
            setOf("2171", "2174") + (0..3).flatMap { listOf("22630$it", "22631$it") }

        private val addressCommands =
            (EcuAddress.entries.map { it.request } + EcuAddress.EVERYONE).map { "ATSH$it" }.toSet()

        /** Adapter settings. These stay in the adapter and are not sent to the car. */
        private val adapterCommands =
            setOf("ATZ", "ATE0", "ATL0", "ATS0", "ATH1", "ATSP0", "ATSP6", "ATDPN", "ATRV", "ATI") +
                setOf("ATCRA", "ATFCSD300000", "ATFCSM1", "ATFCSM0") + addressCommands +
                EcuAddress.entries.flatMap { listOf("ATCRA${it.reply}", "ATFCSH${it.request}") }

        private fun isHex(text: String) = text.isNotEmpty() && text.all { it in "0123456789ABCDEF" }

        /** A busy adapter throws away the first character it gets, so ATZ can arrive as "TZ" and do nothing. */
        fun resetWorked(lines: List<String>) =
            lines.any { it.isNotBlank() } && lines.none { it == "?" || "STOPPED" in it }
    }
}
