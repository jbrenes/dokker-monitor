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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import kotlin.time.Duration.Companion.minutes

@OptIn(ExperimentalCoroutinesApi::class)
class ScanTest {
    @get:Rule val folder = TemporaryFolder()

    private class Run(val session: CarSession, val sent: MutableList<String>, val adapters: MutableList<SimulatedElm327>, val job: Job) {
        val scan get() = session.state.value.scan
        val adapter get() = adapters.last()
        fun count(request: String) = sent.count { it == request }
        fun progress(ecu: EcuAddress = EcuAddress.ENGINE) = scan.progress.getValue(ecu)
        fun kind(id: Int) = scan.results.firstOrNull { it.id == id }?.kind
    }

    private fun TestScope.start(store: CarStore = CarStore(), scenario: SimScenario = SimScenario.PARKED, prepare: (SimulatedElm327) -> Unit = {}): Run {
        val sent = mutableListOf<String>()
        val adapters = mutableListOf<SimulatedElm327>()
        val session = CarSession(
            { SimulatedElm327(scenario = scenario, now = { currentTime }).also(prepare).also(adapters::add) },
            { if (it.direction == Direction.SENT) sent += it.text }, { currentTime }, store,
        )
        return Run(session, sent, adapters, launch { session.run() }).also { advanceTimeBy(10_000) }
    }

    /** Waits for the scan to end by itself. */
    private fun TestScope.finish(run: Run, seconds: Int = 600) {
        repeat(seconds * 5) { if (run.scan.activity != ScanActivity.IDLE) advanceTimeBy(200) }
        assertEquals(ScanActivity.IDLE, run.scan.activity)
    }

    @Test fun `known list reads both ECUs and restores the adapter`() = runTest {
        val path = folder.newFolder()
        val run = start(CarStore(path))
        run.session.readKnownList()
        finish(run, 30)
        assertEquals("8 of 8 known values answered.", run.scan.message)
        assertEquals(RenaultValues.all.map { it.key }.toSet(), run.scan.results.map { it.known!!.key }.toSet())
        assertEquals("62 %", run.scan.results.first { it.idText == "2201" }.value)
        assertEquals("19 °C", run.scan.results.first { it.idText == "200C" }.value)
        assertTrue(run.adapter.restored)
        run.job.cancel()
        val again = start(CarStore(path))
        assertEquals(8, again.scan.results.size)
        again.job.cancel()
    }

    @Test fun `every kind of reply is classified`() = runTest {
        val run = start { sim ->
            sim.intercept = { address, request ->
                when {
                    address != "7E0" || !request.startsWith("22") -> null
                    request == "222004" -> emptyList()
                    request == "222005" -> listOf(0x7F, 0x22, 0x12)
                    request == "222006" -> listOf(0x62, 0x20, 0x07, 1) // Answers another question.
                    else -> null
                }
            }
        }
        run.session.startScan(EcuAddress.ENGINE, 0x2000, 0x2110)
        finish(run)
        assertEquals(ScanKind.FOUND, run.kind(0x2001))
        assertEquals("00 00", run.scan.results.first { it.id == 0x2003 }.raw)
        assertEquals(12, run.scan.results.first { it.id == 0x2100 }.data.size) // Several CAN messages.
        assertEquals(ScanKind.LOCKED, run.kind(0x2010))
        assertEquals(ScanKind.LATER, run.kind(0x2020))
        assertEquals("55", run.scan.results.first { it.id == 0x2030 }.raw) // Asked to wait first.
        assertEquals(ScanKind.REFUSED, run.kind(0x2005))
        assertEquals(ScanKind.UNCLEAR, run.kind(0x2006))
        assertNull(run.kind(0x2004))
        assertNull(run.kind(0x2000))
        assertEquals(2, run.count("222004")) // Silence is asked once more.
        assertEquals(2, run.count("222020")) // "Conditions not right" gets one more chance at the end.
        assertTrue(run.progress().finished)
        assertTrue(run.scan.message!!.startsWith("The scan is complete."))
        assertFalse(run.scan.problem)
        assertTrue(run.adapter.restored)
        // Live values go on afterwards.
        advanceTimeBy(5_000)
        assertFalse(run.session.state.value.readings.getValue(Pids.SPEED).isOld(currentTime))
        run.job.cancel()
    }

