package app.getknit.knit.call

import app.getknit.knit.call.TalkQueue.Step
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The group walkie's session (the group mesh call's Phase 1): who is in it, what it takes, and its speakers' order. */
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
        assertTrue(groups.leave())
        assertNull(groups.state.value)
        assertFalse(groups.leave())
        assertNull(groups.onTalk("bob", TalkWire.tagOf("s1")))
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
        assertEquals("s1", groups.onTalk("bob", tag))
        assertNull(groups.onTalk("mallory", tag))
        assertNull(groups.onTalk("carol", tag xor 1))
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
        groups.onTalk("bob", tag)
        val noted = groups.state.value
        now += GroupCallManager.HEARD_STEP_MS - 1
        groups.onTalk("bob", tag)
        // The state does not move with every chunk.
        assertTrue(noted === groups.state.value)
        now += 1
        groups.onTalk("bob", tag)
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
        groups.keepMembers(listOf("carol"))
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
        groups.keepMembers(listOf("carol"))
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
