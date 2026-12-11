// SPDX-License-Identifier: Apache-2.0
package io.hyeok.openlens.core.protocol

import io.hyeok.openlens.core.bytesOf
import io.hyeok.openlens.core.hexToBytes
import io.hyeok.openlens.core.toHex
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test

class GlassesProtocolTest {
    private fun parse(cmd: Int, vararg payload: Int) = GlassesEvents.parse(BleFrame(cmd, bytesOf(*payload)))

    private fun thumbnail(total: Int, index: Int, data: ByteArray) =
        BleFrame(Cmd.THUMBNAIL, bytesOf(0x00, total and 0xFF, total ushr 8, index and 0xFF, index ushr 8) + data)

    @Test
    fun `decodes SoftAP credentials`() {
        val ssid = "LENS_AP_1234".encodeToByteArray()
        val pass = "testpass99".encodeToByteArray()
        val payload = bytesOf(0x02, 0x01, 0x14, 0x01, ssid.size, 0, pass.size, 0) + ssid + pass
        val event = assertIs<GlassesEvent.SoftApStarted>(GlassesEvents.parse(BleFrame(Cmd.CAMERA, payload)))
        assertEquals(SoftApCredentials("LENS_AP_1234", "testpass99"), event.credentials)
        assertFalse("testpass99" in event.credentials.toString())
        assertNull(SoftApCredentials.parse(bytesOf(0x02, 0x01, 0x14, 0x01, 0x20, 0, 0x08, 0)))
        assertIs<GlassesEvent.CameraResponse>(parse(Cmd.CAMERA, 0x02, 0x01, 0x06, 0x00))
    }

    @Test
    fun `camera command builders`() {
        assertEquals("020101", GlassesCommands.takePhoto().payload.toHex())
        assertEquals("020119", GlassesCommands.takePhotoInChat().payload.toHex())
        assertEquals("0201060606", GlassesCommands.captureSnapshot().payload.toHex())
        assertEquals("02011a0606", GlassesCommands.captureSnapshotInChat().payload.toHex())
        assertEquals("020b0505", GlassesCommands.setSnapshotQuality().payload.toHex())
        assertEquals("02010701", GlassesCommands.startContinuousAiVoice().payload.toHex())
        assertEquals("02010b", GlassesCommands.stopAiVoice().payload.toHex())
        assertEquals("02011402", GlassesCommands.startRtspSoftAp().payload.toHex())
        assertEquals("02011501", GlassesCommands.stopWifi().payload.toHex())
        assertEquals("0401", GlassesCommands.rtspHeartbeat().payload.toHex())
        assertEquals("010201", GlassesCommands.thumbnailChunkRequest(0x0102).payload.toHex())
        assertEquals("01ffff0100", GlassesCommands.thumbnailStreamRequest().payload.toHex())

        val rejected = assertIs<GlassesEvent.CameraResponse>(parse(Cmd.CAMERA, 0x02, 0x01, 0x07, 0x00, 0x06))
        assertEquals(0x07, rejected.actionSubCmd)
        assertEquals(0x00, rejected.actionStatus)
        assertEquals(0x06, rejected.busyType)
        assertTrue(rejected.isActionRejected)

        val accepted = assertIs<GlassesEvent.CameraResponse>(parse(Cmd.CAMERA, 0x02, 0x01, 0x07, 0x01))
        assertEquals(0x07, accepted.actionSubCmd)
        assertFalse(accepted.isActionRejected)

        val acceptedFf = assertIs<GlassesEvent.CameraResponse>(parse(Cmd.CAMERA, 0x02, 0x01, 0x07, 0xFF, 0xFF))
        assertEquals(0x07, acceptedFf.actionSubCmd)
        assertFalse(acceptedFf.isActionRejected)
    }

    @Test
    fun `snapshot ready then chunked jpeg assembles in any order`() {
        val ready = assertIs<GlassesEvent.SnapshotReady>(parse(Cmd.NOTIFY, 0x02, 0x00, 0x23, 0x01, 0x00))
        assertFalse(ready.fastMode)
        assertTrue(assertIs<GlassesEvent.SnapshotReady>(parse(Cmd.NOTIFY, 0x02, 0x00, 0x23, 0x01, 0x00, 0x01)).fastMode)
        assertEquals(0x23, ready.chunkCount)
        assertFalse(ready.captureFailed)
        // Measured on firmware 1.00.06 when a capture produced no image.
        val failed = assertIs<GlassesEvent.SnapshotReady>(parse(Cmd.NOTIFY, 0x02, 0x00, 0x00, 0xFF, 0x01))
        assertEquals(0, failed.chunkCount)
        assertTrue(failed.captureFailed)

        val jpeg = bytesOf(0xFF, 0xD8) + ByteArray(2500) { (it % 251).toByte() } + bytesOf(0xFF, 0xD9)
        val parts = listOf(jpeg.copyOfRange(0, 1013), jpeg.copyOfRange(1013, 2026), jpeg.copyOfRange(2026, jpeg.size))
        val assembler = SnapshotAssembler()
        val reassembler = FrameReassembler()
        var result: ByteArray? = null
        for (i in listOf(2, 0, 1)) {
            val encoded = BleFrameCodec.encodeChunked(thumbnail(3, i, parts[i]))
            val frames = encoded.flatMap { reassembler.feed(it) }
            val chunk = assertIs<GlassesEvent.ThumbnailChunk>(GlassesEvents.parse(frames.single()))
            result = assembler.offer(chunk)
            if (i == 2) assertEquals(listOf(0, 1), assembler.missingIndices())
        }
        assertContentEquals(jpeg, result)
        assertTrue(SnapshotAssembler.isJpeg(result!!))
        assertEquals(0, assembler.expectedChunks)
    }

