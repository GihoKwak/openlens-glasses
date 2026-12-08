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
    const val MEDIA_COUNT = 0x49
    const val VOLUME = 0x51
    const val AI_SHORTCUT = 0x57
    const val AUDIO = 0x59
    const val AUTH = 0x72
    const val NOTIFY = 0x73
    const val THUMBNAIL = 0xFD
}

/** `0x48` voice state codes. */
enum class VoiceState(val code: Int) {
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
    const val DEFAULT_SNAPSHOT_QUALITY = 4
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

    // 0x41 camera / media / Wi-Fi
    fun cameraConfigQuery() = frame(Cmd.CAMERA, 0x01, 0x02)

    fun captureSnapshot(quality: Int = DEFAULT_SNAPSHOT_QUALITY): BleFrame {
        require(quality in 0..0xFF) { "quality must be a byte" }
        return frame(Cmd.CAMERA, 0x02, 0x01, 0x06, quality, quality)
    }

    fun startRtspP2p() = frame(Cmd.CAMERA, 0x02, 0x01, 0x14, 0x01)
    fun startRtspSoftAp() = frame(Cmd.CAMERA, 0x02, 0x01, 0x14, 0x02)
    fun stopWifi() = frame(Cmd.CAMERA, 0x02, 0x01, 0x15, 0x01)

    fun batteryQuery() = frame(Cmd.BATTERY, 0x00, 0x00)
    fun firmwareQuery() = frame(Cmd.FIRMWARE, 0x00, 0x00)

    fun wakeWordQuery() = frame(Cmd.WAKE_WORD, 0x01, 0x00)
    fun setWakeWord(enabled: Boolean) = frame(Cmd.WAKE_WORD, 0x02, if (enabled) 1 else 0)

    fun heartbeat() = frame(Cmd.HEARTBEAT, 0x07, 0x01)

    fun wearDetectQuery() = frame(Cmd.WEAR_DETECT, 0x01, 0x00)
    fun setWearDetect(enabled: Boolean) = frame(Cmd.WEAR_DETECT, 0x02, if (enabled) 1 else 0)

    fun voiceState(state: VoiceState) = frame(Cmd.VOICE_STATE, 0x02, state.code)

    fun mediaCountQuery() = frame(Cmd.MEDIA_COUNT, 0x01, 0x00)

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
