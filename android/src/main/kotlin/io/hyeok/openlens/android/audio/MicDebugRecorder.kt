package io.hyeok.openlens.android.audio

import android.util.Log
import java.io.File
import java.io.RandomAccessFile
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.sqrt

/**
 * Debug-build helper: writes each session's decoded 16 kHz mic PCM to a WAV file and logs
 * frame/level statistics, so "the AI can't hear me" can be checked against the real signal.
 * Keeps only the newest [keep] recordings.
 */
class MicDebugRecorder(private val dir: File, private val keep: Int = 3) {
    private var raf: RandomAccessFile? = null
    private var file: File? = null
    private var dataBytes = 0L
    private var opusFrames = 0
    private var decodeMisses = 0
    private var sumSquares = 0.0
    private var samples = 0L
    private var peak = 0
    private var startedMs = 0L

    @Synchronized
    fun start() {
        stop()
        runCatching {
            dir.mkdirs()
            dir.listFiles { f -> f.name.startsWith("mic_") && f.extension == "wav" }
                ?.sortedByDescending { it.lastModified() }
                ?.drop(keep - 1)
                ?.forEach { it.delete() }
            val f = File(dir, "mic_${System.currentTimeMillis()}.wav")
            raf = RandomAccessFile(f, "rw").apply {
                setLength(0)
                write(ByteArray(44))
            }
            file = f
        }.onFailure { Log.w(TAG, "mic dump disabled: ${it.message}") }
        dataBytes = 0; opusFrames = 0; decodeMisses = 0
        sumSquares = 0.0; samples = 0; peak = 0
        startedMs = System.currentTimeMillis()
    }

    @Synchronized
    fun onFrame(opusSize: Int, pcm: ByteArray?) {
        if (raf == null && file == null) return
        opusFrames++
        if (pcm == null || pcm.isEmpty()) {
            decodeMisses++
            return
        }
        var i = 0
        while (i + 1 < pcm.size) {
            val s = ((pcm[i + 1].toInt() shl 8) or (pcm[i].toInt() and 0xFF)).toShort().toInt()
            sumSquares += s.toDouble() * s
            if (abs(s) > peak) peak = abs(s)
            samples++
            i += 2
        }
        runCatching { raf?.write(pcm); dataBytes += pcm.size }
    }

    @Synchronized
    fun stop() {
        val r = raf ?: return
        raf = null
        runCatching {
            r.seek(0)
            r.write(wavHeader(dataBytes))
            r.close()
        }
        val secs = (System.currentTimeMillis() - startedMs) / 1000.0
        val expected = (secs * 50).toInt()
        val rms = if (samples > 0) sqrt(sumSquares / samples) else 0.0
        fun dbfs(v: Double) = if (v <= 0) -120.0 else 20 * log10(v / 32768.0)
        Log.i(
            TAG,
            "session %.1fs: opus frames=%d (expected≈%d), decode misses=%d, pcm=%.1fs, rms=%.1f dBFS, peak=%.1f dBFS -> %s".format(
                secs, opusFrames, expected, decodeMisses, dataBytes / 32_000.0, dbfs(rms), dbfs(peak.toDouble()),
                file?.absolutePath,
            ),
        )
        file = null
    }

    private fun wavHeader(dataLen: Long): ByteArray {
        val sr = 16_000
        val byteRate = sr * 2
        fun le32(v: Long) = byteArrayOf(v.toByte(), (v shr 8).toByte(), (v shr 16).toByte(), (v shr 24).toByte())
        fun le16(v: Int) = byteArrayOf(v.toByte(), (v shr 8).toByte())
        return "RIFF".toByteArray() + le32(36 + dataLen) + "WAVEfmt ".toByteArray() +
            le32(16) + le16(1) + le16(1) + le32(sr.toLong()) + le32(byteRate.toLong()) + le16(2) + le16(16) +
            "data".toByteArray() + le32(dataLen)
    }

    companion object {
        private const val TAG = "MicDebug"
    }
}