    @Test
    fun `snapshot assembler restarts on new total`() {
        val a = SnapshotAssembler()
        assertNull(a.offer(GlassesEvent.ThumbnailChunk(0, 2, 0, bytesOf(1))))
        assertNull(a.offer(GlassesEvent.ThumbnailChunk(0, 3, 0, bytesOf(2))))
        assertEquals(1, a.receivedChunks)
        assertEquals(listOf(1, 2), a.missingIndices())
    }

    @Test
    fun `volume set and parse`() {
        val settings = VolumeSettings(
            listOf(VolumeChannel(1, 0, 16, 8), VolumeChannel(2, 0, 15, 5), VolumeChannel(3, 0, 16, 10)),
            activeChannel = 1,
        )
        assertEquals("020100100802000f050300100a01", GlassesCommands.setVolume(settings).payload.toHex())
        assertEquals("01", GlassesCommands.volumeQuery().payload.toHex())

        val response = hexToBytes("0100" + "01001008" + "02000f05" + "0300100a" + "01" + "0000000000")
        assertEquals(20, response.size)
        val event = assertIs<GlassesEvent.Volume>(GlassesEvents.parse(BleFrame(Cmd.VOLUME, response)))
        assertEquals(settings, event.settings)
        assertEquals(16, event.settings!!.withCurrent(VolumeSettings.MUSIC, 99).channel(VolumeSettings.MUSIC)!!.current)
        assertNull(assertIs<GlassesEvent.Volume>(parse(Cmd.VOLUME, 0x00, 0x01)).settings)
    }

    @Test
    fun `notification events`() {
        assertEquals(GlassesEvent.VoiceInvoke(true), parse(Cmd.NOTIFY, 0x03, 0x01))
        assertEquals(GlassesEvent.DeviceVoiceEnded, parse(Cmd.NOTIFY, 0x0A, 0x01))
        assertEquals(GlassesEvent.AiInterrupted(1), parse(Cmd.NOTIFY, 0x0C, 0x01))
        assertEquals(GlassesEvent.BatteryChanged(85, true), parse(Cmd.NOTIFY, 0x05, 85, 0x01))
        assertEquals(GlassesEvent.ShortcutTriggered(0x1A, 3), parse(Cmd.NOTIFY, 0x1A, 0x03))
        assertEquals(GlassesEvent.InitialState(1), parse(Cmd.NOTIFY, 0x26, 0x01))
        assertTrue(assertIs<GlassesEvent.InitialState>(parse(Cmd.NOTIFY, 0x26, 0x01)).isBleEncrypted)
        assertFalse(assertIs<GlassesEvent.InitialState>(parse(Cmd.NOTIFY, 0x26, 0x00)).isBleEncrypted)

        assertEquals("010100", GlassesCommands.linkSecurityQuery().payload.toHex())
        assertEquals("020200", GlassesCommands.requestLinkSecurity().payload.toHex())
        val sec = assertIs<GlassesEvent.LinkSecurity>(parse(Cmd.LINK_SECURITY, 0x01, 0x01, 0x00))
        assertEquals(0x01, sec.op)
        assertEquals(0x00, sec.status)

        assertEquals("01", GlassesCommands.userBindRead().payload.toHex())
        assertEquals("0203616263", GlassesCommands.userBindWrite("abc").payload.toHex())
        assertEquals("0303616263", GlassesCommands.userBindVerify("abc").payload.toHex())
        assertEquals("04", GlassesCommands.userBindClear().payload.toHex())
        val ubRead = assertIs<GlassesEvent.UserBind>(parse(Cmd.USER_BIND, 0x01, 0x03, 'a'.code, 'b'.code, 'c'.code))
        assertEquals("abc", ubRead.userId)
        val ubChk = assertIs<GlassesEvent.UserBind>(parse(Cmd.USER_BIND, 0x03, 0x01))
        assertEquals(0x01, ubChk.status)
        val ip = assertIs<GlassesEvent.WifiIp>(parse(Cmd.NOTIFY, 0x08, 192, 168, 4, 1))
        assertEquals("rtsp://192.168.4.1:8554/ch0", ip.rtspUrl)
        assertIs<GlassesEvent.UnknownNotification>(parse(Cmd.NOTIFY, 0x7F))
        assertIs<GlassesEvent.Malformed>(parse(Cmd.NOTIFY))
        assertIs<GlassesEvent.Malformed>(parse(Cmd.NOTIFY, 0x08, 192))
    }

