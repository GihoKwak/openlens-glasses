// SPDX-License-Identifier: Apache-2.0
package io.hyeok.openlens.core.auth

import io.hyeok.openlens.core.Base64Codec
import io.hyeok.openlens.core.protocol.BleFrame
import io.hyeok.openlens.core.protocol.Cmd
import io.hyeok.openlens.core.protocol.GlassesCommands
import io.hyeok.openlens.core.protocol.GlassesEvent
import io.hyeok.openlens.core.protocol.GlassesEvents
import io.hyeok.openlens.core.putU32le
import io.hyeok.openlens.core.u32le
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull

/** Ticket clock: seconds since 2000-01-01T00:00:00 at UTC+8 (docs/protocol.md §5). */
object DeviceEpoch {
    const val UNIX_OFFSET_SECONDS: Long = 946_656_000L
    const val TZ_OFFSET_SECONDS: Int = 8 * 3600

    fun fromUnix(unixSeconds: Long): Long = unixSeconds - UNIX_OFFSET_SECONDS
    fun toUnix(deviceSeconds: Long): Long = deviceSeconds + UNIX_OFFSET_SECONDS
}

/** Credential submitted via `0x72 [02, mode, lenLE16, data]`. */
sealed interface AuthTicket {
    val mode: Int
    fun submitData(): ByteArray
}

/** Mode 2 offline ticket: `issued(u32 LE) + expires(u32 LE) + signature(256B)` = 264B. */
class OfflineTicket(val issued: Long, val expires: Long, signature: ByteArray) : AuthTicket {
    val signature: ByteArray = signature.copyOf()

    init {
        require(issued in 0..U32_MAX && expires in 0..U32_MAX) { "issued/expires must be u32" }
        require(signature.size == SIGNATURE_SIZE) { "signature must be $SIGNATURE_SIZE bytes, got ${signature.size}" }
    }

    override val mode: Int get() = MODE

    override fun submitData(): ByteArray = ByteArray(ENCODED_SIZE).also {
        it.putU32le(0, issued)
        it.putU32le(4, expires)
        signature.copyInto(it, 8)
    }

    fun isValidAt(unixSeconds: Long): Boolean = DeviceEpoch.fromUnix(unixSeconds) in issued..expires

    override fun toString(): String = "OfflineTicket(issued=$issued, expires=$expires, signature=<${signature.size}B>)"

    companion object {
        const val MODE = 2
        const val SIGNATURE_SIZE = 256
        const val ENCODED_SIZE = 264
        private const val U32_MAX = 0xFFFF_FFFFL

        fun decode(bytes: ByteArray): OfflineTicket {
            require(bytes.size == ENCODED_SIZE) { "offline ticket must be $ENCODED_SIZE bytes, got ${bytes.size}" }
            return OfflineTicket(bytes.u32le(0), bytes.u32le(4), bytes.copyOfRange(8, ENCODED_SIZE))
        }
    }
}

/** Opaque credential produced by an injected (e.g. partner SDK) provider. */
class OnlineAuth(override val mode: Int, data: ByteArray) : AuthTicket {
    private val data = data.copyOf()

    init {
        require(mode in 0..0xFF) { "mode must be a byte" }
    }

    override fun submitData(): ByteArray = data.copyOf()
    override fun toString(): String = "OnlineAuth(mode=$mode, data=<${data.size}B>)"
}

class TicketRequest(val challenge: ByteArray?, val challengeStatus: Int?, val unixSeconds: Long) {
    val deviceSeconds: Long get() = DeviceEpoch.fromUnix(unixSeconds)
}

/** Boundary for user-supplied credentials. The core never ships or derives tickets. */
interface TicketProvider {
    /** Returns a ticket, or null if none is available. */
    suspend fun provide(request: TicketRequest): AuthTicket?
}

/**
 * Optional ServiceLoader SPI allowing an external local module to supply a [TicketProvider]
 * without coupling any external endpoints into the open-source core.
 */
interface TicketProviderFactory {
    fun create(
        deviceMac: String,
        cachedTicketJson: String?,
        onSaveCache: (String) -> Unit,
    ): TicketProvider?
}

/**
 * Serves a user-provided ticket. Accepted formats:
 * - Base64 of the 264-byte Mode 2 blob
 * - `{"mode":2,"issued":u32,"expires":u32,"signature":"<b64 256B>"}`
 * - `{"mode":2,"ticket":"<b64 264B>"}` or `{"mode":N,"data":"<b64>"}` (opaque)
 */
class ManualTicketProvider(val ticket: AuthTicket) : TicketProvider {
    override suspend fun provide(request: TicketRequest): AuthTicket = ticket

