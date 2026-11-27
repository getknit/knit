package app.getknit.knit.call

import app.getknit.knit.call.TalkQueue.Step
import app.getknit.knit.mesh.protocol.FrameId
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The group walkie's session (ADR 2026-11.ry36): who is in it, what it takes, and its speakers' order. */
@OptIn(ExperimentalCoroutinesApi::class) // UnconfinedTestDispatcher
class GroupCallManagerTest {
    private var now = 1_000L
    private var busy = false

    private fun manager(enabled: Boolean = true) =
        GroupCallManager(enabled = enabled, busyElsewhere = { busy }, clock = { now }, newId = { "session-1" })

    // ---- GroupCallManager ----

    @Test
    fun aStartedSessionIsJoinedUnderItsNewIdWithTheGroupsOtherMembers() {
        val groups = manager()
        val (joined, id) = groups.start("g1", listOf("bob", "carol", "bob"))
        assertEquals(GroupJoin.JOINED, joined)
        assertEquals("session-1", id)
        val s = groups.state.value!!
        assertEquals("g1", s.groupId)
        assertEquals(listOf("bob", "carol"), s.members)
        assertEquals(now, s.joinedAt)
        assertEquals(TalkWire.tagOf("session-1"), s.tag)
    }

    @Test
    fun theSameSessionJoinedTwiceChangesNothingAndAnotherIsBusy() {
        val groups = manager()
        assertEquals(GroupJoin.JOINED, groups.join("s1", "g1", listOf("bob")))
        val first = groups.state.value
        assertEquals(GroupJoin.ALREADY, groups.join("s1", "g1", listOf("bob", "carol")))
        assertEquals(first, groups.state.value)
        assertEquals(GroupJoin.BUSY, groups.join("s2", "g2", listOf("dave")))
        assertEquals("s1", groups.state.value?.id)
    }

    @Test
    fun aOneToOneCallHoldsThePhoneSoNoSessionIsJoined() {
        val groups = manager()
        busy = true
        assertEquals(GroupJoin.BUSY, groups.join("s1", "g1", listOf("bob")))
        assertNull(groups.state.value)
        busy = false
        assertEquals(GroupJoin.JOINED, groups.join("s1", "g1", listOf("bob")))
    }

    @Test
    fun aGroupWithNoOtherMemberOrABuildWithoutTheWalkieJoinsNothing() {
        assertEquals(GroupJoin.NO_MEMBERS, manager().join("s1", "g1", emptyList()))
        val off = manager(enabled = false)
        assertEquals(GroupJoin.OFF, off.join("s1", "g1", listOf("bob")))
        assertEquals(GroupJoin.OFF, off.start("g1", listOf("bob")).first)
        assertNull(off.state.value)
    }

    @Test
    fun leavingEndsTheSessionOnce() {
        val groups = manager()
        groups.join("s1", "g1", listOf("bob"))
        groups.onTalkKey("bob", "g1", "s1", 5, ByteArray(GroupCallManager.KEY_BYTES) { 1 }, stamp = 100)
        assertTrue(groups.leave())
        assertNull(groups.state.value)
        assertFalse(groups.leave())
        assertNull(groups.admit("bob", 5, TalkWire.tagOf("s1"), b = 0, q = 0, sentAt = 200))
    }

    @Test
    fun theLatestSessionStaysDrawnAsLeftUntilTheNextIsJoined() {
        val groups = manager()
        assertNull(groups.latest.value)
        groups.join("s1", "g1", listOf("bob"))
        assertEquals(groups.state.value, groups.latest.value)
        now += 500
        groups.leave()
        assertEquals("s1", groups.latest.value?.id)
        assertEquals(now, groups.latest.value?.endedAt)
        groups.join("s2", "g1", listOf("bob"))
        assertEquals("s2", groups.latest.value?.id)
        assertNull(groups.latest.value?.endedAt)
    }

    @Test
    fun muteHoldsOnlyInASession() {
        val groups = manager()
        assertFalse(groups.setMuted(true))
        groups.join("s1", "g1", listOf("bob"))
        assertTrue(groups.setMuted(true))
        assertEquals(true, groups.state.value?.muted)
        assertEquals(true, groups.latest.value?.muted)
        assertTrue(groups.setMuted(false))
        assertEquals(false, groups.state.value?.muted)
    }

    @Test
    fun aChunkBelongsToTheSessionOnlyFromAMemberUnderItsTag() {
        val groups = manager()
        groups.join("s1", "g1", listOf("bob", "carol"))
        val tag = TalkWire.tagOf("s1")
        val k = ByteArray(GroupCallManager.KEY_BYTES) { 1 }
        groups.onTalkKey("bob", "g1", "s1", 5, k, stamp = 100)
        groups.onTalkKey("carol", "g1", "s1", 6, k, stamp = 100)
        assertEquals("s1", groups.admit("bob", 5, tag, b = 0, q = 0, sentAt = 200))
        assertNull(groups.admit("mallory", 5, tag, b = 0, q = 1, sentAt = 200))
        assertNull(groups.admit("carol", 6, tag xor 1, b = 0, q = 0, sentAt = 200))
        assertEquals(
            setOf("bob"),
            groups.state.value
                ?.heard
                ?.keys,
        )
    }

