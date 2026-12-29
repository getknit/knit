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

/** A set peer's init that reaches this phone through a relay alone, never a radio (the session-set contract, revision 138). */
@RunWith(RobolectricTestRunner::class)
class SpoolInitLabTest {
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
     * A set pair parted on the radios. Bob declares a loss: his frame carries his new session's init and travels only through
     * the relay. Alice pulls it from a scope of theirs, adds the session and opens it; Bob's next DM, sealed under it, opens
     * too.
     *
     * Oracle: Alice holds one more session with Bob and heard the loss; she reads Bob's DM; the pair converges.
     */
    @Test
    fun aSetPeersInitOverTheRelayAloneAddsItsSessionAndOpens() =
        runBlocking {
            val spool = FakeSpool()
            val alice = lab.pqNode("alice", spool).apply { setDisplayName("Alice") }
            val bob = lab.pqNode("bob", spool).apply { setDisplayName("Bob") }
            lab.link(alice, bob)
            lab.awaitAcquainted(alice, bob)
            lab.befriend(alice, bob)
            lab.awaitPinned(bob, alice, alice.publishedVersion())
            lab.awaitPinned(alice, bob, bob.publishedVersion())
            assertTrue(alice.sendDm(bob, "alice opens"))
            assertTrue(bob.sendDm(alice, "bob answers"))
            lab.assertConverged(listOf(alice, bob), atLeast = 2, conversation = dmThreadOf(alice, bob))
            assertTrue("in the set", alice.sessionSetWith(bob) != null && bob.sessionSetWith(alice) != null)
            lab.unlink(alice, bob)
            lab.awaitDmScope(alice, bob)
            lab.awaitDmScope(bob, alice)
            val held = checkNotNull(alice.sessionSetWith(bob)).set.sessions.size

            assertEquals(null, bob.resetSession(alice))
            assertTrue(
                "alice never added bob's session from the relay\n${lab.report(listOf(alice, bob))}",
                lab.tryAwait(1, timeoutMs = MeshLab.SPOOL_AWAIT_MS) {
                    alice.manager.refreshRelays()
                    bob.manager.refreshRelays()
                    val now =
                        alice
                            .sessionSetWith(bob)
                            ?.set
                            ?.sessions
                            ?.size ?: 0
                    if (now > held && alice.metrics.keys().dmLossesHeard >= 1) 1 else 0
                },
            )
            assertTrue(bob.sendDm(alice, "under the new session"))
            lab.await(1, timeoutMs = MeshLab.SPOOL_AWAIT_MS) {
                alice.manager.refreshRelays()
                bob.manager.refreshRelays()
                alice.count(bob, "under the new session")
            }
            lab.assertConverged(listOf(alice, bob), atLeast = 3, timeoutMs = MeshLab.SPOOL_AWAIT_MS, conversation = dmThreadOf(alice, bob))
        }
}
