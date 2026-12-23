package dev.dokker.obd

import kotlinx.coroutines.ExperimentalCoroutinesApi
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
class LimitsTest {
    @get:Rule val folder = TemporaryFolder()

    /** Judges one value every two seconds and returns the levels. */
    private fun levels(id: String, values: List<Double>, engine: Boolean? = true, stepMs: Long = 2_000): List<Level> {
        var last: Judgement? = null
        return values.mapIndexed { i, value -> Judge.next(Limits.get(id), last, value, i * stepMs, engine).also { last = it }.level }
    }

    private fun hold(value: Double, seconds: Int) = List(seconds / 2 + 1) { value }

    @Test fun `coolant goes from warming up to normal, attention and danger`() {
        assertEquals(listOf(Level.WARMING_UP, Level.NORMAL, Level.NORMAL, Level.OUTSIDE), levels("coolant", listOf(46.0, 80.0, 100.0, 101.0)))
        val high = levels("coolant", hold(103.0, 70))
        assertEquals(Level.OUTSIDE, high[29])
        assertEquals(Level.ATTENTION, high[30]) // Exactly one minute.
        assertEquals(Level.DANGER, levels("coolant", listOf(90.0, 110.0)).last())
    }

    @Test fun `values at a limit do not flicker`() {
        // Sitting at 100 and 101 never lasts a minute outside.
        assertFalse(levels("coolant", List(200) { if (it % 2 == 0) 101.0 else 100.0 }).any { it == Level.ATTENTION })
        // After a warning, 100 is still too close to end it. 99 is not.
        val after = levels("coolant", hold(103.0, 62) + listOf(100.0, 101.0, 100.0, 99.0))
        assertEquals(listOf(Level.ATTENTION, Level.ATTENTION, Level.ATTENTION, Level.NORMAL), after.takeLast(4))
        // Danger holds at 109 and ends at 108, but attention stays.
        assertEquals(listOf(Level.DANGER, Level.DANGER, Level.DANGER, Level.ATTENTION), levels("coolant", listOf(110.0, 109.0, 110.0, 108.0)))
        assertEquals(setOf(Level.NORMAL), levels("coolant", List(50) { if (it % 2 == 0) 80.0 else 79.0 }).toSet())
    }

    @Test fun `battery is judged only while the engine runs`() {
        assertEquals(setOf(Level.NOT_JUDGED), levels("battery", hold(12.4, 120), engine = false).toSet())
        assertEquals(setOf(Level.NOT_JUDGED), levels("battery", hold(12.4, 120), engine = null).toSet())
        assertEquals(Level.ATTENTION, levels("battery", hold(12.9, 62)).last())
        assertEquals(Level.ATTENTION, levels("battery", hold(15.1, 62)).last())
        assertEquals(setOf(Level.NORMAL), levels("battery", listOf(13.2, 14.8, 14.2)).toSet())
    }

    @Test fun `a gap in the data starts the minute again`() {
        assertEquals(Level.OUTSIDE, levels("coolant", listOf(103.0, 103.0), stepMs = 90_000).last())
    }

    @Test fun `values without a fixed range are never judged and say why`() {
        val free = Limits.all.filter { !it.hasRange }
        assertEquals(setOf("boost", "airflow", "intake", "rail"), free.map { it.id }.toSet())
        for (limit in free) {
            assertTrue(limit.note.startsWith("Varies with"))
            assertEquals(Level.NOT_JUDGED, levels(limit.id, listOf(9_999.0)).single())
        }
    }

    private fun TestScope.session(scenario: SimScenario, store: CarStore = CarStore()) =
        CarSession({ SimulatedElm327(scenario = scenario, now = { currentTime }) }, now = { currentTime }, store = store)

    @Test fun `coolant too hot lights the lamp, slightly high does not`() = runTest {
        val hot = session(SimScenario.COOLANT_HOT)
        val high = session(SimScenario.COOLANT_HIGH)
        val jobs = listOf(launch { hot.run() }, launch { high.run() })
        advanceTimeBy(90_000)
        assertEquals(WarningLight.COOLANT_HOT, hot.state.value.warningLight(currentTime))
        assertEquals(Level.ATTENTION, high.state.value.judgements.getValue("coolant").level)
        assertNull(high.state.value.warningLight(currentTime))
        jobs.forEach { it.cancel() }
    }

