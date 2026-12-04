package app.getknit.knit.call

import app.getknit.knit.mesh.protocol.WireEnvelope
import app.getknit.knit.transfer.GroupCredentials
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class GroupLaneControllerTest {
    private class FakeLane(
        val owner: String,
    ) : GroupLaneHandle {
        override val state = MutableStateFlow(GroupLaneState())
        override val invite = MutableStateFlow<GroupLaneTicket?>(null)
        var upNow = false
        override val up: Boolean get() = upNow
        var hosted: Pair<String, Int>? = null
        var joined: Pair<GroupLaneTicket, String>? = null
        val rotated = mutableListOf<Int>()
        val pruned = mutableListOf<Set<String>>()
        val reconnected = mutableListOf<GroupLaneTicket>()
        var stopped = false

        override fun host(
            sid: String,
            kid: Int,
        ) {
            hosted = sid to kid
            state.value = GroupLaneState(role = GroupLaneState.Role.HOST, stage = "raising", hostId = ME)
        }

        override fun join(
            ticket: GroupLaneTicket,
            sid: String,
            hostId: String,
        ) {
            joined = ticket to hostId
            state.value = GroupLaneState(role = GroupLaneState.Role.MEMBER, stage = "joining", hostId = hostId)
        }

        override fun rotate(kid: Int) {
            rotated += kid
        }

        override fun prune(members: Set<String>) {
            pruned += members
        }

        override fun reconnect(ticket: GroupLaneTicket) {
            reconnected += ticket
        }

        override fun send(wire: WireEnvelope) = Unit

        override suspend fun stop() {
            stopped = true
        }

        override fun snapshot() = state.value

        // The lane came up with [members] on it.
        fun upWith(members: List<String>) {
            upNow = true
            val s = state.value
            state.value = s.copy(stage = if (s.role == GroupLaneState.Role.HOST) "hosting" else "lane", members = members)
        }
    }

    private class FakeMesh : GroupLaneMesh {
        var host = true
        var join = true
        val invites = mutableListOf<GroupLaneTicket>()

        override fun canHost() = host

        override fun canJoin() = join

        override suspend fun sendInvite(
            groupId: String,
            sid: String,
            ticket: GroupLaneTicket,
        ) {
            invites += ticket
        }

        override suspend fun check(wire: WireEnvelope): String? = null

        override suspend fun deliver(
            wire: WireEnvelope,
            hostId: String,
        ) = Unit
    }

    private inner class Rig(
        scope: TestScope,
    ) {
        val mesh = FakeMesh()
        val lanes = mutableListOf<FakeLane>()
        var hooks: GroupLaneHooks? = null
        val calls = MutableStateFlow<GroupCallState?>(null)
        val controller =
            GroupLaneController(
                self = { ME },
                laneOf = { owner, _, h -> FakeLane(owner).also { lanes += it }.also { hooks = h } },
                mesh = mesh,
                fitness = { LaneFitness() },
                scope = scope.backgroundScope,
                clock = { scope.testScheduler.currentTime },
                timings = GroupLaneControllerTimings(),
                jitter = { 0 },
            ).also { it.start(calls) }

        val lane: FakeLane get() = lanes.last()

        fun session(
            started: Boolean = false,
            inCall: Set<String> = setOf(ME, "bob", "carol"),
            kid: Int = 1,
            id: String = SID,
        ) {
            calls.value =
                GroupCallState(
                    id = id,
                    groupId = GROUP,
                    members = listOf("bob", "carol"),
                    joinedAt = 0,
                    kid = kid,
                    inCall = inCall,
                    startedHere = started,
                )
        }
    }

    private fun ticket(
        kid: Int = 7,
        ssid: String = "DIRECT-kn-abcdefgh",
    ) = GroupLaneTicket(GroupCredentials(ssid, "passphrase-0123456789ab"), 41_000, ByteArray(32) { 1 }, kid)

    @Test
    fun theStarterHostsAtOnceAndSendsItsInviteWhenUpAndAfterEachHere() =
        runTest {
            val rig = Rig(this)
            rig.session(started = true)
            runCurrent()
            assertEquals(SID to 1, rig.lane.hosted)
            val t = ticket(kid = 1)
            rig.lane.invite.value = t
            runCurrent()
            assertEquals(listOf(t), rig.mesh.invites)
            rig.controller.onHereSent()
            runCurrent()
            assertEquals(2, rig.mesh.invites.size)
        }

    /**
     * A radio copy behind a cast (ADR 2026-12.f92p) goes up the lane only from a member of the session as the call layer
     * admits it, whatever the pipeline still has to say of its cast: never from someone not in the roster (a member who
     * left, a stranger), and from nobody once the session ends.
     */
    @Test
    fun theLaneAdmitsARadioCopyBehindACastOnlyFromAMemberOfTheSession() =
        runTest {
            val rig = Rig(this)
            assertFalse("no session", rig.controller.admits("bob"))
            rig.session(inCall = setOf(ME, "bob"))
            runCurrent()
            assertTrue(rig.controller.admits("bob"))
            assertTrue("in the roster, not yet heard in the call", rig.controller.admits("carol"))
            assertTrue(rig.controller.admits(ME))
            assertFalse("not a member", rig.controller.admits("mallory"))
            rig.calls.value = null
            runCurrent()
            assertFalse(rig.controller.admits("bob"))
        }

    @Test
    fun aMemberHoldingAnothersKeyRaisesAGroupOnlyAfterWaitingForAnInvite() =
        runTest {
            val rig = Rig(this)
            rig.session()
            runCurrent()
            assertTrue(rig.lanes.isEmpty())
            advanceTimeBy(3_000)
            runCurrent()
            assertTrue(rig.lanes.isEmpty())
            advanceTimeBy(2_000)
            runCurrent()
            assertEquals(SID to 1, rig.lane.hosted)
        }

    @Test
    fun aMemberThatCannotHostNeverRaisesOne() =
        runTest {
            val rig = Rig(this)
            rig.mesh.host = false
            rig.session(started = true)
            advanceTimeBy(30_000)
            runCurrent()
            assertTrue(rig.lanes.isEmpty())
        }

    @Test
    fun anInviteWithNoLaneJoinsTheSendersGroup() =
        runTest {
            val rig = Rig(this)
            rig.session()
            runCurrent()
            val t = ticket()
            rig.controller.onInvite("bob", GROUP, SID, t)
            runCurrent()
            assertEquals(t to "bob", rig.lane.joined)
        }

    @Test
    fun aFailedJoinIsTriedAgainUnderTheLastInviteAndNoGroupIsRaisedMeanwhile() =
        runTest {
            val rig = Rig(this)
            rig.session()
            runCurrent()
            rig.controller.onInvite("bob", GROUP, SID, ticket())
            runCurrent()
            // The radio was still busy handing over: the join fails.
            rig.lane.state.value =
                rig.lane.state.value
                    .copy(stage = "failed")
            runCurrent()
            advanceTimeBy(3_001)
            runCurrent()
            assertEquals(2, rig.lanes.size)
            assertEquals("bob", rig.lane.joined?.second)
            assertEquals(null, rig.lane.hosted)
        }

    @Test
    fun onceAnInviteWasSeenOnlyItsSilenceRaisesAGroupHere() =
        runTest {
            val rig = Rig(this)
            rig.session()
            runCurrent()
            rig.controller.onInvite("bob", GROUP, SID, ticket())
            runCurrent()
            rig.mesh.join = false
            rig.lane.state.value =
                rig.lane.state.value
                    .copy(stage = "failed")
            runCurrent()
            // No retry can join (the radio stays busy), and bob's invites stopped: no group of its own for 45 s.
            advanceTimeBy(40_000)
            runCurrent()
            assertTrue(rig.lanes.none { it.hosted != null })
            advanceTimeBy(6_000)
            runCurrent()
            assertEquals(SID to 1, rig.lane.hosted)
        }

    @Test
    fun anInviteForAnotherSessionOrGroupIsIgnored() =
        runTest {
            val rig = Rig(this)
            rig.session()
            runCurrent()
            rig.controller.onInvite("bob", GROUP, "another-session-id", ticket())
            rig.controller.onInvite("bob", "g-other", SID, ticket())
            runCurrent()
            assertTrue(rig.lanes.isEmpty())
        }

    @Test
    fun glareKeepsALaneWithMembersAndOtherwiseTheSmallerHostIdWins() =
        runTest {
            // ME = "kim": "bob" orders before it, "zed" after.
            val rig = Rig(this)
            rig.session(started = true, inCall = setOf(ME, "bob", "zed"))
            runCurrent()
            val own = rig.lane
            rig.controller.onInvite("zed", GROUP, SID, ticket())
            runCurrent()
            assertFalse(own.stopped)
            rig.controller.onInvite("bob", GROUP, SID, ticket())
            runCurrent()
            assertTrue(own.stopped)
            assertEquals("bob", rig.lane.joined?.second)

            val rig2 = Rig(this)
            rig2.session(started = true, inCall = setOf(ME, "bob", "zed"))
            runCurrent()
            rig2.lane.upWith(listOf(ME, "zed"))
            runCurrent()
            rig2.controller.onInvite("bob", GROUP, SID, ticket())
            runCurrent()
            assertFalse("a lane with members is kept", rig2.lane.stopped)
        }

    @Test
    fun theHostsNewKeyOnTheSameGroupReconnectsAndANewGroupRejoins() =
        runTest {
            val rig = Rig(this)
            rig.session()
            runCurrent()
            rig.controller.onInvite("bob", GROUP, SID, ticket(kid = 7))
            runCurrent()
            val lane = rig.lane
            lane.upWith(listOf("bob", ME))
            runCurrent()
            val rekeyed = ticket(kid = 8)
            rig.controller.onInvite("bob", GROUP, SID, rekeyed)
            runCurrent()
            assertEquals(listOf(rekeyed), lane.reconnected)
            rig.controller.onInvite("bob", GROUP, SID, ticket(kid = 9, ssid = "DIRECT-kn-zzzzzzzz"))
            runCurrent()
            assertTrue(lane.stopped)
            assertEquals(
                "DIRECT-kn-zzzzzzzz",
                rig.lane.joined
                    ?.first
                    ?.credentials
                    ?.ssid,
            )
        }

    @Test
    fun threeFailedJoinsInASessionAndThisPhoneStaysOffTheLane() =
        runTest {
            val rig = Rig(this)
            rig.mesh.host = false
            rig.session()
            runCurrent()
            repeat(3) {
                rig.controller.onInvite("bob", GROUP, SID, ticket())
                runCurrent()
                rig.lane.state.value =
                    rig.lane.state.value
                        .copy(stage = "failed")
                runCurrent()
            }
            val tries = rig.lanes.size
            rig.controller.onInvite("bob", GROUP, SID, ticket())
            runCurrent()
            assertEquals(tries, rig.lanes.size)
        }

    @Test
    fun whenTheHostIsLostTheSmallestIdOnTheLastRosterHostsNext() =
        runTest {
            val rig = Rig(this)
            rig.session(inCall = setOf(ME, "zed", "zoe"))
            runCurrent()
            rig.controller.onInvite("zed", GROUP, SID, ticket())
            runCurrent()
            rig.lane.upWith(listOf("zed", ME, "zoe"))
            rig.hooks!!.onRoster(GroupLaneFrame.Roster(listOf("zed", ME, "zoe"), emptyMap()))
            runCurrent()
            val lost = rig.lane
            lost.state.value = lost.state.value.copy(stage = "ended")
            runCurrent()
            assertTrue(lost.stopped)
            assertEquals("kim, before zoe, hosts next", SID to 1, rig.lane.hosted)
        }

    @Test
    fun aMemberThatIsNotNextWaitsForTheSuccessorsInvite() =
        runTest {
            val rig = Rig(this)
            rig.session(inCall = setOf(ME, "bob", "zed"))
            runCurrent()
            rig.controller.onInvite("zed", GROUP, SID, ticket())
            runCurrent()
            rig.lane.upWith(listOf("zed", "bob", ME))
            rig.hooks!!.onRoster(GroupLaneFrame.Roster(listOf("zed", "bob", ME), emptyMap()))
            runCurrent()
            val lost = rig.lane
            lost.state.value = lost.state.value.copy(stage = "ended")
            runCurrent()
            assertEquals(1, rig.lanes.size)
            rig.controller.onInvite("bob", GROUP, SID, ticket())
            runCurrent()
            assertEquals("bob", rig.lane.joined?.second)
        }

    @Test
    fun aHostThatDropsAMembersFramesIsLeftAndItsInvitesIgnored() =
        runTest {
            val rig = Rig(this)
            rig.mesh.host = false
            rig.session(inCall = setOf(ME, "bob", "zed"))
            runCurrent()
            rig.controller.onInvite("zed", GROUP, SID, ticket())
            runCurrent()
            val lane = rig.lane
            lane.upWith(listOf("zed", "bob", ME))
            rig.hooks!!.onRoster(GroupLaneFrame.Roster(listOf("zed", "bob", ME), emptyMap()))
            runCurrent()
            // Bob's frames keep coming over the lane for a while, then stop while the roster still names him.
            rig.controller.onLaneFrame("bob")
            advanceTimeBy(40_000)
            runCurrent()
            assertFalse(lane.stopped)
            advanceTimeBy(50_000)
            runCurrent()
            assertTrue(lane.stopped)
            rig.controller.onInvite("zed", GROUP, SID, ticket())
            runCurrent()
            assertEquals(1, rig.lanes.size)
        }

    @Test
    fun theRouteSaysWhenThisPhoneBridges() =
        runTest {
            val rig = Rig(this)
            rig.session()
            runCurrent()
            rig.controller.onInvite("bob", GROUP, SID, ticket())
            runCurrent()
            rig.lane.upWith(listOf("bob", ME))
            rig.hooks!!.onRoster(GroupLaneFrame.Roster(listOf("bob", ME), mapOf(ME to listOf("carol"))))
            runCurrent()
            val route = rig.controller.route.value
            assertTrue(route.up && route.bridging)
            assertEquals(setOf("bob", ME), route.onLane)
            assertEquals("bob", route.hostId)
        }

    @Test
    fun leavingTheSessionStopsTheLane() =
        runTest {
            val rig = Rig(this)
            rig.session(started = true)
            runCurrent()
            val lane = rig.lane
            rig.calls.value = null
            runCurrent()
            assertTrue(lane.stopped)
            assertNull(rig.controller.laneState.value)
        }

    @Test
    fun theHostRotatesItsLaneWhenItsTalkKeyMoves() =
        runTest {
            val rig = Rig(this)
            rig.session(started = true, kid = 1)
            runCurrent()
            rig.session(started = true, kid = 2)
            runCurrent()
            assertEquals(listOf(2), rig.lane.rotated)
        }

    @Test
    fun theHostDropsAMemberThatLeftTheSessionFromItsLane() =
        runTest {
            val rig = Rig(this)
            rig.session(started = true, inCall = setOf(ME, "bob", "carol"))
            runCurrent()
            rig.session(started = true, inCall = setOf(ME, "bob"))
            runCurrent()
            assertEquals(setOf(ME, "bob"), rig.lane.pruned.last())
        }

    @Test
    fun anInviteThisPhoneWillNotTakeIsWiped() =
        runTest {
            val rig = Rig(this)
            rig.session()
            runCurrent()
            val stray = ticket()
            rig.controller.onInvite("bob", GROUP, "another-session-id", stray)
            runCurrent()
            assertTrue(stray.secret.all { it == 0.toByte() })
        }

    @Test
    fun aHostAnswersAnOffLaneMembersHereWithAnInviteAtMostOnceAFloor() =
        runTest {
            val rig = Rig(this)
            rig.session(started = true)
            runCurrent()
            rig.lane.invite.value = ticket(kid = 1)
            runCurrent()
            val before = rig.mesh.invites.size
            rig.controller.onHereHeard("bob")
            rig.controller.onHereHeard("bob")
            runCurrent()
            assertEquals(before + 1, rig.mesh.invites.size)
            advanceTimeBy(5_001)
            rig.controller.onHereHeard("bob")
            runCurrent()
            assertEquals(before + 2, rig.mesh.invites.size)
            // A stranger to the session gets none.
            rig.controller.onHereHeard("mallory")
            runCurrent()
            assertEquals(before + 2, rig.mesh.invites.size)
        }

    private companion object {
        const val ME = "kim"
        const val SID = "AAAAAAAAAAAAAAAAAAAAAA"
        const val GROUP = "g-1"
    }
}
