package dev.dokker.obd

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** The two connection indicators, the preset requests and the pause button. */
@OptIn(ExperimentalCoroutinesApi::class)
class StatusTest {
    private val log = mutableListOf<LogEntry>()
    private val cars = mutableListOf<SimulatedElm327>()
    private fun TestScope.session(scenario: SimScenario = SimScenario.NORMAL) =
        CarSession({ SimulatedElm327(scenario = scenario, now = { currentTime }).also { cars += it } }, { log += it }, { currentTime })

    private fun CarSession.status() = state.value.adapterStatus to state.value.carStatus

    @Test fun `indicators follow a connection from start to loss`() = runTest {
        val session = session()
        assertEquals(AdapterStatus.DISCONNECTED to CarStatus.NO_DATA, session.status())
        val job = launch { session.run() }
        advanceTimeBy(100)
        assertEquals(AdapterStatus.CONNECTING to CarStatus.NO_DATA, session.status())
        advanceTimeBy(340) // The adapter has answered, the car has not been asked yet.
        assertEquals(AdapterStatus.CONNECTED to CarStatus.SEARCHING, session.status())
        advanceTimeBy(5_000)
        assertEquals(AdapterStatus.CONNECTED to CarStatus.RECEIVING, session.status())
        assertEquals(setOf("7E8"), session.state.value.ecuReplies.keys)
        cars[0].close()
        advanceTimeBy(300)
        assertEquals(AdapterStatus.RECONNECTING to CarStatus.NO_DATA, session.status())
        assertEquals("The connection to the adapter was lost.", session.state.value.lastError)
        job.cancel()
    }

    @Test fun `voltage and NO DATA do not count as an answer`() = runTest {
        val session = session()
        val job = launch { session.run() }
        advanceTimeBy(10_000)
        cars[0].ignitionOn = false
        val last = session.state.value.lastEcuReplyAt
        advanceTimeBy(3_000)
        assertEquals(CarStatus.RECEIVING, session.state.value.carStatus)
        advanceTimeBy(20_000)
        assertEquals(CarStatus.STOPPED, session.state.value.carStatus)
        assertEquals(AdapterStatus.CONNECTED, session.state.value.adapterStatus)
        assertTrue(log.any { it.text == "ATRV" })
        assertEquals(last!!.toDouble(), session.state.value.lastEcuReplyAt!!.toDouble(), 200.0)
        job.cancel()
    }

    @Test fun `silence is noticed while a request is still waiting`() = runTest {
        val session = CarSession({
            object : ObdTransport by SimulatedElm327(now = { currentTime }).also({ cars += it }) {
                override suspend fun write(text: String) { if (currentTime < 10_000) cars[0].write(text) }
            }
        }, { log += it }, { currentTime })
        val job = launch { session.run() }
        advanceTimeBy(14_400) // Hangs from 10 s. The request itself times out at about 15 s.
        assertEquals(Phase.CONNECTED, session.state.value.phase)
        assertEquals(CarStatus.STOPPED, session.state.value.carStatus)
        job.cancel()
    }

    @Test fun `preset runs between live values without overlapping`() = runTest {
        val session = session()
        val job = launch { session.run() }
        advanceTimeBy(10_000)
        session.runPreset("010C")
        session.runPreset("0105") // Ignored: one at a time.
        assertTrue(session.state.value.preset!!.running)
        advanceTimeBy(500)
        val preset = session.state.value.preset!!
        assertFalse(preset.running)
        assertTrue(preset.result, Regex("7E8: \\d+ rpm").matches(preset.result))
        assertEquals("010C", preset.request)
        assertTrue(preset.responseMs!! > 0)
        // One queue: every command is followed by its own reply before the next one goes out.
        var waiting = false
        for (entry in log) when (entry.direction) {
            Direction.SENT -> { assertFalse("overlap at ${entry.text}", waiting); waiting = true }
            Direction.RECEIVED -> if (entry.responseMs != null) waiting = false
            else -> Unit
        }
        assertThrows(IllegalArgumentException::class.java) { session.runPreset("04") }
        job.cancel()
    }

