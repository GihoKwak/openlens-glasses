// SPDX-License-Identifier: Apache-2.0
package io.hyeok.openlens.core.session

import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test

@OptIn(ExperimentalCoroutinesApi::class)
class LinkRecoveryTest {
    private class FakeLink(private val afterConnect: LinkState = LinkState.READY) : LinkRecovery.Link {
        val log = mutableListOf<String>()
        var sessionJob: Job? = null
        override var state = LinkState.READY
        override var unlocked = true
        override suspend fun endSession() {
            log += "end"
            sessionJob?.cancel()
        }
        override fun disconnect() { log += "disconnect"; state = LinkState.DOWN }
        override fun connect() { log += "connect"; state = afterConnect }
        override suspend fun onRestored(unlocked: Boolean) { log += "restored($unlocked)" }
        override fun onFailed() { log += "failed" }
    }

    @Test
    fun `reconnects although ending the session cancels the job that noticed the stall`() = runTest {
        val link = FakeLink()
        val recovery = LinkRecovery(this, link)
        link.sessionJob = launch {
            recovery.start()
            awaitCancellation()
        }
        advanceUntilIdle()
        assertEquals(listOf("end", "disconnect", "connect", "restored(true)"), link.log)
        assertFalse(recovery.isRunning)
    }

    @Test
    fun `stays running while the link is down and ignores a second start`() = runTest {
        val link = FakeLink(afterConnect = LinkState.CONNECTING)
        val recovery = LinkRecovery(this, link)
        assertTrue(recovery.start())
        assertTrue(recovery.isRunning)
        advanceTimeBy(5_000)
        assertTrue(recovery.isRunning)
        assertFalse(recovery.start())
        link.state = LinkState.READY
        advanceUntilIdle()
        assertEquals(listOf("end", "disconnect", "connect", "restored(true)"), link.log)
    }

    @Test
    fun `reports failure once when the transport gives up or never gets ready`() = runTest {
        for (end in listOf(LinkState.DOWN, LinkState.CONNECTING)) {
            val link = FakeLink(afterConnect = end)
            val recovery = LinkRecovery(this, link)
            recovery.start()
            advanceUntilIdle()
            assertEquals(listOf("end", "disconnect", "connect", "failed"), link.log, "$end")
            assertFalse(recovery.isRunning)
        }
    }

    @Test
    fun `a reconnected but still locked link is restored as locked`() = runTest {
        val link = FakeLink().apply { unlocked = false }
        LinkRecovery(this, link).start()
        advanceUntilIdle()
        assertEquals("restored(false)", link.log.last())
    }

    @Test
    fun `cancelling stops it without a verdict and allows a new start`() = runTest {
        val link = FakeLink(afterConnect = LinkState.CONNECTING)
        val recovery = LinkRecovery(this, link)
        recovery.start()
        advanceTimeBy(1_000)
        recovery.cancel()
        runCurrent()
        assertFalse(recovery.isRunning)
        assertEquals(listOf("end", "disconnect", "connect"), link.log)
        link.state = LinkState.READY
        assertTrue(recovery.start())
        recovery.cancel()
    }
}
