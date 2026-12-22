package dev.dokker.obd

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ProtocolTest {
    private fun data(vararg lines: String, digits: Int = 3) =
        (ReplyParser.parse(lines.toList(), digits) as Reply.Data).messages

    private fun decode(pid: Int, vararg bytes: Int) = Pids.definitions.getValue(pid).decode(bytes)!!

    @Test fun `reads a single frame with and without spaces`() {
        for (line in listOf("7E8 03 41 0D 32 AA AA AA AA", "7E803410D32AAAAAAAA")) {
            val message = data(line).single()
            assertEquals("7E8", message.ecu)
            assertArrayEquals(intArrayOf(0x41, 0x0D, 0x32), message.data)
        }
    }

    @Test fun `joins a multi-frame VIN`() {
        val message = data(
            "7E8 10 14 49 02 01 31 44 34", "7E8 21 47 50 30 30 52 35 35", "7E8 22 42 31 32 33 34 35 36",
        ).single()
        assertEquals(20, message.data.size)
        assertEquals("1D4GP00R55B123456", message.data.drop(3).joinToString("") { it.toChar().toString() })
    }

    @Test fun `keeps computers apart when their frames interleave`() {
        val messages = data(
            "7E8100A430404010299", "7E9100A430401234567", "7E82104030404AAAAAA", "7E92189ABCDEFAAAAAA",
        )
        assertEquals(listOf("7E8", "7E9"), messages.map { it.ecu })
        assertEquals(10, messages[1].data.size)
    }

    @Test fun `drops a message with a missing frame`() {
        val reply = ReplyParser.parse(listOf("7E8 10 14 49 02 01 31 44 34", "7E8 22 42 31 32 33 34 35 36"), 3)
        assertTrue(reply is Reply.Garbled)
    }

    @Test fun `reads 29-bit headers`() {
        assertEquals("18DAF110", data("18DAF11003410D32", digits = 8).single().ecu)
    }

    @Test fun `recognises adapter messages`() {
        fun parse(vararg s: String) = ReplyParser.parse(s.toList(), 3)
        assertEquals(Reply.NoData, parse("NO DATA"))
        assertEquals(Reply.Refused("7E8", 0x01, 0x12), parse("7E8 03 7F 01 12"))
        assertTrue(parse("SEARCHING...", "UNABLE TO CONNECT") is Reply.BusError)
        assertTrue(parse("CAN ERROR") is Reply.BusError)
        assertTrue(parse("?") is Reply.Garbled)
        assertTrue(parse("STOPPED") is Reply.Garbled)
        assertEquals(1, data("SEARCHING...", "7E8 03 41 0D 32").size)
    }

    @Test fun `waits past a response-pending refusal`() {
        assertEquals(1, data("7E8 03 7F 01 78", "7E8 03 41 0D 32").size)
    }

    @Test fun `converts values with the published formulas`() {
        assertEquals(1726.0, decode(0x0C, 0x1A, 0xF8), 0.01)
        assertEquals(50.0, decode(0x0D, 0x32), 0.0)
        assertEquals(-40.0, decode(0x05, 0x00), 0.0)
        assertEquals(100.0, decode(0x04, 0xFF), 0.001)
        assertEquals(655.35, decode(0x10, 0xFF, 0xFF), 0.001)
        // PID 23 counts in 10 kPa, which is 0.1 bar.
        assertEquals(300.0, decode(0x23, 0x0B, 0xB8), 0.001)
        assertEquals(14.2, decode(0x42, 0x37, 0x78), 0.001)
        assertNull(Pids.definitions.getValue(0x0C).decode(intArrayOf(0x1A)))
    }

    @Test fun `never shows minus zero`() {
        val torque = Pids.definitions.getValue(0x62)
        assertEquals("0", torque.format(-0.2))
        assertEquals("-12", torque.format(-12.0))
        assertEquals("100", torque.format(100.0))
    }

    @Test fun `decodes fault codes`() {
        assertEquals("P0299", Dtc.decode(0x02, 0x99))
        assertEquals("P2463", Dtc.decode(0x24, 0x63))
        assertEquals("C0300", Dtc.decode(0x43, 0x00))
        assertEquals("U0100", Dtc.decode(0xC1, 0x00))
        assertEquals("Turbo underboost", Dtc("P0299", "7E8").description)
        assertNull(Dtc("P1234", "7E8").description)
    }

    private fun guardAt(address: String) = ReadOnlyGuard().apply {
        answered("ATZ", listOf("ELM327 v1.4b"))
        if (address != "7DF") { check("ATSH$address"); sending("ATSH$address"); answered("ATSH$address", listOf("OK")) }
    }

    private fun assertBlocked(guard: ReadOnlyGuard, vararg commands: String) = commands.forEach {
        assertThrows("$it must be blocked at ${guard.address}", IllegalArgumentException::class.java) { guard.check(it) }
    }

    /** Services that change something, open a session or reset an ECU, plus attempts to sneak a second command in. */
    private val neverAllowed = arrayOf(
        "04", "0400", "08", "1101", "1003", "10C0", "14FFFFFF", "2701", "2E200101", "2F2001", "310101", "3B00", "3E00",
        "ATMA", "ATPP00SV01", "ATSH7E1", "ATSH744", "ATCRA7E9", "ATFCSH7DF", "ATFCSD300001", "ATFCSM2", "ATSH", "ATSP7",
        "0100\r04", "01 00\r04", "", "0", "0100\n", "222001\r04", "2220011", "22200",
    )

    @Test fun `guard blocks everything that is not a read, whichever ECU is selected`() {
        for (address in listOf("7DF", "7E0", "743", "745")) assertBlocked(guardAt(address), *neverAllowed)
        for (ok in listOf("0100", "0200", "03", "07", "0902", "ATZ", "ATRV")) guardAt("7DF").check(ok)
    }

    @Test fun `guard lets each ECU get only its own requests`() {
        assertBlocked(guardAt("7DF"), "222432", "222201", "2171", "226300")
        for (address in listOf("7E0", "743")) {
            guardAt(address).check("222001")
            assertBlocked(guardAt(address), "0100", "010D", "03", "2171", "2174", "22", "2220", "22200122")
        }
        val tyres = listOf("2171", "2174", "226300", "226301", "226302", "226303", "226310", "226311", "226312", "226313")
        tyres.forEach { guardAt("745").check(it) }
        assertBlocked(guardAt("745"), "0100", "03", "2170", "2172", "2173", "2175", "226304", "226314", "222001", "2263", "22630000")
    }

    @Test fun `guard sends nothing to the car while the address is unknown`() {
        val fresh = ReadOnlyGuard()
        assertBlocked(fresh, "0100", "222001", "2171")
        val guard = guardAt("7DF")
        guard.sending("ATSH745")
        guard.answered("ATSH745", listOf("?"))
        assertNull(guard.address)
        assertBlocked(guard, "0100", "222001", "2171")
        // An interrupted reset did not happen, so it proves nothing about the address.
        guard.sending("ATZ"); guard.answered("ATZ", listOf("STOPPED"))
        assertBlocked(guard, "0100")
        guard.sending("ATZ"); guard.answered("ATZ", listOf("ELM327 v1.4b"))
        guard.check("0100")
    }

    @Test fun `explains commands and replies in plain words`() {
        assertEquals("7E8: 1726 rpm", Explainer.reply("010C", listOf("7E804410C1AF8AAAAAA"), 3))
        assertEquals("Ask for engine speed", Explainer.command("010C"))
        assertEquals("Socket voltage: 12.6V", Explainer.reply("ATRV", listOf("12.6V"), 3))
        assertEquals("7E8: stored faults: P0401", Explainer.reply("03", listOf("7E804430104010000"), 3))
        assertEquals("765: Service not supported", Explainer.reply("2171", listOf("765037F2111"), 3))
        assertEquals("763: Fuel level (Renault): 47 % (unconfirmed)", Explainer.reply("222201", listOf("7630562220109 2E".replace(" ", "")), 3))
        val vin = Explainer.lines("0902", listOf("7E8101449020131443447", "7E82147503030523535", "7E82242313233343536").map { if (it.length > 19) it.take(19) else it }, 3)
        assertEquals("7E8: first piece of a long reply", vin[0])
        assertEquals("7E8: next piece", vin[1])
        assertTrue(vin[2], vin[2].startsWith("7E8: VIN 1"))
    }

    @Test fun `every preset passes the guard and has an explanation`() {
        for (preset in Presets.all) {
            guardAt("7DF").check(preset.request)
            assertTrue(preset.request, Explainer.command(preset.request).length > 10)
        }
    }

    @Test fun `known Renault values use the published formulas`() {
        fun value(id: String, vararg bytes: Int) = RenaultValues.find(id)!!.decode(bytes)!!
        assertEquals(90.0, value("2001", 0x0E, 0x2E), 0.01) // (3630 - 2730) / 10
        assertEquals(12.0, value("2542", 0x80, 0x0C), 0.01)
        assertEquals(2.0, value("2488", 0x1C, 0x20), 0.01)
        assertEquals(19.0, value("200C", 1, 2, 59), 0.01)
        assertEquals((2.56 * 9 + 0.01 * 100) / 50 * 100, value("2201", 9, 100), 0.01)
        assertEquals("raw 80", RenaultValues.find("222F")!!.text(intArrayOf(0x80)))
    }

    @Test fun `log keeps the start and the end`() {
        val log = SessionLog(keepFirst = 2, keepLast = 2)
        (1..6).forEach { log.add("$it") }
        assertEquals("1\n2\n... 2 lines left out ...\n5\n6", log.text())
    }
}
