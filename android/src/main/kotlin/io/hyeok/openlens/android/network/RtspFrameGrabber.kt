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
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.concurrent.thread
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Pure clean-room RTSP-over-TCP (RFC 2326) + RTP H.264/H.265 depacketizer (RFC 6184 / 7798)
 * feeding Android hardware [MediaCodec] to emit crisp native-resolution 1fps JPEG frames, plus an
 * optional AAC audio track (RFC 3640) decoded to 16 kHz mono PCM.
 *
 * Replaces ExoPlayer's RtspMediaSource because embedded camera servers often omit SDP `a=fmtp`
 * (`sprop-parameter-sets`) and deliver SPS/PPS in-band inside the RTP stream—which crashes
 * Media3's `RtspMediaTrack` with `IllegalArgumentException: missing attribute fmtp`.
 */
class RtspFrameGrabber(@Suppress("UNUSED_PARAMETER") context: Context) {

    @Volatile private var running = false
    @Volatile private var activeSocket: Socket? = null
    private var workerThread: Thread? = null

    @Volatile private var audioUdpSocket: DatagramSocket? = null
    private var audioUdpThread: Thread? = null
    @Volatile private var udpAudioPackets: Long = 0

    /** Decoded audio frames delivered since [start]; 0 means the stream has no usable audio track. */
    @Volatile var audioFramesDecoded: Int = 0
        private set

    /** Largest absolute 16-bit sample seen since [start]; stays near 0 for a silent/dummy track. */
    @Volatile var audioPeak: Int = 0
        private set

