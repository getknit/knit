package app.getknit.knit.transfer

import app.getknit.knit.data.message.TransferPhase
import app.getknit.knit.mesh.protocol.TransferPayload
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

/** When an offer still stands, and what READY says: the two answers [TransferManager] takes from [LiveTransfer]. */
class LiveTransferTest {
    private fun transfer(
        outgoing: Boolean,
        phase: TransferPhase = TransferPhase.Offered,
    ) = LiveTransfer(
        TransferState(
            id = "t1",
            peerId = PEER,
            outgoing = outgoing,
            name = "photo.jpg",
            size = 10L,
            mime = "image/jpeg",
            phase = phase,
            expiresAt = EXPIRES_AT,
        ),
        offeredAt = 0L,
    )

    @Test
    fun anOfferStandsUntilTheInstantItExpires() {
        val ours = transfer(outgoing = true)
        assertTrue(ours.isOurOpenOffer(PEER, EXPIRES_AT - 1))
        assertFalse(ours.isOurOpenOffer(PEER, EXPIRES_AT))
        val theirs = transfer(outgoing = false)
        assertTrue(theirs.isOpenIncomingOffer(EXPIRES_AT - 1))
        assertFalse(theirs.isOpenIncomingOffer(EXPIRES_AT))
    }

    @Test
    fun onlyThePeerItWasMadeToCanAnswerOurOffer() {
        assertFalse(transfer(outgoing = true).isOurOpenOffer("another", now = 0L))
    }

    @Test
    fun anOfferIsReadOnlyFromItsOwnSide() {
        assertFalse(transfer(outgoing = false).isOurOpenOffer(PEER, now = 0L))
        assertFalse(transfer(outgoing = true).isOpenIncomingOffer(now = 0L))
    }

    @Test
    fun anAnsweredOrEndedOfferIsNoLongerOpen() {
        TransferPhase.entries.filter { it != TransferPhase.Offered }.forEach { phase ->
            assertFalse("$phase", transfer(outgoing = true, phase = phase).isOurOpenOffer(PEER, now = 0L))
            assertFalse("$phase", transfer(outgoing = false, phase = phase).isOpenIncomingOffer(now = 0L))
        }
    }

    @Test
    fun readyCarriesWhatTheReceiverJoinsWithAndIsTheSameEachTime() {
        val key = ByteArray(32) { (it - 16).toByte() }
        val live =
            transfer(outgoing = true, phase = TransferPhase.Connecting).apply {
                credentials = GroupCredentials(ssid = "DIRECT-ab", passphrase = "secret-words")
                this.key = key
                port = 4_242
            }
        val ready = live.readyPayload()
        assertEquals(
            TransferPayload(
                id = "t1",
                phase = TransferPayload.PHASE_READY,
                ssid = "DIRECT-ab",
                passphrase = "secret-words",
                port = 4_242,
                key = ready.key,
            ),
            ready,
        )
        assertArrayEquals(key, Base64.getDecoder().decode(ready.key))
        assertEquals(ready, live.readyPayload())
    }

    /** READY without credentials or a key would send the receiver to a group it cannot join, or a stream it cannot open. */
    @Test
    fun readyIsRefusedBeforeTheGroupAndTheKeyExist() {
        val live = transfer(outgoing = true)
        assertThrows(IllegalStateException::class.java) { live.readyPayload() }
        live.credentials = GroupCredentials(ssid = "DIRECT-ab", passphrase = "secret-words")
        assertThrows(IllegalStateException::class.java) { live.readyPayload() }
    }

    private companion object {
        const val PEER = "bob"
        const val EXPIRES_AT = 60_000L
    }
}
