package app.getknit.knit.mesh.lab

import app.getknit.knit.mesh.spool.FakeSpool
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Who a relay is asked to subscribe for (the session-set contract §11, revisions 134 and 135): the units tier takes peers
 * accepted on their own DM thread, the roster tier peers whose one acceptance is an accepted group's roster, and a peer
 * that passes neither is subscribed for nothing.
 */
@RunWith(RobolectricTestRunner::class)
class RosterTierLabTest {
    private lateinit var lab: MeshLab

    @get:Rule
    val chaos = LabChaos.rule()

    @Before
    fun setUp() {
        lab = MeshLab()
    }

    @After
    fun tearDown() {
        lab.close()
    }

    /**
     * A relay with a store-wide scope quota. Twenty identities with no standing each send Alice one DM, and four of them sit
     * on the roster of a group Alice founded and then left. Bob shares only a group with Alice, one she founded and wrote in;
     * Carol, off the relay, is the one other member of a group Alice leaves once its scope is up.
     *
     * Oracle: Alice's group scope is subscribed, and Bob's scope with her, through the group's roster; none of the twenty
     * has a scope of Alice's, the groups she left have none either; the group converges over the relay.
     */
    @Test
    fun onlyAcceptedAndRosterPeersAreSubscribedForUnderAScopeQuota() =
        runBlocking {
            val spool = FakeSpool(scopeQuota = 8)
            val alice = lab.pqNode("alice", spool).apply { setDisplayName("Alice") }
            val bob = lab.pqNode("bob", spool).apply { setDisplayName("Bob") }
            val mallory = lab.node("mallory", board = false).apply { setDisplayName("Mallory") }
            val carol = lab.pqNode("carol").apply { setDisplayName("Carol") }
            lab.link(alice, bob)
            lab.link(alice, carol)
            lab.awaitAcquainted(alice, bob)
            lab.awaitAcquainted(alice, carol)

            val sybils = sybilsDmThrough(mallory, alice)

            // Carol's leg first: what Alice sends her around the leave has the group's founding below to reach Bob by link.
            val gone = leftOnceItsScopeIsUp(alice, carol)
            lab.unlink(alice, carol)
            val groupId = alice.createGroup(bob)
            assertTrue(alice.sendGroup(groupId, "founded"))
            lab.assertConverged(listOf(alice, bob), atLeast = 1) { groupId }
            val left = alice.createGroupWith(sybils.take(4).map { it.nodeId })
            alice.leaveGroup(left)
            // The leaves go out over the link, not the relay.
            partOnceCustodyAgrees(alice, bob)

            lab.awaitGroupScope(alice, groupId)
            val groupScope = checkNotNull(alice.scopeStatus(groupId)).scopeHex
            assertTrue(
                "alice's group scope was never subscribed",
                lab.tryAwait(1, timeoutMs = MeshLab.SPOOL_AWAIT_MS) {
                    alice.manager.refreshRelays()
                    if (groupScope in spool.subscribedScopes) 1 else 0
                },
            )
            assertTrue(
                "bob, on the group's roster, has no subscribed scope of alice's",
                lab.tryAwait(1, timeoutMs = MeshLab.SPOOL_AWAIT_MS) {
                    alice.manager.refreshRelays()
                    if (alice.dmScopeStatus(bob)?.scopeHex in spool.subscribedScopes) 1 else 0
                },
            )
            val sybilIds = sybils.mapTo(HashSet()) { it.nodeId }
            val sybilScopes =
                alice.manager
                    .spoolStatus()
                    .flatMap { it.scopes }
                    .filter { it.label in sybilIds }
            assertTrue("no scope of alice's for any of the twenty: ${sybilScopes.map { it.label }}", sybilScopes.isEmpty())
            // A leave wakes the table only where it moves a group's acceptance (one we never accepted moves none), so the
            // check re-derives until the scope is gone.
            assertTrue(
                "the group she left has no scope",
                lab.tryAwait(1, timeoutMs = MeshLab.SPOOL_AWAIT_MS) {
                    alice.manager.refreshRelays()
                    if (alice.scopeStatus(gone) == null && alice.scopeStatus(left) == null) 1 else 0
                },
            )

            // Bob's first write accepts the group on his side, which puts Alice in his plan's roster tier: an acceptance move
            // wakes the table, so this lands well inside the 60 s round that would otherwise be the only path.
            // Custody's own convergence is left the usual bound.
            assertTrue(bob.sendGroup(groupId, "over the relay"))
            assertTrue(
                "alice never read bob's post inside the round",
                lab.tryAwait(1, timeoutMs = BEFORE_THE_ROUND_MS) { alice.decrypted(groupId).count { it.second == "over the relay" } },
            )
            lab.assertConverged(listOf(alice, bob), atLeast = 2, timeoutMs = MeshLab.SPOOL_AWAIT_MS) { groupId }
        }

    /** [SYBILS] identities with no standing, each a profile and one DM to [target], flooded by [mallory] over a link. */
    private suspend fun sybilsDmThrough(
        mallory: LabNode,
        target: LabNode,
    ): List<LabSybil> {
        val sybils = (0 until SYBILS).map { LabSybil(seed = 4_100 + it, name = "S$it") }
        lab.link(mallory, target)
        sybils.forEach { sybil ->
            mallory.flood(sybil.profile(lab.clock.now()))
            mallory.flood(sybil.dm(to = target.nodeId, sentAt = lab.clock.now()))
        }
        withContext(Dispatchers.Default) { target.transport.awaitInboundDrained() }
        lab.unlink(mallory, target)
        return sybils
    }

    /** Unlinks [a] and [b] once [b] holds what [a] does, the same across two polls, with [a]'s inbound drained. */
    private suspend fun partOnceCustodyAgrees(
        a: LabNode,
        b: LabNode,
    ) {
        withContext(Dispatchers.Default) { a.transport.awaitInboundDrained() }
        var agreed: Long? = null
        lab.await(1) {
            val now = a.custodyFingerprint().takeIf { it == b.custodyFingerprint() }
            val steady = now != null && now == agreed
            agreed = now
            if (steady) 1 else 0
        }
        lab.unlink(a, b)
    }

    /**
     * A group [founder] leaves after it had a scope, with [member] its one other member: a root is minted only once every
     * other member is ratchet-capable, which no Sybil is.
     */
    private suspend fun leftOnceItsScopeIsUp(
        founder: LabNode,
        member: LabNode,
    ): String {
        val gone = founder.createGroupWith(listOf(member.nodeId))
        lab.awaitGroupScope(founder, gone)
        founder.leaveGroup(gone)
        return gone
    }

    private companion object {
        const val SYBILS = 20

        /** Under `ScopeSync`'s 60 s reconcile round, so a plan input that wakes nothing fails here instead of waiting. */
        const val BEFORE_THE_ROUND_MS = 45_000L
    }
}