    @Test fun `preset without an answer says so, and link loss ends a waiting one`() = runTest {
        val session = session()
        val job = launch { session.run() }
        advanceTimeBy(10_000)
        cars[0].ignitionOn = false
        session.runPreset("0105")
        advanceTimeBy(1_000)
        assertEquals("Nothing answered in time", session.state.value.preset!!.result)
        assertEquals(listOf("NO DATA"), session.state.value.preset!!.lines)
        cars[0].close()
        session.runPreset("0105")
        advanceTimeBy(1_000)
        assertFalse(session.state.value.preset!!.running)
        assertTrue(session.state.value.preset!!.result.contains("lost"))
        job.cancel()
    }

    @Test fun `pausing stops live values but the car still counts as answering`() = runTest {
        val session = session()
        val job = launch { session.run() }
        advanceTimeBy(10_000)
        session.setPaused(true)
        advanceTimeBy(200)
        val before = log.size
        advanceTimeBy(20_000)
        assertEquals(CarStatus.RECEIVING, session.state.value.carStatus)
        assertEquals(setOf("0100"), log.drop(before).filter { it.direction == Direction.SENT }.map { it.text }.toSet())
        assertTrue(log.size - before < 30)
        assertTrue(session.state.value.readings.getValue(Pids.RPM).isOld(currentTime))
        session.setPaused(false)
        advanceTimeBy(2_000)
        assertFalse(session.state.value.readings.getValue(Pids.RPM).isOld(currentTime))
        job.cancel()
    }

    @Test fun `history covers ten minutes and stays small`() {
        var reading = Reading.first(0.0, 0, Rate.FAST.intervalMs)
        for (at in 250L..1_200_000L step 250L) reading = reading.next(at.toDouble(), at)
        assertEquals(600_000.0, (reading.history.last().at - reading.history.first().at).toDouble(), 2_500.0)
        assertTrue(reading.history.size in 290..305)
    }

    @Test fun `the ECU settings are restored, or the adapter is reset`() = runTest {
        val car = SimulatedElm327(now = { currentTime })
        val elm = Elm327(car, { log += it }, { currentTime })
        elm.initialise()
        elm.withEcu(EcuAddress.BODY) { assertTrue(elm.query("2174") is Reply.Data) }
        assertTrue(car.restored)
        // An error inside still restores.
        runCatching { elm.withEcu(EcuAddress.ENGINE) { error("bug") } }
        assertTrue(car.restored)
        // The adapter refuses to restore: it must be reset before anything else is asked.
        car.refusedCommands += "ATCRA"
        elm.withEcu(EcuAddress.ENGINE) { elm.query("222001") }
        assertTrue(car.restored)
        assertTrue(elm.query("010D") is Reply.Data)
        // The adapter refuses the address: nothing may be asked.
        car.refusedCommands += "ATSH743"
        val sent = log.size
        assertTrue(runCatching { elm.withEcu(EcuAddress.FUEL_LEVEL) { elm.query("222201") } }.exceptionOrNull() is EcuSetupException)
        assertFalse(log.drop(sent).any { it.toCar })
        assertTrue(elm.query("010D") is Reply.Data)
    }

    @Test fun `a cancelled request does not shift later replies`() = runTest {
        val car = SimulatedElm327(now = { currentTime })
        val elm = Elm327(car, { log += it }, { currentTime })
        elm.initialise()
        val job = launch { elm.withEcu(EcuAddress.BODY) { while (true) elm.query("2174") } }
        advanceTimeBy(500)
        job.cancel()
        job.join()
        assertTrue(car.restored)
        assertEquals(0x0D, (elm.query("010D") as Reply.Data).messages.single().data[1])
    }

    @Test fun `waits for the final answer after response pending`() = runTest {
        val elm = Elm327(SimulatedElm327(now = { currentTime }), { log += it }, { currentTime })
        elm.initialise()
        elm.withEcu(EcuAddress.ENGINE) {
            assertEquals("62203055", (elm.query("222030") as Reply.Data).messages.single().hex)
        }
    }
}