    /**
     * @param onAudioPcm16k when set and the stream carries an AAC (`MPEG4-GENERIC`) audio track, that
     * track is requested too and delivered as 16 kHz 16-bit LE mono PCM (the camera's own microphone).
     */
    fun start(
        rtspUrl: String,
        network: Network?,
        intervalMs: Long = 1_000L,
        jpegQuality: Int = 92,
        onFrame: (ByteArray) -> Unit,
        onError: (String) -> Unit,
        onAudioPcm16k: ((ByteArray) -> Unit)? = null,
    ) {
        stop()
        audioFramesDecoded = 0
        udpAudioPackets = 0
        audioPeak = 0
        running = true
        workerThread = thread(name = "RtspGrabber", isDaemon = true) {
            runRtspSession(rtspUrl, network, intervalMs, jpegQuality, onFrame, onError, onAudioPcm16k)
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
        onAudioPcm16k: ((ByteArray) -> Unit)?,
    ) {
        val uri = Uri.parse(rtspUrl)
        val host = uri.host ?: run {
            onError("Invalid RTSP URL: $rtspUrl")
            return
        }
        val port = if (uri.port > 0) uri.port else 554

        var socket: Socket? = null
        var decoder: MediaCodec? = null
        var audioDecoder: AacRtpDecoder? = null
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

            // 3. SETUP. Video is RTP-over-TCP interleaved on channel 0-1. The optional AAC audio track
            // (camera microphone) goes on channel 2-3, or over UDP in the debug transport experiment.
            val audioMode = debugAudioTransport
            var sessionId = ""
            var cseq = 3
            var videoChannel = 0
            var audioChannel = -1
            val audioSdp = if (onAudioPcm16k != null) parseAudioSdp(rtspUrl, desc.headers["content-base"], desc.body) else null

            fun setupVideo() {
                sendRtspRequest(
                    output,
                    buildString {
                        append("SETUP ${sdp.controlUrl} RTSP/1.0\r\n")
                        append("CSeq: ${cseq++}\r\n")
                        append("Transport: RTP/AVP/TCP;unicast;interleaved=0-1\r\n")
                        if (sessionId.isNotEmpty()) append("Session: $sessionId\r\n")
                        append("User-Agent: OpenLens/1.0\r\n\r\n")
                    }
                )
                val setup = readRtspResponse(input)
                if (setup.statusCode != 200) {
                    throw IllegalStateException("RTSP SETUP failed: ${setup.statusLine}")
                }
                if (sessionId.isEmpty()) sessionId = setup.headers["session"]?.substringBefore(';')?.trim().orEmpty()
                videoChannel = interleavedChannel(setup.headers["transport"]) ?: 0
            }

            fun setupAudio() {
                val track = audioSdp ?: return
                val onPcm = onAudioPcm16k ?: return
                Log.i(TAG, "Parsed audio track: enc=${track.encoding} rate=${track.sampleRate} ch=${track.channels} pt=${track.payloadType} control=${track.controlUrl} config=${track.config?.size}")
                if (!track.encoding.equals("MPEG4-GENERIC", ignoreCase = true)) {
                    Log.w(TAG, "Unsupported RTSP audio encoding ${track.encoding} — continuing video-only")
                    return
                }
                var udp: DatagramSocket? = null
                try {
                    val transport = if (audioMode == AUDIO_UDP) {
                        val sock = DatagramSocket(0)
                        udp = sock
                        network?.bindSocket(sock)
                        sock.soTimeout = 0
                        "RTP/AVP;unicast;client_port=${sock.localPort}-${sock.localPort + 1}"
                    } else {
                        "RTP/AVP/TCP;unicast;interleaved=2-3"
                    }
                    sendRtspRequest(
                        output,
                        buildString {
                            append("SETUP ${track.controlUrl} RTSP/1.0\r\n")
                            append("CSeq: ${cseq++}\r\n")
                            append("Transport: $transport\r\n")
                            if (sessionId.isNotEmpty()) append("Session: $sessionId\r\n")
                            append("User-Agent: OpenLens/1.0\r\n\r\n")
                        }
                    )
                    val audioSetup = readRtspResponse(input)
                    if (audioSetup.statusCode != 200) {
                        Log.w(TAG, "RTSP audio SETUP refused (${audioSetup.statusLine}, mode=$audioMode) — continuing video-only")
                        udp?.close()
                        return
                    }
                    if (sessionId.isEmpty()) sessionId = audioSetup.headers["session"]?.substringBefore(';')?.trim().orEmpty()
                    val dec = AacRtpDecoder(track, onPcm)
                    audioDecoder = dec
                    val sock = udp
                    if (sock != null) {
                        audioUdpSocket = sock
                        audioUdpThread = startUdpAudioReader(sock, dec)
                        udp = null
                        Log.i(TAG, "RTSP audio SETUP 200 OK (UDP port ${sock.localPort}, server transport=${audioSetup.headers["transport"]})")
                    } else {
                        audioChannel = interleavedChannel(audioSetup.headers["transport"]) ?: 2
                        Log.i(TAG, "RTSP audio SETUP 200 OK (interleaved channel $audioChannel, mode=$audioMode, server transport=${audioSetup.headers["transport"]})")
                    }
                } catch (e: java.net.SocketException) {
                    udp?.close()
                    throw e
                }
            }

            if (audioMode == AUDIO_TCP_AUDIO_FIRST) {
                setupAudio()
                setupVideo()
            } else {
                setupVideo()
                setupAudio()
            }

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
            val channelPackets = LongArray(8)
            val channelBytes = LongArray(8)
            var lastChannelLogMs = System.currentTimeMillis()
            var audioHeadLogged = 0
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

                // Per-channel traffic summary: shows at a glance whether the audio track carries data.
                if (channel in channelPackets.indices) {
                    channelPackets[channel]++
                    channelBytes[channel] += pktLen
                }
                val nowMs = System.currentTimeMillis()
                if (nowMs - lastChannelLogMs >= 5_000L) {
                    lastChannelLogMs = nowMs
                    Log.i(
                        TAG,
                        "RTSP interleaved traffic (pkts/bytes): " +
                            channelPackets.indices.filter { channelPackets[it] > 0 }
                                .joinToString { "ch$it=${channelPackets[it]}/${channelBytes[it]}" } +
                            " udpAudio=$udpAudioPackets audioDecoded=$audioFramesDecoded"
                    )
                }

                // RTP only: video and (when set up) audio. RTCP on the odd channels is ignored.
                if (pktLen < 12 || (channel != videoChannel && channel != audioChannel)) continue
                if (channel == audioChannel && audioHeadLogged < 3) {
                    audioHeadLogged++
                    Log.i(TAG, "RTSP audio RTP #$audioHeadLogged len=$pktLen head=" +
                        (0 until minOf(pktLen, 28)).joinToString("") { "%02x".format(rtpBuf[it]) })
                }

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

                if (channel == audioChannel) {
                    val dec = audioDecoder ?: continue
                    try {
                        dec.onRtpPayload(rtpBuf, off, end)
                    } catch (e: Exception) {
                        // Audio must never take the video stream down with it.
                        Log.w(TAG, "RTSP audio decode failed — audio track disabled: ${e.message}")
                        dec.release()
                        audioDecoder = null
                    }
                    continue
                }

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
            // The UDP reader owns the audio decoder while it runs: stop it before releasing.
            runCatching { audioUdpSocket?.close() }
            audioUdpSocket = null
            runCatching { audioUdpThread?.join(500) }
            audioUdpThread = null
            runCatching { audioDecoder?.release() }
            runCatching { socket?.close() }
            if (activeSocket === socket) activeSocket = null
        }
    }

