// SPDX-License-Identifier: Apache-2.0
package io.hyeok.openlens.core.protocol

import io.hyeok.openlens.core.hexToBytes
import io.hyeok.openlens.core.toHex
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test

class BleFrameCodecTest {
    private companion object {
        const val BATTERY_QUERY = "bc42020001b00000"
        const val AUTH_CHALLENGE = "bc720200c1e00101"
        const val TIME_SYNC_KST = "bc401000b02f2612081742460d130100000000000000"

        /** 2026-12-08 17:42:46 KST. */
        const val UNIX = 1_796_719_366L
    }

    @Test
    fun `decodes battery query vector`() {
        val frame = BleFrameCodec.decode(hexToBytes(BATTERY_QUERY))
        assertEquals(Cmd.BATTERY, frame.cmd)
        assertContentEquals(byteArrayOf(0, 0), frame.payload)
        assertEquals(BATTERY_QUERY, GlassesCommands.batteryQuery().encode().toHex())
        assertEquals(0xB001, Crc16Modbus.compute(byteArrayOf(0, 0)))
    }

    @Test
    fun `encodes auth challenge vector`() {
        assertEquals(AUTH_CHALLENGE, GlassesCommands.authChallengeRequest().encode().toHex())
        assertEquals(GlassesCommands.authChallengeRequest(), BleFrameCodec.decode(hexToBytes(AUTH_CHALLENGE)))
    }

    @Test
    fun `encodes KST time sync vector`() {
        val explicit = GlassesCommands.timeSync(ClockTime(2026, 12, 8, 17, 42, 46), 9.0, 0x0D)
        assertEquals(TIME_SYNC_KST, explicit.encode().toHex())
        assertEquals(TIME_SYNC_KST, GlassesCommands.timeSyncAt(UNIX, 9 * 3600, 0x0D).encode().toHex())
        val decoded = BleFrameCodec.decode(hexToBytes(TIME_SYNC_KST))
        assertEquals(Cmd.TIME_SYNC, decoded.cmd)
        assertEquals(16, decoded.size)
        assertEquals(0x13, decoded[7])
    }

    @Test
    fun `tz byte formula`() {
        assertEquals(0x11, GlassesCommands.tzByte(8.0))
        assertEquals(0x13, GlassesCommands.tzByte(9.0))
        assertEquals(0x01, GlassesCommands.tzByte(0.0))
        assertEquals(39, GlassesCommands.tzByte(-5.0))
        assertEquals(12, GlassesCommands.tzByte(5.5))
    }

    @Test
    fun `empty payload uses crc FFFF`() {
        assertEquals("bc450000ffff", BleFrameCodec.encode(Cmd.HEARTBEAT).toHex())
        assertEquals(BleFrame(Cmd.HEARTBEAT), BleFrameCodec.decode(hexToBytes("bc450000ffff")))
    }

    @Test
    fun `rejects malformed frames`() {
        assertFailsWith<FrameException> { BleFrameCodec.decode(hexToBytes("bc4202")) }
        assertFailsWith<FrameException> { BleFrameCodec.decode(hexToBytes("ab42020001b00000")) }
        assertFailsWith<FrameException> { BleFrameCodec.decode(hexToBytes("bc42030001b00000")) }
        assertFailsWith<FrameException> { BleFrameCodec.decode(hexToBytes("bc42020001b00001")) }
        assertEquals(2, BleFrameCodec.decode(hexToBytes("bc42020001b00001"), verifyCrc = false).size)
    }

    @Test
    fun `restores MAC from EUI-64 system id`() {
        val systemId = hexToBytes("33 22 11 FE FF CC BB AA")
        assertEquals("AA:BB:CC:11:22:33", BleUuids.macFromSystemId(systemId))
        assertFailsWith<IllegalArgumentException> { BleUuids.macFromSystemId(hexToBytes("332211CCBBAA")) }
    }

    @Test
    fun `chunks by MTU`() {
        assertEquals(244, BleFrameCodec.chunkSizeForMtu(517))
        assertEquals(20, BleFrameCodec.chunkSizeForMtu(23))
        val frame = BleFrame(0x59, ByteArray(600) { it.toByte() })
        val chunks = BleFrameCodec.encodeChunked(frame)
        assertEquals(listOf(244, 244, 118), chunks.map { it.size })
        assertContentEquals(frame.encode(), chunks.reduce { a, b -> a + b })
    }

    @Test
    fun `reassembles split frame`() {
        val frame = BleFrame(0xFD, ByteArray(1018) { (it * 7).toByte() })
        val r = FrameReassembler()
        val chunks = BleFrameCodec.encodeChunked(frame, mtu = 185)
        chunks.dropLast(1).forEach { assertTrue(r.feed(it).isEmpty()) }
        assertEquals(listOf(frame), r.feed(chunks.last()))
        assertEquals(0, r.pendingBytes)
    }

    @Test
    fun `reassembles concatenated frames and header split across chunks`() {
        val a = hexToBytes(BATTERY_QUERY)
        val b = hexToBytes(AUTH_CHALLENGE)
        val c = hexToBytes(TIME_SYNC_KST)
        val r = FrameReassembler()
        assertEquals(listOf(Cmd.BATTERY, Cmd.AUTH), r.feed(a + b + c.copyOfRange(0, 3)).map { it.cmd })
        assertEquals(3, r.pendingBytes)
        assertEquals(listOf(Cmd.TIME_SYNC), r.feed(c.copyOfRange(3, c.size)).map { it.cmd })
    }

    @Test
    fun `resyncs on garbage and drops bad crc`() {
        val r = FrameReassembler()
        val bad = hexToBytes("bc42020001b00001")
        val frames = r.feed(hexToBytes("0011") + bad + hexToBytes(AUTH_CHALLENGE))
        assertEquals(listOf(GlassesCommands.authChallengeRequest()), frames)
        assertEquals(2L, r.discardedBytes)
        assertEquals(1, r.crcErrors)
        r.feed(hexToBytes("bc42"))
        r.reset()
        assertEquals(0, r.pendingBytes)
    }
}
