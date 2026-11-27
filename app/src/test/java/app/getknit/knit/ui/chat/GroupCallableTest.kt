package app.getknit.knit.ui.chat

import app.getknit.knit.data.group.GroupEntity
import app.getknit.knit.data.group.GroupMembersStore
import app.getknit.knit.mesh.protocol.Protocol
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** [groupCallable]: a group offers its Mesh call when every other member takes the ratchet seal and one runs the call. */
class GroupCallableTest {
    private fun group(
        members: List<String>,
        departed: List<String> = emptyList(),
        left: Boolean = false,
    ) = GroupEntity(
        groupId = "g-1",
        name = "",
        members = GroupMembersStore.encode(members),
        createdBy = "me",
        createdAt = 0L,
        left = left,
        departed = GroupMembersStore.encode(departed),
    )

    private val both = Protocol.CAP_RATCHET or Protocol.CAP_GROUP_WALKIE

    @Test
    fun oneOtherMemberRunningItIsEnoughWhileEveryOneTakesTheSeal() {
        val caps = mapOf("bob" to both, "carol" to Protocol.CAP_RATCHET)
        assertTrue(groupCallable(group(listOf("me", "bob", "carol")), "me") { caps[it] })
    }

    @Test
    fun noMemberRunningItOrOneWithoutTheRatchetOffersNothing() {
        val none = mapOf("bob" to Protocol.CAP_RATCHET, "carol" to Protocol.CAP_RATCHET)
        assertFalse(groupCallable(group(listOf("me", "bob", "carol")), "me") { none[it] })
        // Carol's profile unpinned or without the ratchet: no beacon could be sealed to the group.
        val missing = mapOf("bob" to both)
        assertFalse(groupCallable(group(listOf("me", "bob", "carol")), "me") { missing[it] })
    }

    @Test
    fun aDepartedMemberDoesNotCountAndALeftGroupOffersNothing() {
        // Carol left without the ratchet: she no longer gates the seal.
        val caps = mapOf("bob" to both)
        assertTrue(groupCallable(group(listOf("me", "bob", "carol"), departed = listOf("carol")), "me") { caps[it] })
        assertFalse(groupCallable(group(listOf("me", "bob"), left = true), "me") { caps[it] })
        assertFalse(groupCallable(group(listOf("me")), "me") { caps[it] })
    }
}