    /**
     * Debug transport experiment: receives the audio track as plain RTP over UDP on its own thread.
     * The decoder is only ever fed from this thread, so it needs no locking.
     */
    private fun startUdpAudioReader(sock: DatagramSocket, dec: AacRtpDecoder): Thread =
        thread(name = "RtspAudioUdp", isDaemon = true) {
            val buf = ByteArray(4_096)
            val packet = DatagramPacket(buf, buf.size)
            try {
                while (running && !sock.isClosed) {
                    packet.setData(buf, 0, buf.size)
                    sock.receive(packet)
                    val len = packet.length
                    udpAudioPackets++
                    if (udpAudioPackets <= 3) {
                        Log.i(TAG, "RTSP audio UDP #$udpAudioPackets len=$len head=" +
                            (0 until minOf(len, 28)).joinToString("") { "%02x".format(buf[it]) })
                    }
                    if (len < 12) continue
                    val b0 = buf[0].toInt() and 0xFF
                    var off = 12 + (b0 and 0x0F) * 4
                    if ((b0 and 0x10) != 0 && off + 4 <= len) {
                        val extWords = ((buf[off + 2].toInt() and 0xFF) shl 8) or (buf[off + 3].toInt() and 0xFF)
                        off += 4 + extWords * 4
                    }
                    var end = len
                    if ((b0 and 0x20) != 0 && end > off) {
                        val padLen = buf[end - 1].toInt() and 0xFF
                        if (padLen in 1..(end - off)) end -= padLen
                    }
                    if (off < end) dec.onRtpPayload(buf, off, end)
                }
            } catch (e: Exception) {
                if (running && !sock.isClosed) Log.w(TAG, "RTSP audio UDP reader stopped: ${e.message}")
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

    private class AudioSdpInfo(
        val encoding: String,
        val payloadType: Int,
        val sampleRate: Int,
        val channels: Int,
        val controlUrl: String,
        val sizeLength: Int,
        val indexLength: Int,
        /** AudioSpecificConfig from `fmtp config=`, when the server provides one. */
        val config: ByteArray?,
    )

    /**
     * RFC 3640 (`mode=AAC-hbr`) depacketizer + [MediaCodec] AAC decoder + resampler to 16 kHz mono.
     * Driven from the RTSP reader thread only.
     */
    private inner class AacRtpDecoder(
        private val sdp: AudioSdpInfo,
        private val onPcm16k: (ByteArray) -> Unit,
    ) {
        private val codec: MediaCodec
        private val info = MediaCodec.BufferInfo()
        private val resampler = LinearResampler(OUT_RATE)
        private var outRate = sdp.sampleRate
        private var outChannels = sdp.channels
        private var queuedFrames = 0L
        private val fragment = ByteArrayOutputStream(2_048)
        private var fragmentExpected = 0
        private var statFrames = 0
        private var statSumSquares = 0.0
        private var statSamples = 0L
        private var statPeak = 0
        private var lastStatMs = System.currentTimeMillis()

        init {
            val asc = sdp.config ?: buildAacLcConfig(sdp.sampleRate, sdp.channels)
            val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, sdp.sampleRate, sdp.channels).apply {
                setByteBuffer("csd-0", ByteBuffer.wrap(asc))
                setInteger(MediaFormat.KEY_IS_ADTS, 0)
            }
            codec = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_AUDIO_AAC).also {
                it.configure(format, null, null, 0)
                it.start()
            }
            Log.i(TAG, "Started AAC decoder: ${sdp.sampleRate}Hz ch=${sdp.channels} asc=${asc.joinToString("") { "%02x".format(it) }}")
        }

        fun onRtpPayload(buf: ByteArray, off: Int, end: Int) {
            if (end - off < 2) return
            val headersBits = ((buf[off].toInt() and 0xFF) shl 8) or (buf[off + 1].toInt() and 0xFF)
            val headerBits = sdp.sizeLength + sdp.indexLength
            if (headerBits <= 0 || headersBits < headerBits) return
            val headersStart = off + 2
            var data = headersStart + (headersBits + 7) / 8
            if (data > end) return
            val count = headersBits / headerBits
            for (i in 0 until count) {
                val size = readBits(buf, headersStart, i * headerBits, sdp.sizeLength)
                if (size <= 0) continue
                val available = end - data
                if (count == 1 && (size > available || fragment.size() > 0)) {
                    // One access unit split across several RTP packets; each repeats the full AU size.
                    if (fragment.size() == 0) fragmentExpected = size
                    fragment.write(buf, data, available)
                    if (fragment.size() >= fragmentExpected) {
                        val whole = fragment.toByteArray()
                        fragment.reset()
                        decode(whole, 0, minOf(whole.size, fragmentExpected))
                    }
                    return
                }
                if (size > available) return
                decode(buf, data, size)
                data += size
            }
        }

        private fun decode(frame: ByteArray, off: Int, len: Int) {
            val inIdx = codec.dequeueInputBuffer(5_000)
            if (inIdx >= 0) {
                val inBuf = codec.getInputBuffer(inIdx)
                if (inBuf != null && len <= inBuf.capacity()) {
                    inBuf.clear()
                    inBuf.put(frame, off, len)
                    val ptsUs = queuedFrames * 1024L * 1_000_000L / sdp.sampleRate
                    queuedFrames++
                    codec.queueInputBuffer(inIdx, 0, len, ptsUs, 0)
                } else {
                    codec.queueInputBuffer(inIdx, 0, 0, 0, 0)
                }
            }
            while (running) {
                val outIdx = codec.dequeueOutputBuffer(info, 0)
                when {
                    outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val of = codec.outputFormat
                        outRate = of.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                        outChannels = of.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                        Log.i(TAG, "RTSP audio decoded format: ${outRate}Hz ch=$outChannels -> ${OUT_RATE}Hz mono")
                    }
                    outIdx >= 0 -> {
                        val outBuf = codec.getOutputBuffer(outIdx)
                        if (outBuf != null && info.size > 0) {
                            outBuf.position(info.offset)
                            outBuf.limit(info.offset + info.size)
                            val shorts = outBuf.order(ByteOrder.nativeOrder()).asShortBuffer()
                            val interleaved = ShortArray(shorts.remaining())
                            shorts.get(interleaved)
                            emit(interleaved)
                        }
                        codec.releaseOutputBuffer(outIdx, false)
                    }
                    else -> break
                }
            }
        }

