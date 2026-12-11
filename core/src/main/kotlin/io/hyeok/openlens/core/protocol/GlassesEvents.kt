// SPDX-License-Identifier: Apache-2.0
package io.hyeok.openlens.core.protocol

import io.hyeok.openlens.core.u16le
import io.hyeok.openlens.core.u8

/** SoftAP RTSP credentials from `0x41 [02,01,14,01, ssidLenLE16, passLenLE16, ssid, pass]`. */
data class SoftApCredentials(val ssid: String, val password: String) {
    override fun toString(): String = "SoftApCredentials(ssid=$ssid, password=***)"

    companion object {
        fun parse(payload: ByteArray): SoftApCredentials? {
            if (payload.size < 8 || payload.u8(0) != 0x02 || payload.u8(1) != 0x01 || payload.u8(2) != 0x14) return null
            val ssidLen = payload.u16le(4)
            val passLen = payload.u16le(6)
            if (ssidLen == 0 || payload.size < 8 + ssidLen + passLen) return null
            return SoftApCredentials(
                ssid = payload.decodeToString(8, 8 + ssidLen),
                password = payload.decodeToString(8 + ssidLen, 8 + ssidLen + passLen),
            )
        }
    }
}

/** Typed glasses → phone events (responses and async notifications). */
sealed interface GlassesEvent {
    data class TimeSyncAck(val status: Int) : GlassesEvent
    data class SoftApStarted(val credentials: SoftApCredentials) : GlassesEvent
    data class CameraResponse(val payload: ByteArray) : GlassesEvent {
        /** Action sub-command byte when this is a `0x41 [02, 01, subCmd, status, ...]` reply. */
        val actionSubCmd: Int?
            get() = if (payload.size >= 4 && payload.u8(0) == 0x02 && payload.u8(1) == 0x01) payload.u8(2) else null

        /** Status byte (`0x00` means rejected/busy; `0x01` or `0xFF` means accepted). */
        val actionStatus: Int?
            get() = if (actionSubCmd != null) payload.u8(3) else null

        /** Busy/error reason byte present when [isActionRejected] and payload has >= 5 bytes. */
        val busyType: Int?
            get() = if (isActionRejected && payload.size >= 5) payload.u8(4) else null

        val isActionRejected: Boolean
            get() = actionStatus == 0x00
    }
    data class Battery(val levelPercent: Int, val charging: Boolean) : GlassesEvent
    data class FirmwareVersion(val version: String, val raw: ByteArray) : GlassesEvent
    data class WakeWordState(val enabled: Boolean) : GlassesEvent
    data class Heartbeat(val payload: ByteArray) : GlassesEvent
    data class WearDetectState(val enabled: Boolean) : GlassesEvent
    data class VoiceStateAck(val code: Int) : GlassesEvent {
        val state: VoiceState? get() = VoiceState.fromCode(code)
    }
    /** Reply to `0x41 [02, 04]`: three little-endian counters of media not yet imported. */
    data class MediaCount(val counts: List<Int>, val raw: ByteArray) : GlassesEvent {
        val total: Int get() = counts.sum()
    }

    /**
     * `0x49` Classic Bluetooth state. A query (`op` 1) answers `[01, switch, link]` where `01` means
     * on / connected and `02` off / not connected; a set (`op` 2) only acknowledges.
     */
    data class ClassicBtState(val op: Int, val switchOn: Boolean?, val connected: Boolean?, val raw: ByteArray) : GlassesEvent
    data class Volume(val settings: VolumeSettings?, val raw: ByteArray) : GlassesEvent
    data class LinkSecurity(val op: Int, val status: Int, val raw: ByteArray) : GlassesEvent
    data class UserBind(val op: Int, val status: Int, val userId: String, val raw: ByteArray) : GlassesEvent
    data class AuthChallenge(val status: Int, val challenge: ByteArray) : GlassesEvent
    data class AuthResult(val passed: Boolean) : GlassesEvent