    @Test fun `stop and resume, also after an app restart`() = runTest {
        val path = folder.newFolder()
        val run = start(CarStore(path))
        run.session.startScan(EcuAddress.ENGINE, 0x2000, 0x2200)
        advanceTimeBy(12_000)
        run.session.stopScan()
        assertEquals(ScanActivity.STOPPING, run.scan.activity)
        advanceTimeBy(1_000)
        assertEquals(ScanActivity.IDLE, run.scan.activity)
        assertFalse(run.scan.problem)
        assertTrue(run.adapter.restored)
        val next = run.progress().next
        assertTrue("$next", next in 0x2050..0x21F0)
        assertNotNull(run.scan.speed)
        run.job.cancel()

        val again = start(CarStore(path))
        assertEquals(next, again.progress().next)
        assertEquals(ScanKind.FOUND, again.kind(0x2001))
        again.session.resumeScan(EcuAddress.ENGINE)
        finish(again)
        val asked = again.sent.filter { it.length == 6 && it.startsWith("22") && it != "222201" }
        assertFalse("222001 was already tested", asked.count { it == "222001" } > 1) // Once, as a sign of life.
        assertEquals("22%04X".format(next), asked.first { it.substring(2).toInt(16) >= next && it != "222432" })
        assertTrue(again.progress().finished)
        assertEquals(ScanKind.FOUND, again.kind(0x2100))
        // A finished scan cannot be resumed, only started over.
        again.session.resumeScan(EcuAddress.ENGINE)
        assertEquals(ScanActivity.IDLE, again.scan.activity)
        again.job.cancel()
    }

    @Test fun `a lost link never marks an unanswered identifier as tested`() = runTest {
        val run = start()
        run.session.startScan(EcuAddress.ENGINE, 0x2000, 0x2300)
        advanceTimeBy(7_000)
        run.adapter.close()
        advanceTimeBy(500)
        assertEquals(ScanActivity.IDLE, run.scan.activity)
        assertTrue(run.scan.problem)
        assertTrue(run.scan.message!!.contains("connection was lost"))
        val next = run.progress().next
        val lastAsked = run.sent.last { it.length == 6 && it.startsWith("22") }.drop(2).toInt(16)
        assertTrue("$next $lastAsked", next <= lastAsked)
        advanceTimeBy(15_000)
        assertEquals(Phase.CONNECTED, run.session.state.value.phase)
        assertEquals(ScanActivity.IDLE, run.scan.activity) // Only the user resumes.
        run.session.resumeScan(EcuAddress.ENGINE)
        finish(run)
        assertTrue(run.progress().finished)
        run.job.cancel()
    }

    @Test fun `an ECU that goes quiet pauses the scan, and its silence is not a result`() = runTest {
        val run = start()
        run.session.startScan(EcuAddress.FUEL_LEVEL, 0x2000, 0x2300)
        advanceTimeBy(4_000)
        run.adapter.silent += "743"
        val before = run.sent.last { it.startsWith("22") }.drop(2).toInt(16)
        finish(run, 30)
        assertTrue(run.scan.message!!, run.scan.message!!.contains("stopped answering"))
        assertTrue(run.progress(EcuAddress.FUEL_LEVEL).next <= before)
        assertTrue(run.adapter.restored)
        run.adapter.silent.clear()
        run.session.resumeScan(EcuAddress.FUEL_LEVEL)
        finish(run)
        assertEquals(ScanKind.FOUND, run.kind(0x2201))
        run.job.cancel()
    }

    @Test fun `an ECU that never answers is not scanned`() = runTest {
        val run = start { it.silent += "743" }
        run.session.startScan(EcuAddress.FUEL_LEVEL)
        finish(run, 30)
        assertTrue(run.scan.message!!.contains("does not answer"))
        assertEquals(0, run.progress(EcuAddress.FUEL_LEVEL).tested)
        run.job.cancel()
    }