    @Test
    fun aMemberHeardIsNotedAtMostOncePerStep() {
        val groups = manager()
        groups.join("s1", "g1", listOf("bob"))
        val tag = TalkWire.tagOf("s1")
        groups.onTalkKey("bob", "g1", "s1", 5, ByteArray(GroupCallManager.KEY_BYTES) { 1 }, stamp = 100)
        groups.admit("bob", 5, tag, b = 0, q = 0, sentAt = 200)
        val noted = groups.state.value
        now += GroupCallManager.HEARD_STEP_MS - 1
        groups.admit("bob", 5, tag, b = 0, q = 1, sentAt = 200)
        // The state does not move with every chunk.
        assertTrue(noted === groups.state.value)
        now += 1
        groups.admit("bob", 5, tag, b = 0, q = 2, sentAt = 200)
        assertEquals(
            now,
            groups.state.value
                ?.heard
                ?.get("bob"),
        )
    }

    // ---- talk keys and the replay floor (the group frame) ----

    private fun key(
        kid: Int,
        fill: Byte = 7,
    ) = ByteArray(GroupCallManager.KEY_BYTES) { fill }.let { TalkKey(kid, it) }

    @Test
    fun eachJoinMintsAFreshKeyAndLeavingZeroesIt() {
        var minted = 0
        val groups =
            GroupCallManager(enabled = true, busyElsewhere = { false }, clock = { now }, mintKey = { key(++minted, fill = 9) })
        assertNull(groups.ownKey())
        groups.join("s1", "g1", listOf("bob"))
        val first = groups.ownKey()!!
        assertEquals(1, first.kid)
        groups.leave()
        assertNull(groups.ownKey())
        assertTrue(first.k.all { it == 0.toByte() })
        groups.join("s1", "g1", listOf("bob"))
        assertEquals(2, groups.ownKey()?.kid)
    }

    @Test
    fun aMembersKeyIsTakenOnlyForTheJoinedSessionFromAMember() {
        val groups = manager()
        groups.join("s1", "g1", listOf("bob"))
        val k = ByteArray(GroupCallManager.KEY_BYTES) { 1 }
        assertFalse(groups.onTalkKey("mallory", "g1", "s1", 5, k, stamp = 100))
        assertFalse(groups.onTalkKey("bob", "g2", "s1", 5, k, stamp = 100))
        assertFalse(groups.onTalkKey("bob", "g1", "s2", 5, k, stamp = 100))
        assertFalse(groups.onTalkKey("bob", "g1", "s1", 5, ByteArray(16), stamp = 100))
        assertNull(groups.talkKey("bob", 5))
        assertTrue(groups.onTalkKey("bob", "g1", "s1", 5, k, stamp = 100))
        val held = groups.talkKey("bob", 5)!!
        assertEquals("s1", held.sid)
        assertTrue(held.k.contentEquals(k))
        // Only the latest two of a member's keys are kept.
        groups.onTalkKey("bob", "g1", "s1", 6, k, stamp = 200)
        groups.onTalkKey("bob", "g1", "s1", 7, k, stamp = 300)
        assertNull(groups.talkKey("bob", 5))
        assertTrue(groups.talkKey("bob", 7) != null)
    }

    @Test
    fun aChunkIsAdmittedOnceAndNeverForAnOlderBurstUnderItsKey() {
        val groups = manager()
        groups.join("s1", "g1", listOf("bob"))
        val tag = TalkWire.tagOf("s1")
        // No key held for it yet: nothing plays.
        assertNull(groups.admit("bob", 5, tag, b = 0, q = 0, sentAt = 200))
        groups.onTalkKey("bob", "g1", "s1", 5, ByteArray(GroupCallManager.KEY_BYTES) { 1 }, stamp = 100)
        assertEquals("s1", groups.admit("bob", 5, tag, b = 3, q = 0, sentAt = 200))
        assertEquals("s1", groups.admit("bob", 5, tag, b = 3, q = 2, sentAt = 200))
        // The same chunk again, aired by anyone, is a replay.
        assertNull(groups.admit("bob", 5, tag, b = 3, q = 2, sentAt = 200))
        assertEquals("s1", groups.admit("bob", 5, tag, b = 4, q = 0, sentAt = 200))
        // Burst 3 is behind the newest now, however long the speaker was quiet.
        now += 60_000
        assertNull(groups.admit("bob", 5, tag, b = 3, q = 1, sentAt = 200))
        assertNull(groups.admit("bob", 5, tag xor 1, b = 9, q = 0, sentAt = 200))
    }

