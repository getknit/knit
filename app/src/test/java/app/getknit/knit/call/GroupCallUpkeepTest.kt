package app.getknit.knit.call

import app.getknit.knit.mesh.protocol.FrameId
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/** [GroupCallUpkeep]: each session left gets its LEAVE, and time passes for the offers. */
@OptIn(ExperimentalCoroutinesApi::class) // runCurrent, advanceTimeBy
class GroupCallUpkeepTest {
    private val leaves = mutableListOf<Triple<String, String, Int>>()

    @Test
    fun aHangUpSendsItsLeaveAndAGroupLeaveNone() =
        runTest {
            val calls = GroupCallManager(enabled = true, busyElsewhere = { false }, clock = { testScheduler.currentTime })
            GroupCallUpkeep(calls, { g, sid, kid -> leaves.add(Triple(g, sid, kid)) }, backgroundScope).start()
            runCurrent()
            calls.join("s1", "g1", listOf("bob"))
            val kid = calls.ownKey()!!.kid
            calls.leave()
            runCurrent()
            assertEquals(listOf(Triple("g1", "s1", kid)), leaves)
            // Leaving the group: the leaver sent the LEAVE already.
            calls.join("s2", "g1", listOf("bob"))
            calls.leaveGroup("g1")
            runCurrent()
            assertEquals(1, leaves.size)
        }

    @Test
    fun aFailedLeaveCostsThatLeaveAlone() =
        runTest {
            val calls = GroupCallManager(enabled = true, busyElsewhere = { false }, clock = { testScheduler.currentTime })
            GroupCallUpkeep(calls, { g, sid, _ ->
                if (sid ==
                    "s1"
                ) {
                    error("no radio")
                } else {
                    leaves.add(Triple(g, sid, 0))
                }
            }, backgroundScope).start()
            runCurrent()
            calls.join("s1", "g1", listOf("bob"))
            calls.leave()
            runCurrent()
            calls.join("s2", "g1", listOf("bob"))
            calls.leave()
            runCurrent()
            assertEquals(listOf("s2"), leaves.map { it.second })
        }

    @Test
    fun anOfferEndsWithNoBeaconOnceTimeHasPassed() =
        runTest {
            val calls = GroupCallManager(enabled = true, busyElsewhere = { false }, clock = { testScheduler.currentTime })
            GroupCallUpkeep(calls, { _, _, _ -> true }, backgroundScope).start()
            runCurrent()
            val beacon = GroupBeacon(FrameId.new(), GroupBeacon.HERE, 5, ByteArray(GroupCallManager.KEY_BYTES) { 1 })
            calls.onBeacon("bob", "g1", beacon, stamp = 100)
            runCurrent()
            assertNotNull(calls.offers.value["g1"])
            // No beacon for longer than a member counts as in the call, and a tick past it: the offer is gone.
            advanceTimeBy(GroupCallManager.OFFER_MS + GroupCallUpkeep.TICK_MS + 1)
            runCurrent()
            assertNull(calls.offers.value["g1"])
        }
}