    @Test fun `a silent car comes before a hot one`() = runTest {
        val session = session(SimScenario.CAR_STOPS)
        val job = launch { session.run() }
        advanceTimeBy(15_000)
        assertNull(session.state.value.warningLight(currentTime))
        advanceTimeBy(12_000)
        val car = session.state.value
        assertEquals(WarningLight.STOPPED, car.warningLight(currentTime))
        assertEquals(WarningLight.STOPPED, car.copy(judgements = mapOf("coolant" to Judgement(Level.DANGER))).warningLight(currentTime))
        assertTrue(car.isOld(car.battery!!, currentTime))
        job.cancel()
    }

    @Test fun `changed limits count at once, are saved per car and can be undone`() = runTest {
        val path = folder.newFolder()
        val first = session(SimScenario.COOLANT_HOT, CarStore(path))
        var job = launch { first.run() }
        advanceTimeBy(60_000)
        assertEquals(WarningLight.COOLANT_HOT, first.state.value.warningLight(currentTime))
        first.setLimits("coolant", LimitValues(75.0, 115.0, 118.0))
        assertNull(first.state.value.warningLight(currentTime))
        assertEquals(Level.NORMAL, first.state.value.judgements.getValue("coolant").level)
        job.cancel()

        val second = session(SimScenario.COOLANT_HOT, CarStore(path))
        val other = session(SimScenario.NORMAL, CarStore(path))
        job = launch { second.run() }
        val otherJob = launch { other.run() }
        advanceTimeBy(60_000)
        assertEquals(118.0, second.state.value.limit("coolant").danger!!, 0.0)
        assertEquals(110.0, other.state.value.limit("coolant").danger!!, 0.0)
        assertNull(second.state.value.warningLight(currentTime))
        second.setLimits("coolant", null)
        assertEquals(Limits.get("coolant"), second.state.value.limit("coolant"))
        assertEquals(WarningLight.COOLANT_HOT, second.state.value.warningLight(currentTime))
        job.cancel()
        otherJob.cancel()
    }

    @Test fun `limits that make no sense are refused`() {
        val coolant = Limits.get("coolant")
        assertNull(coolant.problem(LimitValues(80.0, 100.0, 110.0)))
        for (wrong in listOf(LimitValues(100.0, 80.0, 110.0), LimitValues(80.0, 100.0, 100.0), LimitValues(80.0, 100.0, 300.0), LimitValues(0.0, 100.0, 110.0))) {
            assertTrue("$wrong", coolant.problem(wrong) != null)
            assertTrue(runCatching { CarSession({ SimulatedElm327() }).setLimits("coolant", wrong) }.isFailure)
        }
        assertTrue(runCatching { CarSession({ SimulatedElm327() }).setLimits("boost", LimitValues(0.0, 1.0, null)) }.isFailure)
    }

    @Test fun `boost uses 101 kPa until the engine-off pressure is known, then remembers it`() = runTest {
        val folderPath = folder.newFolder()
        val first = session(SimScenario.PARKED, CarStore(folderPath))
        var job = launch { first.run() }
        advanceTimeBy(1_500)
        assertTrue(first.state.value.outsideAir.approximate)
        advanceTimeBy(8_000)
        assertEquals(OutsideAir(98.0, OutsideAir.Source.ENGINE_OFF), first.state.value.outsideAir)
        assertEquals(0.0, first.state.value.boost!!.value, 0.001)
        assertEquals(false, first.state.value.engineRunning(currentTime))
        assertEquals(Level.NOT_JUDGED, first.state.value.judgements.getValue("battery").level)
        job.cancel()
        // A new app start reads it back.
        assertEquals("98.0", CarStore(folderPath).car(SimScenario.PARKED.vin)["outsideAir"])

        val driving = session(SimScenario.NORMAL)
        job = launch { driving.run() }
        advanceTimeBy(30_000)
        assertTrue(driving.state.value.outsideAir.approximate) // The engine never stopped.
        val intake = driving.state.value.readings.getValue(Pids.INTAKE_PRESSURE).value
        assertEquals((intake - 101) / 100, driving.state.value.boost!!.value, 0.001)
        job.cancel()
    }
}