    @Test
    fun aRecordedOlderBeaconNeitherAddsAKeyNorPushesTheLiveOneOut() {
        val groups = manager()
        groups.join("s1", "g1", listOf("bob"))
        val k = ByteArray(GroupCallManager.KEY_BYTES) { 1 }
        // Bob's live key, beaconed at his 10 s and again at 30 s.
        assertTrue(groups.onTalkKey("bob", "g1", "s1", 7, k, stamp = 10_000))
        assertTrue(groups.onTalkKey("bob", "g1", "s1", 7, k, stamp = 30_000))
        // Two keys of Bob's earlier joins, their beacons re-aired: older stamps, refused, however often.
        assertFalse(groups.onTalkKey("bob", "g1", "s1", 5, k, stamp = 5_000))
        assertFalse(groups.onTalkKey("bob", "g1", "s1", 6, k, stamp = 29_000))
        assertFalse(groups.onTalkKey("bob", "g1", "s1", 5, k, stamp = 5_000))
        assertTrue(groups.talkKey("bob", 7) != null)
        assertNull(groups.talkKey("bob", 5))
    }

    @Test
    fun anOlderKeyRetiresOnceANewerOneOutlivesItAndNeverComesBack() {
        val groups = manager()
        groups.join("s1", "g1", listOf("bob"))
        val k = ByteArray(GroupCallManager.KEY_BYTES) { 1 }
        groups.onTalkKey("bob", "g1", "s1", 5, k, stamp = 1_000)
        // Bob joins again: a new kid, both held while the old one's chunks may still be in flight.
        groups.onTalkKey("bob", "g1", "s1", 6, k, stamp = 2_000)
        assertTrue(groups.talkKey("bob", 5) != null)
        // His new key's beacons run on: exactly the overlap past the old key's last, it is still held; a millisecond more
        // and it retires.
        groups.onTalkKey("bob", "g1", "s1", 6, k, stamp = 1_000 + GroupCallManager.KEY_OVERLAP_MS)
        assertTrue(groups.talkKey("bob", 5) != null)
        groups.onTalkKey("bob", "g1", "s1", 6, k, stamp = 1_001 + GroupCallManager.KEY_OVERLAP_MS)
        assertNull(groups.talkKey("bob", 5))
        // A retired kid is never taken again in the session, whatever its stamp claims.
        assertFalse(groups.onTalkKey("bob", "g1", "s1", 5, k, stamp = 10 * GroupCallManager.KEY_OVERLAP_MS))
        assertNull(groups.talkKey("bob", 5))
    }

    @Test
    fun aChunkStampedWellBeforeItsKeysFirstBeaconHereIsAReplay() {
        val groups = manager()
        groups.join("s1", "g1", listOf("bob"))
        val tag = TalkWire.tagOf("s1")
        groups.onTalkKey("bob", "g1", "s1", 5, ByteArray(GroupCallManager.KEY_BYTES) { 1 }, stamp = 100_000)
        val edge = 100_000 - GroupCallManager.BEACON_SLACK_MS
        // A burst under way when the key came plays; one recorded long before does not.
        assertNull(groups.admit("bob", 5, tag, b = 1, q = 0, sentAt = edge - 1))
        assertEquals("s1", groups.admit("bob", 5, tag, b = 1, q = 0, sentAt = edge))
    }

    @Test
    fun aPhoneThatJoinsAgainSoonKeepsItsFloorsSoTheSameKeyReplaysNothing() {
        val groups = manager()
        val tag = TalkWire.tagOf("s1")
        val k = ByteArray(GroupCallManager.KEY_BYTES) { 1 }
        groups.join("s1", "g1", listOf("bob"))
        groups.onTalkKey("bob", "g1", "s1", 5, k, stamp = 100)
        assertEquals("s1", groups.admit("bob", 5, tag, b = 3, q = 0, sentAt = 200))
        groups.leave()
        // Back inside the keep window, Bob's same key beaconed again: his burst 3, recorded, is still taken.
        now += GroupCallManager.KEEP_AFTER_LEAVE_MS
        groups.join("s1", "g1", listOf("bob"))
        groups.onTalkKey("bob", "g1", "s1", 5, k, stamp = 150)
        assertNull(groups.admit("bob", 5, tag, b = 3, q = 0, sentAt = 200))
        assertEquals("s1", groups.admit("bob", 5, tag, b = 4, q = 0, sentAt = 300))
        groups.leave()
        // Past it, the floors go: the mesh's freshness check refuses anything that old by then.
        now += GroupCallManager.KEEP_AFTER_LEAVE_MS + 1
        groups.join("s1", "g1", listOf("bob"))
        groups.onTalkKey("bob", "g1", "s1", 5, k, stamp = 150)
        assertEquals("s1", groups.admit("bob", 5, tag, b = 4, q = 0, sentAt = 300))
    }

