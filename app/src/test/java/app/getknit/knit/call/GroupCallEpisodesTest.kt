package app.getknit.knit.call

import app.getknit.knit.data.message.CallRecord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** [GroupCallEpisodes]: one card per group call, from its first sight to its end (ADR 2026-11.ry36, 2026-12-01). */
class GroupCallEpisodesTest {
    private var minted = 0
    private val episodes = GroupCallEpisodes(newId = { "c${minted++}" })

    private fun offer(
        vararg members: String,
        sid: String = "s1",
        group: String = "g",
    ) = mapOf(group to GroupCallOffer(group, sid, members.toSet()))

    private fun session(
        vararg inCall: String,
        endedAt: Long? = null,
        group: String = "g",
    ) = GroupCallState(id = "s1", groupId = group, members = inCall.toList(), joinedAt = 0L, inCall = inCall.toSet(), endedAt = endedAt)

    private fun update(
        now: Long,
        offers: Map<String, GroupCallOffer> = emptyMap(),
        session: GroupCallState? = null,
    ) = episodes.update(offers, session, "me", now)

    @Test
    fun anOfferOpensOneCardThatEndsOnlyOnceTheGraceHasPassed() {
        val first = update(0L, offer("alex")).single()
        assertEquals("g", first.groupId)
        assertEquals(0L, first.startedAt)
        assertEquals(listOf("alex"), first.record.participants)
        assertNull(first.record.joinedMs)
        assertNull(first.record.endedAt)
        assertEquals(CallRecord.rowId("c0"), episodes.live(offer("alex"), null, "me").getValue("g").rowId)
        // Nothing the card shows changed: no write.
        assertTrue(update(5_000L, offer("alex")).isEmpty())
        // Off, inside the grace: not on, not ended yet.
        assertTrue(update(10_000L).isEmpty())
        assertTrue(episodes.live(emptyMap(), null, "me").isEmpty())
        // A millisecond short of the grace, still open.
        assertTrue(update(5_000L + GroupCallEpisodes.GRACE_MS - 1).isEmpty())
        val ended = update(5_000L + GroupCallEpisodes.GRACE_MS).single()
        assertEquals(5_000L, ended.record.endedAt)
        assertEquals(5_000L, ended.record.durationMs)
        assertFalse(episodes.anyOpen)
    }

    @Test
    fun joiningAndLeavingCountsThisPhonesTimeInIt() {
        update(0L, offer("alex"))
        val joined = update(10_000L, session = session("alex")).single()
        assertEquals(listOf("alex", "me"), joined.record.participants)
        assertEquals(0L, joined.record.joinedMs)
        // While in it nothing changes: no write until the seen step.
        assertTrue(update(40_000L, session = session("alex")).isEmpty())
        val left = update(75_000L, offer("alex"), session("alex", endedAt = 70_000L)).single()
        assertEquals(60_000L, left.record.joinedMs)
        assertFalse(episodes.live(offer("alex"), session("alex", endedAt = 70_000L), "me").getValue("g").joined)
    }

    @Test
    fun aMemberWhoseHeresLapsedButWhoseBurstPlayedIsListedOnTheCard() {
        // Alex's HEREs stopped reaching this phone while her bursts still played (the field run of 2026-12-04): she is
        // out of the beacons' view and in the call's, and the card lists her as the call screen does.
        val spoke = session().copy(members = listOf("alex"), spoke = setOf("alex"))
        val joined = update(0L, session = spoke).single()
        assertEquals(listOf("alex", "me"), joined.record.participants)
        assertEquals(setOf("alex", "me"), episodes.live(emptyMap(), spoke, "me").getValue("g").inIt)
    }

    @Test
    fun aGlareMoveAndARestartInsideTheGraceKeepOneCardAndAfterItANewOne() {
        update(0L, offer("alex", sid = "s1"))
        update(30_000L)
        update(60_000L, offer("bob", sid = "s2"))
        assertEquals(1, minted)
        assertEquals(listOf("alex", "bob"), update(60_000L + GroupCallEpisodes.GRACE_MS).single().record.participants)
        update(60_000L + 2 * GroupCallEpisodes.GRACE_MS, offer("alex"))
        assertEquals(2, minted)
    }

    @Test
    fun pastTheHourlyCapACallFoldsIntoTheGroupsLastCard() {
        var t = 0L
        repeat(GroupCallEpisodes.PER_HOUR) {
            update(t, offer("alex"))
            t += GroupCallEpisodes.GRACE_MS
            update(t)
            t += 1_000L
        }
        assertEquals(GroupCallEpisodes.PER_HOUR, minted)
        val folded = update(t, offer("mallory")).single()
        assertEquals("c${GroupCallEpisodes.PER_HOUR - 1}", folded.record.id)
        assertNull("folded back open", folded.record.endedAt)
        assertEquals(GroupCallEpisodes.PER_HOUR, minted)
        // Another group has its own cap.
        update(t, offer("alex", group = "h") + offer("mallory"))
        assertEquals(GroupCallEpisodes.PER_HOUR + 1, minted)
        // An hour after the first card, the cap has room again: the next call gets a card of its own.
        update(t + GroupCallEpisodes.GRACE_MS)
        update(60 * 60_000L, offer("alex"))
        assertEquals(GroupCallEpisodes.PER_HOUR + 2, minted)
    }

    @Test
    fun aCardOnWithNothingChangingIsWrittenEverySeenStepForItsEndAfterARestart() {
        update(0L, offer("alex"))
        assertTrue(update(GroupCallEpisodes.SEEN_STEP_MS - 1, offer("alex")).isEmpty())
        val seen = update(GroupCallEpisodes.SEEN_STEP_MS, offer("alex")).single()
        assertEquals(GroupCallEpisodes.SEEN_STEP_MS, seen.record.lastSeenAt)
        assertNull(seen.record.endedAt)
        // A card a process death left open reads as ended at its last sight.
        assertEquals(GroupCallEpisodes.SEEN_STEP_MS, seen.record.durationMs)
    }

    @Test
    fun onlyACardsFirstWriteMayInsertItAndARetiredCardIsNeverWrittenOrFoldedIntoAgain() {
        val first = update(0L, offer("alex")).single()
        assertTrue(first.first)
        val second = update(1_000L, offer("alex", "bob")).single()
        assertFalse(second.first)
        // The person deleted it: nothing of this call is written again, and it is not on.
        episodes.retire("g", first.record.id)
        assertTrue(update(2_000L, offer("alex", "bob", "carol")).isEmpty())
        assertTrue(episodes.live(offer("alex"), null, "me").isEmpty())
        assertTrue(update(2_000L + GroupCallEpisodes.GRACE_MS).isEmpty())
        // Past the hourly cap a call would fold into the group's last card; a retired one stays gone.
        var t = 2_000L + 2 * GroupCallEpisodes.GRACE_MS
        repeat(GroupCallEpisodes.PER_HOUR - 1) {
            update(t, offer("alex"))
            t += GroupCallEpisodes.GRACE_MS
            update(t)
            t += 1_000L
        }
        val last = "c${GroupCallEpisodes.PER_HOUR - 1}"
        episodes.retire("g", last)
        assertTrue(update(t, offer("mallory")).isEmpty())
    }
}
