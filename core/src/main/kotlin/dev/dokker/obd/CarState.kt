package dev.dokker.obd

enum class Phase { IDLE, CONNECTING, CONNECTED, RECONNECTING, FAILED }

/** The link between the app and the adapter. */
enum class AdapterStatus { DISCONNECTED, CONNECTING, CONNECTED, RECONNECTING, FAILED }

/** Whether the car's computers reply. */
enum class CarStatus { NO_DATA, SEARCHING, RECEIVING, STOPPED }

/** One point of a trend. [at] is in milliseconds on the session's clock. */
data class Sample(val at: Long, val value: Double)

/** The latest value, when it arrived, and the last ten minutes. */
data class Reading(
    val value: Double,
    val at: Long,
    val history: List<Sample> = emptyList(),
    /** The normal time between updates. */
    val intervalMs: Long = Rate.NORMAL.intervalMs,
) {
    fun age(now: Long) = now - at

    /** Old means that about three normal updates were missed. */
    fun isOld(now: Long) = age(now) > oldAfter(intervalMs)

    fun next(value: Double, at: Long): Reading {
        val last = history.lastOrNull()
        val kept = history.dropWhile { at - it.at > KEEP_MS }
        return copy(value = value, at = at, history = if (last == null || at - last.at >= THIN_MS) kept + Sample(at, value) else kept)
    }

    companion object {
        const val KEEP_MS = 10 * 60_000L

        /** Fast values are kept once per this time, which still gives 300 points in ten minutes. */
        const val THIN_MS = 2_000L

        /** Fast values share one queue with everything else, so a second or two of delay is normal. */
        private const val SHORTEST_OLD_MS = 3_000L

        fun oldAfter(intervalMs: Long) = maxOf(3 * intervalMs, SHORTEST_OLD_MS)

        fun first(value: Double, at: Long, intervalMs: Long) = Reading(value, at, listOf(Sample(at, value)), intervalMs)
    }
}

/** A preset request from the debug screen and what came back. */
data class PresetRun(
    val request: String,
    val running: Boolean,
    val lines: List<String> = emptyList(),
    val result: String = "",
    val responseMs: Long? = null,
)

data class CarState(
    val phase: Phase = Phase.IDLE,
    /** What is happening now, or why it failed. */
    val message: String = "",
    val adapter: String = "",
    val protocol: String = "",
    val vin: String? = null,
    val supported: Map<String, Set<Int>> = emptyMap(),
    val readings: Map<Int, Reading> = emptyMap(),
    val battery: Reading? = null,
    val faults: FaultReport? = null,
    val readingFaults: Boolean = false,
    /** False when the link works but no ECU has sent a valid reply for a few seconds. */
    val carAnswering: Boolean = true,
    /** The link is open and the adapter has answered on it. */
    val adapterReady: Boolean = false,
    /** An ECU has replied since the link was opened. */
    val carHeard: Boolean = false,
    /** Time of the last valid reply from each ECU, by reply address. Kept after the link drops. */
    val ecuReplies: Map<String, Long> = emptyMap(),
    val lastError: String? = null,
    /** Live values are paused from the debug screen. */
    val paused: Boolean = false,
    val preset: PresetRun? = null,
    /** How each row of limits.csv stands, by its id. */
    val judgements: Map<String, Judgement> = emptyMap(),
    /** limits.csv with the changes that the user made for this car. */
    val limits: List<Limit> = Limits.all,
    val outsideAir: OutsideAir = OutsideAir.ASSUMED,
    val tyres: TyreStatus = TyreStatus(),
    val scan: ScanState = ScanState(),
    /** Only read after the user confirmed on this car that the value is right. */
    val fuel: Reading? = null,
) {
    val supportedPids: Set<Int> get() = supported.values.flatten().toSortedSet()
    val live: Boolean get() = phase == Phase.CONNECTED && carAnswering
    val voltage: Double? get() = battery?.value
    val lastEcuReplyAt: Long? get() = ecuReplies.values.maxOrNull()

    val adapterStatus: AdapterStatus
        get() = when (phase) {
            Phase.IDLE -> AdapterStatus.DISCONNECTED
            Phase.CONNECTED -> AdapterStatus.CONNECTED
            Phase.CONNECTING -> if (adapterReady) AdapterStatus.CONNECTED else AdapterStatus.CONNECTING
            Phase.RECONNECTING -> if (adapterReady) AdapterStatus.CONNECTED else AdapterStatus.RECONNECTING
            Phase.FAILED -> AdapterStatus.FAILED
        }

    val carStatus: CarStatus
        get() = when {
            phase == Phase.IDLE || phase == Phase.FAILED || !adapterReady -> CarStatus.NO_DATA
            !carHeard -> CarStatus.SEARCHING
            carAnswering -> CarStatus.RECEIVING
            else -> CarStatus.STOPPED
        }
}
