package app.getknit.knit.mesh.crypto.ratchet

import app.getknit.knit.mesh.crypto.ratchet.SetSoakOracle.Delivery
import app.getknit.knit.mesh.crypto.ratchet.SetSoakOracle.Fate
import app.getknit.knit.mesh.crypto.ratchet.SetSoakOracle.PassKind
import app.getknit.knit.mesh.crypto.ratchet.SetSoakOracle.ResealFate
import org.junit.Assert.assertEquals
import org.junit.Test

/** The set soak's property 5 judgement ([SetSoakOracle]): the session-set contract's revision 172 acceptance (`00fccde`). */
class SetSoakOracleTest {
    private val window = SetSoakOracle.SEEN_WINDOW_MS

    private fun reseal(
        fate: Fate,
        run: Int? = 3,
        at: Long = 0L,
    ) = ResealFate(PassKind.RESEAL, run, at, fate)

    private fun pass(
        fate: Fate,
        at: Long,
        run: Int = 3,
    ) = ResealFate(PassKind.SECOND_PASS, run, at, fate)

    @Test
    fun aResealDroppedAsSeenWithItsSecondPassAWindowLaterAndLostIsExcusedApart() {
        assertEquals(Delivery.SEEN_BEFORE_ITS_SECOND_PASS, SetSoakOracle.judge(listOf(reseal(Fate.ABSORBED), pass(Fate.LOST, window))))
        assertEquals(
            Delivery.SEEN_BEFORE_ITS_SECOND_PASS,
            SetSoakOracle.judge(listOf(reseal(Fate.ABSORBED), pass(Fate.LOST, window + 60_000L))),
        )
    }

    @Test
    fun aResealDroppedAsSeenWithItsSecondPassEarlyOrMissingIsNotExcused() {
        assertEquals(Delivery.DELIVERED, SetSoakOracle.judge(listOf(reseal(Fate.ABSORBED), pass(Fate.LOST, window - 1))))
        assertEquals(Delivery.DELIVERED, SetSoakOracle.judge(listOf(reseal(Fate.ABSORBED))))
        // Another run's pass is no pass of its batch, and a re-send outside a run has none.
        assertEquals(Delivery.DELIVERED, SetSoakOracle.judge(listOf(reseal(Fate.ABSORBED), pass(Fate.LOST, window, run = 4))))
        assertEquals(Delivery.DELIVERED, SetSoakOracle.judge(listOf(reseal(Fate.ABSORBED, run = null), pass(Fate.LOST, window))))
    }

    /** Each guard of the pass rule decides a case: a second pass is never excused by another, nor a run-less re-send. */
    @Test
    fun onlyARunsResealIsExcusedByItsOwnRunsPass() {
        // A second pass dropped as seen, with a later pass of the same run lost: delivered (the RESEAL guard).
        assertEquals(Delivery.DELIVERED, SetSoakOracle.judge(listOf(pass(Fate.ABSORBED, 0L), pass(Fate.LOST, window))))
        // A run-less re-send dropped as seen, with a run-less pass lost a window later: delivered (the run guard).
        val runless = ResealFate(PassKind.SECOND_PASS, null, window, Fate.LOST)
        assertEquals(Delivery.DELIVERED, SetSoakOracle.judge(listOf(reseal(Fate.ABSORBED, run = null), runless)))
    }

    @Test
    fun aSecondPassDroppedAsSeenCountsAsDelivered() {
        assertEquals(Delivery.DELIVERED, SetSoakOracle.judge(listOf(reseal(Fate.LOST), pass(Fate.ABSORBED, window))))
        assertEquals(Delivery.DELIVERED, SetSoakOracle.judge(listOf(reseal(Fate.ABSORBED), pass(Fate.ABSORBED, window))))
    }

    @Test
    fun everyResealLostOnTheWayIsExcusedApartAndNoResealExcusesNothing() {
        assertEquals(Delivery.LOST_ON_THE_WAY, SetSoakOracle.judge(listOf(reseal(Fate.LOST), pass(Fate.LOST, window))))
        assertEquals(Delivery.NO_RESEAL, SetSoakOracle.judge(emptyList()))
    }

    /** Revision 5: only an epoch lost in a wipe leaves property 1; retention's loss fails it, apart. */
    @Test
    fun onlyAnEpochLostInAWipeLeavesPropertyOne() {
        assertEquals(SetSoakOracle.PastEpoch.LOST_IN_A_WIPE, SetSoakOracle.pastEpoch(epochGone = true, heldBeforeWipe = true))
        assertEquals(SetSoakOracle.PastEpoch.BY_RETENTION, SetSoakOracle.pastEpoch(epochGone = true, heldBeforeWipe = false))
        assertEquals(SetSoakOracle.PastEpoch.NOT_PAST, SetSoakOracle.pastEpoch(epochGone = false, heldBeforeWipe = true))
    }

    @Test
    fun aResealThatReachedTheOpenWasDelivered() {
        assertEquals(Delivery.DELIVERED, SetSoakOracle.judge(listOf(reseal(Fate.OFFERED), pass(Fate.LOST, window))))
    }
}
