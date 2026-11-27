package app.getknit.knit.mesh.lab

import app.getknit.knit.mesh.inet.FakeLinkNet.Nat
import app.getknit.knit.mesh.inet.LinkOutcome
import app.getknit.knit.mesh.inet.LinkPath
import app.getknit.knit.mesh.inet.LinkSignalLanes
import app.getknit.knit.mesh.inet.LinkWhy
import app.getknit.knit.mesh.protocol.FrameType
import app.getknit.knit.mesh.spool.FakeSpool
import app.getknit.knit.mesh.spool.SpoolSigInfo
import app.getknit.knit.mesh.spool.SpoolTicket
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.random.Random

/**
 * A direct link whose offer rides the radio (GitLab #237, GitHub #66; `docs/DIRECT_LINKS.md` L-2-8, L-4-4): two contacts
 * a Bluetooth link joins, on one Wi-Fi, with no relay between them — on a home network with no uplink at all. The offer
 * and the answer cross their own sealed radio link point to point, the link comes up over their LAN addresses, and a
 * large attachment crosses it while every frame stays on the radio. No signal is ever custodied, flooded or relayed. A
 * contact on a build from before the radio lane is sent none there, and links by the relay as before.
 */
@RunWith(RobolectricTestRunner::class)
class LinkOverRadioLabTest {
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
     * The issue's case: a home network whose uplink is down, no relay, a Bluetooth link between the two. Alice's 300 KB
     * file is too big for the radio's pace and there is no Wi-Fi Aware, so she raises a free link (`why` BULK); its offer
     * and answer cross the radio, the link comes up over the LAN (`HOST`), and the file crosses it once.
     */
    @Test
    fun twoContactsOnALanWithNoUplinkAndNoRelayMoveAFileOverALinkTheRadioSignalled() =
        runBlocking {
            val (alice, bob) = onAnOfflineLanOverARadio()
            val (_, hash) = send(alice, bob, BULK_BYTES, "the plan", seed = 2_371)

            assertTrue(
                "bob never got the file\n${alice.linkLog}\n${bob.linkLog}\n${lab.report(listOf(alice, bob))}",
                lab.tryAwait(1) { if (bob.holdsBlob(hash)) 1 else 0 },
            )
            assertEquals("one copy over the link: ${alice.linkFiles}", 1, alice.linkFiles.count { hash in it && bob.nodeId in it })
            assertEquals("a copy over the radio: ${alice.transport.files}", 0, alice.transport.files.count { hash in it })
            val raised = checkNotNull(checkNotNull(alice.links).lastTries()[bob.nodeId]) { "alice raised no link" }
            assertEquals(LinkOutcome.UP to LinkWhy.BULK, raised.outcome to raised.why)
            assertEquals(LinkPath.HOST to LinkSignalLanes.RADIO, raised.path to raised.lane)
            val answered = checkNotNull(checkNotNull(bob.links).lastTries()[alice.nodeId]) { "bob answered nothing" }
            assertEquals(LinkSignalLanes.RADIO, answered.lane)
            lab.assertConverged(listOf(alice, bob), atLeast = 1) { it.dmWith(if (it === alice) bob else alice) }
            assertNoSignalCustodied(alice, bob)
        }

    /**
     * Both lanes at once: with a relay that carries sigs beside the radio, one seal goes both ways under one id, the radio's
     * copy lands first and the relay's is dropped by its id — one answer, one link.
     */
    @Test
    fun aSignalOnTheRadioAndTheRelayIsAnsweredOnce() =
        runBlocking {
            val home = lab.lan()
            val spool = sigRelay()
            val alice = lab.node("alice", spool = spool, internet = Nat.PORT_RESTRICTED, lan = home).apply { setDisplayName("Alice") }
            val bob = lab.node("bob", spool = spool, internet = Nat.PORT_RESTRICTED, lan = home).apply { setDisplayName("Bob") }
            lab.meetOnTheRelay(alice, bob)
            lab.link(alice, bob)
            alice.awaitLinksActedOn()
            bob.awaitLinksActedOn()
            val (_, hash) = send(alice, bob, BULK_BYTES, "both ways", seed = 2_372)

            assertTrue(
                "bob never got the file\n${alice.linkLog}\n${bob.linkLog}\n${lab.report(listOf(alice, bob))}",
                lab.tryAwait(1) { if (bob.holdsBlob(hash)) 1 else 0 },
            )
            val raised = checkNotNull(checkNotNull(alice.links).lastTries()[bob.nodeId]) { "alice raised no link" }
            assertEquals(LinkOutcome.UP to LinkSignalLanes.BOTH, raised.outcome to raised.lane)
            assertEquals("one answer for the one offer: ${bob.linkLog}", 1, bob.linkLog.count { it.startsWith("link UP ←") })
            lab.assertConverged(listOf(alice, bob), atLeast = 1) { it.dmWith(if (it === alice) bob else alice) }
            assertNoSignalCustodied(alice, bob)
        }