    // 0x73 notifications
    /**
     * `0x73 [02, ...]`: the shutter finished. [chunkCount] is the number of thumbnail chunks the
     * glasses will serve (payload bytes 1-2, big-endian; measured `02 00 3E 01 00` for a 62-chunk image).
     */
    data class SnapshotReady(val fastMode: Boolean, val metadata: ByteArray, val chunkCount: Int? = null) : GlassesEvent {
        /**
         * The firmware reports a capture that produced no image as a zero-chunk notice (measured
         * `02 00 00 FF 01`, repeated). There is nothing to fetch then: asking for a chunk only makes
         * the glasses repeat the notice.
         */
        val captureFailed: Boolean get() = chunkCount == 0
    }
    data class VoiceInvoke(val startListening: Boolean) : GlassesEvent
    data class BatteryChanged(val levelPercent: Int, val charging: Boolean) : GlassesEvent
    data class WifiIp(val ip: String) : GlassesEvent {
        val rtspUrl: String get() = "rtsp://$ip:8554/ch0"
    }
    data object DeviceVoiceEnded : GlassesEvent
    data class AiInterrupted(val flag: Int) : GlassesEvent
    data class ShortcutTriggered(val subType: Int, val shortcutId: Int) : GlassesEvent
    data class InitialState(val flag: Int) : GlassesEvent {
        /** `0x73 [26, 01]` indicates the BLE LE link is encrypted; `0x00` means unencrypted. */
        val isBleEncrypted: Boolean get() = flag == 0x01
    }
    data class UnknownNotification(val subType: Int, val payload: ByteArray) : GlassesEvent

    /** `0x59` raw Opus frame (16 kHz mono, 40 B / 20 ms CBR, no header). */
    data class AudioFrame(val opus: ByteArray) : GlassesEvent

    /** `0xFD` `[status, totalLE16, idxLE16, jpeg...]`. */
    data class ThumbnailChunk(val status: Int, val total: Int, val index: Int, val data: ByteArray) : GlassesEvent

    data class Unknown(val cmd: Int, val payload: ByteArray) : GlassesEvent
    data class Malformed(val cmd: Int, val payload: ByteArray, val reason: String) : GlassesEvent
}

object GlassesEvents {
    object NotifyType {
        const val SNAPSHOT_READY = 0x02
        const val VOICE_INVOKE = 0x03
        const val BATTERY = 0x05
        const val WIFI_IP = 0x08
        const val VOICE_ENDED = 0x0A
        const val AI_INTERRUPTED = 0x0C
        const val SHORTCUT_A = 0x1A
        const val SHORTCUT_B = 0x1B
        const val INITIAL_STATE = 0x26
    }

    private val VERSION_REGEX = Regex("""\d+(?:\.\d+)+""")

    /** Never throws; malformed payloads map to [GlassesEvent.Malformed]. */
    fun parse(frame: BleFrame): GlassesEvent {
        val p = frame.payload
        fun malformed(reason: String) = GlassesEvent.Malformed(frame.cmd, p, reason)
        return when (frame.cmd) {
            Cmd.TIME_SYNC -> GlassesEvent.TimeSyncAck(if (p.isEmpty()) -1 else p.u8(0))
            Cmd.CAMERA -> SoftApCredentials.parse(p)?.let { GlassesEvent.SoftApStarted(it) }
                ?: parseMediaCount(p)
                ?: GlassesEvent.CameraResponse(p)
            Cmd.BATTERY -> if (p.size < 2) malformed("battery < 2B") else GlassesEvent.Battery(p.u8(0), p.u8(1) != 0)
            Cmd.FIRMWARE -> GlassesEvent.FirmwareVersion(extractVersion(p), p)
            Cmd.WAKE_WORD -> if (p.size < 2) malformed("wake word < 2B") else GlassesEvent.WakeWordState(p.u8(1) == 1)
            Cmd.HEARTBEAT -> GlassesEvent.Heartbeat(p)
            Cmd.WEAR_DETECT -> if (p.size < 2) malformed("wear detect < 2B") else GlassesEvent.WearDetectState(p.u8(1) == 1)
            Cmd.VOICE_STATE -> if (p.size < 2) malformed("voice state < 2B") else GlassesEvent.VoiceStateAck(p.u8(1))
            Cmd.CLASSIC_BT -> parseClassicBt(p) ?: malformed("classic bt too short")
            Cmd.VOLUME -> GlassesEvent.Volume(parseVolume(p), p)
            Cmd.AUDIO -> GlassesEvent.AudioFrame(p)
            Cmd.LINK_SECURITY -> if (p.size < 2) {
                malformed("link security < 2B")
            } else {
                GlassesEvent.LinkSecurity(
                    op = p.u8(0),
                    status = p.u8(p.size - 1),
                    raw = p,
                )
            }
            Cmd.USER_BIND -> parseUserBind(p) ?: malformed("user bind")
            Cmd.AUTH -> parseAuth(p) ?: malformed("auth")
            Cmd.NOTIFY -> if (p.isEmpty()) malformed("empty notification") else parseNotification(p) ?: malformed("notification")
            Cmd.THUMBNAIL -> if (p.size < 5) {
                malformed("thumbnail header < 5B")
            } else {
                GlassesEvent.ThumbnailChunk(p.u8(0), p.u16le(1), p.u16le(3), p.copyOfRange(5, p.size))
            }
            else -> GlassesEvent.Unknown(frame.cmd, p)
        }
    }

