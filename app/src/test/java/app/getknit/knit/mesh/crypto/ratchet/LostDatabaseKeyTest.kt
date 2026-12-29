package app.getknit.knit.mesh.crypto.ratchet

import app.getknit.knit.data.crypto.AnsweredInit
import app.getknit.knit.data.crypto.IdentityKeyStore
import app.getknit.knit.mesh.crypto.ratchet.set.SessionId
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Revision 176's cutoff ([LostDatabaseKey.marks]): a lost database key marks the inits its record says this phone
 * answered within 48 h before the loss, by peer, and none answered earlier.
 */
class LostDatabaseKeyTest {
    private fun id(n: Int) = SessionId.of(ByteArray(SessionId.SIZE) { n.toByte() })

    private fun answered(
        peer: String,
        n: Int,
        at: Long,
    ) = AnsweredInit(peer, id(n).toByteArray(), at)

    @Test
    fun revision176MarksWhatWasAnsweredWithin48hBeforeTheLossByPeer() {
        val marks =
            LostDatabaseKey.marks(
                listOf(
                    answered(ALICE, 1, LOST_AT - TTL + 1),
                    answered(ALICE, 2, LOST_AT),
                    answered(CAROL, 3, LOST_AT - HOUR),
                    answered(ALICE, 2, LOST_AT - HOUR),
                ),
                LOST_AT,
            )
        assertEquals(mapOf(ALICE to listOf(id(1), id(2)), CAROL to listOf(id(3))), marks)
    }

    @Test
    fun revision176DoesNotMarkAnInitAnsweredMoreThan48hBeforeTheLoss() {
        val marks =
            LostDatabaseKey.marks(
                listOf(answered(ALICE, 1, LOST_AT - TTL), answered(ALICE, 2, LOST_AT - TTL - HOUR), answered(ALICE, 3, LOST_AT - 1)),
                LOST_AT,
            )
        assertEquals("only the init inside the 48 h", mapOf(ALICE to listOf(id(3))), marks)
    }

    /**
     * A clock stepped back between an answer and the loss stamps the loss before the answer: the init is still one this
     * phone answered before the loss, and is marked. An alias of the wrong size marks nothing.
     */
    @Test
    fun revision176MarksAnInitStampedAfterTheLossByAClockSteppedBackButNoMalformedAlias() {
        val marks =
            LostDatabaseKey.marks(
                listOf(answered(ALICE, 1, LOST_AT + HOUR), AnsweredInit(ALICE, ByteArray(SessionId.SIZE - 1), LOST_AT - HOUR)),
                LOST_AT,
            )
        assertEquals(mapOf(ALICE to listOf(id(1))), marks)
    }

    private companion object {
        const val ALICE = "aaaaaaaa"
        const val CAROL = "cccccccc"
        const val HOUR = 60 * 60_000L
        const val TTL = IdentityKeyStore.ANSWERED_TTL_MS
        const val LOST_AT = 1_000L * TTL
    }
}