    @Test
    fun aKidRetiredBeforeLeavingStaysRetiredOnAJoinSoonAfterAndNoLater() {
        val groups = manager()
        val k = ByteArray(GroupCallManager.KEY_BYTES) { 1 }
        groups.join("s1", "g1", listOf("bob"))
        groups.onTalkKey("bob", "g1", "s1", 5, k, stamp = 1_000)
        groups.onTalkKey("bob", "g1", "s1", 6, k, stamp = 1_001 + GroupCallManager.KEY_OVERLAP_MS)
        assertNull(groups.talkKey("bob", 5))
        groups.leave()
        // Back inside the keep window: kid 5's recorded beacon is still refused, whatever stamp it claims.
        now += GroupCallManager.KEEP_AFTER_LEAVE_MS
        groups.join("s1", "g1", listOf("bob"))
        assertFalse(groups.onTalkKey("bob", "g1", "s1", 5, k, stamp = 100 * GroupCallManager.KEY_OVERLAP_MS))
        groups.leave()
        // A millisecond past it, the kept set is gone (the mesh's freshness check refuses anything that old by then).
        now += GroupCallManager.KEEP_AFTER_LEAVE_MS + 1
        groups.join("s1", "g1", listOf("bob"))
        assertTrue(groups.onTalkKey("bob", "g1", "s1", 5, k, stamp = 100 * GroupCallManager.KEY_OVERLAP_MS))
    }

    @Test
    fun aMemberGoneFromTheGroupLosesItsKeysAndItsPlace() {
        val groups = manager()
        groups.join("s1", "g1", listOf("bob", "carol"))
        groups.onTalkKey("bob", "g1", "s1", 5, ByteArray(GroupCallManager.KEY_BYTES) { 1 }, stamp = 100)
        groups.setMembers(listOf("carol"), setOf("carol"))
        assertEquals(listOf("carol"), groups.state.value?.members)
        assertNull(groups.talkKey("bob", 5))
        assertNull(groups.admit("bob", 5, TalkWire.tagOf("s1"), b = 0, q = 0, sentAt = 200))
    }

    @Test
    fun aDroppedMembersKidStaysRetiredOnAJoinSoonAfter() {
        val groups = manager()
        val k = ByteArray(GroupCallManager.KEY_BYTES) { 1 }
        groups.join("s1", "g1", listOf("bob", "carol"))
        groups.onTalkKey("bob", "g1", "s1", 5, k, stamp = 100)
        assertEquals("s1", groups.admit("bob", 5, TalkWire.tagOf("s1"), b = 3, q = 0, sentAt = 200))
        groups.setMembers(listOf("carol"), setOf("carol"))
        groups.leave()
        // Back in the roster and joined again inside the keep window: his floor went with him, so his recorded beacon
        // must not bring kid 5 back.
        now += GroupCallManager.KEEP_AFTER_LEAVE_MS
        groups.join("s1", "g1", listOf("bob", "carol"))
        assertFalse(groups.onTalkKey("bob", "g1", "s1", 5, k, stamp = 300))
        assertNull(groups.talkKey("bob", 5))
        // A key he mints on joining again is taken.
        assertTrue(groups.onTalkKey("bob", "g1", "s1", 6, k, stamp = 400))
    }

    // ---- beacons, offers, glare and the roster (ADR 2026-11.ry36) ----

    // Session ids as FrameId.new mints them, in their sort order: [ids][0] orders first.
    private val ids = List(4) { FrameId.new() }.sorted()

    private fun here(
        sid: String,
        kid: Int,
    ) = GroupBeacon(sid, GroupBeacon.HERE, kid, ByteArray(GroupCallManager.KEY_BYTES) { kid.toByte() })

    private fun leaving(
        sid: String,
        kid: Int,
    ) = GroupBeacon(sid, GroupBeacon.LEAVE, kid, null)

    private fun GroupCallManager.offerOn(groupId: String) = offers.value[groupId]

    @Test
    fun aHereForASessionNotJoinedOffersItAndALeaveAloneOffersNothing() {
        val groups = manager()
        assertFalse(groups.onBeacon("bob", "g1", leaving(ids[0], 5), stamp = 100))
        // A LEAVE heard first (a phone coming into range as someone hangs up) is no call to join.
        assertNull(groups.offerOn("g1"))
        assertFalse(groups.onBeacon("carol", "g1", here(ids[1], 6), stamp = 100))
        assertEquals(GroupCallOffer("g1", ids[1], setOf("carol")), groups.offerOn("g1"))
    }

    @Test
    fun anOfferEndsWhenItsMembersGoQuietOrSayLeave() {
        val groups = manager()
        groups.onBeacon("bob", "g1", here(ids[0], 5), stamp = 100)
        groups.onBeacon("carol", "g1", here(ids[0], 6), stamp = 100)
        groups.onBeacon("bob", "g1", leaving(ids[0], 5), stamp = 200)
        assertEquals(setOf("carol"), groups.offerOn("g1")?.members)
        now += GroupCallManager.OFFER_MS
        groups.tick()
        assertEquals(setOf("carol"), groups.offerOn("g1")?.members)
        now += 1
        groups.tick()
        assertNull(groups.offerOn("g1"))
    }