    private fun parseUserBind(p: ByteArray): GlassesEvent? {
        if (p.size < 2) return null
        val op = p.u8(0)
        return when (op) {
            0x01, 0x02 -> {
                val len = p.u8(1)
                if (p.size < 2 + len) return null
                val uid = if (len > 0) p.decodeToString(2, 2 + len) else ""
                GlassesEvent.UserBind(op = op, status = if (op == 0x01 || len > 0) 1 else 0, userId = uid, raw = p)
            }
            0x03, 0x04 -> GlassesEvent.UserBind(op = op, status = p.u8(1), userId = "", raw = p)
            else -> GlassesEvent.UserBind(op = op, status = p.u8(1), userId = "", raw = p)
        }
    }

    private fun parseAuth(p: ByteArray): GlassesEvent? = when {
        p.size >= 4 && p.u8(0) == 0x01 -> {
            val len = p.u16le(2)
            if (p.size < 4 + len) null else GlassesEvent.AuthChallenge(p.u8(1), p.copyOfRange(4, 4 + len))
        }
        p.size >= 2 && p.u8(0) == 0x02 -> GlassesEvent.AuthResult(p.u8(1) == 0x01)
        else -> null
    }

    private fun parseNotification(p: ByteArray): GlassesEvent? {
        val sub = p.u8(0)
        val arg = if (p.size >= 2) p.u8(1) else -1
        return when (sub) {
            NotifyType.SNAPSHOT_READY ->
                // Frame-level rule `pkt.length >= 12 && pkt[11] == 1` == payload[5] == 1.
                GlassesEvent.SnapshotReady(
                    fastMode = p.size >= 6 && p.u8(5) == 1,
                    metadata = p.copyOfRange(1, p.size),
                    chunkCount = if (p.size >= 3) (p.u8(1) shl 8) or p.u8(2) else null,
                )
            NotifyType.VOICE_INVOKE -> GlassesEvent.VoiceInvoke(arg == 0x01)
            NotifyType.BATTERY -> if (p.size < 3) null else GlassesEvent.BatteryChanged(p.u8(1), p.u8(2) != 0)
            NotifyType.WIFI_IP -> if (p.size < 5) null else GlassesEvent.WifiIp((1..4).joinToString(".") { p.u8(it).toString() })
            NotifyType.VOICE_ENDED -> GlassesEvent.DeviceVoiceEnded
            NotifyType.AI_INTERRUPTED -> GlassesEvent.AiInterrupted(arg)
            NotifyType.SHORTCUT_A, NotifyType.SHORTCUT_B -> if (p.size < 2) null else GlassesEvent.ShortcutTriggered(sub, arg)
            NotifyType.INITIAL_STATE -> GlassesEvent.InitialState(arg)
            else -> GlassesEvent.UnknownNotification(sub, p)
        }
    }

