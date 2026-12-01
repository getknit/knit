package app.getknit.knit.call

import app.getknit.knit.mesh.protocol.FrameId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The group walkie's pairwise heal (ADR 2026-11.ry36's amendment of 2026-11-27), in the call layer: who a joined phone owes
 * its HERE sealed to them alone (`GroupCallManager.onRejoin`, `pairwiseDue`, `owesPairwise`), the key's roster rule, and
 * the bounds of [PairwiseWindows]. Beside `GroupCallManagerTest`, which covers the session's other rules.
 */
class GroupCallPairwiseTest {
    private var now = 1_000L

    // Session ids as FrameId.new mints them, in their sort order: [ids][0] orders first.
    private val ids = List(4) { FrameId.new() }.sorted()

    private fun key(kid: Int) = TalkKey(kid, ByteArray(GroupCallManager.KEY_BYTES) { 7 })

    private fun here(
        sid: String,
        kid: Int,
    ) = GroupBeacon(sid, GroupBeacon.HERE, kid, ByteArray(GroupCallManager.KEY_BYTES) { kid.toByte() })

    // A session of g1 on [ids][3] with Bob and Carol, keys minted 1, 2, … in order; both on the roster.
    private fun joinedWithBobAndCarol(): Pair<GroupCallManager, () -> Int> {
        var minted = 0
        val groups = GroupCallManager(enabled = true, busyElsewhere = { false }, clock = { now }, mintKey = { key(++minted) })
        groups.join(ids[3], "g1", listOf("bob", "carol"), roster = setOf("bob", "carol"))
        return groups to { minted }
    }

    // As `beaconRound` books one that went.
    private fun GroupCallManager.sendPairwise(): List<String> =
        pairwiseDue("g1", ids[3]).onEach { member ->
            assertTrue(owesPairwise("g1", ids[3], member, checkNotNull(ownKey()).kid))
            pairwiseSent("g1", member)
        }

    @Test
    fun aRejoinInsideTheFloorIsOwedTheKeyItLeftUnderOnceItIsBackInTheMembers() {
        val (groups, minted) = joinedWithBobAndCarol()
        // Past the day's rekeys: Carol's leave and return mint nothing.
        repeat(GroupCallManager.REKEYS_PER_DAY) {
            now += GroupCallManager.REKEY_FLOOR_MS
            groups.setMembers(listOf("bob"), setOf("bob"))
            now += GroupCallManager.REKEY_FLOOR_MS
            groups.setMembers(listOf("bob", "carol"), setOf("bob", "carol"))
        }
        val kid = checkNotNull(groups.ownKey()).kid
        now += GroupCallManager.REKEY_FLOOR_MS
        groups.setMembers(listOf("bob"), setOf("bob"))
        assertEquals("past the budget", kid, groups.ownKey()?.kid)
        // Her rejoin commits before the roster's settle hands her back: the window waits for her.
        groups.onRejoin("g1", "carol", floored = true)
        assertTrue(groups.pairwiseDue("g1", ids[3]).isEmpty())
        groups.setMembers(listOf("bob", "carol"), setOf("bob", "carol"))
        assertEquals(kid, groups.ownKey()?.kid)
        assertEquals(listOf("carol"), groups.sendPairwise())
        // Every round while the window is open, sealed afresh each time.
        now += 20_000
        assertEquals(listOf("carol"), groups.sendPairwise())
        // Her HERE for our session leaves it open: she may have entered from an offer ours had not reached, and holds no
        // key of ours until a pairwise one lands. It runs to its age.
        groups.onBeacon("carol", "g1", here(ids[3], 9), stamp = 100)
        assertEquals(listOf("carol"), groups.pairwiseDue("g1", ids[3]))
        now += PairwiseWindows.WINDOW_MS + 1
        assertTrue(groups.pairwiseDue("g1", ids[3]).isEmpty())
        assertEquals(1 + GroupCallManager.REKEYS_PER_DAY, minted())
    }

    @Test
    fun aFlooredRejoinStaysFlooredThoughTheMembersHereNamesASessionOfItsOwn() {
        val (groups, _) = joinedWithBobAndCarol()
        // Carol leaves; the departure's key is minted without her.
        groups.setMembers(listOf("bob"), setOf("bob"))
        val out = checkNotNull(groups.ownKey()).kid
        // Back inside the floor: she is owed it, as she is sent that epoch's seed anyway.
        groups.onRejoin("g1", "carol", floored = true)
        groups.setMembers(listOf("bob", "carol"), setOf("bob", "carol"))
        assertEquals(out, groups.ownKey()?.kid)
        assertEquals(listOf("carol"), groups.sendPairwise())
        // She starts a call of her own: her HERE for it says nothing of her rejoin, so the window stays as it was.
        groups.onBeacon("carol", "g1", here(ids[0], 9), stamp = 100)
        assertEquals(listOf("carol"), groups.sendPairwise())
        // Past the window's age, a HERE of hers opens another, still floored.
        now += PairwiseWindows.WINDOW_MS + 1
        assertTrue(groups.pairwiseDue("g1", ids[3]).isEmpty())
        groups.onBeacon("carol", "g1", here(FrameId.new(), 9), stamp = now)
        assertEquals(listOf("carol"), groups.sendPairwise())
        // Her next rejoin, past the floor, says otherwise.
        groups.onRejoin("g1", "carol", floored = false)
        assertTrue(groups.pairwiseDue("g1", ids[3]).isEmpty())
    }

