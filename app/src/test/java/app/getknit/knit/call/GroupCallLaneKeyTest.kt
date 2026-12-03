package app.getknit.knit.call

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [GroupCallManager.laneKey] (ADR 2026-12.fc65): the key a lane invite opens with is the sender's newest held in the joined
 * session, never an older one of its keys, and a kid not held yet is told apart from one retired, so the mesh holds only
 * the first for the key's arrival.
 */
class GroupCallLaneKeyTest {
    private val now = 1_000L

    private fun manager() = GroupCallManager(enabled = true, busyElsewhere = { false }, clock = { now }, newId = { "session-1" })

    private fun key(b: Int) = ByteArray(GroupCallManager.KEY_BYTES) { b.toByte() }

    @Test
    fun onlyTheSendersNewestKeyOpensAnInviteWithItsSessionAndGroup() {
        val groups = manager()
        assertEquals(LaneKeyLookup.NotJoined, groups.laneKey("bob", 5))
        groups.join("s1", "g1", listOf("bob"))
        assertEquals(LaneKeyLookup.Unknown, groups.laneKey("bob", 5))
        assertEquals("not a member of the session", LaneKeyLookup.NotJoined, groups.laneKey("mallory", 5))

        groups.onTalkKey("bob", "g1", "s1", 5, key(1), stamp = 100)
        val first = groups.laneKey("bob", 5)
        assertTrue(first is LaneKeyLookup.Newest)
        first as LaneKeyLookup.Newest
        assertEquals("g1", first.groupId)
        assertEquals("s1", first.sid)
        assertArrayEquals(key(1), first.k)
        // A copy: the mesh zeroes it, and the session's own key stays whole.
        first.k.fill(0)
        assertArrayEquals(key(1), (groups.laneKey("bob", 5) as LaneKeyLookup.Newest).k)

        // A newer key: the older one is outlived while both are held, and the newer one opens.
        groups.onTalkKey("bob", "g1", "s1", 6, key(2), stamp = 200)
        assertEquals(LaneKeyLookup.Outlived, groups.laneKey("bob", 5))
        assertArrayEquals(key(2), (groups.laneKey("bob", 6) as LaneKeyLookup.Newest).k)
        assertEquals(LaneKeyLookup.Unknown, groups.laneKey("bob", 7))
    }

    @Test
    fun aRetiredKeyIsOutlivedAndLeavingEndsEveryKey() {
        val groups = manager()
        groups.join("s1", "g1", listOf("bob"))
        groups.onTalkKey("bob", "g1", "s1", 5, key(1), stamp = 100)
        groups.onTalkKey("bob", "g1", "s1", 6, key(2), stamp = 200)
        // Past the two-key overlap the older is retired for the session: still not one an invite opens under.
        groups.onTalkKey("bob", "g1", "s1", 7, key(3), stamp = 200 + GroupCallManager.KEY_OVERLAP_MS + 1)
        assertEquals(LaneKeyLookup.Outlived, groups.laneKey("bob", 5))
        groups.leave()
        assertEquals(LaneKeyLookup.NotJoined, groups.laneKey("bob", 7))
    }
}