    internal fun extractVersion(p: ByteArray): String {
        val text = CharArray(p.size) { val c = p.u8(it); if (c in 0x20..0x7E) Char(c) else ' ' }.concatToString()
        return VERSION_REGEX.find(text)?.value ?: text.trim()
    }

    /** Locates the `[01,min,max,cur, 02,…, 03,…, active]` block inside the 20B response (layout heuristic). */
    private fun parseMediaCount(p: ByteArray): GlassesEvent.MediaCount? {
        if (p.size < 8 || p.u8(0) != 0x02 || p.u8(1) != 0x04) return null
        return GlassesEvent.MediaCount(listOf(p.u16le(2), p.u16le(4), p.u16le(6)), p)
    }

    private fun parseClassicBt(p: ByteArray): GlassesEvent? {
        val isQuery = p.isNotEmpty() && p.u8(0) == 0x01
        if (p.size < (if (isQuery) 3 else 2)) return null
        fun flag(v: Int): Boolean? = when (v) {
            0x01 -> true
            0x02 -> false
            else -> null
        }
        return GlassesEvent.ClassicBtState(
            op = p.u8(0),
            switchOn = if (isQuery) flag(p.u8(1)) else null,
            connected = if (isQuery) flag(p.u8(2)) else null,
            raw = p,
        )
    }

    internal fun parseVolume(p: ByteArray): VolumeSettings? {
        for (i in 0..p.size - 12) {
            if (p.u8(i) != 1 || p.u8(i + 4) != 2 || p.u8(i + 8) != 3) continue
            val channels = (0 until 3).map { k ->
                val o = i + 4 * k
                VolumeChannel(p.u8(o), p.u8(o + 1), p.u8(o + 2), p.u8(o + 3))
            }
            if (channels.any { it.min > it.max || it.current !in it.min..it.max }) continue
            val active = if (i + 12 < p.size) p.u8(i + 12) else VolumeSettings.MUSIC
            return VolumeSettings(channels, active)
        }
        return null
    }
}

/**
 * Collects `0xFD` chunks (sequential or fast-stream) into one JPEG. Index-base agnostic: completes when
 * `total` distinct indices arrived; a different `total` starts a new image. Not thread-safe.
 */
class SnapshotAssembler {
    private val chunks = HashMap<Int, ByteArray>()

    var expectedChunks: Int = 0
        private set
    val receivedChunks: Int get() = chunks.size
    val isComplete: Boolean get() = expectedChunks > 0 && chunks.size >= expectedChunks

    /** Returns the assembled image once complete (and resets), else null. */
    fun offer(chunk: GlassesEvent.ThumbnailChunk): ByteArray? {
        // Index 0..total covers both numbering schemes (0-based and 1-based); anything else is a stray.
        if (chunk.total == 0 || chunk.index > chunk.total) return null
        if (chunk.total != expectedChunks) {
            chunks.clear()
            expectedChunks = chunk.total
        }
        chunks[chunk.index] = chunk.data
        if (!isComplete) return null
        val ordered = chunks.keys.sorted().map { chunks.getValue(it) }
        val out = ByteArray(ordered.sumOf { it.size })
        var pos = 0
        for (part in ordered) {
            part.copyInto(out, pos)
            pos += part.size
        }
        reset()
        return out
    }

    /** Indices still missing, for sequential re-requests. Assumes 0-based unless index `total` was seen. */
    fun missingIndices(): List<Int> {
        if (expectedChunks == 0) return emptyList()
        // The glasses number chunks from 0 (measured). Treating "1 seen, 0 not seen" as 1-based would
        // stop a lost chunk 0 from ever being re-requested, so only index `total` proves 1-based.
        val base = if (0 !in chunks && expectedChunks in chunks) 1 else 0
        return (base until base + expectedChunks).filter { it !in chunks }
    }

    fun reset() {
        chunks.clear()
        expectedChunks = 0
    }

    companion object {
        fun isJpeg(bytes: ByteArray): Boolean = bytes.size >= 4 &&
            bytes.u8(0) == 0xFF && bytes.u8(1) == 0xD8 &&
            bytes.u8(bytes.size - 2) == 0xFF && bytes.u8(bytes.size - 1) == 0xD9
    }
}
