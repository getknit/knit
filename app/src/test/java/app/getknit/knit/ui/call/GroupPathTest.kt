package app.getknit.knit.ui.call

import app.getknit.knit.call.GroupCallState
import app.getknit.knit.call.TalkLink
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * [groupPath], [pathMembers] and [groupLinks]: a group session's way to the members in its call, as a group frame goes
 * (radios alone, one relay hop, a cast where the group casts).
 */
@OptIn(ExperimentalCoroutinesApi::class) // runCurrent
class GroupPathTest {
    @Test
    fun theBestRadioWayToAnyMemberIsTheSessions() {
        assertEquals(TalkPath.WIFI_AWARE, groupPath(listOf(TalkPath.BLUETOOTH, TalkPath.WIFI_AWARE, TalkPath.FLOODED)))
        assertEquals(TalkPath.FLOODED, groupPath(listOf(TalkPath.NONE, TalkPath.FLOODED)))
    }

    @Test
    fun aMemberReachedOnlyByARelayOrADirectLinkIsNoWayForAGroupFrameThatIsNotCast() {
        // The 1:1 card's "Through the relay · cast" on a group burst (2026-11-25): without group casts a group frame is
        // never cast.
        assertEquals(TalkPath.NONE, groupPath(listOf(TalkPath.SPOOL, TalkPath.CAST_UNSEEN, TalkPath.DIRECT_LINK)))
        assertEquals(TalkPath.NONE, groupPath(emptyList()))
    }

    @Test
    fun aFadingBluetoothLinkReadsAsBluetoothWithNoRelayBesideIt() {
        assertEquals(TalkPath.BLUETOOTH, groupPath(listOf(TalkPath.FADING, TalkPath.SPOOL)))
    }

    @Test
    fun whereTheGroupCastsAMemberNoRadioReachesGoesThroughTheRelay() {
        // ADR 2026-12.f92p: heard in the call, the relay carries it; not heard yet, the cast goes to nobody we know of.
        assertEquals(TalkPath.SPOOL, groupPath(listOf(TalkPath.NONE, TalkPath.DIRECT_LINK), casts = true, heard = listOf(false, true)))
        assertEquals(TalkPath.CAST_UNSEEN, groupPath(listOf(TalkPath.SPOOL), casts = true, heard = listOf(false)))
        // A radio way is still the session's best.
        assertEquals(TalkPath.BLUETOOTH, groupPath(listOf(TalkPath.NONE, TalkPath.BLUETOOTH), casts = true, heard = listOf(true, true)))
    }

    @Test
    fun aGroupLinkIsTheRelayOnlyWhereTheGroupCasts() {
        assertEquals(TalkLink.SPOOL, groupLink(TalkLink.NONE, casts = true))
        assertEquals(TalkLink.SPOOL, groupLink(TalkLink.DIRECT_LINK, casts = true))
        assertEquals(TalkLink.NONE, groupLink(TalkLink.SPOOL, casts = false))
        assertEquals(TalkLink.NONE, groupLink(TalkLink.DIRECT_LINK, casts = false))
        assertEquals(TalkLink.DIRECT, groupLink(TalkLink.DIRECT, casts = true))
        assertEquals(TalkLink.MESH, groupLink(TalkLink.MESH, casts = false))
    }

    @Test
    fun onlyTheMembersInTheCallAreCountedAndTheWholeRosterWhileNoneIs() {
        val roster = listOf("alex", "dae", "emma")
        assertEquals(listOf("alex", "emma"), pathMembers(roster, connected = setOf("emma", "alex")))
        // Nobody listed yet: a first listener comes by any member's way.
        assertEquals(roster, pathMembers(roster, connected = emptySet()))
        // Someone listed who is no longer on the roster counts for nothing, and does not empty it.
        assertEquals(roster, pathMembers(roster, connected = setOf("gone")))
    }

    @Test
    fun aMemberOutsideTheCallInBluetoothRangeIsNotTheSessionsLink() =
        runTest {
            // The field run of 2026-12-05: Dae, on the roster but never in the call, came into Bluetooth range while the
            // only member in the call was reached through the relay.
            val links = fakeLinks(mapOf("alex" to TalkLink.SPOOL, "dae" to TalkLink.DIRECT))
            val group = GroupCallState(id = "s", groupId = "g", members = listOf("alex", "dae"), joinedAt = 0L)
            val connected = MutableStateFlow(emptySet<String>())
            val seen = mutableListOf<TalkLink>()
            val job = launch { groupLinks(links, group, connected) {}.collect { seen += it } }
            runCurrent()
            assertEquals("before anyone is in the call, the roster's best", TalkLink.DIRECT, seen.last())

            connected.value = setOf("alex")
            runCurrent()
            assertEquals(TalkLink.SPOOL, seen.last())

            connected.value = setOf("alex", "dae")
            runCurrent()
            assertEquals(TalkLink.DIRECT, seen.last())
            job.cancel()
        }

    @Test
    fun withNoCastsAMemberInTheCallReachedOnlyByTheRelayIsNoLinkWhateverTheRosterHas() =
        runTest {
            val links = fakeLinks(mapOf("alex" to TalkLink.SPOOL, "dae" to TalkLink.MESH), casts = false)
            val group = GroupCallState(id = "s", groupId = "g", members = listOf("alex", "dae"), joinedAt = 0L)
            val seen = mutableListOf<TalkLink>()
            val job = launch { groupLinks(links, group, flowOf(setOf("alex"))) {}.collect { seen += it } }
            runCurrent()
            assertEquals(listOf(TalkLink.NONE), seen)
            job.cancel()
        }

    private fun fakeLinks(
        byMember: Map<String, TalkLink>,
        casts: Boolean = true,
    ) = object : TalkLinks {
        override fun linkTo(
            peerId: String,
            peerTicketed: () -> Boolean,
        ): Flow<TalkLink> = flowOf(byMember.getValue(peerId))

        override fun raise(peerId: String): Boolean = false

        override fun pathTo(
            peerId: String,
            peerTicketed: Boolean,
            castToo: Boolean,
        ): TalkPath = TalkPath.NONE

        override suspend fun groupCasts(groupId: String): Boolean = casts
    }
}