    /**
     * Bob's build is from before the radio lane (no `CAP_LINK_SIG_RADIO`): his router would mark a radio copy's id and
     * drop it, costing the relay's copy behind it. Alice sends him nothing over the radio, and they link by the relay.
     */
    @Test
    fun aContactFromBeforeTheRadioLaneIsSentNoSignalThereAndLinksByTheRelay() =
        runBlocking {
            val home = lab.lan()
            val spool = sigRelay()
            val alice = lab.node("alice", spool = spool, internet = Nat.PORT_RESTRICTED, lan = home).apply { setDisplayName("Alice") }
            val bob =
                lab
                    .node(
                        "bob",
                        spool = spool,
                        internet = Nat.PORT_RESTRICTED,
                        lan = home,
                        limits = LabLimits(linkSignalOverRadio = false),
                    ).apply { setDisplayName("Bob") }
            lab.meetOnTheRelay(alice, bob)
            lab.link(alice, bob)
            alice.awaitLinksActedOn()
            bob.awaitLinksActedOn()
            val (_, hash) = send(alice, bob, BULK_BYTES, "the old way", seed = 2_373)

            assertTrue(
                "bob never got the file\n${alice.linkLog}\n${bob.linkLog}\n${lab.report(listOf(alice, bob))}",
                lab.tryAwait(1) { if (bob.holdsBlob(hash)) 1 else 0 },
            )
            val raised = checkNotNull(checkNotNull(alice.links).lastTries()[bob.nodeId]) { "alice raised no link" }
            assertEquals(LinkOutcome.UP to LinkSignalLanes.RELAY, raised.outcome to raised.lane)
            assertEquals("a signal over the radio: ${alice.transport.sent}", 0, signalsSent(alice))
            lab.assertConverged(listOf(alice, bob), atLeast = 1) { it.dmWith(if (it === alice) bob else alice) }
        }

    // Alice and Bob on one home network with no uplink and no relay, acquainted over the radio with a DM each way, so each
    // holds a confirmed session and Alice wrote to Bob: what a link offer needs (L-1-1). Still linked by the radio.
    private suspend fun onAnOfflineLanOverARadio(): Pair<LabNode, LabNode> {
        val home = lab.lan(offline = true)
        val alice = lab.node("alice", internet = Nat.PORT_RESTRICTED, lan = home).apply { setDisplayName("Alice") }
        val bob = lab.node("bob", internet = Nat.PORT_RESTRICTED, lan = home).apply { setDisplayName("Bob") }
        lab.link(alice, bob)
        lab.awaitAcquainted(alice, bob)
        assertTrue(alice.sendDm(bob, "hello"))
        lab.await(1) { bob.decrypted(bob.dmWith(alice)).size }
        assertTrue(bob.sendDm(alice, "hi"))
        lab.assertConverged(listOf(alice, bob), atLeast = 2) { it.dmWith(if (it === alice) bob else alice) }
        alice.awaitLinksActedOn()
        bob.awaitLinksActedOn()
        return alice to bob
    }

    // A relay that carries sigs and frames but takes attachments only from a files ticket nobody holds, so a file crosses
    // the link or the radio, never the relay (`LinkBesideRadioLabTest.filesGatedRelay`).
    private fun sigRelay() =
        FakeSpool(
            sig = SpoolSigInfo(maxBytes = 8_192, rate = 2),
            stun = listOf(LabInternet.STUN_URL),
            ent = true,
            entGates = SpoolTicket.FL_FILES,
        )

    // Alice sends Bob a named file of [size] bytes, and Bob holds its message. Returns the message id and the file's hash.
    private suspend fun send(
        alice: LabNode,
        bob: LabNode,
        size: Int,
        caption: String,
        seed: Int,
    ): Pair<String, String> {
        val bytes = Random(seed).nextBytes(size)
        assertTrue(alice.sendFile(bytes, "notes.bin", "application/octet-stream", text = caption, to = bob))
        lab.await(1) { bob.decrypted(bob.dmWith(alice)).count { it.second == caption } }
        val id = alice.ownMessageId(alice.dmWith(bob), caption)
        return id to checkNotNull(alice.attachmentHash(alice.dmWith(bob), id))
    }

    // How many link signals [node]'s radio handed a peer (`LabTransport.sent`'s `#seq to type id …` lines).
    private fun signalsSent(node: LabNode) = node.transport.sent.count { it.split(' ').getOrNull(2) == FrameType.LINK }

    // No link signal either node's radio carried is in either node's custody: a signal is for its addressee alone, now.
    private suspend fun assertNoSignalCustodied(
        alice: LabNode,
        bob: LabNode,
    ) {
        val signals =
            (alice.transport.sent + bob.transport.sent)
                .map { it.split(' ') }
                .filter { it.getOrNull(2) == FrameType.LINK }
                .mapNotNull { it.getOrNull(3) }
                .toSet()
        assertTrue("no signal crossed the radio", signals.isNotEmpty())
        val custodied = alice.custodyIds() + bob.custodyIds()
        assertTrue("a signal was custodied: ${signals intersect custodied}", (signals intersect custodied).isEmpty())
    }

    private companion object {
        // Over the composite's 128 KiB arm gate and under the receiver's 1 MB download limit: a plain want the sender's
        // free link carries.
        const val BULK_BYTES = 300_000
    }
}