    @Test fun `an ECU that ignores unknown identifiers can still be scanned`() = runTest {
        val run = start { sim ->
            sim.intercept = { address, request ->
                if (address == "7E0" && request.startsWith("22") && request.drop(2) !in setOf("2001", "2100", "2432")) emptyList() else null
            }
        }
        run.session.startScan(EcuAddress.ENGINE, 0x2000, 0x2110)
        finish(run)
        assertTrue(run.progress().finished)
        assertEquals(setOf(0x2001, 0x2100), run.scan.results.map { it.id }.toSet())
        run.job.cancel()
    }

    @Test fun `a refused service stops the scan with an explanation`() = runTest {
        for (code in listOf(0x11, 0x7F)) {
            val run = start { sim -> sim.intercept = { address, request -> if (address == "7E0" && request.startsWith("22")) listOf(0x7F, 0x22, code) else null } }
            run.session.startScan(EcuAddress.ENGINE)
            finish(run, 30)
            assertTrue(run.scan.message!!.contains("refuses service 22"))
            assertEquals(0, run.progress().tested)
            run.job.cancel()
        }
    }

    @Test fun `a moving car or a weak battery pauses the scan`() = runTest {
        val run = start()
        run.session.startScan(EcuAddress.ENGINE)
        advanceTimeBy(6_000)
        run.adapter.speed = 7.0
        finish(run, 30)
        assertTrue(run.scan.message!!.contains("moving"))
        run.adapter.speed = null

        run.session.resumeScan(EcuAddress.ENGINE)
        advanceTimeBy(6_000)
        run.adapter.voltage = 11.7
        advanceTimeBy(6_000)
        run.adapter.voltage = null // A short dip is not a reason to stop.
        advanceTimeBy(12_000)
        assertEquals(ScanActivity.FULL_SCAN, run.scan.activity)
        run.adapter.voltage = 11.7
        finish(run, 30)
        assertTrue(run.scan.message!!.contains("below 12 V"))
        run.job.cancel()

        val driving = start(scenario = SimScenario.NORMAL)
        driving.session.startScan(EcuAddress.ENGINE)
        finish(driving, 30)
        assertTrue(driving.scan.message!!.contains("moving"))
        assertEquals(0, driving.count("220000"))
        driving.job.cancel()
    }

    @Test fun `ignition off pauses the scan`() = runTest {
        val run = start()
        run.session.startScan(EcuAddress.ENGINE)
        advanceTimeBy(6_000)
        run.adapter.ignitionOn = false
        finish(run, 60)
        assertTrue(run.scan.problem)
        run.job.cancel()
    }

    @Test fun `a preset still gets its turn during a scan`() = runTest {
        val run = start()
        run.session.startScan(EcuAddress.ENGINE)
        advanceTimeBy(6_000)
        run.session.runPreset("0105")
        advanceTimeBy(1_500)
        assertFalse(run.session.state.value.preset!!.running)
        assertEquals("7E8: 41 °C", run.session.state.value.preset!!.result)
        assertEquals(ScanActivity.FULL_SCAN, run.scan.activity)
        run.job.cancel()
    }

    @Test fun `only service 22 goes to one ECU, and never to the body computer`() = runTest {
        val run = start(scenario = SimScenario.PARKED)
        run.sent.clear()
        run.session.startScan(EcuAddress.ENGINE, 0x2000, 0x2080)
        finish(run)
        var address = "7DF"
        for (command in run.sent) {
            if (command.startsWith("ATSH")) address = command.drop(4)
            if (!command.startsWith("AT")) assertTrue("$address $command", if (address == "7DF") command.take(2) in setOf("01") else command.startsWith("22"))
        }
        assertFalse("ATSH745" in run.sent)
        assertTrue(runCatching { run.session.startScan(EcuAddress.BODY) }.isFailure)
        run.job.cancel()
    }

    @Test fun `re-reading marks the bytes that change`() = runTest {
        var counter = 0
        val run = start { sim -> sim.intercept = { address, request -> if (address == "7E0" && request == "223000") listOf(0x62, 0x30, 0x00, 7, counter++ / 2, 9) else null } }
        run.session.startReread(EcuAddress.ENGINE, 0x3000)
        advanceTimeBy(10_000)
        val reread = run.scan.reread!!
        assertTrue(reread.count > 4)
        assertEquals(setOf(1), reread.changedEver)
        run.session.stopReread()
        advanceTimeBy(2_000)
        val asked = run.count("223000")
        advanceTimeBy(5_000)
        assertEquals(asked, run.count("223000"))
        run.job.cancel()
    }

