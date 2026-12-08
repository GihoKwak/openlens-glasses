package io.hyeok.openlens.android.audio

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import kotlin.math.PI
import kotlin.math.sin

enum class SoundCue {
    LISTENING_START,
    SNAPSHOT_CAPTURED,
    SESSION_END,
    TRANSLATE_MODE,
    ERROR,
}

/**
 * Generates subtle, Apple-inspired tonal confirmation cues purely in memory
 * (zero external audio assets). Completely silenced when quietMode is enabled.
 */
class SoundCuePlayer {
    @Volatile
    var quietMode: Boolean = false

    fun play(cue: SoundCue) {
        if (quietMode) return
        val pcm = when (cue) {
            SoundCue.LISTENING_START -> synthTwoTone(660.0, 880.0, 65, 85, 0.22)
            SoundCue.SNAPSHOT_CAPTURED -> synthSingleTone(1046.5, 45, 0.18)
            SoundCue.SESSION_END -> synthTwoTone(784.0, 523.25, 65, 90, 0.20)
            SoundCue.TRANSLATE_MODE -> synthTwoTone(587.3, 880.0, 60, 100, 0.22)
            SoundCue.ERROR -> synthTwoTone(330.0, 293.66, 90, 110, 0.22)
        }
        playStaticPcm(pcm)
    }

    private fun playStaticPcm(samples: ShortArray) {
        val bytes = samples.size * 2
        runCatching {
            val track = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(SAMPLE_RATE)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build()
                )
                .setTransferMode(AudioTrack.MODE_STATIC)
                .setBufferSizeInBytes(bytes)
                .build()
            track.write(samples, 0, samples.size)
            track.setNotificationMarkerPosition(samples.size)
            track.setPlaybackPositionUpdateListener(object : AudioTrack.OnPlaybackPositionUpdateListener {
                override fun onMarkerReached(t: AudioTrack?) {
                    runCatching { t?.release() }
                }
                override fun onPeriodicNotification(t: AudioTrack?) = Unit
            })
            track.play()
        }
    }

    private fun synthSingleTone(freqHz: Double, durationMs: Int, gain: Double): ShortArray {
        val count = (SAMPLE_RATE * durationMs) / 1000
        val out = ShortArray(count)
        val fadeSamples = (SAMPLE_RATE * 10) / 1000
        for (i in 0 until count) {
            val env = when {
                i < fadeSamples -> i.toDouble() / fadeSamples
                i > count - fadeSamples -> (count - i).toDouble() / fadeSamples
                else -> 1.0
            }
            val sample = sin(2.0 * PI * freqHz * i / SAMPLE_RATE) * gain * env
            out[i] = (sample * Short.MAX_VALUE).toInt().coerceIn(-32768, 32767).toShort()
        }
        return out
    }

    private fun synthTwoTone(f1: Double, f2: Double, d1Ms: Int, d2Ms: Int, gain: Double): ShortArray {
        val a = synthSingleTone(f1, d1Ms, gain)
        val gap = ShortArray((SAMPLE_RATE * 18) / 1000)
        val b = synthSingleTone(f2, d2Ms, gain)
        return a + gap + b
    }

    companion object {
        private const val SAMPLE_RATE = 24_000
    }
}
