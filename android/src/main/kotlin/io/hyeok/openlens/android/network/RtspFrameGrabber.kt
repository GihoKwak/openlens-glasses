package io.hyeok.openlens.android.network

import android.content.Context
import android.graphics.ImageFormat
import android.graphics.Rect
import android.graphics.YuvImage
import android.media.Image
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.net.Network
import android.net.Uri
import android.util.Base64
import android.util.Log
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.ByteBuffer
import kotlin.concurrent.thread

/**
 * Pure clean-room RTSP-over-TCP (RFC 2326) + RTP H.264/H.265 depacketizer (RFC 6184 / 7798)
 * feeding Android hardware [MediaCodec] to emit crisp native-resolution 1fps JPEG frames.
 *
 * Replaces ExoPlayer's RtspMediaSource because embedded camera servers often omit SDP `a=fmtp`
 * (`sprop-parameter-sets`) and deliver SPS/PPS in-band inside the RTP stream—which crashes
 * Media3's `RtspMediaTrack` with `IllegalArgumentException: missing attribute fmtp`.
 */
class RtspFrameGrabber(@Suppress("UNUSED_PARAMETER") context: Context) {

    @Volatile private var running = false
    @Volatile private var activeSocket: Socket? = null
    private var workerThread: Thread? = null

    fun start(
        rtspUrl: String,
        network: Network?,
        intervalMs: Long = 1_000L,
        jpegQuality: Int = 92,
        onFrame: (ByteArray) -> Unit,
        onError: (String) -> Unit,
    ) {
        stop()
        running = true
        workerThread = thread(name = "RtspGrabber", isDaemon = true) {
            runRtspSession(rtspUrl, network, intervalMs, jpegQuality, onFrame, onError)
        }
    }

    fun stop() {
        running = false
        val sock = activeSocket
        activeSocket = null
        runCatching { sock?.close() }
        workerThread?.interrupt()
        workerThread = null
    }

