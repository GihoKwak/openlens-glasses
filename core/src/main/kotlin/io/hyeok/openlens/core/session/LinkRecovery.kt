// SPDX-License-Identifier: Apache-2.0
package io.hyeok.openlens.core.session

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

enum class LinkState { DOWN, CONNECTING, READY }

/**
 * Drops a control link that stopped answering and opens it again.
 *
 * It runs in its own job: dropping the link ends the session, which cancels the session's jobs,
 * including the heartbeat loop that notices the stall. While [isRunning] is true the host must not
 * treat the disconnect as "glasses switched off".
 */
class LinkRecovery(
    private val scope: CoroutineScope,
    private val link: Link,
    private val settleMs: Long = 400L,
    /** The transport retries on its own (up to four attempts of 12 s) before it reports DOWN. */
    private val readyTimeoutMs: Long = 60_000L,
    private val unlockTimeoutMs: Long = 15_000L,
) {
    interface Link {
        val state: LinkState

        /** True once the glasses accept commands again after the reconnect. */
        val unlocked: Boolean

        suspend fun endSession()
        fun disconnect()
        fun connect()
        suspend fun onRestored(unlocked: Boolean)
        fun onFailed()
    }

    private val lock = Any()
    @Volatile private var job: Job? = null

    val isRunning: Boolean get() = job != null

    /** Returns false when a recovery is already running. */
    fun start(): Boolean {
        val started = synchronized(lock) {
            if (job != null) return false
            scope.launch(start = CoroutineStart.LAZY) { run() }.also { job = it }
        }
        started.start()
        return true
    }

    fun cancel() {
        synchronized(lock) { job.also { job = null } }?.cancel()
    }

    private suspend fun run() {
        val restored = try {
            link.endSession()
            link.disconnect()
            delay(settleMs)
            link.connect()
            withTimeoutOrNull(readyTimeoutMs) {
                while (link.state == LinkState.CONNECTING) delay(POLL_MS)
            }
            if (link.state == LinkState.READY) {
                withTimeoutOrNull(unlockTimeoutMs) { while (!link.unlocked) delay(POLL_MS) }
            }
            link.state == LinkState.READY
        } finally {
            finish()
        }
        if (restored) link.onRestored(link.unlocked) else link.onFailed()
    }

    private suspend fun finish() {
        val self = kotlin.coroutines.coroutineContext[Job]
        synchronized(lock) { if (job === self) job = null }
    }

    private companion object {
        const val POLL_MS = 100L
    }
}