    @Test
    fun aRecordedHereBehindTheMembersLeaveRevivesNothing() {
        val groups = manager()
        groups.onBeacon("bob", "g1", here(ids[0], 5), stamp = 100)
        groups.onBeacon("bob", "g1", leaving(ids[0], 5), stamp = 200)
        // Bob's HERE re-aired once the mesh's dedup forgot it (#233): its stamp is behind his LEAVE.
        groups.onBeacon("bob", "g1", here(ids[0], 5), stamp = 100)
        groups.onBeacon("bob", "g1", here(ids[0], 5), stamp = 150)
        assertNull(groups.offerOn("g1"))
        // Joined anyway, no key comes of it either.
        groups.join(ids[0], "g1", listOf("bob"))
        assertFalse(groups.onBeacon("bob", "g1", here(ids[0], 5), stamp = 199))
        assertNull(groups.talkKey("bob", 5))
    }

    @Test
    fun aMemberIsInOneSessionOfAGroupSoOneMemberHoldsOneRow() {
        val groups = manager()
        groups.onBeacon("bob", "g1", here(ids[3], 5), stamp = 100)
        groups.onBeacon("carol", "g1", here(ids[3], 6), stamp = 100)
        // Bob grinds a fresh id per beacon, each ordering before Carol's: each moves him, never adds a row, and never
        // hides Carol's call, heard longer than any of his.
        now += 20_000
        groups.onBeacon("bob", "g1", here(ids[0], 5), stamp = 200)
        now += 20_000
        groups.onBeacon("bob", "g1", here(ids[1], 5), stamp = 300)
        assertEquals(GroupCallOffer("g1", ids[3], setOf("carol")), groups.offerOn("g1"))
        // Two in his against one in hers: the session more members are in is offered.
        groups.onBeacon("dave", "g1", here(ids[1], 7), stamp = 100)
        assertEquals(GroupCallOffer("g1", ids[1], setOf("bob", "dave")), groups.offerOn("g1"))
    }

    @Test
    fun aBeaconWithASessionIdNoPhoneMintsOrAMisshapenKeyIsRefused() {
        val groups = manager()
        assertFalse(groups.onBeacon("bob", "g1", here("s1", 5), stamp = 100))
        assertFalse(groups.onBeacon("bob", "g1", GroupBeacon(ids[0], GroupBeacon.HERE, 5, ByteArray(16)), stamp = 100))
        assertFalse(groups.onBeacon("bob", "g1", GroupBeacon(ids[0], GroupBeacon.LEAVE, 5, ByteArray(1)), stamp = 100))
        assertFalse(groups.onBeacon("bob", "g1", GroupBeacon(ids[0], 2, 5, null), stamp = 100))
        assertNull(groups.offerOn("g1"))
    }

    @Test
    fun enteringJoinsTheOfferedSessionAndOpensItsChunksAtOnce() {
        val groups = manager()
        groups.onBeacon("bob", "g1", here(ids[0], 5), stamp = 100)
        val (joined, sid) = groups.enter("g1", listOf("bob", "carol"))
        assertEquals(GroupJoin.JOINED, joined)
        assertEquals(ids[0], sid)
        // The key Bob's HERE carried is held already: no wait for his next beacon.
        assertEquals(ids[0], groups.talkKey("bob", 5)?.sid)
        assertEquals(setOf("bob"), groups.state.value?.inCall)
        // The call the surfaces draw is this phone's own id, never the session's.
        assertEquals("session-1", groups.state.value?.callId)
        // With no offer, entering starts a session.
        val other = manager()
        assertEquals(GroupJoin.JOINED to "session-1", other.enter("g2", listOf("bob")))
    }

    @Test
    fun aLeaveRetiresTheMembersKeysButAnOlderOneNeverItsNewest() {
        val groups = manager()
        groups.join(ids[0], "g1", listOf("bob"))
        assertTrue(groups.onBeacon("bob", "g1", here(ids[0], 5), stamp = 100))
        groups.onBeacon("bob", "g1", leaving(ids[0], 5), stamp = 200)
        assertNull(groups.talkKey("bob", 5))
        assertEquals(emptySet<String>(), groups.state.value?.inCall)
        // Bob comes back under a new key; his old LEAVE, re-aired, leaves the new key alone.
        assertTrue(groups.onBeacon("bob", "g1", here(ids[0], 6), stamp = 300))
        groups.onBeacon("bob", "g1", leaving(ids[0], 5), stamp = 200)
        assertEquals(ids[0], groups.talkKey("bob", 6)?.sid)
        assertEquals(setOf("bob"), groups.state.value?.inCall)
    }

