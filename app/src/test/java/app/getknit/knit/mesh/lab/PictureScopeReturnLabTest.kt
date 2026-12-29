package app.getknit.knit.mesh.lab

import app.getknit.knit.mesh.spool.FakeSpool
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.random.Random

/**
 * A picture over the relay whose DM scope leaves Alice's table while its upload waits on the relay, and comes back: the
 * chunks withheld while the scope was out never went, so nothing of them is remembered as sent, and the upload completes in
 * the returned scope at once, not at the hour's recheck.
 */
@RunWith(RobolectricTestRunner::class)
class PictureScopeReturnLabTest {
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

    // The DM scopes [x] lists, by hex.
    private fun dmScopesOf(x: LabNode): Set<String> =
        x.manager
            .spoolStatus()
            .flatMap { it.scopes }
            .filter { !it.pair }
            .mapTo(HashSet()) { it.scopeHex }

    /**
     * Alice and Bob, a session-set pair, met on the radio and parted: the relay is their only path. Alice sends Bob a picture
     * while the relay holds its answer to her upload's first question; [LabNode.block] meanwhile takes their DM scope
     * off her table, then the relay answers, and [LabNode.unblock] puts it back.
     *
     * Oracle: no chunk into the scope while it was out of her table; Bob holds the picture well inside the hour once it is
     * back; the picture's chunks went into at most four scopes; the pair converges.
     */
    @Test
    fun aPictureWhoseScopeLeavesAndReturnsCompletesThere() =
        runBlocking {
            val spool = FakeSpool()
            // A pair in the session set: what Alice exports toward Bob, and so lists, follows `blockedNodeIds`
            // (`exportsSet`), which is how this scenario takes the scope off her table and puts it back.
            val alice = lab.pqNode("alice", spool).apply { setDisplayName("Alice") }
            val bob = lab.pqNode("bob", spool).apply { setDisplayName("Bob") }
            lab.link(alice, bob)
            lab.awaitAcquainted(alice, bob)
            lab.befriend(alice, bob)
            lab.awaitPinned(bob, alice, alice.publishedVersion())
            lab.awaitPinned(alice, bob, bob.publishedVersion())
            assertTrue(alice.sendDm(bob, "hello"))
            assertTrue(bob.sendDm(alice, "hi"))
            lab.assertConverged(listOf(alice, bob), atLeast = 2, conversation = dmThreadOf(alice, bob))
            lab.unlink(alice, bob)
            lab.awaitDmScope(alice, bob)
            lab.awaitDmScope(bob, alice)
            val scopes = dmScopesOf(alice)

            // Bob off the relay meanwhile, so no ✓✓ of his crosses then.
            lab.leaveRelay(bob)
            spool.holdAhaves()
            val picture = Random(73).nextBytes(PICTURE_BYTES)
            assertTrue(alice.sendImage(picture, "back again", to = bob))
            val hash = checkNotNull(alice.attachmentHash(alice.dmWith(bob), alice.ownMessageId(alice.dmWith(bob), "back again")))
            assertTrue(
                "alice's upload never asked the relay",
                lab.tryAwait(1, timeoutMs = MeshLab.SPOOL_AWAIT_MS) {
                    alice.manager.refreshRelays()
                    spool.presenceAsks.size
                },
            )

            alice.block(bob)
            assertTrue(
                "the scope never left alice's table",
                lab.tryAwait(1, timeoutMs = MeshLab.SPOOL_AWAIT_MS) {
                    alice.manager.refreshRelays()
                    if (dmScopesOf(alice).none { it in scopes }) 1 else 0
                },
            )
            val out = spool.aputsInto.size
            spool.releaseAhaves()
            // A chunk is what this window would catch; none coming is the pass: the wait running out is the expected case.
            val _ = lab.tryAwait(1, timeoutMs = MeshLab.AWAIT_MS) { if (spool.aputsInto.size > out) 1 else 0 }
            val whileOut =
                spool.aputsInto
                    .toList()
                    .drop(out)
                    .filter { it.first in scopes }
            assertTrue("a chunk went into the scope while it was out of the table: $whileOut", whileOut.isEmpty())

            alice.unblock(bob)
            lab.rejoinRelay(bob)
            assertTrue(
                "bob never got the picture once the scope was back",
                lab.tryAwait(1, timeoutMs = MeshLab.SPOOL_AWAIT_MS) {
                    alice.manager.refreshRelays()
                    bob.manager.refreshRelays()
                    if (bob.holdsBlob(hash)) 1 else 0
                },
            )
            val reached = spool.aputsInto.mapTo(HashSet()) { it.first }
            assertTrue("chunks in more than four scopes: $reached", reached.size <= MAX_SCOPES)
            lab.assertConverged(listOf(alice, bob), atLeast = 3, timeoutMs = MeshLab.SPOOL_AWAIT_MS, conversation = dmThreadOf(alice, bob))
        }

    private companion object {
        // A picture of a few chunks.
        const val PICTURE_BYTES = 100_000

        // The copy count's places per frame per relay.
        const val MAX_SCOPES = 4
    }
}