        private fun emit(interleaved: ShortArray) {
            val ch = outChannels.coerceAtLeast(1)
            val mono = if (ch == 1) interleaved else ShortArray(interleaved.size / ch) { i ->
                var sum = 0
                for (c in 0 until ch) sum += interleaved[i * ch + c]
                (sum / ch).toShort()
            }
            val resampled = resampler.process(mono, outRate)
            if (resampled.isEmpty()) return
            val bytes = ByteArray(resampled.size * 2)
            var peak = statPeak
            for (i in resampled.indices) {
                val s = resampled[i].toInt()
                bytes[i * 2] = s.toByte()
                bytes[i * 2 + 1] = (s shr 8).toByte()
                val a = abs(s)
                if (a > peak) peak = a
                statSumSquares += s.toDouble() * s
            }
            statPeak = peak
            statSamples += resampled.size
            statFrames++
            if (peak > audioPeak) audioPeak = peak
            audioFramesDecoded++
            val now = System.currentTimeMillis()
            if (audioFramesDecoded == 1 || now - lastStatMs >= 5_000L) {
                val rms = if (statSamples > 0) sqrt(statSumSquares / statSamples) else 0.0
                Log.i(
                    TAG,
                    "RTSP audio: frames=$statFrames rms=%.1f dBFS peak=%.1f dBFS (total=$audioFramesDecoded)"
                        .format(dbfs(rms), dbfs(statPeak.toDouble()))
                )
                statFrames = 0
                statSumSquares = 0.0
                statSamples = 0
                statPeak = 0
                lastStatMs = now
            }
            onPcm16k(bytes)
        }

        private fun dbfs(amplitude: Double): Double = if (amplitude < 1.0) -96.0 else 20.0 * log10(amplitude / 32768.0)