    @Test
    fun aLeaveSentAfterTheMemberJoinedAgainRetiresItsOldKeyAndLeavesTheMemberIn() {
        val groups = manager()
        groups.join(ids[0], "g1", listOf("bob", "carol"))
        assertTrue(groups.onBeacon("bob", "g1", here(ids[0], 5), stamp = 100))
        // Bob hangs up and joins again at once: his new HERE goes out before the app has sent the LEAVE of his first
        // join, which his clock therefore stamps later.
        assertTrue(groups.onBeacon("bob", "g1", here(ids[0], 6), stamp = 300))
        groups.onBeacon("bob", "g1", leaving(ids[0], 5), stamp = 310)
        assertNull(groups.talkKey("bob", 5))
        assertEquals(ids[0], groups.talkKey("bob", 6)?.sid)
        assertEquals(setOf("bob"), groups.state.value?.inCall)
        // The old key stays retired: its HERE re-aired gives nothing back.
        assertFalse(groups.onBeacon("bob", "g1", here(ids[0], 5), stamp = 100))
        // The same, for a key this phone never held: Carol's first join ended before this phone joined.
        assertTrue(groups.onBeacon("carol", "g1", here(ids[0], 8), stamp = 300))
        groups.onBeacon("carol", "g1", leaving(ids[0], 7), stamp = 310)
        assertEquals(ids[0], groups.talkKey("carol", 8)?.sid)
        assertEquals(setOf("bob", "carol"), groups.state.value?.inCall)
        // Her LEAVE of the key she speaks under now does take her out.
        groups.onBeacon("carol", "g1", leaving(ids[0], 8), stamp = 400)
        assertNull(groups.talkKey("carol", 8))
        assertEquals(setOf("bob"), groups.state.value?.inCall)
        // A phone not in the session keeps offering Bob's: his earlier join's LEAVE never took him out of it.
        val other = manager()
        other.onBeacon("bob", "g1", here(ids[0], 6), stamp = 300)
        other.onBeacon("bob", "g1", leaving(ids[0], 5), stamp = 310)
        assertEquals(setOf("bob"), other.offerOn("g1")?.members)
    }

    @Test
    fun twoLonePhonesMeetInTheSessionWhoseIdOrdersFirstOnceItIsBeaconedTwice() =
        runTest(UnconfinedTestDispatcher()) {
            var minted = 0
            val groups =
                GroupCallManager(
                    enabled = true,
                    busyElsewhere = { false },
                    clock = { now },
                    newId = { "call-1" },
                    mintKey = { key(++minted) },
                )
            val left = mutableListOf<GroupCallLeft>()
            backgroundScope.launch { groups.left.toList(left) }
            groups.join(ids[1], "g1", listOf("bob"))
            groups.onBeacon("bob", "g1", here(ids[0], 5), stamp = 100)
            // One beacon (a replay, a fresh id per beacon) moves nothing.
            assertEquals(ids[1], groups.state.value?.id)
            now += 20_000
            groups.onBeacon("bob", "g1", here(ids[0], 5), stamp = 20_100)
            val s = groups.state.value!!
            assertEquals(ids[0], s.id)
            // The same call throughout, under a new key, with Bob's key held at once; the old session's LEAVE is owed,
            // and no record.
            assertEquals("call-1", s.callId)
            assertEquals(2, s.kid)
            assertEquals(ids[0], groups.talkKey("bob", 5)?.sid)
            runCurrent()
            assertEquals(listOf(GroupCallLeft("g1", ids[1], 1, "call-1", 1_000, now, record = false)), left)
        }

    @Test
    fun aSessionWithMoreMembersInItHoldsAgainstOneWhoseIdOrdersFirst() {
        val groups = manager()
        groups.join(ids[2], "g1", listOf("bob", "carol", "dave"))
        groups.onBeacon("bob", "g1", here(ids[2], 5), stamp = 100)
        // Carol alone in a session whose id orders first, beaconed twice: two of us against one.
        groups.onBeacon("carol", "g1", here(ids[0], 6), stamp = 100)
        groups.onBeacon("carol", "g1", here(ids[0], 6), stamp = 200)
        assertEquals(ids[2], groups.state.value?.id)
        // Carol and Dave in another whose id orders after ours: as many as us, so we stay.
        groups.onBeacon("carol", "g1", here(ids[3], 6), stamp = 300)
        groups.onBeacon("carol", "g1", here(ids[3], 6), stamp = 400)
        groups.onBeacon("dave", "g1", here(ids[3], 7), stamp = 100)
        assertEquals(ids[2], groups.state.value?.id)
        // Eve in it too, but she is no member of this phone's session until the group holds her: then three against two.
        groups.onBeacon("eve", "g1", here(ids[3], 8), stamp = 100)
        assertEquals(ids[2], groups.state.value?.id)
        groups.setMembers(listOf("bob", "carol", "dave", "eve"), setOf("bob", "carol", "dave", "eve"))
        groups.tick()
        assertEquals(ids[3], groups.state.value?.id)
    }

