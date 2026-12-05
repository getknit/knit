package app.getknit.knit.ui.call

import app.getknit.knit.call.GroupCallState
import app.getknit.knit.call.GroupRelayGap
import app.getknit.knit.call.TalkLink
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * [groupRelayGaps]: the group call screen's relay notice as it changes (docs/VOICE_CALLS.md C-3.15-21). It follows the
 * session's group, looks again on a clock for what arrives on no flow (a ticket, a member's flag, a relay's hello), and
 * says nothing outside a session or once it ends.
 */
@OptIn(ExperimentalCoroutinesApi::class) // runCurrent and advanceTimeBy
class GroupRelayGapsTest {
    // What the mesh answers for each group now; the test moves it between looks.
    private val answers = HashMap<String, GroupRelayGap?>()
    private val asked = mutableListOf<String>()

    private val links =
        object : TalkLinks {
            override fun linkTo(
                peerId: String,
                peerTicketed: () -> Boolean,
            ): Flow<TalkLink> = emptyFlow()

            override fun raise(peerId: String): Boolean = false

            override fun pathTo(
                peerId: String,
                peerTicketed: Boolean,
                castToo: Boolean,
            ): TalkPath = TalkPath.NONE

            override suspend fun groupRelayGap(groupId: String): GroupRelayGap? {
                asked += groupId
                return answers[groupId]
            }
        }

    private fun session(groupId: String) = GroupCallState(id = "s-$groupId", groupId = groupId, members = listOf("a"), joinedAt = 0L)

    @Test
    fun theNoticeFollowsTheSessionsGroupOnTheClockAndClearsWhenTheSessionEnds() =
        runTest {
            val sessions = MutableStateFlow<GroupCallState?>(null)
            val seen = mutableListOf<GroupRelayGap?>()
            val job = launch { groupRelayGaps(links, sessions).collect { seen += it } }
            runCurrent()
            assertEquals("outside a session, nothing is asked", listOf<GroupRelayGap?>(null), seen)
            assertEquals(emptyList<String>(), asked)

            answers["g-1"] = GroupRelayGap.LOCKED
            sessions.value = session("g-1")
            runCurrent()
            assertEquals(listOf(null, GroupRelayGap.LOCKED), seen)

            // A member's flag unlocks the casts: the next look, one clock later, clears it.
            answers["g-1"] = null
            advanceTimeBy(LOOK_MS - 1)
            runCurrent()
            assertEquals(listOf(null, GroupRelayGap.LOCKED), seen)
            advanceTimeBy(1)
            runCurrent()
            assertEquals(listOf(null, GroupRelayGap.LOCKED, null), seen)

            answers["g-2"] = GroupRelayGap.NO_CASTS
            sessions.value = session("g-2")
            runCurrent()
            assertEquals(GroupRelayGap.NO_CASTS, seen.last())

            sessions.value = null
            runCurrent()
            assertEquals("the session ended", null, seen.last())
            val looks = asked.size
            advanceTimeBy(LOOK_MS * 3)
            runCurrent()
            assertEquals("no look outside a session", looks, asked.size)
            job.cancel()
        }

    @Test
    fun withoutTheMeshOrGroupCallsItSaysNothing() =
        runTest {
            val seen = mutableListOf<GroupRelayGap?>()
            groupRelayGaps(null, MutableStateFlow(session("g-1"))).collect { seen += it }
            groupRelayGaps(links, null).collect { seen += it }
            assertEquals(listOf<GroupRelayGap?>(null, null), seen)
            assertEquals(emptyList<String>(), asked)
        }

    private companion object {
        // WalkieTalk's GROUP_CAST_LOOK_MS.
        const val LOOK_MS = 5_000L
    }
}
