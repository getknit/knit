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