    @Test
    fun aMemberGrindingEverSmallerIdsMovesThePhoneAtMostTheHourlyCap() {
        var minted = 0
        val groups =
            GroupCallManager(enabled = true, busyElsewhere = { false }, clock = { now }, mintKey = { key(++minted) })
        val grind = List(1_000) { FrameId.new() }.sorted().reversed()
        // Our session's id orders after every id a phone mints ('z' is base64url's last), so every ground one would win.
        groups.join("z".repeat(22), "g1", listOf("mallory"))
        var stamp = 1L
        // Each id beaconed twice, a second apart: half an hour of them.
        for (sid in grind) {
            repeat(2) {
                now += 1_000
                groups.onBeacon("mallory", "g1", here(sid, 9), stamp = stamp++)
            }
        }
        // One key for the join, one per move: each move seals a LEAVE and a HERE, so the cap bounds the chain steps.
        assertEquals(1 + GroupCallManager.GLARE_PER_HOUR, minted)
    }

    @Test
    fun aChangeOfTheRosterMintsANewKeyAndABlockAloneDoesNot() {
        var minted = 0
        val groups =
            GroupCallManager(enabled = true, busyElsewhere = { false }, clock = { now }, mintKey = { key(++minted) })
        groups.join("s1", "g1", listOf("bob", "carol"), roster = setOf("bob", "carol"))
        assertEquals(1, groups.state.value?.kid)
        // Carol blocked: she is left out of what plays, and her chains are unchanged, so no key.
        groups.setMembers(listOf("bob"), setOf("bob", "carol"))
        assertEquals(1, groups.ownKey()?.kid)
        // Carol left the group: the next HERE carries a new key, sealed after the departure's rekey.
        groups.setMembers(listOf("bob"), setOf("bob"))
        assertEquals(2, groups.ownKey()?.kid)
        assertEquals(2, groups.state.value?.kid)
    }

    @Test
    fun aLeaveAndARejoinSettledIntoOneRosterStillRekeyByTheRosterClock() {
        var minted = 0
        val groups =
            GroupCallManager(enabled = true, busyElsewhere = { false }, clock = { now }, mintKey = { key(++minted) })
        val both = setOf("bob", "carol")
        groups.join("s1", "g1", listOf("bob", "carol"), roster = both)
        // The first clock after the join only sets the mark.
        groups.setMembers(listOf("bob", "carol"), both, clock = 1_000)
        assertEquals(1, groups.ownKey()?.kid)
        // Carol left and came back inside one settle: the roster is as it was, the clock is not.
        groups.setMembers(listOf("bob", "carol"), both, clock = 5_000)
        assertEquals(2, groups.ownKey()?.kid)
        // The same clock again (a block, say) is no roster change.
        now += GroupCallManager.REKEY_FLOOR_MS
        groups.setMembers(listOf("bob"), both, clock = 5_000)
        assertEquals(2, groups.ownKey()?.kid)
    }

    @Test
    fun aMemberFlippingLeaveAndRejoinMintsNoMoreThanTheDaysRekeysAndAHeldBackOneComesOnATick() {
        var minted = 0
        val groups =
            GroupCallManager(enabled = true, busyElsewhere = { false }, clock = { now }, mintKey = { key(++minted) })
        val both = setOf("bob", "carol")
        groups.join(ids[3], "g1", listOf("bob", "carol"), roster = both)
        // Carol leaves the group: a new key at once.
        groups.setMembers(listOf("bob"), setOf("bob"))
        assertEquals(2, groups.ownKey()?.kid)
        // She comes back 3 s later, inside the floor: the key she can open waits for the first tick past it.
        now += 3_000
        groups.setMembers(listOf("bob", "carol"), both)
        assertEquals(2, groups.ownKey()?.kid)
        now += GroupCallManager.REKEY_FLOOR_MS
        groups.tick()
        assertEquals(3, groups.ownKey()?.kid)
        // Half an hour of her flipping every 4.5 s, each settled flip a roster change: the day's rekeys are spent.
        repeat(400) { i ->
            now += 4_500
            if (i % 2 == 0) groups.setMembers(listOf("bob"), setOf("bob")) else groups.setMembers(listOf("bob", "carol"), both)
            groups.tick()
        }
        assertEquals(1 + GroupCallManager.REKEYS_PER_DAY, minted)
        // Nor does glare mint for her: a move after a change of the roster spends a rekey too.
        groups.onBeacon("bob", "g1", here(ids[0], 5), stamp = 100)
        groups.onBeacon("bob", "g1", here(ids[0], 5), stamp = 200)
        groups.onBeacon("carol", "g1", here(ids[0], 6), stamp = 100)
        assertEquals(ids[3], groups.state.value?.id)
        assertEquals(1 + GroupCallManager.REKEYS_PER_DAY, minted)
        // A day after the first rekey, the held-back one comes.
        now += 24 * 3_600_000L
        groups.tick()
        assertEquals(2 + GroupCallManager.REKEYS_PER_DAY, minted)
        assertEquals(minted, groups.state.value?.kid)
    }

