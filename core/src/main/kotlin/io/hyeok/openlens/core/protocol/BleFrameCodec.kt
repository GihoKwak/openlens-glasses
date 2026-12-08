// SPDX-License-Identifier: Apache-2.0
package io.hyeok.openlens.core.protocol

import io.hyeok.openlens.core.putU16le
import io.hyeok.openlens.core.toHex
import io.hyeok.openlens.core.u16le
import io.hyeok.openlens.core.u8

/** GATT identifiers of the control channel (docs/protocol.md §1). */
object BleUuids {
    const val CONTROL_SERVICE = "de5bf728-d711-4e47-af26-65e3012a5dc7"
    const val NOTIFY_CHARACTERISTIC = "de5bf729-d711-4e47-af26-65e3012a5dc7"
    const val WRITE_CHARACTERISTIC = "de5bf72a-d711-4e47-af26-65e3012a5dc7"
    const val CCCD_DESCRIPTOR = "00002902-0000-1000-8000-00805f9b34fb"
    const val DEVICE_INFO_SERVICE = "0000180a-0000-1000-8000-00805f9b34fb"
    const val SYSTEM_ID_CHARACTERISTIC = "00002a23-0000-1000-8000-00805f9b34fb"

    private val MAC_ORDER = intArrayOf(7, 6, 5, 2, 1, 0)

    /** Restores the 48-bit MAC from the 8-byte EUI-64 System ID as `[7]:[6]:[5]:[2]:[1]:[0]`. */
    fun macFromSystemId(systemId: ByteArray): String {
        require(systemId.size == 8) { "System ID must be 8 bytes, got ${systemId.size}" }
        return MAC_ORDER.joinToString(":") { systemId.u8(it).toString(16).padStart(2, '0').uppercase() }
    }
}

/** CRC-16/MODBUS (reflected poly 0xA001, init 0xFFFF, no final xor). */
object Crc16Modbus {
    fun compute(data: ByteArray, offset: Int = 0, length: Int = data.size - offset): Int {
        var crc = 0xFFFF
        for (i in offset until offset + length) {
            crc = crc xor data.u8(i)
            repeat(8) { crc = if ((crc and 1) != 0) (crc ushr 1) xor 0xA001 else crc ushr 1 }
        }
        return crc
    }
}

class FrameException(message: String) : IllegalArgumentException(message)

/** One decoded `0xBC` packet. Equality is by content. */
class BleFrame(val cmd: Int, val payload: ByteArray = ByteArray(0)) {
    init {
        require(cmd in 0..0xFF) { "cmd out of range: $cmd" }
        require(payload.size <= BleFrameCodec.MAX_PAYLOAD_SIZE) { "payload too large: ${payload.size}" }
    }

    val size: Int get() = payload.size

    /** Unsigned payload byte. */
    operator fun get(index: Int): Int = payload.u8(index)

    fun encode(): ByteArray = BleFrameCodec.encode(this)

    override fun equals(other: Any?): Boolean =
        other is BleFrame && cmd == other.cmd && payload.contentEquals(other.payload)

    override fun hashCode(): Int = 31 * cmd + payload.contentHashCode()

    override fun toString(): String = "BleFrame(cmd=0x${cmd.toString(16).padStart(2, '0')}, payload=${payload.toHex()})"
}

/** `0xBC | cmd | lenLE16 | crcLE16 | payload` framing and MTU chunking (docs/protocol.md §2). */
object BleFrameCodec {
    const val MAGIC: Int = 0xBC
    const val HEADER_SIZE: Int = 6
    const val MAX_CHUNK_SIZE: Int = 244
    const val MAX_PAYLOAD_SIZE: Int = 0xFFFF

    fun encode(frame: BleFrame): ByteArray = encode(frame.cmd, frame.payload)

