// SPDX-License-Identifier: Apache-2.0
package io.hyeok.openlens.core.protocol

import io.hyeok.openlens.core.bytesOf
import io.hyeok.openlens.core.putU16le
import kotlin.math.roundToInt

/** Command / event IDs (docs/protocol.md §3-4). */
object Cmd {
    const val TIME_SYNC = 0x40
    const val CAMERA = 0x41
    const val BATTERY = 0x42
    const val FIRMWARE = 0x43
    const val WAKE_WORD = 0x44
    const val HEARTBEAT = 0x45
    const val WEAR_DETECT = 0x46
    const val VOICE_STATE = 0x48
    const val CLASSIC_BT = 0x49
    const val VOLUME = 0x51
    const val AI_SHORTCUT = 0x57
    const val AUDIO = 0x59
    const val LINK_SECURITY = 0x69
    const val USER_BIND = 0x71
    const val AUTH = 0x72
    const val NOTIFY = 0x73
    const val THUMBNAIL = 0xFD
}

/** `0x48` voice playback / state codes. Opening/closing the mic itself uses `0x41 [02,01,07,01]` / `[02,01,0B]`. */
enum class VoiceState(val code: Int) {
    PLAYING_START(0x01),
    PLAYING_HEARTBEAT(0x02),
    LISTENING(0x03),
    END(0x0B),
    NETWORK_ERROR(0xF1);

    companion object {
        fun fromCode(code: Int): VoiceState? = entries.firstOrNull { it.code == code }
    }
}

data class VolumeChannel(val id: Int, val min: Int, val max: Int, val current: Int) {
    init {
        require(listOf(id, min, max, current).all { it in 0..0xFF }) { "volume fields must fit in a byte" }
    }
}

/** `0x51` three-channel volume. ch1 = music (0..16); ch3 = system/cue (fixed by observed firmware). */
data class VolumeSettings(val channels: List<VolumeChannel>, val activeChannel: Int) {
    fun channel(id: Int): VolumeChannel? = channels.firstOrNull { it.id == id }

    fun withCurrent(id: Int, value: Int): VolumeSettings =
        copy(channels = channels.map { if (it.id == id) it.copy(current = value.coerceIn(it.min, it.max)) else it })

    companion object {
        const val MUSIC = 1
        const val SYSTEM = 3
    }
}

/** Civil wall-clock time; platform-neutral replacement for java.time types. */
data class ClockTime(val year: Int, val month: Int, val day: Int, val hour: Int, val minute: Int, val second: Int) {
    init {
        require(month in 1..12 && day in 1..31 && hour in 0..23 && minute in 0..59 && second in 0..59) {
            "invalid clock time: $this"
        }
    }

    companion object {
        /** Converts Unix seconds + UTC offset to civil time (H. Hinnant's days-to-civil algorithm). */
        fun fromEpochSeconds(epochSeconds: Long, offsetSeconds: Int = 0): ClockTime {
            val local = epochSeconds + offsetSeconds
            val days = local.floorDiv(86_400L)
            val secs = local.mod(86_400L).toInt()
            val z = days + 719_468
            val era = (if (z >= 0) z else z - 146_096) / 146_097
            val doe = z - era * 146_097
            val yoe = (doe - doe / 1_460 + doe / 36_524 - doe / 146_096) / 365
            val doy = doe - (365 * yoe + yoe / 4 - yoe / 100)
            val mp = (5 * doy + 2) / 153
            val day = doy - (153 * mp + 2) / 5 + 1
            val month = if (mp < 10) mp + 3 else mp - 9
            val year = yoe + era * 400 + if (month <= 2) 1 else 0
            return ClockTime(year.toInt(), month.toInt(), day.toInt(), secs / 3600, secs % 3600 / 60, secs % 60)
        }
    }
}

/** Phone → glasses frame builders (docs/protocol.md §3). */
object GlassesCommands {
    /**
     * Capture quality for one-off snapshots. Measured on firmware 1.00.06:
     * 4 = 640x480 (~28 KB), 5 = 960x720 (~50-60 KB, max supported by `0x0B` setting),
     * 6 = 1088x816 (~70-97 KB, too slow over sequential BLE during voice chat).
     */
    const val DEFAULT_SNAPSHOT_QUALITY = 5

    /** Value for the stored quality setting (`0x0B`); only 5 has been sent to a device. */
    const val SNAPSHOT_SETTING_QUALITY = 5
    const val TZ_BYTE_UTC8 = 0x11

    private fun frame(cmd: Int, vararg bytes: Int) = BleFrame(cmd, bytesOf(*bytes))

    private fun bcd(v: Int): Int = ((v / 10) shl 4) or (v % 10)

