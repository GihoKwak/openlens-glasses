// SPDX-License-Identifier: Apache-2.0
package io.hyeok.openlens.core.auth

import io.hyeok.openlens.core.Base64Codec
import io.hyeok.openlens.core.bytesOf
import io.hyeok.openlens.core.toHex
import io.hyeok.openlens.core.protocol.BleFrame
import io.hyeok.openlens.core.protocol.Cmd
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test

class TicketProviderTest {
    private companion object {
        /** 2026-12-08 08:42:46 UTC = 16:42:46 UTC+8 = 17:42:46 KST. */
        const val NOW = 1_796_719_366L
        const val KST = 9 * 3600
        const val LANG = 0x0D
        const val ISSUED = 850_000_000L
        const val EXPIRES = 900_000_000L
        const val TIME_SYNC_KST = "bc401000b02f2612081742460d130100000000000000"
        val SIGNATURE = ByteArray(OfflineTicket.SIGNATURE_SIZE) { (it * 3).toByte() }
        val CHALLENGE = ByteArray(16) { (0xA0 + it).toByte() }
    }

    private fun ticket(issued: Long = ISSUED, expires: Long = EXPIRES) = OfflineTicket(issued, expires, SIGNATURE)

    @Test
    fun `offline ticket layout`() {
        val blob = ticket().submitData()
        assertEquals(OfflineTicket.ENCODED_SIZE, blob.size)
        assertEquals("80f8a932", blob.copyOfRange(0, 4).toHex())
        assertContentEquals(SIGNATURE, blob.copyOfRange(8, 264))
        val back = OfflineTicket.decode(blob)
        assertEquals(ISSUED, back.issued)
        assertEquals(EXPIRES, back.expires)
        assertFalse(Base64Codec.encode(SIGNATURE) in back.toString())
        assertFailsWith<IllegalArgumentException> { OfflineTicket(0, 1, ByteArray(10)) }
    }

    @Test
    fun `device epoch is 2000-01-01 UTC+8`() {
        assertEquals(946_656_000L, DeviceEpoch.toUnix(0))
        assertEquals(850_063_366L, DeviceEpoch.fromUnix(NOW))
        assertTrue(ticket().isValidAt(NOW))
        assertTrue(ticket().isValidAt(DeviceEpoch.toUnix(EXPIRES)))
        assertFalse(ticket().isValidAt(DeviceEpoch.toUnix(EXPIRES) + 1))
    }

    @Test
    fun `manual provider from base64`() = runTest {
        val b64 = Base64Codec.encode(ticket().submitData())
        val t = assertIs<OfflineTicket>(ManualTicketProvider.fromBase64(b64).provide(TicketRequest(null, null, NOW)))
        assertContentEquals(ticket().submitData(), t.submitData())
        val wrapped = b64.chunked(64).joinToString("\n", prefix = "  ", postfix = "\n")
        assertContentEquals(ticket().submitData(), ManualTicketProvider.parseTicket(wrapped).submitData())
    }

    @Test
    fun `manual provider from json variants`() {
        val fields = """{"mode":2,"issued":$ISSUED,"expires":$EXPIRES,"signature":"${Base64Codec.encode(SIGNATURE)}"}"""
        assertContentEquals(ticket().submitData(), ManualTicketProvider.fromJson(fields).ticket.submitData())

        val blob = """{"mode":2,"ticket":"${Base64Codec.encode(ticket().submitData())}"}"""
        assertIs<OfflineTicket>(ManualTicketProvider.from(blob).ticket)

        val online = assertIs<OnlineAuth>(ManualTicketProvider.from("""{"mode":5,"data":"AQID"}""").ticket)
        assertEquals(5, online.mode)
        assertContentEquals(bytesOf(1, 2, 3), online.submitData())

        assertFailsWith<IllegalArgumentException> { ManualTicketProvider.fromJson("""{"mode":2,"issued":1,"expires":2}""") }
        assertFailsWith<IllegalArgumentException> { ManualTicketProvider.fromJson("""{"mode":7}""") }
    }