    companion object {
        fun from(text: String): ManualTicketProvider = ManualTicketProvider(parseTicket(text))
        fun fromJson(json: String): ManualTicketProvider = ManualTicketProvider(parseJson(json))
        fun fromBase64(base64: String): ManualTicketProvider =
            ManualTicketProvider(OfflineTicket.decode(Base64Codec.decode(base64)))

        fun parseTicket(text: String): AuthTicket {
            val t = text.trim()
            return if (t.startsWith("{")) parseJson(t) else OfflineTicket.decode(Base64Codec.decode(t))
        }

        fun parseJson(json: String): AuthTicket {
            val o = Json.parseToJsonElement(json).jsonObject
            val mode = o.prim("mode")?.intOrNull ?: OfflineTicket.MODE
            (o.str("ticket") ?: o.str("data"))?.let { blob ->
                val bytes = Base64Codec.decode(blob)
                return if (mode == OfflineTicket.MODE) OfflineTicket.decode(bytes) else OnlineAuth(mode, bytes)
            }
            require(mode == OfflineTicket.MODE) { "mode $mode requires a 'data' field" }
            val issued = o.prim("issued")?.longOrNull ?: throw IllegalArgumentException("missing 'issued'")
            val expires = o.prim("expires")?.longOrNull ?: throw IllegalArgumentException("missing 'expires'")
            val signature = o.str("signature") ?: throw IllegalArgumentException("missing 'signature'")
            return OfflineTicket(issued, expires, Base64Codec.decode(signature))
        }

        private fun JsonObject.prim(key: String): JsonPrimitive? = this[key] as? JsonPrimitive
        private fun JsonObject.str(key: String): String? = prim(key)?.takeIf { it.isString }?.content
    }
}

enum class AuthStepKind { SYNC_AUTH_CLOCK, REQUEST_CHALLENGE, SUBMIT_TICKET, RESTORE_LOCAL_CLOCK }

data class AuthStep(val kind: AuthStepKind, val frame: BleFrame, val expectCmd: Int)

sealed interface AuthOutcome {
    data object Passed : AuthOutcome
    data object Rejected : AuthOutcome
    data object NoTicket : AuthOutcome
    data class Expired(val ticket: OfflineTicket) : AuthOutcome
    data class Timeout(val step: AuthStepKind) : AuthOutcome
    data class ProtocolError(val step: AuthStepKind, val detail: String) : AuthOutcome
}

/** Request/response transport used by [AuthHandshakePlanner.execute]; returns null on timeout. */
interface AuthLink {
    suspend fun exchange(frame: BleFrame, expectCmd: Int): BleFrame?
}

/**
 * Plans the gate-unlock sequence: `0x40` clock → UTC+8 (tz 0x11), `0x72` challenge, `0x72` Mode-N submit,
 * then `0x40` restore to the local zone. Gate stays open across BLE reconnects until power cycle.
 */
class AuthHandshakePlanner(
    val language: Int,
    val localOffsetSeconds: Int,
    val restoreLocalTime: Boolean = true,
) {
    fun syncAuthClock(unixSeconds: Long) = AuthStep(
        AuthStepKind.SYNC_AUTH_CLOCK,
        GlassesCommands.timeSyncAt(unixSeconds, DeviceEpoch.TZ_OFFSET_SECONDS, language),
        Cmd.TIME_SYNC,
    )

    fun requestChallenge() = AuthStep(AuthStepKind.REQUEST_CHALLENGE, GlassesCommands.authChallengeRequest(), Cmd.AUTH)

    fun submit(ticket: AuthTicket) =
        AuthStep(AuthStepKind.SUBMIT_TICKET, GlassesCommands.authSubmit(ticket.mode, ticket.submitData()), Cmd.AUTH)

    fun restoreLocalClock(unixSeconds: Long): AuthStep? = if (!restoreLocalTime) null else AuthStep(
        AuthStepKind.RESTORE_LOCAL_CLOCK,
        GlassesCommands.timeSyncAt(unixSeconds, localOffsetSeconds, language),
        Cmd.TIME_SYNC,
    )

    /** Static plan for a pre-loaded ticket (challenge is still requested to arm the gate). */
    fun plan(unixSeconds: Long, ticket: AuthTicket): List<AuthStep> =
        listOfNotNull(syncAuthClock(unixSeconds), requestChallenge(), submit(ticket), restoreLocalClock(unixSeconds))

    /** Runs the handshake. The local clock is restored whenever the UTC+8 sync was acknowledged. */
    suspend fun execute(link: AuthLink, provider: TicketProvider, nowUnix: () -> Long): AuthOutcome {
        link.exchange(syncAuthClock(nowUnix()).frame, Cmd.TIME_SYNC) ?: return AuthOutcome.Timeout(AuthStepKind.SYNC_AUTH_CLOCK)
        val outcome: AuthOutcome = run {
            val challengeFrame = link.exchange(requestChallenge().frame, Cmd.AUTH)
                ?: return@run AuthOutcome.Timeout(AuthStepKind.REQUEST_CHALLENGE)
            val challenge = GlassesEvents.parse(challengeFrame) as? GlassesEvent.AuthChallenge
                ?: return@run AuthOutcome.ProtocolError(AuthStepKind.REQUEST_CHALLENGE, "unexpected $challengeFrame")
            val ticket = provider.provide(TicketRequest(challenge.challenge, challenge.status, nowUnix()))
                ?: return@run AuthOutcome.NoTicket
            if (ticket is OfflineTicket && !ticket.isValidAt(nowUnix())) return@run AuthOutcome.Expired(ticket)
            val resultFrame = link.exchange(submit(ticket).frame, Cmd.AUTH)
                ?: return@run AuthOutcome.Timeout(AuthStepKind.SUBMIT_TICKET)
            when (val result = GlassesEvents.parse(resultFrame)) {
                is GlassesEvent.AuthResult -> if (result.passed) AuthOutcome.Passed else AuthOutcome.Rejected
                else -> AuthOutcome.ProtocolError(AuthStepKind.SUBMIT_TICKET, "unexpected $resultFrame")
            }
        }
        restoreLocalClock(nowUnix())?.let { link.exchange(it.frame, it.expectCmd) }
        return outcome
    }
}
