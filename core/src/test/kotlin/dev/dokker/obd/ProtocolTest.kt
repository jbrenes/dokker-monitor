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
        assertEquals(Reply.NoData, parse("7E8 03 7F 01 12"))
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

    @Test fun `guard blocks everything that is not a read`() {
        for (ok in listOf("0100", "03", "07", "0902", "ATZ", "ATRV")) ReadOnlyGuard.check(ok)
        val blocked = listOf(
            "04", "0400", "08", "1101", "1003", "14FFFFFF", "2701", "2E200101", "2F2001", "310101", "3E00",
            "222432", "ATSH7E0", "ATMA", "ATPP00SV01", "0100\r04", "01 00\r04", "", "0", "0100\n",
        )
        for (command in blocked) {
            assertThrows("$command must be blocked", IllegalArgumentException::class.java) { ReadOnlyGuard.check(command) }
        }
    }

    @Test fun `log keeps the start and the end`() {
        val log = SessionLog(keepFirst = 2, keepLast = 2)
        (1..6).forEach { log.add("$it") }
        assertEquals("1\n2\n... 2 lines left out ...\n5\n6", log.text())
    }
}
