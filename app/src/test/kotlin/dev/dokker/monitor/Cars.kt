package dev.dokker.monitor

import dev.dokker.obd.CarSession
import dev.dokker.obd.CarState
import dev.dokker.obd.SessionLog
import dev.dokker.obd.SimScenario
import dev.dokker.obd.SimulatedElm327
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest

/** The real session code after a stretch of simulated driving on a virtual clock, so the pictures show real states. */
class Drive(val car: CarState, val now: Long, val log: SessionLog) {
    val ui get() = MonitorUiState(car, simulated = true, now = now)
}

@OptIn(ExperimentalCoroutinesApi::class)
fun drive(seconds: Int, scenario: SimScenario = SimScenario.NORMAL, during: suspend (CarSession, () -> Long) -> Unit = { _, _ -> }): Drive {
    lateinit var result: Drive
    runTest {
        val log = SessionLog(clock = { 1_766_400_000_000 + currentTime })
        val session = CarSession({ SimulatedElm327(scenario = scenario, now = { currentTime }) }, log::add, { currentTime })
        val job = launch { session.run() }
        advanceTimeBy(seconds * 1_000L)
        during(session) { currentTime }
        result = Drive(session.state.value, currentTime, log)
        job.cancel()
    }
    return result
}
