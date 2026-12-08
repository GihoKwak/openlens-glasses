// SPDX-License-Identifier: Apache-2.0
package io.hyeok.openlens.core

/* Small, platform-neutral byte helpers shared by the core packages (no java.* APIs). */

internal fun ByteArray.u8(index: Int): Int = this[index].toInt() and 0xFF

internal fun ByteArray.u16le(index: Int): Int = u8(index) or (u8(index + 1) shl 8)

internal fun ByteArray.u32le(index: Int): Long = u16le(index).toLong() or (u16le(index + 2).toLong() shl 16)

internal fun ByteArray.putU16le(index: Int, value: Int) {
    this[index] = value.toByte()
    this[index + 1] = (value ushr 8).toByte()
}

internal fun ByteArray.putU32le(index: Int, value: Long) {
    for (i in 0 until 4) this[index + i] = (value ushr (8 * i)).toByte()
}

internal fun bytesOf(vararg values: Int): ByteArray = ByteArray(values.size) { values[it].toByte() }

internal fun ByteArray.toHex(): String = joinToString("") { (it.toInt() and 0xFF).toString(16).padStart(2, '0') }

internal fun hexToBytes(hex: String): ByteArray {
    val clean = hex.filterNot { it.isWhitespace() || it == ':' }
    require(clean.length % 2 == 0) { "Odd hex length" }
    return ByteArray(clean.length / 2) { clean.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
}

/** Lenient Base64 codec: accepts standard and URL-safe alphabets, optional padding and whitespace. */
internal object Base64Codec {
    private const val ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"
    private val DECODE = IntArray(128) { -1 }.also { t ->
        ALPHABET.forEachIndexed { i, c -> t[c.code] = i }
        t['-'.code] = 62
        t['_'.code] = 63
    }

    fun encode(src: ByteArray): String = buildString((src.size + 2) / 3 * 4) {
        var i = 0
        while (i < src.size) {
            val b1 = if (i + 1 < src.size) src.u8(i + 1) else 0
            val b2 = if (i + 2 < src.size) src.u8(i + 2) else 0
            val n = (src.u8(i) shl 16) or (b1 shl 8) or b2
            append(ALPHABET[(n ushr 18) and 63])
            append(ALPHABET[(n ushr 12) and 63])
            append(if (i + 1 < src.size) ALPHABET[(n ushr 6) and 63] else '=')
            append(if (i + 2 < src.size) ALPHABET[n and 63] else '=')
            i += 3
        }
    }

    fun decode(text: CharSequence): ByteArray {
        val out = ByteArray(text.length * 3 / 4 + 3)
        var acc = 0
        var bits = 0
        var n = 0
        for (c in text) {
            if (c == '=' || c.isWhitespace()) continue
            val v = if (c.code < 128) DECODE[c.code] else -1
            require(v >= 0) { "Invalid Base64 character '$c'" }
            acc = (acc shl 6) or v
            bits += 6
            if (bits >= 8) {
                bits -= 8
                out[n++] = (acc ushr bits).toByte()
                acc = acc and ((1 shl bits) - 1)
            }
        }
        return out.copyOf(n)
    }
}