        fun release() {
            runCatching { codec.stop() }
            runCatching { codec.release() }
        }
    }

    /** Streaming linear-interpolation resampler; keeps phase and the last sample across calls. */
    private class LinearResampler(private val dstRate: Int) {
        private var prev: Short = 0
        private var pos = 0.0

        fun process(input: ShortArray, srcRate: Int): ShortArray {
            val n = input.size
            if (n == 0) return input
            if (srcRate == dstRate) return input
            val step = srcRate.toDouble() / dstRate
            val out = ShortArray(((n - 1 - pos) / step).toInt() + 2)
            var o = 0
            var p = pos
            while (p < n - 1 && o < out.size) {
                val i = floor(p).toInt()
                val a = if (i < 0) prev.toInt() else input[i].toInt()
                val b = input[i + 1].toInt()
                out[o++] = (a + (b - a) * (p - i)).roundToInt().toShort()
                p += step
            }
            prev = input[n - 1]
            pos = p - n
            return if (o == out.size) out else out.copyOf(o)
        }
    }

    private fun readBits(buf: ByteArray, byteOffset: Int, bitOffset: Int, count: Int): Int {
        var value = 0
        for (i in 0 until count) {
            val bit = bitOffset + i
            val b = buf[byteOffset + bit / 8].toInt() and 0xFF
            value = (value shl 1) or ((b shr (7 - bit % 8)) and 1)
        }
        return value
    }

    /** 2-byte AudioSpecificConfig for AAC-LC (object type 2) when the SDP carries no `config=`. */
    private fun buildAacLcConfig(sampleRate: Int, channels: Int): ByteArray {
        val idx = AAC_SAMPLE_RATES.indexOf(sampleRate).takeIf { it >= 0 }
            ?: throw IllegalArgumentException("Unsupported AAC sample rate $sampleRate")
        return byteArrayOf(
            ((2 shl 3) or (idx shr 1)).toByte(),
            (((idx and 1) shl 7) or (channels shl 3)).toByte(),
        )
    }

    private fun interleavedChannel(transport: String?): Int? =
        transport?.let { Regex("interleaved=(\\d+)").find(it)?.groupValues?.getOrNull(1)?.toIntOrNull() }

    private fun parseAudioSdp(rtspUrl: String, contentBase: String?, sdp: String): AudioSdpInfo? {
        var inAudio = false
        var found = false
        var encoding = ""
        var pt = -1
        var rate = 0
        var channels = 1
        var control = ""
        var sizeLength = 13
        var indexLength = 3
        var config: ByteArray? = null

        for (rawLine in sdp.lineSequence()) {
            val line = rawLine.trim()
            if (line.startsWith("m=")) {
                if (found) break
                inAudio = line.startsWith("m=audio")
                if (inAudio) {
                    found = true
                    pt = line.split(' ').getOrNull(3)?.toIntOrNull() ?: -1
                }
                continue
            }
            if (!inAudio) continue
            when {
                line.startsWith("a=rtpmap:") -> {
                    val spec = line.removePrefix("a=rtpmap:").substringAfter(' ', "").split('/')
                    encoding = spec.getOrNull(0).orEmpty()
                    rate = spec.getOrNull(1)?.toIntOrNull() ?: 0
                    channels = spec.getOrNull(2)?.toIntOrNull() ?: 1
                }
                line.startsWith("a=control:") -> control = line.removePrefix("a=control:").trim()
                line.startsWith("a=fmtp:") -> {
                    Regex("sizelength=(\\d+)", RegexOption.IGNORE_CASE).find(line)?.groupValues?.get(1)?.toIntOrNull()?.let { sizeLength = it }
                    Regex("indexlength=(\\d+)", RegexOption.IGNORE_CASE).find(line)?.groupValues?.get(1)?.toIntOrNull()?.let { indexLength = it }
                    Regex("config=([0-9a-fA-F]+)").find(line)?.groupValues?.get(1)?.takeIf { it.length % 2 == 0 }?.let { hex ->
                        config = ByteArray(hex.length / 2) { i -> hex.substring(i * 2, i * 2 + 2).toInt(16).toByte() }
                    }
                }
            }
        }
        if (!found || control.isBlank() || rate <= 0) return null
        val base = (contentBase?.takeIf { it.isNotBlank() } ?: rtspUrl).trimEnd('/')
        val resolved = if (control.startsWith("rtsp://", ignoreCase = true)) control else "$base/${control.trimStart('/')}"
        return AudioSdpInfo(encoding, pt, rate, channels, resolved, sizeLength, indexLength, config)
    }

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
        const val AUDIO_TCP = "tcp"
        const val AUDIO_TCP_AUDIO_FIRST = "tcp_audio_first"
        const val AUDIO_UDP = "udp"

        /**
         * How the audio track is requested. [AUDIO_TCP] (interleaved after video) is the default; the
         * other two exist to find out whether a camera that accepts the audio SETUP but never sends
         * audio packets behaves differently with another SETUP order or transport.
         */
        @Volatile var debugAudioTransport: String = AUDIO_TCP

        private const val TAG = "RtspFrameGrabber"
        private val START_CODE = byteArrayOf(0, 0, 0, 1)
        private const val OUT_RATE = 16_000
        private val AAC_SAMPLE_RATES = listOf(96000, 88200, 64000, 48000, 44100, 32000, 24000, 22050, 16000, 12000, 11025, 8000, 7350)
    }
}
