package dev.dokker.obd

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
class SessionTest {
    /** Plays back fixed replies. A null reply means silence. */
    private class ScriptedLink(private val replies: (String) -> String?) : ObdTransport {
        override val incoming = Channel<String>(Channel.UNLIMITED)
        override suspend fun connect() = Unit
        override suspend fun write(text: String) {
            replies(text.trim())?.let { incoming.trySend("$it\r\r>") }
        }
        override suspend fun close() { incoming.close() }
    }

    private fun setup(command: String) = when (command) {
        "ATZ" -> "ELM327 v2.1"
        "ATDPN" -> "6"
        "ATRV" -> "12.6V"
        else -> if (command.startsWith("AT")) "OK" else null
    }

    private fun TestScope.session(log: MutableList<String> = mutableListOf(), link: () -> ObdTransport) =
        CarSession(link, { log += it.raw }, { currentTime })

    @Test fun `simulated Dokker connects, scans and updates`() = runTest {
        val log = mutableListOf<String>()
        val session = session(log) { SimulatedElm327(now = { currentTime }) }
        val job = launch { session.run() }
        advanceTimeBy(20_000)
        val first = session.state.value
        assertEquals(Phase.CONNECTED, first.phase)
        assertEquals("ELM327 v1.5 (simulated)", first.adapter)
        assertEquals(SimulatedElm327.VIN, first.vin)
        assertEquals(setOf(1, 4, 5, 0xB, 0xC, 0xD, 0xF, 0x10, 0x11, 0x20, 0x21, 0x23, 0x31), first.supportedPids)
        assertEquals(listOf("P0401"), first.faults!!.stored!!.map { it.code })
        assertEquals(listOf("P0299"), first.faults!!.pending!!.map { it.code })
        assertEquals(true, first.faults!!.engineLightOn)
        assertEquals(14.2, first.voltage!!, 0.0)
        // Every supported value with a definition has been read, slow ones too.
        assertEquals(setOf(4, 5, 0xB, 0xC, 0xD, 0xF, 0x10, 0x11, 0x21, 0x23, 0x31), first.readings.keys)
        // Engine speed is read much more often than coolant temperature.
        val rpmReads = log.count { it == "> 010C" }
        val coolantReads = log.count { it == "> 0105" }
        assertTrue("rpm $rpmReads, coolant $coolantReads", rpmReads > 4 * coolantReads && coolantReads >= 4)

        advanceTimeBy(20_000)
        assertTrue(session.state.value.readings.getValue(Pids.SPEED).value > 60)
        for ((pid, reading) in session.state.value.readings) {
            val definition = Pids.definitions.getValue(pid)
            assertTrue("${definition.name} ${reading.value}", reading.value in definition.min..definition.max)
        }
        job.cancel()
    }

    @Test fun `fault scan can be repeated`() = runTest {
        val log = mutableListOf<String>()
        val session = session(log) { SimulatedElm327(now = { currentTime }) }
        val job = launch { session.run() }
        advanceTimeBy(5_000)
        session.requestFaultScan()
        assertTrue(session.state.value.readingFaults)
        advanceTimeBy(1_000)
        assertFalse(session.state.value.readingFaults)
        assertEquals(2, log.count { it == "> 03" })
        job.cancel()
    }

    @Test fun `ignition off at the start explains itself`() = runTest {
        val session = session { SimulatedElm327(now = { currentTime }).apply { ignitionOn = false } }
        session.run()
        assertEquals(Phase.FAILED, session.state.value.phase)
        assertTrue(session.state.value.message.contains("ignition"))
    }

    @Test fun `ignition off during a drive is noticed and recovers`() = runTest {
        val car = SimulatedElm327(now = { currentTime })
        val session = session { car }
        val job = launch { session.run() }
        advanceTimeBy(10_000)
        assertTrue(session.state.value.live)
        car.ignitionOn = false
        advanceTimeBy(5_000)
        assertFalse(session.state.value.live)
        assertEquals(Phase.CONNECTED, session.state.value.phase)
        assertTrue(session.state.value.readings.getValue(Pids.RPM).isOld(currentTime))
        car.ignitionOn = true
        advanceTimeBy(5_000)
        assertTrue(session.state.value.live)
        job.cancel()
    }