    @Test
    fun leavingEmitsTheRecordAndLeavingTheGroupLeavesTheLeaveToTheCaller() =
        runTest(UnconfinedTestDispatcher()) {
            val groups = manager()
            val left = mutableListOf<GroupCallLeft>()
            backgroundScope.launch { groups.left.toList(left) }
            groups.join("s1", "g1", listOf("bob"))
            assertNull(groups.leaveGroup("g2"))
            now += 5_000
            val ended = groups.leaveGroup("g1")
            val kid = groups.latest.value!!.kid
            assertEquals(GroupCallLeft("g1", "s1", kid, "session-1", 1_000, 6_000, record = true, sendLeave = false), ended)
            groups.join("s2", "g1", listOf("bob"))
            assertTrue(groups.leave())
            runCurrent()
            assertEquals(listOf(true, true), left.map { it.record })
            assertEquals(listOf(false, true), left.map { it.sendLeave })
        }

    // ---- SpeakerBursts ----

    @Test
    fun burstsAreNumberedInTheOrderEachBeganToArrive() {
        val bursts = SpeakerBursts()
        assertEquals(0, bursts.number("bob", 4, at = 0))
        assertEquals(1, bursts.number("carol", 0, at = 10))
        // A later chunk of a numbered burst keeps its number.
        assertEquals(0, bursts.number("bob", 4, at = 20))
        assertEquals(2, bursts.number("bob", 5, at = 30))
        assertEquals("bob", bursts.speakerOf(0))
        assertEquals("carol", bursts.speakerOf(1))
        assertNull(bursts.speakerOf(3))
    }

    @Test
    fun aSpeakersBurstBehindOneAlreadyNumberedIsLateUnlessTheyWereQuietLongEnough() {
        val bursts = SpeakerBursts(restartMs = 1_000)
        bursts.number("bob", 4, at = 0)
        bursts.number("bob", 5, at = 100)
        assertNull(bursts.number("bob", 3, at = 200))
        // A phone that left and joined again counts from 0: late until the window from Bob's last burst numbered runs
        // out, however many late chunks come meanwhile.
        assertNull(bursts.number("bob", 0, at = 1_099))
        assertEquals(2, bursts.number("bob", 0, at = 1_150))
        assertEquals(3, bursts.number("bob", 1, at = 1_300))
    }

    @Test
    fun onlyTheLatestBurstsAreRemembered() {
        val bursts = SpeakerBursts(keep = 2)
        bursts.number("bob", 0, at = 0)
        bursts.number("bob", 1, at = 1)
        bursts.number("bob", 2, at = 2)
        assertNull(bursts.speakerOf(0))
        assertEquals("bob", bursts.speakerOf(2))
        // Forgotten, and behind the speaker's newest: still late, never played again as new.
        assertNull(bursts.number("bob", 0, at = 3))
    }

    @Test
    fun aMemberOpeningBurstAfterBurstForgetsOnlyItsOwnNeverAnothersPlayingOne() {
        val bursts = SpeakerBursts(keep = 4)
        val bobs = bursts.number("bob", 4, at = 0)
        // Mallory floods one fresh burst number after another while Bob's burst plays.
        repeat(64) { bursts.number("mallory", it, at = 1L + it) }
        // Bob's next chunk is still his playing burst, and still his.
        assertEquals(bobs, bursts.number("bob", 4, at = 100))
        assertEquals("bob", bursts.speakerOf(bobs!!))
    }

    @Test
    fun twoSpeakersInterleavedPlayOneAfterTheOtherInArrivalOrder() {
        val bursts = SpeakerBursts()
        val queue = TalkQueue()

        fun offer(
            speaker: String,
            b: Int,
            q: Int,
            e: Boolean,
            at: Long,
        ) {
            val local = bursts.number(speaker, b, at) ?: error("burst $b of $speaker taken as late")
            queue.offer(TalkChunk(local, q, byteArrayOf(q.toByte()), e), at)
        }
        // Bob began first; Carol's chunks land between his.
        offer("bob", 7, 0, e = false, at = 0)
        offer("carol", 2, 0, e = false, at = 10)
        offer("bob", 7, 1, e = true, at = 20)
        offer("carol", 2, 1, e = true, at = 30)
        val played = mutableListOf<String>()
        while (true) {
            val step = queue.poll(40) as? Step.Play ?: break
            played += "${bursts.speakerOf(step.burst)}:${step.audio[0]}"
        }
        assertEquals(listOf("bob:0", "bob:1", "carol:0", "carol:1"), played)
    }
}