    @Test
    fun `audio frames and simple responses`() {
        val opus = ByteArray(40) { it.toByte() }
        val audio = assertIs<GlassesEvent.AudioFrame>(GlassesEvents.parse(BleFrame(Cmd.AUDIO, opus)))
        assertContentEquals(opus, audio.opus)
        assertEquals(GlassesEvent.Battery(100, false), parse(Cmd.BATTERY, 0x64, 0x00))
        assertEquals(GlassesEvent.WakeWordState(true), parse(Cmd.WAKE_WORD, 0x01, 0x01))
        assertEquals(VoiceState.LISTENING, assertIs<GlassesEvent.VoiceStateAck>(parse(Cmd.VOICE_STATE, 0x02, 0x03)).state)
        assertEquals("1.00.06", assertIs<GlassesEvent.FirmwareVersion>(
            GlassesEvents.parse(BleFrame(Cmd.FIRMWARE, bytesOf(0x00) + "FW V1.00.06".encodeToByteArray())),
        ).version)
        assertEquals(GlassesEvent.AuthResult(true), parse(Cmd.AUTH, 0x02, 0x01))
        assertIs<GlassesEvent.Unknown>(parse(0x99))
    }

    @Test
    fun `classic bluetooth state and pending media count are parsed`() {
        val afterBoot = assertIs<GlassesEvent.ClassicBtState>(parse(Cmd.CLASSIC_BT, 0x01, 0x01, 0x02, 0x00))
        assertEquals(true, afterBoot.switchOn)
        assertEquals(false, afterBoot.connected)
        val dropped = assertIs<GlassesEvent.ClassicBtState>(parse(Cmd.CLASSIC_BT, 0x01, 0x02, 0x02))
        assertEquals(false, dropped.switchOn)
        val setAck = assertIs<GlassesEvent.ClassicBtState>(parse(Cmd.CLASSIC_BT, 0x02, 0x01, 0x00))
        assertEquals(2, setAck.op)
        assertEquals(null, setAck.switchOn)
        assertEquals(2, assertIs<GlassesEvent.ClassicBtState>(parse(Cmd.CLASSIC_BT, 0x02, 0x01)).op)
        assertIs<GlassesEvent.Malformed>(parse(Cmd.CLASSIC_BT, 0x01, 0x01))

        assertEquals(listOf(0x49, 0x01, 0x00), GlassesCommands.classicBtQuery().payloadWithCmd())
        assertEquals(listOf(0x49, 0x02, 0x01), GlassesCommands.classicBtEnable().payloadWithCmd())
        assertEquals(listOf(0x41, 0x02, 0x04), GlassesCommands.mediaCountQuery().payloadWithCmd())

        val media = assertIs<GlassesEvent.MediaCount>(
            parse(Cmd.CAMERA, 0x02, 0x04, 0x05, 0x00, 0x00, 0x00, 0x00, 0x00, 0x01, 0x00, 0x00)
        )
        assertEquals(listOf(5, 0, 0), media.counts)
        assertEquals(5, media.total)
        // An ordinary action reply must still be a CameraResponse.
        assertIs<GlassesEvent.CameraResponse>(parse(Cmd.CAMERA, 0x02, 0x01, 0x06, 0xFF, 0xFF))
    }

    private fun BleFrame.payloadWithCmd(): List<Int> = listOf(cmd) + payload.map { it.toInt() and 0xFF }

    @Test
    fun `assembler ignores stray chunks and still re-requests a lost first chunk`() {
        val a = SnapshotAssembler()
        // An index beyond the announced total is not part of this image.
        assertNull(a.offer(GlassesEvent.ThumbnailChunk(0, 3, 0xFFFF, byteArrayOf(9))))
        assertEquals(0, a.receivedChunks)
        // Chunk 0 lost in a streamed transfer: it must stay on the re-request list.
        assertNull(a.offer(GlassesEvent.ThumbnailChunk(0, 3, 1, byteArrayOf(2))))
        assertNull(a.offer(GlassesEvent.ThumbnailChunk(0, 3, 2, byteArrayOf(3))))
        assertEquals(listOf(0), a.missingIndices())
        val out = a.offer(GlassesEvent.ThumbnailChunk(0, 3, 0, byteArrayOf(1)))
        assertTrue(out != null && out.contentEquals(byteArrayOf(1, 2, 3)))
    }
}
