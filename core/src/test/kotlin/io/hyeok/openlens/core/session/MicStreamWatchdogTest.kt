// SPDX-License-Identifier: Apache-2.0
package io.hyeok.openlens.core.session

import io.hyeok.openlens.core.session.MicAction.CYCLE
import io.hyeok.openlens.core.session.MicAction.GIVE_UP
import io.hyeok.openlens.core.session.MicAction.NONE
import io.hyeok.openlens.core.session.MicAction.RESEND
import kotlin.test.assertEquals
import org.junit.jupiter.api.Test

class MicStreamWatchdogTest {
    private val dog = MicStreamWatchdog(stallMs = 4_000, blockedRetryMs = 10_000)

    @Test
    fun `flowing audio never triggers a restart`() {
        for (now in 0L..60_000L step 2_000L) assertEquals(NONE, dog.check(now, true, lastFrameMs = now - 20, lastStartMs = 0))
    }

    @Test
    fun `an acknowledged start without audio escalates and then gives up`() {
        // The host stamps lastStart on every restart it sends; no frame ever follows.
        assertEquals(NONE, dog.check(10_000, true, lastFrameMs = 9_990, lastStartMs = 0))
        assertEquals(NONE, dog.check(12_000, true, lastFrameMs = 9_990, lastStartMs = 0))
        assertEquals(RESEND, dog.check(14_000, true, lastFrameMs = 9_990, lastStartMs = 0))
        assertEquals(NONE, dog.check(16_000, true, lastFrameMs = 9_990, lastStartMs = 14_000))
        assertEquals(CYCLE, dog.check(18_000, true, lastFrameMs = 9_990, lastStartMs = 14_000))
        assertEquals(NONE, dog.check(20_000, true, lastFrameMs = 9_990, lastStartMs = 18_000))
        assertEquals(GIVE_UP, dog.check(22_000, true, lastFrameMs = 9_990, lastStartMs = 18_000))
    }

    @Test
    fun `returning audio resets the escalation`() {
        dog.check(10_000, true, lastFrameMs = 9_990, lastStartMs = 0)
        assertEquals(RESEND, dog.check(14_000, true, lastFrameMs = 9_990, lastStartMs = 0))
        assertEquals(NONE, dog.check(16_000, true, lastFrameMs = 15_990, lastStartMs = 14_000))
        assertEquals(RESEND, dog.check(20_000, true, lastFrameMs = 15_990, lastStartMs = 14_000))
    }

    @Test
    fun `a camera pause is not a stall and gets a full grace period afterwards`() {
        for (now in 10_000L..30_000L step 2_000L) assertEquals(NONE, dog.check(now, false, lastFrameMs = 9_990, lastStartMs = 0))
        assertEquals(NONE, dog.check(32_000, true, lastFrameMs = 9_990, lastStartMs = 0))
        assertEquals(NONE, dog.check(34_000, true, lastFrameMs = 9_990, lastStartMs = 0))
        assertEquals(RESEND, dog.check(36_000, true, lastFrameMs = 9_990, lastStartMs = 0))
    }

    @Test
    fun `glasses busy with a recording are asked slowly and never given up on`() {
        var lastStart = 0L
        val sent = mutableListOf<Long>()
        for (now in 10_000L..100_000L step 2_000L) {
            val action = dog.check(now, true, lastFrameMs = 5_000, lastStartMs = lastStart, blocked = true)
            if (action != NONE) {
                assertEquals(RESEND, action)
                sent += now
                lastStart = now
            }
        }
        assertEquals(listOf(20_000L, 30_000L, 40_000L, 50_000L, 60_000L, 70_000L, 80_000L, 90_000L, 100_000L), sent)
    }
}