    /** `round(((tzHours + 24) % 24) * 2 + 1)`: UTC+8 → 0x11, UTC+9 → 0x13. */
    fun tzByte(tzHours: Double): Int {
        require(tzHours in -12.0..14.0) { "tz out of range: $tzHours" }
        return (((tzHours + 24) % 24) * 2 + 1).roundToInt()
    }

    /** `0x40`: `[BCD yy, MM, dd, HH, mm, ss, lang, tzByte, 0x01, 0x00 x7]`. */
    fun timeSync(time: ClockTime, tzHours: Double, language: Int): BleFrame {
        require(language in 0..0xFF) { "language must be a byte" }
        val p = ByteArray(16)
        intArrayOf(time.year % 100, time.month, time.day, time.hour, time.minute, time.second)
            .forEachIndexed { i, v -> p[i] = bcd(v).toByte() }
        p[6] = language.toByte()
        p[7] = tzByte(tzHours).toByte()
        p[8] = 0x01
        return BleFrame(Cmd.TIME_SYNC, p)
    }

    fun timeSyncAt(unixSeconds: Long, offsetSeconds: Int, language: Int): BleFrame =
        timeSync(ClockTime.fromEpochSeconds(unixSeconds, offsetSeconds), offsetSeconds / 3600.0, language)

    // 0x41 camera / media / Wi-Fi / continuous AI voice
    fun cameraConfigQuery() = frame(Cmd.CAMERA, 0x01, 0x02)

    fun takePhoto() = frame(Cmd.CAMERA, 0x02, 0x01, 0x01)
    fun takePhotoInChat() = frame(Cmd.CAMERA, 0x02, 0x01, 0x19)
    /** Toggles on-glasses SD video recording (`0x41 [02, 01, 02]`). */
    fun toggleVideoRecording() = frame(Cmd.CAMERA, 0x02, 0x01, 0x02)

    /** Sets the glasses' default BLE AI snapshot resolution tier (`0..5`, `5` = max clarity). */
    fun setSnapshotQuality(quality: Int = SNAPSHOT_SETTING_QUALITY): BleFrame {
        require(quality in 0..5) { "snapshot quality must be in 0..5" }
        return frame(Cmd.CAMERA, 0x02, 0x0B, quality, quality)
    }

    fun captureSnapshot(quality: Int = DEFAULT_SNAPSHOT_QUALITY): BleFrame {
        require(quality in 0..0xFF) { "quality must be a byte" }
        return frame(Cmd.CAMERA, 0x02, 0x01, 0x06, quality, quality)
    }

    /** Captures a BLE AI snapshot while continuous AI voice chat (`0x07`) is active. */
    fun captureSnapshotInChat(quality: Int = DEFAULT_SNAPSHOT_QUALITY): BleFrame {
        require(quality in 0..0xFF) { "quality must be a byte" }
        return frame(Cmd.CAMERA, 0x02, 0x01, 0x1A, quality, quality)
    }

    /** Enters continuous AI voice mode so the glasses stream `0x59` Opus without the ~5s 1-shot VAD cutoff. */
    fun startContinuousAiVoice() = frame(Cmd.CAMERA, 0x02, 0x01, 0x07, 0x01)

    /** Stops the glasses' AI voice / microphone stream cleanly. */
    fun stopAiVoice() = frame(Cmd.CAMERA, 0x02, 0x01, 0x0B)

    fun startRtspP2p() = frame(Cmd.CAMERA, 0x02, 0x01, 0x14, 0x01)
    fun startRtspSoftAp() = frame(Cmd.CAMERA, 0x02, 0x01, 0x14, 0x02)
    /** Starts Wi-Fi Direct P2P HTTP file server (`http://<ip>/files/media.config`) for media import. */
    fun startMediaTransferP2p() = frame(Cmd.CAMERA, 0x02, 0x01, 0x04, 0x01)
    /** Closes Wi-Fi media transfer session cleanly after downloads complete. */
    fun stopMediaTransfer() = frame(Cmd.CAMERA, 0x02, 0x01, 0x09)
    fun stopWifi() = frame(Cmd.CAMERA, 0x02, 0x01, 0x15, 0x01)

    fun batteryQuery() = frame(Cmd.BATTERY, 0x00, 0x00)
    fun firmwareQuery() = frame(Cmd.FIRMWARE, 0x00, 0x00)

    fun wakeWordQuery() = frame(Cmd.WAKE_WORD, 0x01, 0x00)
    fun setWakeWord(enabled: Boolean) = frame(Cmd.WAKE_WORD, 0x02, if (enabled) 1 else 0)

    fun heartbeat() = frame(Cmd.HEARTBEAT, 0x07, 0x01)
    fun rtspHeartbeat() = frame(Cmd.HEARTBEAT, 0x04, 0x01)

    fun wearDetectQuery() = frame(Cmd.WEAR_DETECT, 0x01, 0x00)
    fun setWearDetect(enabled: Boolean) = frame(Cmd.WEAR_DETECT, 0x02, if (enabled) 1 else 0)

