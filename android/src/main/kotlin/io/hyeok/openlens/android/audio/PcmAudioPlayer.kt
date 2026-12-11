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
    @Volatile private var framesWritten = 0L
    /** Wall-clock time until which already-written audio is expected to be audible. */
    @Volatile var audibleUntilMs: Long = 0L
        private set

    @Volatile
    var quietMode: Boolean = false
    @Volatile
    private var communicationMode: Boolean = false

    fun setCommunicationMode(enabled: Boolean) = synchronized(lock) {
        if (communicationMode == enabled) return
        communicationMode = enabled
        // Recreate AudioTrack lazily on next write() with the matching AudioAttributes
        val old = track
        track = null
        framesWritten = 0L
        audibleUntilMs = 0L
        if (old != null) {
            runCatching {
                old.pause()
                old.flush()
                old.stop()
                old.release()
            }
        }
    }

    fun start() = synchronized(lock) {
        if (track != null) return
        val minBuf = AudioTrack.getMinBufferSize(
            sampleRateHz,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(4096)

        val usage = if (communicationMode) {
            AudioAttributes.USAGE_VOICE_COMMUNICATION
        } else {
            AudioAttributes.USAGE_MEDIA
        }
        val audioTrack = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(usage)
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

        // Do not call play() here: starting an empty STREAM AudioTrack opens the
        // Bluetooth A2DP channel with silence, producing audible white noise on
        // open-ear speakers while waiting for speech. Playback starts lazily in write().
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
            } else {
                framesWritten += written / 2
                val queuedFrames = (framesWritten - (t.playbackHeadPosition.toLong() and 0xFFFFFFFFL)).coerceAtLeast(0)
                audibleUntilMs = System.currentTimeMillis() + queuedFrames * 1000 / sampleRateHz
            }
        }
    }

    /** True while model speech is (or is about to be) coming out of the speaker, plus [tailMs]. */
    fun isAudible(tailMs: Long = 0L): Boolean = System.currentTimeMillis() < audibleUntilMs + tailMs

    /** Immediate stop & flush for user barge-in; stays paused until the next write(). */
    fun interrupt() {
        audibleUntilMs = 0L
        synchronized(lock) {
            val t = track ?: return
            runCatching {
                t.pause()
                t.flush()
            }
            framesWritten = t.playbackHeadPosition.toLong() and 0xFFFFFFFFL
        }
    }

    /** Pauses the AudioTrack when no model speech is playing so A2DP idles silently. */
    fun pauseIdle() {
        synchronized(lock) {
            val t = track ?: return
            if (t.playState == AudioTrack.PLAYSTATE_PLAYING && !isAudible(tailMs = 200L)) {
                runCatching { t.pause() }
            }
        }
    }

    fun release() {
        synchronized(lock) {
            val t = track ?: return
            track = null
            framesWritten = 0L
            audibleUntilMs = 0L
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
