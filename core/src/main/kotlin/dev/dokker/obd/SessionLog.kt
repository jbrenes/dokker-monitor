package dev.dokker.obd

enum class Direction { SENT, RECEIVED, NOTE }

/** One line of the conversation. [toCar] tells requests that reach the car from adapter-only commands. */
data class LogEntry(
    val direction: Direction,
    val text: String,
    val toCar: Boolean = false,
    /** The computer that sent this line. */
    val ecu: String? = null,
    /** How long the whole reply took. Only on the last line of a reply. */
    val responseMs: Long? = null,
    val explanation: String = "",
    val error: Boolean = false,
    val id: Long = 0,
    /** Clock time, set by [SessionLog]. */
    val at: Long = 0,
) {
    val raw: String
        get() = when (direction) {
            Direction.SENT -> "> $text"
            Direction.RECEIVED -> "< $text"
            Direction.NOTE -> text
        }
}

/**
 * Raw adapter conversation, for the debug screen and for sharing after a drive. Keeps the start
 * (connection and scan) and the most recent lines, and drops the middle.
 */
class SessionLog(
    private val keepFirst: Int = 400,
    private val keepLast: Int = 1_600,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val first = ArrayList<LogEntry>()
    private val last = ArrayDeque<LogEntry>()
    private var nextId = 1L

    var dropped = 0
        private set

    fun add(note: String) = add(LogEntry(Direction.NOTE, note))

    @Synchronized
    fun add(entry: LogEntry) {
        val stored = entry.copy(id = nextId++, at = clock())
        if (first.size < keepFirst) {
            first += stored
            return
        }
        last.addLast(stored)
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
    fun entries(): List<LogEntry> = first + last

    /** Rises with every line, so a screen can tell whether anything is new. */
    @get:Synchronized
    val lastId: Long get() = nextId - 1

    @Synchronized
    fun text(): String {
        val gap = if (dropped > 0) listOf("... $dropped lines left out ...") else emptyList()
        return (first.map { it.raw } + gap + last.map { it.raw }).joinToString("\n")
    }
}