    @Test fun `reconnects after the link drops`() = runTest {
        val links = mutableListOf<SimulatedElm327>()
        val session = session { SimulatedElm327(now = { currentTime }).also { links += it } }
        val job = launch { session.run() }
        advanceTimeBy(10_000)
        links[0].close()
        advanceTimeBy(500)
        assertEquals(Phase.RECONNECTING, session.state.value.phase)
        advanceTimeBy(5_000)
        assertEquals(Phase.CONNECTED, session.state.value.phase)
        assertEquals(2, links.size)
        job.cancel()
    }

    @Test fun `gives up after repeated failures`() = runTest {
        var count = 0
        val session = session {
            if (count++ == 0) SimulatedElm327(now = { currentTime }).also { link -> launch { kotlinx.coroutines.delay(10_000); link.close() } }
            else object : ObdTransport {
                override val incoming = Channel<String>()
                override suspend fun connect() = throw IOException("no adapter")
                override suspend fun write(text: String) = Unit
                override suspend fun close() = Unit
            }
        }
        session.run()
        assertEquals(Phase.FAILED, session.state.value.phase)
        assertEquals(5, count)
    }

    @Test fun `silent adapter is an error, not a hang`() = runTest {
        val session = session { ScriptedLink { null } }
        session.run()
        assertEquals("The adapter stopped answering.", session.state.value.message)
    }

    @Test fun `no answer about faults is not reported as no faults`() = runTest {
        val session = session {
            ScriptedLink { c ->
                setup(c) ?: when (c) {
                    "0100" -> "7E806410008000000"
                    "03" -> "7E8024300"
                    else -> "NO DATA"
                }
            }
        }
        val job = launch { session.run() }
        advanceTimeBy(1_000)
        val faults = session.state.value.faults!!
        assertEquals(emptyList<Dtc>(), faults.stored)
        assertNull(faults.pending)
        assertNull(faults.engineLightOn)
        assertNull(session.state.value.vin)
        job.cancel()
    }

    @Test fun `merges two computers and long fault lists`() = runTest {
        val elm = Elm327(ScriptedLink { c ->
            when (c) {
                "0100" -> "7E806410000000001\r7E906410008000000"
                "0120" -> "7E806412000000000"
                "03" -> "7E8100A430402990401\r7E8212463C100AAAAAA\r7E904430103000000"
                "07" -> "7E8024700"
                else -> setup(c) ?: "NO DATA"
            }
        })
        elm.reset()
        val reader = ObdReader(elm)
        assertEquals(mapOf("7E8" to setOf(0x20), "7E9" to setOf(0x05)), reader.supportedPids())
        assertEquals(
            listOf(Dtc("P0299", "7E8"), Dtc("P0401", "7E8"), Dtc("P2463", "7E8"), Dtc("U0100", "7E8"), Dtc("P0300", "7E9")),
            reader.faults().stored,
        )
    }

    @Test fun `falls back to a protocol search`() = runTest {
        var automatic = false
        val elm = Elm327(ScriptedLink { c ->
            when (c) {
                "ATSP0" -> "OK".also { automatic = true }
                "ATDPN" -> "A7"
                "0100" -> if (automatic) "SEARCHING...\r18DAF11006410008000000" else "UNABLE TO CONNECT"
                "010D" -> "18DAF11003410D32"
                else -> setup(c)
            }
        })
        elm.initialise()
        assertEquals("CAN 29-bit, 500 kbit/s", elm.protocol)
        assertEquals(50.0, ObdReader(elm).read(Pids.definitions.getValue(Pids.SPEED))!!, 0.0)
    }
}