    fun voiceState(state: VoiceState) = frame(Cmd.VOICE_STATE, 0x02, state.code)

    /** Media not yet imported; answered by `0x41 [02, 04, n1 LE16, n2 LE16, n3 LE16, ...]`. */
    fun mediaCountQuery() = frame(Cmd.CAMERA, 0x02, 0x04)

    /** Classic Bluetooth (A2DP/HFP) switch and link state of the glasses. */
    fun classicBtQuery() = frame(Cmd.CLASSIC_BT, 0x01, 0x00)

    /** Turns the glasses' Classic Bluetooth switch on so the audio profiles can (re)connect. */
    fun classicBtEnable() = frame(Cmd.CLASSIC_BT, 0x02, 0x01)

    fun volumeQuery() = frame(Cmd.VOLUME, 0x01)

    /** `[02, id,min,max,cur x3, activeCh]`. */
    fun setVolume(settings: VolumeSettings): BleFrame {
        require(settings.channels.size == 3) { "exactly 3 channels required" }
        require(settings.activeChannel in 0..0xFF) { "activeChannel must be a byte" }
        val p = ByteArray(14)
        p[0] = 0x02
        settings.channels.sortedBy { it.id }.forEachIndexed { i, c ->
            val o = 1 + i * 4
            p[o] = c.id.toByte()
            p[o + 1] = c.min.toByte()
            p[o + 2] = c.max.toByte()
            p[o + 3] = c.current.toByte()
        }
        p[13] = settings.activeChannel.toByte()
        return BleFrame(Cmd.VOLUME, p)
    }

    fun shortcutQuery() = frame(Cmd.AI_SHORTCUT, 0x01)
    fun setShortcut(typeId: Int) = frame(Cmd.AI_SHORTCUT, 0x02, typeId)

    /** Queries the firmware BLE LE link encryption / pairing state (`0x69 [01, 01, 00]`). */
    fun linkSecurityQuery() = frame(Cmd.LINK_SECURITY, 0x01, 0x01, 0x00)

    /** Requests firmware-initiated BLE SMP encryption on the active GATT link (`0x69 [02, 02, 00]`). */
    fun requestLinkSecurity() = frame(Cmd.LINK_SECURITY, 0x02, 0x02, 0x00)

    /** Reads the currently bound user ID from the glasses (`0x71 [01]`). */
    fun userBindRead() = frame(Cmd.USER_BIND, 0x01)

    /** Writes a user binding ID to the glasses (`0x71 [02, len, utf8...]`). */
    fun userBindWrite(userId: String): BleFrame {
        val id = userId.encodeToByteArray()
        require(id.size in 1..64) { "userId must be 1..64 UTF-8 bytes" }
        val p = ByteArray(2 + id.size)
        p[0] = 0x02
        p[1] = id.size.toByte()
        id.copyInto(p, 2)
        return BleFrame(Cmd.USER_BIND, p)
    }

    /** Verifies a user binding ID against the glasses (`0x71 [03, len, utf8...]`). */
    fun userBindVerify(userId: String): BleFrame {
        val id = userId.encodeToByteArray()
        require(id.size in 1..64) { "userId must be 1..64 UTF-8 bytes" }
        val p = ByteArray(2 + id.size)
        p[0] = 0x03
        p[1] = id.size.toByte()
        id.copyInto(p, 2)
        return BleFrame(Cmd.USER_BIND, p)
    }

    /** Clears the glasses' stored user binding ID (`0x71 [04]`). */
    fun userBindClear() = frame(Cmd.USER_BIND, 0x04)

    fun authChallengeRequest() = frame(Cmd.AUTH, 0x01, 0x01)

    /** `[02, mode, dataLenLE16, data...]`. */
    fun authSubmit(mode: Int, data: ByteArray): BleFrame {
        require(mode in 0..0xFF) { "mode must be a byte" }
        require(data.size <= BleFrameCodec.MAX_PAYLOAD_SIZE - 4) { "auth data too large" }
        val p = ByteArray(4 + data.size)
        p[0] = 0x02
        p[1] = mode.toByte()
        p.putU16le(2, data.size)
        data.copyInto(p, 4)
        return BleFrame(Cmd.AUTH, p)
    }

    /** Sequential thumbnail chunk request `[01, idxLE16]`. */
    fun thumbnailChunkRequest(index: Int): BleFrame {
        require(index in 0..0xFFFF) { "index out of range" }
        return frame(Cmd.THUMBNAIL, 0x01, index and 0xFF, index ushr 8)
    }

    /** Fast-stream thumbnail request `[01, FF, FF, 01, 00]`. */
    fun thumbnailStreamRequest() = frame(Cmd.THUMBNAIL, 0x01, 0xFF, 0xFF, 0x01, 0x00)
}
