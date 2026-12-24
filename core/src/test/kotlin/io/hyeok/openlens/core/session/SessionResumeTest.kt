// SPDX-License-Identifier: Apache-2.0
package io.hyeok.openlens.core.session

import io.hyeok.openlens.core.session.SessionResume.Plan
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test

class SessionResumeTest {
    @Test
    fun `resumes in the mode the conversation had, with live vision as voice`() {
        val expected = mapOf(
            SessionState.Idle to null,
            SessionState.Listening to TriggerInput.ResumeVoice,
            SessionState.Speaking to TriggerInput.ResumeVoice,
            SessionState.LiveVision to TriggerInput.ResumeVoice,
            SessionState.Translating to TriggerInput.ResumeTranslate,
        )
        for (state in SessionState.entries) {
            val r = SessionResume()
            r.capture(state, "s1", 1_000)
            assertEquals(expected.getValue(state)?.let { Plan("s1", it) }, r.take(5_000), "$state")
        }
    }

    @Test
    fun `does not open the microphone long after the stall`() {
        val r = SessionResume(maxGapMs = 30_000)
        r.capture(SessionState.Listening, "s1", 1_000)
        assertNull(r.take(31_001))
        assertFalse(r.isPending)
        r.capture(SessionState.Listening, "s1", 1_000)
        assertEquals("s1", r.take(31_000)?.sessionId)
    }

    @Test
    fun `stops after one resume until a turn is exchanged`() {
        val r = SessionResume()
        r.capture(SessionState.Listening, "s1", 0)
        assertEquals("s1", r.take(1_000)?.sessionId)
        r.capture(SessionState.Listening, "s1", 40_000)
        assertFalse(r.isPending)
        assertNull(r.take(41_000))
        r.onTurn()
        r.capture(SessionState.Listening, "s1", 80_000)
        assertEquals("s1", r.take(81_000)?.sessionId)
    }

    @Test
    fun `a plan is used once and can be dropped`() {
        val r = SessionResume()
        r.capture(SessionState.Listening, "s1", 0)
        assertTrue(r.isPending)
        r.clear()
        assertNull(r.take(1))
        r.capture(SessionState.Listening, "s1", 0)
        r.take(1)
        assertNull(r.take(2))
        r.onTurn()
        r.capture(SessionState.Listening, "", 0)
        assertNull(r.take(1))
    }
}