    private fun runRtspSession(
        rtspUrl: String,
        network: Network?,
        intervalMs: Long,
        jpegQuality: Int,
        onFrame: (ByteArray) -> Unit,
        onError: (String) -> Unit,
    ) {
        val uri = Uri.parse(rtspUrl)
        val host = uri.host ?: run {
            onError("Invalid RTSP URL: $rtspUrl")
            return
        }
        val port = if (uri.port > 0) uri.port else 554

        var socket: Socket? = null
        var decoder: MediaCodec? = null
        try {
            socket = if (network != null) network.socketFactory.createSocket() else Socket()
            activeSocket = socket
            socket.soTimeout = 8_000
            socket.tcpNoDelay = true
            socket.connect(InetSocketAddress(host, port), 6_000)
            Log.i(TAG, "TCP connected to $host:$port ($rtspUrl, boundNet=${network != null})")

            val input = DataInputStream(BufferedInputStream(socket.getInputStream(), 65_536))
            val output = socket.getOutputStream()

            // 1. OPTIONS
            sendRtspRequest(output, "OPTIONS $rtspUrl RTSP/1.0\r\nCSeq: 1\r\nUser-Agent: OpenLens/1.0\r\n\r\n")
            readRtspResponse(input)

            // 2. DESCRIBE
            sendRtspRequest(output, "DESCRIBE $rtspUrl RTSP/1.0\r\nCSeq: 2\r\nAccept: application/sdp\r\nUser-Agent: OpenLens/1.0\r\n\r\n")
            val desc = readRtspResponse(input)
            if (desc.statusCode != 200) {
                throw IllegalStateException("RTSP DESCRIBE failed: ${desc.statusLine}")
            }
            Log.i(TAG, "RTSP SDP (${desc.body.length}B):\n${desc.body.trim()}")

            val sdp = parseVideoSdp(rtspUrl, desc.headers["content-base"], desc.body)
            Log.i(TAG, "Parsed video track: codec=${sdp.codec} pt=${sdp.payloadType} control=${sdp.controlUrl} sps=${sdp.sps?.size} pps=${sdp.pps?.size}")

            // 3. SETUP video track (RTP-over-TCP interleaved on channel 0-1).
            var cseq = 3
            sendRtspRequest(
                output,
                buildString {
                    append("SETUP ${sdp.controlUrl} RTSP/1.0\r\n")
                    append("CSeq: ${cseq++}\r\n")
                    append("Transport: RTP/AVP/TCP;unicast;interleaved=0-1\r\n")
                    append("User-Agent: OpenLens/1.0\r\n\r\n")
                }
            )
            val setup = readRtspResponse(input)
            if (setup.statusCode != 200) {
                throw IllegalStateException("RTSP SETUP failed: ${setup.statusLine}")
            }
            val sessionId = setup.headers["session"]?.substringBefore(';')?.trim().orEmpty()
            val videoChannel = interleavedChannel(setup.headers["transport"]) ?: 0

            // 4. PLAY
            val playReq = buildString {
                append("PLAY $rtspUrl RTSP/1.0\r\n")
                append("CSeq: ${cseq++}\r\n")
                if (sessionId.isNotEmpty()) append("Session: $sessionId\r\n")
                append("Range: npt=0.000-\r\n")
                append("User-Agent: OpenLens/1.0\r\n\r\n")
            }
            sendRtspRequest(output, playReq)
            val play = readRtspResponse(input)
            if (play.statusCode != 200) {
                throw IllegalStateException("RTSP PLAY failed: ${play.statusLine}")
            }
            // RTP-Info lists the tracks the server actually agreed to play.
            Log.i(TAG, "RTSP PLAY 200 OK (session=$sessionId, rtp-info=${play.headers["rtp-info"]}) — streaming RTP frames")

            // Decode state
            val isHevc = sdp.codec.contains("265", ignoreCase = true) || sdp.codec.contains("HEVC", ignoreCase = true)
            val mime = if (isHevc) MediaFormat.MIMETYPE_VIDEO_HEVC else MediaFormat.MIMETYPE_VIDEO_AVC
            var sps: ByteArray? = sdp.sps
            var pps: ByteArray? = sdp.pps
            var vps: ByteArray? = sdp.vps
            val fuaBuf = ByteArrayOutputStream(65_536)
            var fuaActive = false
            var lastEmitMs = 0L
            var ptsUs = 0L
            val bufferInfo = MediaCodec.BufferInfo()
            var frameCount = 0

            fun ensureDecoder(): MediaCodec? {
                decoder?.let { return it }
                if (isHevc) {
                    val v = vps ?: return null
                    val s = sps ?: return null
                    val p = pps ?: return null
                    val csd = ByteArrayOutputStream().apply {
                        write(START_CODE); write(v)
                        write(START_CODE); write(s)
                        write(START_CODE); write(p)
                    }.toByteArray()
                    val fmt = MediaFormat.createVideoFormat(mime, 1280, 960).apply {
                        setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
                        setByteBuffer("csd-0", ByteBuffer.wrap(csd))
                    }
                    return MediaCodec.createDecoderByType(mime).also {
                        it.configure(fmt, null, null, 0)
                        it.start()
                        decoder = it
                        Log.i(TAG, "Started HEVC hardware decoder (vps=${v.size} sps=${s.size} pps=${p.size})")
                    }
                } else {
                    val s = sps ?: return null
                    val p = pps ?: return null
                    val fmt = MediaFormat.createVideoFormat(mime, 1280, 960).apply {
                        setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
                        setByteBuffer("csd-0", ByteBuffer.wrap(START_CODE + s))
                        setByteBuffer("csd-1", ByteBuffer.wrap(START_CODE + p))
                    }
                    return MediaCodec.createDecoderByType(mime).also {
                        it.configure(fmt, null, null, 0)
                        it.start()
                        decoder = it
                        Log.i(TAG, "Started H.264 hardware decoder (sps=${s.size} pps=${p.size})")
                    }
                }
            }

            fun feedNal(nalPayload: ByteArray) {
                if (nalPayload.isEmpty()) return
                if (isHevc) {
                    val nalType = (nalPayload[0].toInt() ushr 1) and 0x3F
                    when (nalType) {
                        32 -> { vps = nalPayload; return }
                        33 -> { sps = nalPayload; return }
                        34 -> { pps = nalPayload; return }
                    }
                } else {
                    val nalType = nalPayload[0].toInt() and 0x1F
                    when (nalType) {
                        7 -> { sps = nalPayload; return }
                        8 -> { pps = nalPayload; return }
                        6, 9 -> return // SEI / AUD
                    }
                }
                val codec = ensureDecoder() ?: return
                val inIdx = codec.dequeueInputBuffer(10_000)
                if (inIdx >= 0) {
                    val inBuf = codec.getInputBuffer(inIdx)
                    if (inBuf != null) {
                        inBuf.clear()
                        val framed = START_CODE + nalPayload
                        if (framed.size <= inBuf.remaining()) {
                            inBuf.put(framed)
                            ptsUs += 33_333L
                            codec.queueInputBuffer(inIdx, 0, framed.size, ptsUs, 0)
                        } else {
                            codec.queueInputBuffer(inIdx, 0, 0, ptsUs, 0)
                        }
                    }
                }

                // Drain decoded frames
                while (running) {
                    val outIdx = codec.dequeueOutputBuffer(bufferInfo, 0)
                    when {
                        outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            val of = codec.outputFormat
                            val w = of.getInteger(MediaFormat.KEY_WIDTH)
                            val h = of.getInteger(MediaFormat.KEY_HEIGHT)
                            Log.i(TAG, "RTSP native decoded video size: ${w}x${h}")
                        }
                        outIdx >= 0 -> {
                            val now = System.currentTimeMillis()
                            if (now - lastEmitMs >= intervalMs) {
                                val img = runCatching { codec.getOutputImage(outIdx) }.getOrNull()
                                if (img != null) {
                                    try {
                                        val jpeg = yuv420ToJpeg(img, jpegQuality)
                                        if (jpeg != null && jpeg.isNotEmpty()) {
                                            lastEmitMs = now
                                            frameCount++
                                            if (frameCount <= 3 || frameCount % 10 == 0) {
                                                Log.i(TAG, "RTSP emitted frame #$frameCount: ${img.width}x${img.height} (${jpeg.size / 1024} KB)")
                                            }
                                            onFrame(jpeg)
                                        }
                                    } finally {
                                        runCatching { img.close() }
                                    }
                                }
                            }
                            codec.releaseOutputBuffer(outIdx, false)
                        }
                        else -> break
                    }
                }
            }

            // 5. Interleaved RTP-over-TCP read loop
            var rtpBuf = ByteArray(65_536)
            while (running) {
                val first = input.read()
                if (first < 0) {
                    throw IllegalStateException("RTSP stream EOF")
                }
                if (first != 0x24) { // Not '$' — likely an async RTSP header/keepalive line
                    drainNonInterleavedLine(input)
                    continue
                }
                val channel = input.read()
                val lenHi = input.read()
                val lenLo = input.read()
                if (channel < 0 || lenHi < 0 || lenLo < 0) throw IllegalStateException("RTSP truncated header")
                val pktLen = (lenHi shl 8) or lenLo
                if (pktLen > rtpBuf.size) rtpBuf = ByteArray(pktLen)
                input.readFully(rtpBuf, 0, pktLen)

                // Video RTP only (ignore RTCP on odd channels).
                if (pktLen < 12 || channel != videoChannel) continue

                val b0 = rtpBuf[0].toInt() and 0xFF
                val csrcCount = b0 and 0x0F
                val hasExt = (b0 and 0x10) != 0
                val hasPad = (b0 and 0x20) != 0
                var off = 12 + csrcCount * 4
                if (hasExt && off + 4 <= pktLen) {
                    val extWords = ((rtpBuf[off + 2].toInt() and 0xFF) shl 8) or (rtpBuf[off + 3].toInt() and 0xFF)
                    off += 4 + extWords * 4
                }
                var end = pktLen
                if (hasPad && end > off) {
                    val padLen = rtpBuf[end - 1].toInt() and 0xFF
                    if (padLen in 1..(end - off)) end -= padLen
                }
                if (off >= end) continue

                if (isHevc) {
                    val nalType = (rtpBuf[off].toInt() ushr 1) and 0x3F
                    when (nalType) {
                        in 0..47 -> feedNal(rtpBuf.copyOfRange(off, end))
                        48 -> { // AP
                            var p = off + 2
                            while (p + 2 <= end) {
                                val sz = ((rtpBuf[p].toInt() and 0xFF) shl 8) or (rtpBuf[p + 1].toInt() and 0xFF)
                                p += 2
                                if (sz > 0 && p + sz <= end) {
                                    feedNal(rtpBuf.copyOfRange(p, p + sz))
                                }
                                p += sz
                            }
                        }
                        49 -> { // FU
                            if (off + 3 <= end) {
                                val fuHdr = rtpBuf[off + 2].toInt() and 0xFF
                                val isStart = (fuHdr and 0x80) != 0
                                val isEnd = (fuHdr and 0x40) != 0
                                val fuType = fuHdr and 0x3F
                                if (isStart) {
                                    fuaBuf.reset()
                                    val h0 = ((rtpBuf[off].toInt() and 0x81) or (fuType shl 1)).toByte()
                                    val h1 = rtpBuf[off + 1]
                                    fuaBuf.write(h0.toInt())
                                    fuaBuf.write(h1.toInt())
                                    fuaBuf.write(rtpBuf, off + 3, end - (off + 3))
                                    fuaActive = true
                                } else if (fuaActive) {
                                    fuaBuf.write(rtpBuf, off + 3, end - (off + 3))
                                }
                                if (isEnd && fuaActive) {
                                    fuaActive = false
                                    feedNal(fuaBuf.toByteArray())
                                }
                            }
                        }
                    }
                } else {
                    // RFC 6184 H.264 RTP depacketizer
                    val nalHdr = rtpBuf[off].toInt() and 0xFF
                    val nalType = nalHdr and 0x1F
                    when (nalType) {
                        in 1..23 -> feedNal(rtpBuf.copyOfRange(off, end))
                        24 -> { // STAP-A
                            var p = off + 1
                            while (p + 2 <= end) {
                                val sz = ((rtpBuf[p].toInt() and 0xFF) shl 8) or (rtpBuf[p + 1].toInt() and 0xFF)
                                p += 2
                                if (sz > 0 && p + sz <= end) {
                                    feedNal(rtpBuf.copyOfRange(p, p + sz))
                                }
                                p += sz
                            }
                        }
                        28 -> { // FU-A
                            if (off + 2 <= end) {
                                val fuHdr = rtpBuf[off + 1].toInt() and 0xFF
                                val isStart = (fuHdr and 0x80) != 0
                                val isEnd = (fuHdr and 0x40) != 0
                                val origType = fuHdr and 0x1F
                                if (isStart) {
                                    fuaBuf.reset()
                                    val reconstructedHdr = (nalHdr and 0xE0) or origType
                                    fuaBuf.write(reconstructedHdr)
                                    fuaBuf.write(rtpBuf, off + 2, end - (off + 2))
                                    fuaActive = true
                                } else if (fuaActive) {
                                    fuaBuf.write(rtpBuf, off + 2, end - (off + 2))
                                }
                                if (isEnd && fuaActive) {
                                    fuaActive = false
                                    feedNal(fuaBuf.toByteArray())
                                }
                            }
                        }
                    }
                }
            }
        } catch (e: Exception) {
            if (running) {
                Log.w(TAG, "RTSP session error ($rtspUrl): ${e.message}", e)
                onError(e.message ?: e.javaClass.simpleName)
            }
        } finally {
            runCatching { decoder?.stop() }
            runCatching { decoder?.release() }
            runCatching { socket?.close() }
            if (activeSocket === socket) activeSocket = null
        }
    }

    private data class RtspResp(
        val statusCode: Int,
        val statusLine: String,
        val headers: Map<String, String>,
        val body: String,
    )

    private data class VideoSdpInfo(
        val codec: String,
        val payloadType: Int,
        val controlUrl: String,
        val vps: ByteArray?,
        val sps: ByteArray?,
        val pps: ByteArray?,
    )


    private fun interleavedChannel(transport: String?): Int? =
        transport?.let { Regex("interleaved=(\\d+)").find(it)?.groupValues?.getOrNull(1)?.toIntOrNull() }


    private fun sendRtspRequest(out: OutputStream, req: String) {
        out.write(req.toByteArray(Charsets.US_ASCII))
        out.flush()
    }

    private fun readLineAscii(input: DataInputStream): String {
        val sb = StringBuilder()
        while (true) {
            val b = input.read()
            if (b < 0) break
            if (b == '\n'.code) break
            if (b != '\r'.code) sb.append(b.toChar())
        }
        return sb.toString()
    }

    private fun drainNonInterleavedLine(input: DataInputStream) {
        // Consume until CRLF
        readLineAscii(input)
    }

    private fun readRtspResponse(input: DataInputStream): RtspResp {
        var statusLine = ""
        while (statusLine.isBlank()) {
            statusLine = readLineAscii(input)
            if (statusLine.isEmpty()) break
        }
        val code = statusLine.split(' ').getOrNull(1)?.toIntOrNull() ?: -1
        val headers = LinkedHashMap<String, String>()
        while (true) {
            val line = readLineAscii(input)
            if (line.isEmpty()) break
            val idx = line.indexOf(':')
            if (idx > 0) {
                headers[line.substring(0, idx).trim().lowercase()] = line.substring(idx + 1).trim()
            }
        }
        val contentLen = headers["content-length"]?.toIntOrNull() ?: 0
        val body = if (contentLen > 0) {
            val buf = ByteArray(contentLen)
            input.readFully(buf)
            String(buf, Charsets.UTF_8)
        } else {
            ""
        }
        return RtspResp(code, statusLine, headers, body)
    }

    private fun parseVideoSdp(rtspUrl: String, contentBase: String?, sdp: String): VideoSdpInfo {
        var inVideo = false
        var codec = "H264"
        var pt = 96
        var control = ""
        var vps: ByteArray? = null
        var sps: ByteArray? = null
        var pps: ByteArray? = null

        for (rawLine in sdp.lineSequence()) {
            val line = rawLine.trim()
            if (line.startsWith("m=")) {
                inVideo = line.startsWith("m=video")
                if (inVideo) {
                    pt = line.split(' ').getOrNull(3)?.toIntOrNull() ?: 96
                }
                continue
            }
            if (!inVideo) continue
            when {
                line.startsWith("a=rtpmap:") -> {
                    val after = line.removePrefix("a=rtpmap:")
                    val parts = after.split(' ')
                    parts.getOrNull(0)?.toIntOrNull()?.let { pt = it }
                    parts.getOrNull(1)?.substringBefore('/')?.let { codec = it }
                }
                line.startsWith("a=control:") -> {
                    control = line.removePrefix("a=control:").trim()
                }
                line.startsWith("a=fmtp:") -> {
                    val spropMatch = Regex("sprop-parameter-sets=([^;\\s]+)").find(line)
                    spropMatch?.groupValues?.getOrNull(1)?.split(',')?.let { sets ->
                        sets.getOrNull(0)?.let { sps = runCatching { Base64.decode(it, Base64.DEFAULT) }.getOrNull() }
                        sets.getOrNull(1)?.let { pps = runCatching { Base64.decode(it, Base64.DEFAULT) }.getOrNull() }
                    }
                    Regex("sprop-vps=([^;\\s]+)").find(line)?.groupValues?.getOrNull(1)?.let {
                        vps = runCatching { Base64.decode(it, Base64.DEFAULT) }.getOrNull()
                    }
                    Regex("sprop-sps=([^;\\s]+)").find(line)?.groupValues?.getOrNull(1)?.let {
                        sps = runCatching { Base64.decode(it, Base64.DEFAULT) }.getOrNull()
                    }
                    Regex("sprop-pps=([^;\\s]+)").find(line)?.groupValues?.getOrNull(1)?.let {
                        pps = runCatching { Base64.decode(it, Base64.DEFAULT) }.getOrNull()
                    }
                }
            }
        }

        val base = (contentBase?.takeIf { it.isNotBlank() } ?: rtspUrl).trimEnd('/')
        val resolvedControl = when {
            control.isBlank() || control == "*" -> rtspUrl
            control.startsWith("rtsp://", ignoreCase = true) -> control
            else -> "$base/${control.trimStart('/')}"
        }
        return VideoSdpInfo(codec, pt, resolvedControl, vps, sps, pps)
    }

    private fun yuv420ToJpeg(image: Image, quality: Int): ByteArray? {
        val width = image.width
        val height = image.height
        val planes = image.planes
        if (planes.size < 3) return null

        val nv21 = ByteArray(width * height * 3 / 2)
        val yBuf = planes[0].buffer
        val uBuf = planes[1].buffer
        val vBuf = planes[2].buffer
        val yRowStride = planes[0].rowStride
        val yPixelStride = planes[0].pixelStride
        val uRowStride = planes[1].rowStride
        val uPixelStride = planes[1].pixelStride
        val vRowStride = planes[2].rowStride
        val vPixelStride = planes[2].pixelStride

        var pos = 0
        for (row in 0 until height) {
            val rowOff = row * yRowStride
            if (yPixelStride == 1) {
                yBuf.position(rowOff)
                yBuf.get(nv21, pos, width)
                pos += width
            } else {
                for (col in 0 until width) {
                    nv21[pos++] = yBuf.get(rowOff + col * yPixelStride)
                }
            }
        }

        val chromaH = height / 2
        val chromaW = width / 2
        for (row in 0 until chromaH) {
            val vRowOff = row * vRowStride
            val uRowOff = row * uRowStride
            for (col in 0 until chromaW) {
                nv21[pos++] = vBuf.get(vRowOff + col * vPixelStride)
                nv21[pos++] = uBuf.get(uRowOff + col * uPixelStride)
            }
        }

        val out = ByteArrayOutputStream(64 * 1024)
        val ok = YuvImage(nv21, ImageFormat.NV21, width, height, null)
            .compressToJpeg(Rect(0, 0, width, height), quality, out)
        return if (ok) out.toByteArray() else null
    }

    companion object {
        private const val TAG = "RtspFrameGrabber"
        private val START_CODE = byteArrayOf(0, 0, 0, 1)
    }
}