    @Test
    fun aRejoinOutsideTheFloorIsNeverHandedAKeyMintedWhileTheMemberWasOut() {
        val (groups, _) = joinedWithBobAndCarol()
        // Carol leaves: the key minted now is one she must never hold.
        groups.setMembers(listOf("bob"), setOf("bob"))
        val out = checkNotNull(groups.ownKey()).kid
        // She is back at once, and the group rekeyed for it: the call's own rekey waits for the floor.
        groups.onRejoin("g1", "carol", floored = false)
        groups.setMembers(listOf("bob", "carol"), setOf("bob", "carol"))
        assertEquals(out, groups.ownKey()?.kid)
        assertTrue(groups.pairwiseDue("g1", ids[3]).isEmpty())
        assertFalse(groups.owesPairwise("g1", ids[3], "carol", out))
        // The same through a HERE of hers for another session.
        groups.onBeacon("carol", "g1", here(ids[0], 9), stamp = 100)
        assertTrue(groups.pairwiseDue("g1", ids[3]).isEmpty())
        // The rekey for her return is a key minted for a roster with her: the group seal reaches her, and no window is left.
        now += GroupCallManager.REKEY_FLOOR_MS
        groups.tick()
        assertTrue(groups.ownKey()?.kid != out)
        assertTrue(groups.pairwiseDue("g1", ids[3]).isEmpty())
    }

    @Test
    fun aMemberHeardInAnotherSessionIsSentOurHereUntilTheWindowAges() {
        val (groups, _) = joinedWithBobAndCarol()
        // Carol never left: a HERE of hers for another session of the group says she cannot open ours.
        groups.onBeacon("carol", "g1", here(ids[0], 9), stamp = 100)
        assertEquals(listOf("carol"), groups.sendPairwise())
        // Bob's, for this session, opens nothing.
        groups.onBeacon("bob", "g1", here(ids[3], 8), stamp = 100)
        assertEquals(listOf("carol"), groups.pairwiseDue("g1", ids[3]))
        // Her HEREs for this session, an older one and her newest, close nothing: she is in our session, perhaps without
        // our key, since glare counts only the HEREs she opened.
        groups.onBeacon("carol", "g1", here(ids[3], 9), stamp = 50)
        groups.onBeacon("carol", "g1", here(ids[3], 9), stamp = 200)
        assertEquals(listOf("carol"), groups.pairwiseDue("g1", ids[3]))
        now += PairwiseWindows.WINDOW_MS + 1
        assertTrue(groups.pairwiseDue("g1", ids[3]).isEmpty())
    }

    @Test
    fun aWindowClosesOnADepartureARekeyALeaveAndItsOwnAge() {
        val (groups, _) = joinedWithBobAndCarol()

        // Each time a session of hers no glare could move us to: beaconed once, a fresh id.
        fun reopen(at: Long) {
            now = at
            groups.onBeacon("carol", "g1", here(FrameId.new(), 9), stamp = at)
            assertEquals(listOf("carol"), groups.pairwiseDue("g1", ids[3]))
        }
        // A departure.
        reopen(10_000)
        groups.setMembers(listOf("bob"), setOf("bob", "carol"))
        assertTrue(groups.pairwiseDue("g1", ids[3]).isEmpty())
        groups.setMembers(listOf("bob", "carol"), setOf("bob", "carol"))
        // A rekey: the window held the old kid, and the seal re-reads it.
        reopen(10_000 + PairwiseWindows.START_FLOOR_MS)
        val kid = checkNotNull(groups.ownKey()).kid
        groups.setMembers(listOf("bob", "carol"), setOf("bob", "carol"), clock = 1)
        groups.setMembers(listOf("bob", "carol"), setOf("bob", "carol"), clock = 2)
        assertTrue(groups.ownKey()?.kid != kid)
        assertFalse(groups.owesPairwise("g1", ids[3], "carol", kid))
        assertTrue(groups.pairwiseDue("g1", ids[3]).isEmpty())
        // Its age.
        reopen(now + PairwiseWindows.START_FLOOR_MS)
        now += PairwiseWindows.WINDOW_MS + 1
        assertTrue(groups.pairwiseDue("g1", ids[3]).isEmpty())
        // Leaving the session.
        reopen(now + PairwiseWindows.START_FLOOR_MS)
        assertTrue(groups.leave())
        assertTrue(groups.pairwiseDue("g1", ids[3]).isEmpty())
        assertFalse(groups.owesPairwise("g1", ids[3], "carol", kid))
    }

    @Test
    fun aFlipperIsBoundedPerMemberNeverPerTrigger() {
        val (groups, _) = joinedWithBobAndCarol()
        var sent = 0
        // Two hours of Carol beaconing another session every 4.5 s, a fresh id each time, and of rejoins, floored or not.
        repeat(1_600) { i ->
            now += 4_500
            groups.onBeacon("carol", "g1", here(FrameId.new(), 9), stamp = now)
            groups.onRejoin("g1", "carol", floored = i % 2 == 0)
            // The beacon loop's 20 s rounds.
            if (i % 4 == 0) sent += groups.sendPairwise().size
            if (i == 799) assertTrue("$sent in the first hour", sent <= PairwiseWindows.SENDS_PER_HOUR + 1)
        }
        assertTrue("$sent in two hours", sent <= 2 * PairwiseWindows.SENDS_PER_HOUR + 1)
        assertTrue("the heal never ran", sent >= PairwiseWindows.SENDS_PER_HOUR)
    }

    @Test
    fun aRejoinOutsideAnySessionOfTheGroupOpensNoWindow() {
        val (groups, _) = joinedWithBobAndCarol()
        groups.onRejoin("g2", "carol", floored = true)
        assertTrue(groups.pairwiseDue("g1", ids[3]).isEmpty())
        assertTrue(groups.pairwiseDue("g2", ids[3]).isEmpty())
        assertTrue(groups.leave())
        groups.onRejoin("g1", "carol", floored = true)
        assertTrue(groups.pairwiseDue("g1", ids[3]).isEmpty())
    }
}
