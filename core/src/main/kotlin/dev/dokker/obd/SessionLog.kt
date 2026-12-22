package dev.dokker.obd

/**
 * Raw adapter conversation, for sharing after a drive. Keeps the start (connection and scan)
 * and the most recent lines, and drops the middle.
 */
class SessionLog(private val keepFirst: Int = 400, private val keepLast: Int = 1_600) {
    private val first = ArrayList<String>()
    private val last = ArrayDeque<String>()
    private var dropped = 0

    @Synchronized
    fun add(line: String) {
        if (first.size < keepFirst) {
            first += line
            return
        }
        last.addLast(line)
        if (last.size > keepLast) {
            last.removeFirst()
            dropped++
        }
    }

    @Synchronized
    fun clear() {
        first.clear()
        last.clear()
        dropped = 0
    }

    @Synchronized
    fun text(): String =
        (first + (if (dropped > 0) listOf("... $dropped lines left out ...") else emptyList()) + last).joinToString("\n")
}
