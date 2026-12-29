package app.getknit.knit.mesh.lab

import app.getknit.knit.mesh.spool.FakeSpool
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * A pair that meets only on a relay whose `sub` records carry [CAP_UNIT] scopes while its session set changes (the
 * session-set contract §11, revisions 104 and 116): a non-crossing start and a declaration, each with the relay dropping
 * every connection mid-change. Each completes over the relay.
 */
@RunWith(RobolectricTestRunner::class)
class RelayCapSessionLabTest {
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

    /** Alice and Bob, classical, met on the radio, wrote both ways and parted, each on [spool]. */
    private suspend fun classicalPairOnTheRelay(spool: FakeSpool): Pair<LabNode, LabNode> {
        val alice = lab.node("alice", spool = spool, board = false).apply { setDisplayName("Alice") }
        val bob = lab.node("bob", spool = spool, board = false).apply { setDisplayName("Bob") }
        return partedAfterMeeting(alice, bob, postQuantum = false)
    }

    /** Alice and Bob, post-quantum and in the set, met on the radio, wrote both ways and parted, each on [spool]. */
    private suspend fun setPairOnTheRelay(spool: FakeSpool): Pair<LabNode, LabNode> {
        val alice = lab.pqNode("alice", spool).apply { setDisplayName("Alice") }
        val bob = lab.pqNode("bob", spool).apply { setDisplayName("Bob") }
        val pair = partedAfterMeeting(alice, bob, postQuantum = true)
        assertTrue("in the set", alice.sessionSetWith(bob) != null && bob.sessionSetWith(alice) != null)
        return pair
    }

    private suspend fun partedAfterMeeting(
        alice: LabNode,
        bob: LabNode,
        postQuantum: Boolean,
    ): Pair<LabNode, LabNode> {
        lab.link(alice, bob)
        lab.awaitAcquainted(alice, bob)
        lab.befriend(alice, bob)
        if (postQuantum) {
            lab.awaitPinned(bob, alice, alice.publishedVersion())
            lab.awaitPinned(alice, bob, bob.publishedVersion())
        }
        assertTrue(alice.sendDm(bob, "alice opens"))
        assertTrue(bob.sendDm(alice, "bob answers"))
        lab.assertConverged(listOf(alice, bob), atLeast = 2, conversation = dmThreadOf(alice, bob))
        lab.unlink(alice, bob)
        lab.awaitDmScope(alice, bob)
        lab.awaitDmScope(bob, alice)
        return alice to bob
    }

    /** The classical pair goes post-quantum apart, and each pins the other's new keys over the relay. */
    private suspend fun postQuantumApart(
        alice: LabNode,
        bob: LabNode,
    ) {
        lab.goPostQuantum(alice, bob)
        lab.awaitPinned(bob, alice, alice.publishedVersion(), timeoutMs = MeshLab.SPOOL_AWAIT_MS)
        lab.awaitPinned(alice, bob, bob.publishedVersion(), timeoutMs = MeshLab.SPOOL_AWAIT_MS)
    }

    /** Whether [to] reads [body] from [from] within [MeshLab.SPOOL_AWAIT_MS], over the relay. */
    private suspend fun readsOverTheRelay(
        from: LabNode,
        to: LabNode,
        body: String,
    ): Boolean =
        lab.tryAwait(1, timeoutMs = MeshLab.SPOOL_AWAIT_MS) {
            from.manager.refreshRelays()
            to.manager.refreshRelays()
            to.count(from, body)
        }

    /** The pair reads each other both ways over the relay, then converges. */
    private suspend fun convergesOverTheRelay(
        a: LabNode,
        b: LabNode,
        atLeast: Int,
    ) {
        assertTrue(a.sendDm(b, "${a.name} after the change"))
        assertTrue("${b.name} never read it\n${lab.report(listOf(a, b))}", readsOverTheRelay(a, b, "${a.name} after the change"))
        assertTrue(b.sendDm(a, "${b.name} after the change"))
        assertTrue("${a.name} never read it\n${lab.report(listOf(a, b))}", readsOverTheRelay(b, a, "${b.name} after the change"))
        lab.assertConverged(listOf(a, b), atLeast = atLeast, timeoutMs = MeshLab.SPOOL_AWAIT_MS, conversation = dmThreadOf(a, b))
    }

    /**
     * A non-crossing start: Alice writes first post-quantum while the relay keeps her pushes back, so the change is under way
     * and unfinished when the relay drops every connection; then it takes them, and Bob reads it.
     */
    private suspend fun start(cap: Int): Pair<LabNode, LabNode> {
        val spool = FakeSpool(maxScopes = cap)
        val (alice, bob) = classicalPairOnTheRelay(spool)
        postQuantumApart(alice, bob)
        alice.holdRelayPushes()
        assertTrue(alice.sendDm(bob, "alice starts"))
        spool.dropSockets()
        assertEquals("bob read the start before the drop", 0, bob.count(alice, "alice starts"))
        alice.releaseRelayPushes()
        return alice to bob
    }

    /**
     * A declaration: Alice declares a loss while the relay keeps her pushes back, so the relay drops every connection before
     * Bob has heard it; then it takes them.
     */
    private suspend fun declaration(cap: Int): Pair<LabNode, LabNode> {
        val spool = FakeSpool(maxScopes = cap)
        val (alice, bob) = setPairOnTheRelay(spool)
        alice.holdRelayPushes()
        assertEquals(null, alice.resetSession(bob))
        spool.dropSockets()
        assertEquals("bob heard the loss before the drop", 0L, bob.metrics.keys().dmLossesHeard)
        alice.releaseRelayPushes()
        return alice to bob
    }

    /** Oracle: Bob reads the start, both write again under it, and the pair converges, all over the relay. */
    @Test
    fun aNonCrossingStartCompletesOverARelayWithRoomForTheUnit() =
        runBlocking {
            val (alice, bob) = start(CAP_UNIT)
            assertTrue("bob never read the start\n${lab.report(listOf(alice, bob))}", readsOverTheRelay(alice, bob, "alice starts"))
            convergesOverTheRelay(alice, bob, atLeast = 5)
        }

    /** Oracle: Bob hears the loss and writes under it, Alice reads that, and the pair converges, all over the relay. */
    @Test
    fun aDeclarationCompletesOverARelayWithRoomForTheUnit() =
        runBlocking {
            val (alice, bob) = declaration(CAP_UNIT)
            assertTrue(
                "bob never heard alice's loss\n${lab.report(listOf(alice, bob))}",
                lab.tryAwait(1, timeoutMs = MeshLab.SPOOL_AWAIT_MS) {
                    alice.manager.refreshRelays()
                    bob.manager.refreshRelays()
                    if (bob.metrics.keys().dmLossesHeard >= 1) 1 else 0
                },
            )
            convergesOverTheRelay(bob, alice, atLeast = 4)
        }

    private companion object {
        // Room for a peer's unit: two scopes through a change (§11).
        const val CAP_UNIT = 2
    }
}
