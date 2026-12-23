package dev.dokker.obd

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class TyreTest {
    @get:Rule val folder = TemporaryFolder()

    private fun bytes(hex: String) = hex.split(" ").map { it.toInt(16) }.toIntArray()
    private fun reply(hex: String): Reply = Reply.Data(listOf(EcuMessage("765", bytes(hex))))
    private fun step(request: String, reply: Reply) = TyreStep(request, emptyList(), 0, Tyres.decode(request, reply))
    private fun refused(code: Int) = Reply.Refused("765", 0x21, code)

    private val sensors = step("2171", reply("61 71 80 1 2 3 4 5 6 7 8 9 A B C"))
    private val noSensors = step("2171", reply("61 71 00 0 0 0 0 0 0 0 0 0 0 0 0"))
    private val asleep = step("2174", reply("61 74 0 0 0 0 0 0 0 20 20 20 20 0 FF FF FF FF"))

    // Decoding.

    @Test fun `format A lists rear right, rear left, front right, front left`() {
        val answer = Tyres.decode("2174", bytes("61 74 0 0 0 0 0 0 0 C0 00 80 40 0 83 B6 1D A8")) as TyreAnswer.Pressures
        assertEquals(WheelReading(1.798, WheelState.LOW), answer.wheels[Wheel.REAR_RIGHT]!!.rounded())
        assertEquals(WheelReading(2.498, WheelState.OK), answer.wheels[Wheel.REAR_LEFT]!!.rounded())
        assertEquals(WheelReading(0.398, WheelState.FLAT), answer.wheels[Wheel.FRONT_RIGHT]!!.rounded())
        assertEquals(WheelReading(2.306, WheelState.OVER_INFLATED), answer.wheels[Wheel.FRONT_LEFT]!!.rounded())
    }

    private fun WheelReading.rounded() = copy(bar = bar?.let { Math.round(it * 1000) / 1000.0 })

    @Test fun `format B lists front left, front right, rear left, rear right`() {
        val expected = listOf(Wheel.FRONT_LEFT, Wheel.FRONT_RIGHT, Wheel.REAR_LEFT, Wheel.REAR_RIGHT)
        expected.forEachIndexed { i, wheel ->
            val answer = Tyres.decode("22630$i", bytes("62 63 0$i 01 34")) as TyreAnswer.Pressures
            assertEquals(mapOf(wheel to WheelReading(2.31)), answer.wheels)
        }
        assertEquals(TyreAnswer.Pressures(mapOf(Wheel.FRONT_LEFT to WheelReading(null))), Tyres.decode("226300", bytes("62 63 00 03 FF")))
    }

    @Test fun `replies of the wrong length or to another request are not guessed`() {
        for ((request, hex) in listOf("2174" to "61 74 01", "2171" to "61 71 80", "226300" to "62 63 00 01", "226300" to "62 63 01 01 34", "2174" to "61 71 80")) {
            assertTrue("$request $hex", Tyres.decode(request, bytes(hex)) is TyreAnswer.Strange)
        }
        assertTrue(Tyres.decode("2174", Reply.Data(listOf(EcuMessage("7E8", bytes("61 74"))))) is TyreAnswer.Strange)
    }

    // The result of a check.

    @Test fun `every kind of refusal and silence has its own result`() {
        fun result(vararg replies: Reply) = Tyres.conclude((TyreFormat.A.requests + TyreFormat.B.requests).zip(replies.toList()).map { step(it.first, it.second) }).result
        fun all(reply: Reply) = result(reply, reply, reply, reply, reply, reply)
        for (code in listOf(0x11, 0x12, 0x31)) assertEquals(TyreResult.NOT_AVAILABLE, all(refused(code)))
        for (code in listOf(0x22, 0x33, 0x7E, 0x7F, 0x21)) assertEquals(TyreResult.BLOCKED, all(refused(code)))
        assertEquals(TyreResult.UNKNOWN, all(Reply.NoData))
        assertEquals(TyreResult.UNKNOWN_FORMAT, all(Reply.Garbled("x")))
        // Mixed: blocked, then unknown format, then unknown. Silence never becomes "not available".
        val no = refused(0x11)
        assertEquals(TyreResult.BLOCKED, result(no, Reply.NoData, Reply.Garbled("x"), refused(0x22), no, no))
        assertEquals(TyreResult.UNKNOWN_FORMAT, result(no, Reply.NoData, Reply.Garbled("x"), no, no, no))
        assertEquals(TyreResult.UNKNOWN, result(no, no, no, no, no, Reply.NoData))
        assertEquals(TyreResult.UNKNOWN, all(refused(0x78))) // Still waiting when the app gave up.
    }

    @Test fun `sensors, asleep and not fitted`() {
        assertFalse(Tyres.needsFormatB(listOf(sensors, asleep)))
        assertEquals(TyreFinding(TyreResult.WAITING, TyreFormat.A), Tyres.conclude(listOf(sensors, asleep)))
        assertTrue(Tyres.needsFormatB(listOf(noSensors, asleep)))
        assertEquals(TyreResult.NOT_FITTED, Tyres.conclude(listOf(noSensors, asleep)).result)
        val b = (0..3).map { step("22630$it", reply("62 63 0$it 01 34")) }
        assertEquals(TyreFormat.B, Tyres.conclude(listOf(noSensors, asleep) + b).format)
        // Impossible pressures are not shown as real ones.
        val impossible = (0..3).map { step("22630$it", reply("62 63 0$it 03 80")) }
        assertEquals(TyreResult.UNKNOWN_FORMAT, Tyres.conclude(impossible).result)
    }

    @Test fun `low, over-inflated and flat`() {
        fun level(bar: Double?, label: Double? = 2.3, state: WheelState? = null) = Tyres.judge(WheelReading(bar, state), label)
        assertEquals(TyreLevel.NORMAL, level(1.9))
        assertEquals(TyreLevel.LOW, level(1.84))
        assertEquals(TyreLevel.NORMAL, level(2.7))
        assertEquals(TyreLevel.OVER_INFLATED, level(2.76))
        assertEquals(TyreLevel.FLAT, level(0.99))
        // Without the label, only the car's own state and the flat limit count.
        assertEquals(TyreLevel.NORMAL, level(1.2, label = null))
        assertEquals(TyreLevel.FLAT, level(0.4, label = null))
        assertEquals(TyreLevel.LOW, level(1.8, label = null, state = WheelState.LOW))
        assertEquals(TyreLevel.OVER_INFLATED, level(3.1, label = null, state = WheelState.OVER_INFLATED))
        assertEquals(TyreLevel.FLAT, level(null, state = WheelState.FLAT))
        assertEquals(TyreLevel.NO_READING, level(null, state = WheelState.NO_INFORMATION))
    }

    // The check inside a real session.

    private class Run(val session: CarSession, val sent: MutableList<String>, val adapters: MutableList<SimulatedElm327>, val job: Job) {
        val tyres get() = session.state.value.tyres
        val adapter get() = adapters.last()
        fun requests(prefix: String) = sent.count { it.startsWith(prefix) }
    }

    private fun TestScope.run(scenario: SimScenario, store: CarStore = CarStore(), prepare: (SimulatedElm327) -> Unit = {}): Run {
        val sent = mutableListOf<String>()
        val adapters = mutableListOf<SimulatedElm327>()
        val session = CarSession(
            { SimulatedElm327(scenario = scenario, now = { currentTime }).also(prepare).also(adapters::add) },
            { if (it.direction == Direction.SENT) sent += it.text }, { currentTime }, store, { WALL + currentTime },
        )
        return Run(session, sent, adapters, launch { session.run() })
    }

    @Test fun `each simulated car gets its result, live values go on and the adapter is restored`() = runTest {
        val expected = mapOf(
            SimScenario.NORMAL to TyreResult.SUPPORTED, SimScenario.TYRE_MISSING to TyreResult.SUPPORTED,
            SimScenario.TYRE_OTHER_FORMAT to TyreResult.SUPPORTED, SimScenario.TYRE_WAITING to TyreResult.WAITING,
            SimScenario.TYRE_NOT_FITTED to TyreResult.NOT_FITTED, SimScenario.TYRE_REFUSED to TyreResult.NOT_AVAILABLE,
            SimScenario.TYRE_BLOCKED to TyreResult.BLOCKED, SimScenario.TYRE_SILENT to TyreResult.UNKNOWN,
            SimScenario.TYRE_MALFORMED to TyreResult.UNKNOWN_FORMAT,
        )
        for ((scenario, result) in expected) {
            val run = run(scenario)
            advanceTimeBy(15_000)
            assertEquals("$scenario", result, run.tyres.result)
            assertFalse(run.tyres.checking)
            assertTrue(run.adapter.restored)
            val car = run.session.state.value
            assertEquals(Phase.CONNECTED, car.phase)
            assertFalse("$scenario", car.readings.getValue(Pids.SPEED).isOld(currentTime))
            assertEquals(result == TyreResult.UNKNOWN_FORMAT, run.tyres.rawReply != null)
            run.job.cancel()
        }
    }

    @Test fun `the check does not hold up live values`() = runTest {
        val run = run(SimScenario.TYRE_SILENT)
        var longest = 0L
        var last = currentTime
        repeat(300) {
            advanceTimeBy(50)
            val at = run.session.state.value.readings[Pids.SPEED]?.at ?: currentTime
            if (at != last) longest = maxOf(longest, at - last)
            last = at
        }
        assertTrue("Speed stood still for $longest ms", longest < 2_500)
        run.job.cancel()
    }

    @Test fun `pressures arrive in the right places in both formats`() = runTest {
        for (scenario in listOf(SimScenario.NORMAL, SimScenario.TYRE_OTHER_FORMAT)) {
            val run = run(scenario)
            advanceTimeBy(15_000)
            assertEquals(listOf("2.3", "2.3", "2.5", "2.5"), Wheel.entries.map { Tyres.format(run.tyres.wheels.getValue(it).bar) })
            run.job.cancel()
        }
        val flat = run(SimScenario.TYRE_FLAT)
        val low = run(SimScenario.TYRE_LOW)
        advanceTimeBy(15_000)
        assertEquals(listOf(Wheel.FRONT_RIGHT), flat.tyres.wheelsAt(TyreLevel.FLAT))
        assertEquals(WarningLight.TYRE_FLAT, flat.session.state.value.warningLight(currentTime))
        assertEquals(listOf(Wheel.REAR_RIGHT), low.tyres.wheelsAt(TyreLevel.LOW))
        assertEquals(WarningLight.TYRE_PRESSURE, low.session.state.value.warningLight(currentTime))
        flat.job.cancel()
        low.job.cancel()
    }

    @Test fun `readings refresh every 30 seconds with the known format only`() = runTest {
        val run = run(SimScenario.TYRE_OTHER_FORMAT)
        advanceTimeBy(100_000)
        assertEquals(1, run.requests("2174"))
        assertTrue("${run.requests("226300")}", run.requests("226300") in 3..5)
        assertFalse(run.session.state.value.tyresOld(currentTime))
        run.job.cancel()
    }

    @Test fun `sleeping sensors wake up while driving`() = runTest {
        val run = run(SimScenario.TYRE_WAITING)
        advanceTimeBy(140_000)
        assertEquals(TyreResult.WAITING, run.tyres.result)
        advanceTimeBy(120_000)
        assertEquals(TyreResult.SUPPORTED, run.tyres.result)
        assertEquals(2.5, run.tyres.wheels.getValue(Wheel.REAR_LEFT).bar!!, 0.02)
        run.job.cancel()
    }

    @Test fun `a no is remembered, silence is not`() = runTest {
        for (scenario in SimScenario.entries.filter { it.name.startsWith("TYRE_") } + SimScenario.NORMAL) {
            val store = CarStore(folder.newFolder())
            run(scenario, store).also { advanceTimeBy(15_000) }.job.cancel()
            val again = run(scenario, CarStore(folder.newFolder()).let { store })
            advanceTimeBy(15_000)
            val result = again.tyres.result!!
            val asked = again.requests("2171")
            assertEquals("$scenario", if (result.checkAgain) 1 else 0, asked)
            again.job.cancel()
        }
    }

    @Test fun `saved readings return after a restart, old until a new one arrives`() = runTest {
        val path = folder.newFolder()
        val first = run(SimScenario.NORMAL, CarStore(path))
        advanceTimeBy(15_000)
        first.session.setTyreLabels(2.3, 2.5)
        first.session.setTyresConfirmed(true)
        first.job.cancel()
        advanceTimeBy(3 * 3_600_000)
        val second = run(SimScenario.NORMAL, CarStore(path)) { it.silent += EcuAddress.BODY.request }
        advanceTimeBy(15_000)
        assertTrue(second.tyres.confirmed)
        assertEquals(2.5, second.tyres.rearLabel!!, 0.0)
        assertEquals(TyreResult.SUPPORTED, second.tyres.result) // It is only silent, so the panel stays.
        assertEquals(4, second.tyres.wheels.size)
        assertTrue(second.session.state.value.tyresOld(currentTime))
        assertEquals(3.0, (currentTime - second.tyres.readAt!!) / 3_600_000.0, 0.1)
        second.adapter.silent.clear()
        advanceTimeBy(35_000)
        assertFalse(second.session.state.value.tyresOld(currentTime))
        second.job.cancel()
    }

    @Test fun `a check on demand runs even after not fitted, and shows its steps`() = runTest {
        val run = run(SimScenario.TYRE_NOT_FITTED)
        advanceTimeBy(15_000)
        assertEquals(TyreResult.NOT_FITTED, run.tyres.result)
        run.adapter.intercept = { address, request ->
            if (address == "745" && request.startsWith("2263")) listOf(0x62, 0x63, request.last().digitToInt(), 0x01, 0x34) else null
        }
        run.session.checkTyres()
        assertTrue(run.tyres.checking)
        advanceTimeBy(8_000)
        assertEquals(listOf("2171", "2174", "226300", "226301", "226302", "226303"), run.tyres.steps.map { it.request })
        assertEquals("The car has no wheel sensors", run.tyres.steps[0].meaning)
        assertEquals(TyreResult.SUPPORTED, run.tyres.result)
        assertTrue(run.tyres.lastCheck!!.startsWith("Supported"))
        // A silent answer later does not take the panel away.
        run.adapter.silent += "745"
        run.session.checkTyres()
        advanceTimeBy(8_000)
        assertTrue(run.tyres.lastCheck!!.startsWith("Unknown"))
        assertEquals(TyreResult.SUPPORTED, run.tyres.result)
        run.job.cancel()
    }

    @Test fun `a lost link during the check leaves nothing hanging`() = runTest {
        val run = run(SimScenario.TYRE_SILENT)
        while (run.requests("2171") == 0) advanceTimeBy(20)
        run.adapter.close()
        advanceTimeBy(300)
        assertFalse(run.tyres.checking)
        assertNull(run.tyres.result)
        advanceTimeBy(20_000)
        assertEquals(Phase.CONNECTED, run.session.state.value.phase)
        assertEquals(TyreResult.UNKNOWN, run.tyres.result)
        run.job.cancel()
    }

    @Test fun `an adapter that cannot ask one ECU only loses the tyres`() = runTest {
        val run = run(SimScenario.NORMAL) { it.refusedCommands += "ATFCSM1" }
        advanceTimeBy(15_000)
        assertNull(run.tyres.result)
        assertFalse(run.tyres.checking)
        assertTrue(run.adapter.restored)
        assertTrue(run.session.state.value.live)
        run.job.cancel()
    }

    @Test fun `no forbidden request is ever sent`() = runTest {
        val run = run(SimScenario.TYRE_BLOCKED)
        advanceTimeBy(60_000)
        val services = run.sent.filter { !it.startsWith("AT") }.map { it.take(2) }.toSet()
        assertTrue("$services", services.all { it in setOf("01", "03", "07", "09", "21", "22") })
        run.job.cancel()
    }

    private companion object {
        const val WALL = 1_766_400_000_000
    }
}