    fun encode(cmd: Int, payload: ByteArray = ByteArray(0)): ByteArray {
        require(cmd in 0..0xFF) { "cmd out of range: $cmd" }
        require(payload.size <= MAX_PAYLOAD_SIZE) { "payload too large: ${payload.size}" }
        val out = ByteArray(HEADER_SIZE + payload.size)
        out[0] = MAGIC.toByte()
        out[1] = cmd.toByte()
        out.putU16le(2, payload.size)
        out.putU16le(4, Crc16Modbus.compute(payload))
        payload.copyInto(out, HEADER_SIZE)
        return out
    }

    /** Decodes exactly one complete frame. Throws [FrameException] on malformed input. */
    fun decode(bytes: ByteArray, verifyCrc: Boolean = true): BleFrame {
        if (bytes.size < HEADER_SIZE) throw FrameException("Frame shorter than header: ${bytes.size}")
        if (bytes.u8(0) != MAGIC) throw FrameException("Bad magic 0x${bytes.u8(0).toString(16)}")
        val length = bytes.u16le(2)
        if (bytes.size != HEADER_SIZE + length) {
            throw FrameException("Length mismatch: header=$length actual=${bytes.size - HEADER_SIZE}")
        }
        val payload = bytes.copyOfRange(HEADER_SIZE, bytes.size)
        if (verifyCrc) {
            val expected = bytes.u16le(4)
            val actual = Crc16Modbus.compute(payload)
            if (expected != actual) throw FrameException("CRC mismatch: header=0x${expected.toString(16)} actual=0x${actual.toString(16)}")
        }
        return BleFrame(bytes.u8(1), payload)
    }

    /** Write chunk size for a negotiated ATT MTU: `min(244, mtu - 3)`. */
    fun chunkSizeForMtu(mtu: Int): Int = minOf(MAX_CHUNK_SIZE, mtu - 3).coerceAtLeast(1)

    fun chunk(bytes: ByteArray, chunkSize: Int = MAX_CHUNK_SIZE): List<ByteArray> {
        require(chunkSize > 0) { "chunkSize must be positive" }
        return (bytes.indices step chunkSize).map { bytes.copyOfRange(it, minOf(it + chunkSize, bytes.size)) }
    }

    fun encodeChunked(frame: BleFrame, mtu: Int = 517): List<ByteArray> = chunk(encode(frame), chunkSizeForMtu(mtu))
}

/**
 * Rebuilds frames from notification chunks. Handles frames split across notifications,
 * several frames concatenated in one notification, and leading garbage (resyncs on `0xBC`).
 * Frames failing CRC are dropped (counted in [crcErrors]). Not thread-safe; call [reset] on disconnect.
 */
class FrameReassembler(private val verifyCrc: Boolean = true) {
    private var buf = ByteArray(1024)
    private var size = 0

    var crcErrors: Int = 0
        private set
    var discardedBytes: Long = 0
        private set
    val pendingBytes: Int get() = size

    fun feed(chunk: ByteArray): List<BleFrame> {
        append(chunk)
        val out = ArrayList<BleFrame>(1)
        var pos = 0
        while (true) {
            while (pos < size && buf.u8(pos) != BleFrameCodec.MAGIC) {
                pos++
                discardedBytes++
            }
            if (size - pos < BleFrameCodec.HEADER_SIZE) break
            val total = BleFrameCodec.HEADER_SIZE + buf.u16le(pos + 2)
            if (size - pos < total) break
            val payload = buf.copyOfRange(pos + BleFrameCodec.HEADER_SIZE, pos + total)
            if (!verifyCrc || Crc16Modbus.compute(payload) == buf.u16le(pos + 4)) {
                out += BleFrame(buf.u8(pos + 1), payload)
            } else {
                crcErrors++
            }
            pos += total
        }
        if (pos > 0) {
            buf.copyInto(buf, 0, pos, size)
            size -= pos
        }
        return out
    }

    fun reset() {
        size = 0
    }

    private fun append(chunk: ByteArray) {
        if (size + chunk.size > buf.size) buf = buf.copyOf(maxOf(buf.size * 2, size + chunk.size))
        chunk.copyInto(buf, size)
        size += chunk.size
    }
}
