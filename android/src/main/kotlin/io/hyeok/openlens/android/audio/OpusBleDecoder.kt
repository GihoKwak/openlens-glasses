package io.hyeok.openlens.android.audio

import android.media.MediaCodec
import android.media.MediaFormat
import android.util.Log
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Decodes raw RFC 6716 Opus frames (16kHz, mono, 20ms / 40B CBR) streamed from
 * the glasses over BLE cmd 0x59 into 16kHz 16-bit little-endian linear PCM,
 * using Android's built-in MediaCodec ("audio/opus" / libopus, API 29+).
 *
 * Zero proprietary libraries required; preserves A2DP stereo output quality.
 */
class OpusBleDecoder(
    private val targetSampleRate: Int = 16_000,
    private val channels: Int = 1,
) {
    private var codec: MediaCodec? = null
    private var ptsUs: Long = 0L
    private var outputSampleRate: Int = 48_000
    private val lock = Any()

    fun start() = synchronized(lock) {
        if (codec != null) return
        val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_OPUS, 48_000, channels).apply {
            setByteBuffer("csd-0", buildOpusHead(targetSampleRate, channels))
            setByteBuffer("csd-1", longLeBuffer(0L))          // pre-skip ns
            setByteBuffer("csd-2", longLeBuffer(80_000_000L)) // seek pre-roll 80ms
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 256)
        }
        val decoder = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_AUDIO_OPUS)
        decoder.configure(format, null, null, 0)
        decoder.start()
        ptsUs = 0L
        outputSampleRate = 48_000
        codec = decoder
    }

    /**
     * Feeds a single raw Opus packet (typically 40 bytes = 20ms) and drains all
     * immediately available PCM output downsampled to [targetSampleRate] (16kHz 16-bit LE mono).
     */
    fun decodeFrame(rawOpusPacket: ByteArray): ByteArray? = synchronized(lock) {
        val decoder = codec ?: return null
        if (rawOpusPacket.isEmpty()) return null

        try {
            val inIndex = decoder.dequeueInputBuffer(10_000L)
            if (inIndex >= 0) {
                val inBuf = decoder.getInputBuffer(inIndex) ?: return null
                inBuf.clear()
                inBuf.put(rawOpusPacket)
                decoder.queueInputBuffer(inIndex, 0, rawOpusPacket.size, ptsUs, 0)
                ptsUs += 20_000L
            }

            val info = MediaCodec.BufferInfo()
            var collected: MutableList<ByteArray>? = null
            while (true) {
                val outIndex = decoder.dequeueOutputBuffer(info, 2_000L)
                if (outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    val fmt = decoder.outputFormat
                    if (fmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                        outputSampleRate = fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                        Log.i(TAG, "Opus decoder output sampleRate=$outputSampleRate Hz")
                    }
                } else if (outIndex >= 0) {
                    val outBuf = decoder.getOutputBuffer(outIndex)
                    if (outBuf != null && info.size > 0) {
                        val rawPcm = ByteArray(info.size)
                        outBuf.position(info.offset)
                        outBuf.get(rawPcm)
                        val resampled = downsampleIfNeeded(rawPcm, outputSampleRate, targetSampleRate)
                        if (collected == null) collected = mutableListOf()
                        collected.add(resampled)
                    }
                    decoder.releaseOutputBuffer(outIndex, false)
                } else {
                    break
                }
            }

            val chunks = collected ?: return null
            if (chunks.size == 1) return chunks[0]
            val total = chunks.sumOf { it.size }
            val merged = ByteArray(total)
            var offset = 0
            for (c in chunks) {
                System.arraycopy(c, 0, merged, offset, c.size)
                offset += c.size
            }
            return merged
        } catch (e: Exception) {
            Log.w(TAG, "Opus decode frame failed, resetting decoder: ${e.message}")
            stopInternal()
            return null
        }
    }

    private fun downsampleIfNeeded(pcm16Le: ByteArray, fromRate: Int, toRate: Int): ByteArray {
        if (fromRate <= toRate || fromRate % toRate != 0) return pcm16Le
        val factor = fromRate / toRate
        val inSamples = pcm16Le.size / 2
        val outSamples = inSamples / factor
        if (outSamples == 0) return ByteArray(0)

        val inBuf = ByteBuffer.wrap(pcm16Le).order(ByteOrder.LITTLE_ENDIAN)
        val out = ByteArray(outSamples * 2)
        val outBuf = ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until outSamples) {
            var acc = 0
            for (k in 0 until factor) {
                acc += inBuf.getShort((i * factor + k) * 2).toInt()
            }
            outBuf.putShort(i * 2, (acc / factor).coerceIn(-32768, 32767).toShort())
        }
        return out
    }

    fun stop() = synchronized(lock) {
        stopInternal()
    }

    private fun stopInternal() {
        val decoder = codec ?: return
        codec = null
        runCatching { decoder.stop() }
        runCatching { decoder.release() }
    }

    companion object {
        private const val TAG = "OpusBleDecoder"

        private fun buildOpusHead(sampleRate: Int, channels: Int): ByteBuffer {
            val buf = ByteBuffer.allocate(19).order(ByteOrder.LITTLE_ENDIAN)
            buf.put("OpusHead".toByteArray(Charsets.US_ASCII))
            buf.put(1.toByte())           // version
            buf.put(channels.toByte())    // channel count
            buf.putShort(0)               // pre-skip
            buf.putInt(sampleRate)        // input sample rate
            buf.putShort(0)               // output gain
            buf.put(0.toByte())           // channel mapping family
            buf.flip()
            return buf
        }

        private fun longLeBuffer(value: Long): ByteBuffer {
            return ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(value).apply { flip() }
        }
    }
}
