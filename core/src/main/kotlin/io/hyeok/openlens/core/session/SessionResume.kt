// SPDX-License-Identifier: Apache-2.0
package io.hyeok.openlens.core.session

/**
 * Decides whether a conversation that ended because the glasses link stalled is picked up again
 * once the link is back.
 *
 * It is not when the reconnect took too long (the microphone must not open by itself long after the
 * user gave up), nor when the previous resume stalled again before a single turn was exchanged
 * (that would open a new realtime session on every stall).
 */
class SessionResume(private val maxGapMs: Long = 30_000L) {
    data class Plan(val sessionId: String, val trigger: TriggerInput)

    private var pending: Plan? = null
    private var stalledAtMs = 0L
    private var resumedWithoutTurn = false

    @get:Synchronized
    val isPending: Boolean get() = pending != null

    /** Call before the stalled session is torn down. */
    @Synchronized
    fun capture(state: SessionState, sessionId: String, nowMs: Long) {
        stalledAtMs = nowMs
        pending = when {
            sessionId.isBlank() || resumedWithoutTurn -> null
            state == SessionState.Idle -> null
            state == SessionState.Translating -> Plan(sessionId, TriggerInput.ResumeTranslate)
            // Live vision comes back as a voice conversation: the camera is only switched on by the user.
            else -> Plan(sessionId, TriggerInput.ResumeVoice)
        }
    }

    /** The captured conversation, at most once; null when it should stay ended. */
    @Synchronized
    fun take(nowMs: Long): Plan? {
        val plan = pending ?: return null
        pending = null
        if (nowMs - stalledAtMs > maxGapMs) return null
        resumedWithoutTurn = true
        return plan
    }

    /** A turn was exchanged, so the conversation really works again. */
    @Synchronized
    fun onTurn() {
        resumedWithoutTurn = false
    }

    @Synchronized
    fun clear() {
        pending = null
    }
}
