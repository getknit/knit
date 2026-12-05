package app.getknit.knit.call

import app.getknit.knit.call.GroupCastPolicy.Frame
import app.getknit.knit.mesh.spool.GroupCastReach
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GroupCastPolicyTest {
    private fun casts(
        frame: Frame = Frame.CHUNK,
        forMembers: Collection<String> = listOf("me", "a", "far"),
        reachable: Set<String> = setOf("a"),
        keySafe: Boolean = true,
        remintOwed: Boolean = false,
        castable: Boolean = true,
    ) = GroupCastPolicy.casts(frame, forMembers, "me", { it in reachable }, keySafe, remintOwed, castable)

    @Test
    fun aFrameIsCastForAMemberTheRadiosDoNotReach() {
        Frame.entries.forEach { assertTrue("$it", casts(frame = it)) }
    }

    @Test
    fun aFrameEveryMemberIsReachedForIsNeverCast() {
        Frame.entries.forEach { assertFalse("$it", casts(frame = it, reachable = setOf("a", "far"))) }
    }

    @Test
    fun thisPhoneIsNeverTheReasonToCast() {
        assertFalse(casts(forMembers = listOf("me", "a"), reachable = setOf("a")))
        assertFalse(casts(forMembers = listOf("me"), reachable = emptySet()))
    }

    @Test
    fun nothingIsCastWhereNoSpoolWouldCarryIt() {
        Frame.entries.forEach { assertFalse("$it", casts(frame = it, castable = false)) }
    }

    @Test
    fun nothingIsCastWhileTheGroupsReMintIsOwed() {
        Frame.entries.forEach { assertFalse("$it", casts(frame = it, remintOwed = true)) }
    }

    @Test
    fun aKeyALeaverHoldsIsNeverCastButALeaveCarriesNoKey() {
        assertFalse(casts(frame = Frame.CHUNK, keySafe = false))
        assertFalse(casts(frame = Frame.HERE, keySafe = false))
        assertTrue(casts(frame = Frame.LEAVE, keySafe = false))
    }

    private fun gap(
        reach: GroupCastReach,
        unreached: Boolean = true,
        keySafe: Boolean = true,
        remintOwed: Boolean = false,
    ) = GroupCastPolicy.relayGap(reach, unreached, keySafe, remintOwed)

    @Test
    fun theRelaysAreNamedOnlyWhenOneOfThemIsWhyAMemberOutOfRangeHearsNothing() {
        assertEquals(GroupRelayGap.LOCKED, gap(GroupCastReach.LOCKED))
        assertEquals(GroupRelayGap.NO_CASTS, gap(GroupCastReach.NO_CASTS))
        assertNull("the relays carry it", gap(GroupCastReach.CARRIED))
        assertNull("no relay hosting the group is connected", gap(GroupCastReach.NONE))
    }

    @Test
    fun noNoticeWhileEveryMemberIsInRangeOrATicketWouldNotHelp() {
        GroupCastReach.entries.forEach { reach ->
            assertNull("$reach, everyone in range", gap(reach, unreached = false))
            assertNull("$reach, a key a leaver holds", gap(reach, keySafe = false))
            assertNull("$reach, a re-mint owed", gap(reach, remintOwed = true))
        }
    }
}