    @Test fun `fuel level is only read once it is confirmed on this car`() = runTest {
        val path = folder.newFolder()
        val run = start(CarStore(path))
        assertEquals(0, run.count("222201"))
        run.session.setConfirmed(RenaultValues.FUEL_LEVEL, true)
        advanceTimeBy(3_000)
        assertEquals(62.0, run.session.state.value.fuel!!.value, 0.01)
        advanceTimeBy(100_000)
        assertEquals(2, run.count("222201"))
        run.job.cancel()
        val again = start(CarStore(path))
        assertNotNull(again.session.state.value.fuel)
        again.session.setConfirmed(RenaultValues.FUEL_LEVEL, false)
        assertNull(again.session.state.value.fuel)
        again.job.cancel()
    }

    @Test fun `the whole range can be scanned`() = runTest(timeout = 2.minutes) {
        val run = start(CarStore(folder.newFolder()))
        run.session.startScan(EcuAddress.ENGINE)
        repeat(20_000) { if (run.scan.activity != ScanActivity.IDLE) advanceTimeBy(1_000) }
        assertTrue(run.scan.message, run.progress().finished)
        assertEquals(65_536, run.progress().tested)
        assertEquals(setOf(0x2001, 0x2003, 0x2008, 0x2030, 0x2100, 0x222F, 0x2432, 0x2488, 0x2542), run.scan.results.filter { it.kind == ScanKind.FOUND }.map { it.id }.toSet())
        run.job.cancel()
    }

    // The saved file.

    @Test fun `a journal survives a cut last line`() {
        val file = File(folder.newFolder(), "x.scan")
        ScanJournal(EcuAddress.ENGINE, file).apply {
            start(0x2000, 0x20FF)
            add(listOf(ScanResult(EcuAddress.ENGINE, 0x2001, ScanKind.FOUND, listOf(0x0B, 0x97))), 0x2010)
            add(listOf(ScanResult(EcuAddress.ENGINE, 0x2012, ScanKind.LOCKED, code = 0x33)), 0x2020)
        }
        val text = file.readText()
        for (cut in 0..text.length) {
            file.writeText(text.take(cut))
            val journal = ScanJournal(EcuAddress.ENGINE, file)
            val next = journal.progress?.next
            assertTrue("cut at $cut: $next", next in setOf(null, 0x2000, 0x2010, 0x2020))
            if (next == 0x2020) assertEquals(2, journal.results.size)
            if (next != null) {
                journal.add(emptyList(), 0x2030)
                assertEquals(0x2030, ScanJournal(EcuAddress.ENGINE, file).progress!!.next)
            }
        }
    }

    @Test fun `the last identifier and an empty value fit in the journal`() {
        val file = File(folder.newFolder(), "x.scan")
        ScanJournal(EcuAddress.ENGINE, file).apply {
            start(0xFFF0, 0xFFFF)
            add(listOf(ScanResult(EcuAddress.ENGINE, 0xFFFF, ScanKind.FOUND)), 0x10000, finished = true)
        }
        val journal = ScanJournal(EcuAddress.ENGINE, file)
        assertEquals(100.0, journal.progress!!.percent, 0.0)
        assertTrue(journal.progress!!.finished)
        assertEquals(0xFFFF, journal.results.single().id)
    }

    @Test fun `csv has one row per result`() {
        val rows = ScanCsv.text(
            listOf(
                ScanResult(EcuAddress.FUEL_LEVEL, 0x2201, ScanKind.FOUND, listOf(0x0C, 0x1C)),
                ScanResult(EcuAddress.ENGINE, 0x2010, ScanKind.LOCKED, code = 0x33),
            ),
            setOf("743:2201"),
        ).trim().split("\r\n")
        assertEquals("743,763,2201,Found,0C 1C,Fuel level (Renault),62 %,yes", rows[1])
        assertEquals("7E0,7E8,2010,Locked (code 33),,,,", rows[2])
    }
}
