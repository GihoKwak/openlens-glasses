package io.hyeok.openlens.android.audio

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.util.Log
import androidx.core.content.ContextCompat
import kotlin.concurrent.thread

enum class FallbackMicRoute {
    NONE,
    DEVICE_MIC,
}

/**
 * 16 kHz mono PCM from the phone/tablet's own microphone, used while the glasses stream RTSP video:
 * in that mode the firmware refuses its BLE microphone (`busy=20`) and the stream's audio track
 * carries no packets.
 *
 * It deliberately never opens a Bluetooth HFP/SCO link. A call-audio link would switch the glasses'
 * speakers from A2DP to narrowband call quality, so playback stays on A2DP and only the capture side
 * moves to the built-in microphone.
 */
class LocalMicStreamer(private val context: Context) {

    private val audioManager = context.applicationContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    @Volatile private var running = false
    @Volatile var activeRoute: FallbackMicRoute = FallbackMicRoute.NONE
        private set
    private var recorder: AudioRecord? = null
    private var aec: AcousticEchoCanceler? = null
    private var worker: Thread? = null

    val isRunning: Boolean get() = running

    /**
     * True when the system is feeding this recording silence: the app is in the background (or the
     * screen is off) and its foreground service does not hold the microphone capability.
     */
    fun isSilencedBySystem(): Boolean {
        val session = recorder?.audioSessionId ?: return false
        return runCatching {
            audioManager.activeRecordingConfigurations
                .firstOrNull { it.clientAudioSessionId == session }
                ?.isClientSilenced == true
        }.getOrDefault(false)
    }

    fun hasPermission(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED

    @SuppressLint("MissingPermission")
    fun start(onPcm16k: (ByteArray) -> Unit): FallbackMicRoute {
        if (running) return activeRoute
        if (!hasPermission()) {
            Log.w(TAG, "RECORD_AUDIO not granted — cannot start the device mic")
            return FallbackMicRoute.NONE
        }

        val minBuf = AudioRecord.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        )
        if (minBuf <= 0) return FallbackMicRoute.NONE

        // Pin capture to the built-in microphone so a connected headset can never pull it to SCO.
        val builtInMic = runCatching {
            audioManager.getDevices(AudioManager.GET_DEVICES_INPUTS)
                .firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_MIC }
        }.getOrNull()

        val rec = runCatching {
            AudioRecord(
                MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                maxOf(minBuf * 2, FRAME_BYTES * 8),
            ).apply {
                if (builtInMic != null) preferredDevice = builtInMic
            }
        }.getOrNull() ?: return FallbackMicRoute.NONE

        if (rec.state != AudioRecord.STATE_INITIALIZED) {
            runCatching { rec.release() }
            return FallbackMicRoute.NONE
        }

        if (AcousticEchoCanceler.isAvailable()) {
            aec = runCatching {
                AcousticEchoCanceler.create(rec.audioSessionId)?.apply { enabled = true }
            }.getOrNull()
        }

        recorder = rec
        activeRoute = FallbackMicRoute.DEVICE_MIC
        running = true
        rec.startRecording()
        Log.i(TAG, "Started device mic: input=${rec.routedDevice?.type} pinned=${builtInMic != null} aec=${aec?.enabled == true}")

        worker = thread(name = "DeviceMicStreamer", isDaemon = true) {
            val buf = ByteArray(FRAME_BYTES)
            while (running) {
                val n = runCatching { rec.read(buf, 0, buf.size) }.getOrDefault(-1)
                if (n > 0 && running) {
                    onPcm16k(if (n == buf.size) buf.copyOf() else buf.copyOf(n))
                } else if (n < 0) {
                    break
                }
            }
        }
        return activeRoute
    }

    fun stop() {
        running = false
        activeRoute = FallbackMicRoute.NONE
        val rec = recorder
        recorder = null
        runCatching { rec?.stop() }
        runCatching { rec?.release() }
        val fx = aec
        aec = null
        runCatching { fx?.release() }
        worker?.interrupt()
        worker = null
    }

    companion object {
        private const val TAG = "LocalMicStreamer"
        private const val SAMPLE_RATE = 16_000
        private const val FRAME_BYTES = 640 // 20ms @ 16kHz 16-bit mono
    }
}
