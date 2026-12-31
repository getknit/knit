package app.getknit.knit.mesh

import app.getknit.knit.mesh.DeclineGate.Verdict
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** [DeclineGate]: which frame meets a deleted group request, and which post lifts it (#386). */
class DeclineGateTest {
    private val asked = mutableListOf<String>()

    private fun reads(
        arrivedAt: Long? = ARRIVED,
        contact: Boolean = true,
    ) = DeclineGate.Reads(
        me = ME,
        now = { NOW },
        arrivedAt = {
            asked += "arrival"
            arrivedAt
        },
        contact = {
            asked += "contact"
            contact
        },
    )

    private fun post(
        sentAt: Long = DECLINED + 1,
        sender: String = CONTACT,
    ) = DeclineGate.Post("p1", sender, sentAt)

    @Test
    fun aGroupNeverDeclinedTakesTheOrdinaryPathAndReadsNothing() =
        runTest {
            assertEquals(Verdict.NOT_DECLINED, DeclineGate.verdict(null, post(), reads()))
            assertTrue(asked.isEmpty())
        }

    @Test
    fun aFrameThatIsNoPostNeverLifts() =
        runTest {
            assertEquals(Verdict.REFUSE, DeclineGate.verdict(DECLINED, null, reads()))
            assertTrue(asked.isEmpty())
        }

    @Test
    fun aContactsPostStampedAndArrivedAfterTheDeclineLifts() =
        runTest {
            assertEquals(Verdict.LIFT, DeclineGate.verdict(DECLINED, post(), reads()))
        }

    @Test
    fun aPostStampedAtOrBeforeTheDeclineRefusesBeforeAnyRead() =
        runTest {
            assertEquals(Verdict.REFUSE, DeclineGate.verdict(DECLINED, post(sentAt = DECLINED), reads()))
            assertTrue(asked.isEmpty())
        }

    @Test
    fun aPostThatArrivedAtOrBeforeTheDeclineRefusesWhateverItsStamp() =
        runTest {
            // A contact's clock ahead: stamped after the decline, read here before it, and re-served since.
            assertEquals(Verdict.REFUSE, DeclineGate.verdict(DECLINED, post(sentAt = NOW), reads(arrivedAt = DECLINED)))
            assertEquals(listOf("arrival"), asked)
        }

    @Test
    fun aPostCustodyDoesNotHoldArrivesNow() =
        runTest {
            assertEquals(Verdict.LIFT, DeclineGate.verdict(DECLINED, post(), reads(arrivedAt = null)))
            assertEquals(Verdict.REFUSE, DeclineGate.verdict(NOW, post(sentAt = NOW + 1), reads(arrivedAt = null)))
        }

    @Test
    fun aStrangersPostRefuses() =
        runTest {
            assertEquals(Verdict.REFUSE, DeclineGate.verdict(DECLINED, post(sender = "stranger"), reads(contact = false)))
        }

    @Test
    fun ourOwnPostNeverLifts() =
        runTest {
            assertEquals(Verdict.REFUSE, DeclineGate.verdict(DECLINED, post(sender = ME), reads()))
            assertTrue(asked.isEmpty())
        }

    private companion object {
        const val ME = "me"
        const val CONTACT = "contact"
        const val DECLINED = 1_000L
        const val ARRIVED = 2_000L
        const val NOW = 3_000L
    }
}