    @Test
    fun `planner syncs UTC+8 then restores KST`() {
        val steps = AuthHandshakePlanner(LANG, KST).plan(NOW, ticket())
        assertEquals(AuthStepKind.entries, steps.map { it.kind })

        val sync = steps[0].frame
        assertEquals(Cmd.TIME_SYNC, sync.cmd)
        assertEquals("2612081642460d110100000000000000", sync.payload.toHex())

        assertEquals("0101", steps[1].frame.payload.toHex())

        val submit = steps[2].frame
        assertEquals(Cmd.AUTH, submit.cmd)
        assertEquals("02020801", submit.payload.copyOfRange(0, 4).toHex())
        assertContentEquals(ticket().submitData(), submit.payload.copyOfRange(4, submit.size))

        assertEquals(TIME_SYNC_KST, steps[3].frame.encode().toHex())
        assertEquals(3, AuthHandshakePlanner(LANG, KST, restoreLocalTime = false).plan(NOW, ticket()).size)
    }

    private class FakeLink(private val authResult: Int = 0x01, private val timeoutOn: Int? = null) : AuthLink {
        val sent = mutableListOf<BleFrame>()

        override suspend fun exchange(frame: BleFrame, expectCmd: Int): BleFrame? {
            sent += frame
            if (frame.cmd == timeoutOn) return null
            return when {
                frame.cmd == Cmd.TIME_SYNC -> BleFrame(Cmd.TIME_SYNC, bytesOf(0x00))
                frame[0] == 0x01 -> BleFrame(Cmd.AUTH, bytesOf(0x01, 0x00, 0x10, 0x00) + CHALLENGE)
                else -> BleFrame(Cmd.AUTH, bytesOf(0x02, authResult))
            }
        }
    }

    private class RecordingProvider(private val ticket: AuthTicket?) : TicketProvider {
        var request: TicketRequest? = null
        override suspend fun provide(request: TicketRequest): AuthTicket? = ticket.also { this.request = request }
    }

    @Test
    fun `execute passes and restores local clock`() = runTest {
        val link = FakeLink()
        val provider = RecordingProvider(ticket())
        assertEquals(AuthOutcome.Passed, AuthHandshakePlanner(LANG, KST).execute(link, provider) { NOW })
        assertEquals(4, link.sent.size)
        assertEquals(0x11, link.sent.first()[7])
        assertEquals(TIME_SYNC_KST, link.sent.last().encode().toHex())
        assertContentEquals(CHALLENGE, provider.request!!.challenge)
        assertEquals(0, provider.request!!.challengeStatus)
    }

    @Test
    fun `execute reports rejection, expiry, missing ticket and timeout`() = runTest {
        val planner = AuthHandshakePlanner(LANG, KST)

        val rejected = FakeLink(authResult = 0x00)
        assertEquals(AuthOutcome.Rejected, planner.execute(rejected, RecordingProvider(ticket())) { NOW })
        assertEquals(TIME_SYNC_KST, rejected.sent.last().encode().toHex())

        val expiredLink = FakeLink()
        val expired = planner.execute(expiredLink, RecordingProvider(ticket(expires = ISSUED + 1))) { NOW }
        assertIs<AuthOutcome.Expired>(expired)
        assertEquals(listOf(Cmd.TIME_SYNC, Cmd.AUTH, Cmd.TIME_SYNC), expiredLink.sent.map { it.cmd })

        assertEquals(AuthOutcome.NoTicket, planner.execute(FakeLink(), RecordingProvider(null)) { NOW })

        val dead = FakeLink(timeoutOn = Cmd.TIME_SYNC)
        assertEquals(AuthOutcome.Timeout(AuthStepKind.SYNC_AUTH_CLOCK), planner.execute(dead, RecordingProvider(ticket())) { NOW })
        assertEquals(1, dead.sent.size)
    }
}
