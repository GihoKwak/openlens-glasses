// SPDX-License-Identifier: Apache-2.0
package io.hyeok.openlens.core.session

/** What the host should do about the glasses microphone right now. */
enum class MicAction {
    NONE,

    /** Send the continuous-voice start command again. */
    RESEND,

    /** Close the microphone first, then start it again. */
    CYCLE,

    /** Every restart failed: tell the user instead of pretending to listen. */
    GIVE_UP,
}

/**
 * Decides when a glasses microphone that should be streaming has silently stopped.
 *
 * Only audio frames count as proof. The glasses stream constant-bitrate Opus even in silence, while
 * a start command can be acknowledged (and heartbeats keep being answered) without any audio.
 */
class MicStreamWatchdog(
    private val stallMs: Long = 4_000L,
    private val blockedRetryMs: Long = 10_000L,
) {
    private var expectedSinceMs: Long? = null
    private var attempts = 0

    /**
     * @param micExpected false while the camera, RTSP or a media transfer legitimately owns the glasses.
     * @param blocked the last start was refused because the glasses are busy with something else (e.g.
     *   recording a video). That is not a fault: keep asking slowly and never give up because of it.
     */
    fun check(nowMs: Long, micExpected: Boolean, lastFrameMs: Long, lastStartMs: Long, blocked: Boolean = false): MicAction {
        if (!micExpected) {
            expectedSinceMs = null
            attempts = 0
            return MicAction.NONE
        }
        val since = expectedSinceMs ?: nowMs.also { expectedSinceMs = it }
        if (nowMs - lastFrameMs < stallMs) {
            attempts = 0
            return MicAction.NONE
        }
        val quietMs = nowMs - maxOf(lastFrameMs, lastStartMs, since)
        if (blocked) {
            attempts = 0
            return if (quietMs >= blockedRetryMs) MicAction.RESEND else MicAction.NONE
        }
        if (quietMs < stallMs) return MicAction.NONE
        return when (attempts++) {
            0 -> MicAction.RESEND
            1 -> MicAction.CYCLE
            else -> MicAction.GIVE_UP
        }
    }
}
