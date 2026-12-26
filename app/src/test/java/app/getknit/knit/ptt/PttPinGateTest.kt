package app.getknit.knit.ptt

import app.getknit.knit.data.GroupRepository
import app.getknit.knit.data.group.GroupEntity
import app.getknit.knit.data.group.GroupMembersStore
import app.getknit.knit.data.message.Conversations
import app.getknit.knit.data.settings.PttTarget
import app.getknit.knit.data.settings.PttTargetKind.DM
import app.getknit.knit.data.settings.PttTargetKind.GROUP
import app.getknit.knit.ui.OfferedConversations
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

/** GitHub #71: which conversations a button nobody is looking at may send a note to. */
class PttPinGateTest {
    private val group = Conversations.groupIdFor(listOf(ME, PEER))
    private var row: GroupEntity? =
        GroupEntity(groupId = group, name = "", members = GroupMembersStore.encode(listOf(ME, PEER)), createdBy = ME, createdAt = 1L)

    /** What the chat list offers; everything, unless a test says otherwise. */
    private val offered = mockk<OfferedConversations> { coEvery { isOffered(any()) } returns true }
    private val groups = mockk<GroupRepository> { coEvery { find(any()) } answers { row } }

    // On the test's own clock, or the check's limit would pass in no time while a real thread worked.
    private fun TestScope.gate() = PttPinGate(lazyOf(offered), lazyOf(groups), { ME }, StandardTestDispatcher(testScheduler))

    @Test
    fun anOfferedDmAndAJoinedGroupMayGetANote() =
        runTest {
            val gate = gate()
            assertEquals(PttPin.Dm(PEER), gate.check(PttTarget(PEER, DM)))
            assertEquals(group, (gate.check(PttTarget(group, GROUP)) as PttPin.Group).info.id)
        }

    @Test
    fun aConversationTheChatListDoesNotOfferIsGone() =
        runTest {
            val gate = gate()
            coEvery { offered.isOffered(any()) } returns false
            assertEquals(PttPin.Gone, gate.check(PttTarget(PEER, DM)))
            assertEquals(PttPin.Gone, gate.check(PttTarget(group, GROUP)))
        }

    /** The chat list offers every one of these; the pin says "a DM" or "a group", and none is. */
    @Test
    fun aRoomIsNeverAPinWhateverKindItClaims() =
        runTest {
            val gate = gate()
            val commons = Conversations.COMMONS_PREFIX + "x"
            val rooms = listOf(Conversations.NEARBY, Conversations.MESHTASTIC, Conversations.MESHCORE_PUBLIC, commons)
            for (id in rooms + group) assertEquals(id, PttPin.Gone, gate.check(PttTarget(id, DM)))
            for (id in rooms + PEER) assertEquals(id, PttPin.Gone, gate.check(PttTarget(id, GROUP)))
        }

    @Test
    fun aGroupLeftMissingOrWithoutUsInItIsGone() =
        runTest {
            val gate = gate()
            val joined = checkNotNull(row)
            for (now in listOf(joined.copy(left = true), joined.copy(members = GroupMembersStore.encode(listOf(PEER))), null)) {
                row = now
                assertEquals("$now", PttPin.Gone, gate.check(PttTarget(group, GROUP)))
            }
        }

    /** `ConversationGate` lets a thread open when it cannot tell; a button that records unseen must not. */
    @Test
    fun aCheckThatFailsOrHangsRefusesAndIsNotAnAnswer() =
        runTest {
            val gate = gate()
            coEvery { offered.isOffered(any()) } throws IllegalStateException("storage")
            assertEquals(PttPin.Unknown, gate.check(PttTarget(PEER, DM)))
            coEvery { offered.isOffered(any()) } coAnswers { awaitCancellation() }
            assertEquals(PttPin.Unknown, gate.check(PttTarget(PEER, DM)))
        }

    private companion object {
        const val ME = "me"
        const val PEER = "peer"
    }
}
