package dev.dokker.obd

/** Filters keep whole exchanges, so a reply is always shown with the request that caused it. */
object LogFilter {
    const val ALL = "all"
    const val ADAPTER = "adapter"
    const val ERRORS = "errors"

    /** The general filters, then every ECU seen in the log. */
    fun options(entries: List<LogEntry>): List<String> =
        listOf(ALL, ADAPTER, ERRORS) + entries.mapNotNull { it.ecu }.distinct().sorted()

    fun label(filter: String): String = when (filter) {
        ALL -> "All"
        ADAPTER -> "Adapter only"
        ERRORS -> "Errors"
        else -> "ECU $filter"
    }

    fun apply(entries: List<LogEntry>, filter: String): List<LogEntry> {
        if (filter == ALL) return entries
        val exchanges = mutableListOf<MutableList<LogEntry>>()
        for (entry in entries) {
            if (entry.direction != Direction.RECEIVED || exchanges.isEmpty()) exchanges += mutableListOf<LogEntry>()
            exchanges.last() += entry
        }
        return exchanges.filter { exchange ->
            when (filter) {
                ADAPTER -> exchange.none { it.toCar }
                ERRORS -> exchange.any { it.error }
                else -> exchange.any { it.ecu == filter }
            }
        }.flatten()
    }
}
