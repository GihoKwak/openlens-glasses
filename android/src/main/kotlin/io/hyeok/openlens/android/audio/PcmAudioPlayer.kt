package io.hyeok.openlens.android.audio

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.util.Log

/**
 * Low-latency 24kHz 16-bit LE mono PCM player routed via USAGE_MEDIA so audio
 * plays smoothly over Bluetooth A2DP open-ear speakers without switching to HFP.
 * Supports instant barge-in interruption and quiet-mode muting.
 */
class PcmAudioPlayer(
    private val sampleRateHz: Int = 24_000,
) {
    private var track: AudioTrack? = null
    private val lock = Any()

    @Volatile
    var quietMode: Boolean = false

    fun start() = synchronized(lock) {
        if (track != null) return
        val minBuf = AudioTrack.getMinBufferSize(
            sampleRateHz,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(4096)

        val audioTrack = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(sampleRateHz)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build()
            )
            .setTransferMode(AudioTrack.MODE_STREAM)
            .setBufferSizeInBytes(minBuf * 2)
            .build()

        audioTrack.play()
        track = audioTrack
    }

    fun write(pcm16Le: ByteArray) {
        if (quietMode || pcm16Le.isEmpty()) return
        synchronized(lock) {
            if (track == null) start()
            val t = track ?: return
            if (t.playState != AudioTrack.PLAYSTATE_PLAYING) {
                runCatching { t.play() }
            }
            val written = t.write(pcm16Le, 0, pcm16Le.size, AudioTrack.WRITE_BLOCKING)
            if (written < 0) {
                Log.w(TAG, "AudioTrack write error: $written")
            }
        }
    }

    /** Immediate stop & flush for user barge-in. */
    fun interrupt() {
        synchronized(lock) {
            val t = track ?: return
            runCatching {
                t.pause()
                t.flush()
                t.play()
            }
        }
    }

    fun release() {
        synchronized(lock) {
            val t = track ?: return
            track = null
            runCatching {
                t.pause()
                t.flush()
                t.stop()
                t.release()
            }
        }
    }

    companion object {
        private const val TAG = "PcmAudioPlayer"
    }
}
