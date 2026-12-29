package app.getknit.knit.mesh.lab

import app.getknit.knit.data.message.PendingEditRepository
import app.getknit.knit.mesh.DropReason
import app.getknit.knit.mesh.EditOutcome
import app.getknit.knit.mesh.SeenSet
import app.getknit.knit.mesh.crypto.MessageContent
import app.getknit.knit.mesh.protocol.FrameId
import app.getknit.knit.mesh.protocol.Mention
import app.getknit.knit.mesh.protocol.ReplyRef
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Message edits between real stacks (ADR 2026-12.awwd): an edit is an ordinary sealed chat frame carrying `ed`, applied
 * to the message its `replyTo` names inside each door's own commit, held when it lands first, acked under its own id and
 * re-sent while unacked. Every case ends in the oracle, whose message check reads the same (id, body) set off every node,
 * so a phone left on older words fails it.
 */
@RunWith(RobolectricTestRunner::class)
class EditLabTest {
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

    /** A DM and a group message, each edited twice, end on their second edit on every phone, with no row per edit. */
    @Test
    fun aDmAndAGroupMessageEditedTwiceConvergeOnTheLastWords() =
        runBlocking {
            val alice = lab.node("alice").apply { setDisplayName("Alice") }
            val bob = lab.node("bob").apply { setDisplayName("Bob") }
            val carol = lab.node("carol").apply { setDisplayName("Carol") }
            lab.linkAll(alice to bob, bob to carol, alice to carol)
            lab.awaitAcquainted(alice, bob, carol)

            assertTrue(alice.sendDm(bob, "see you at 6"))
            val dm = alice.ownMessageId(alice.dmWith(bob), "see you at 6")
            lab.assertConverged(listOf(alice, bob), atLeast = 1) { it.dmWith(if (it === alice) bob else alice) }
            assertEquals(EditOutcome.Sent, alice.edit(dm, "see you at 7"))
            assertEquals(EditOutcome.Sent, alice.edit(dm, "see you at 8"))
            lab.assertConverged(listOf(alice, bob), atLeast = 1) { it.dmWith(if (it === alice) bob else alice) }
            assertEquals("see you at 8", bob.messages.find(dm)?.body)
            assertEquals(2, bob.messages.find(dm)?.editSeq)

            val groupId = alice.createGroup(bob, carol)
            assertTrue(alice.sendGroup(groupId, "bring snacks"))
            val post = alice.ownMessageId(groupId, "bring snacks")
            lab.assertConverged(listOf(alice, bob, carol), atLeast = 1) { groupId }
            assertEquals(EditOutcome.Sent, alice.edit(post, "bring drinks"))
            assertEquals(EditOutcome.Sent, alice.edit(post, "bring drinks and snacks"))
            lab.assertConverged(listOf(alice, bob, carol), atLeast = 1) { groupId }
            listOf(bob, carol).forEach { assertEquals(it.name, "bring drinks and snacks", it.messages.find(post)?.body) }
        }

    /**
     * A DM edit between a set pair (both nodes post-quantum): the set seal draws its own stamp (revision 147), and the edit
     * frame must carry that stamp, or the receiver's AAD, built from the envelope's `sentAt`, fails and the edit is lost.
     * Bob shows the edited words, Alice's edit is acked, and nothing failed its AEAD.
     */
    @Test
    fun aDmEditBetweenASetPairOpensAndIsAcked() =
        runBlocking {
            val alice = lab.pqNode("alice").apply { setDisplayName("Alice") }
            val bob = lab.pqNode("bob").apply { setDisplayName("Bob") }
            lab.link(alice, bob)
            lab.awaitAcquainted(alice, bob)
            lab.befriend(alice, bob)
            lab.awaitPinned(bob, alice, alice.publishedVersion())
            lab.awaitPinned(alice, bob, bob.publishedVersion())
            assertTrue(alice.sendDm(bob, "see you at 6"))
            assertTrue(bob.sendDm(alice, "ok"))
            val dm = alice.ownMessageId(alice.dmWith(bob), "see you at 6")
            lab.assertConverged(listOf(alice, bob), atLeast = 2) { it.dmWith(if (it === alice) bob else alice) }
            assertTrue("a set pair", alice.sessionSetWith(bob) != null && bob.sessionSetWith(alice) != null)

            assertEquals(EditOutcome.Sent, alice.edit(dm, "see you at 7"))
            lab.assertConverged(listOf(alice, bob), atLeast = 2) { it.dmWith(if (it === alice) bob else alice) }
            assertEquals("see you at 7", bob.messages.find(dm)?.body)
            assertTrue("the edit acked", lab.tryAwait(1) { if (alice.messages.find(dm)?.editAcked == true) 1 else 0 })
            assertEquals("no edit failed its AEAD", 0L, bob.drops(DropReason.RATCHET_AEAD_FAIL))
        }

    /** An edit that overtakes its message is held and folds in when the message lands: the reader never sees the typo. */
    @Test
    fun anEditThatOvertakesItsMessageFoldsIn() =
        runBlocking {
            val alice = lab.node("alice").apply { setDisplayName("Alice") }
            val bob = lab.node("bob").apply { setDisplayName("Bob") }
            lab.link(alice, bob)
            lab.awaitAcquainted(alice, bob)
            assertTrue(alice.sendDm(bob, "first"))
            lab.assertConverged(listOf(alice, bob), atLeast = 1) { it.dmWith(if (it === alice) bob else alice) }

            alice.transport.hold(bob.transport)
            assertTrue(alice.sendDm(bob, "teh plan"))
            val dm = alice.ownMessageId(alice.dmWith(bob), "teh plan")
            assertEquals(EditOutcome.Sent, alice.edit(dm, "the plan"))
            val released = alice.transport.release(bob.transport) { it.reversed() }
            assertTrue("two frames were held, got ${released.size}", released.size >= 2)

            lab.assertConverged(listOf(alice, bob), atLeast = 2) { it.dmWith(if (it === alice) bob else alice) }
            assertEquals("the plan", bob.messages.find(dm)?.body)
        }

    /**
     * Two edits whose author's clock stepped back between them, landing in reverse: the order is the edit number before the
     * stamp, so both phones keep the second edit. The step stays inside custody's five-minute future window, so both
     * custodies keep both frames and the oracle's custody leg holds; past it, the reader's custody refuses the first
     * frame (its stamp is in the future there) while the author keeps it, a divergence of custody's own, not the edit's.
     */
    @Test
    fun twoEditsReversedAcrossAClockStepEndOnTheLaterNumber() =
        runBlocking {
            val alice = lab.node("alice").apply { setDisplayName("Alice") }
            val bob = lab.node("bob").apply { setDisplayName("Bob") }
            lab.link(alice, bob)
            lab.awaitAcquainted(alice, bob)
            assertTrue(alice.sendDm(bob, "v0"))
            val dm = alice.ownMessageId(alice.dmWith(bob), "v0")
            lab.assertConverged(listOf(alice, bob), atLeast = 1) { it.dmWith(if (it === alice) bob else alice) }

            alice.transport.hold(bob.transport)
            lab.clock.skew("alice", STEP_MS)
            assertEquals(EditOutcome.Sent, alice.edit(dm, "v1"))
            lab.clock.skew("alice", 0L)
            assertEquals(EditOutcome.Sent, alice.edit(dm, "v2"))
            val released = alice.transport.release(bob.transport) { it.reversed() }
            assertTrue("two frames were held, got ${released.size}", released.size >= 2)

            lab.assertConverged(listOf(alice, bob), atLeast = 1) { it.dmWith(if (it === alice) bob else alice) }
            assertEquals("v2", bob.messages.find(dm)?.body)
        }

    /**
     * An edit lost on the way, then a reset from its reader: the reset's re-seal carries the unacked edit under its own id
     * and stamp on the new root, so the reader converges on the edited words.
     */
    @Test
    fun anUnackedEditRidesTheResetsReseal() =
        runBlocking {
            val alice = lab.node("alice").apply { setDisplayName("Alice") }
            val bob = lab.node("bob").apply { setDisplayName("Bob") }
            lab.link(alice, bob)
            lab.awaitAcquainted(alice, bob)
            assertTrue(alice.sendDm(bob, "before"))
            val dm = alice.ownMessageId(alice.dmWith(bob), "before")
            lab.assertConverged(listOf(alice, bob), atLeast = 1) { it.dmWith(if (it === alice) bob else alice) }

            alice.transport.hold(bob.transport)
            assertEquals(EditOutcome.Sent, alice.edit(dm, "after"))
            // The lost copy is sealed under the era bob's reset abandons: the reset's re-seal, not the re-offer, is what is waited on.
            // lab-lint: allow filtered-release-then-oracle — the re-seal is the subject
            alice.transport.release(bob.transport) { emptyList() }
            assertNull("bob's reset is what owes the edit", bob.resetSession(alice))

            lab.assertConverged(listOf(alice, bob), atLeast = 1) { it.dmWith(if (it === alice) bob else alice) }
            assertEquals("after", bob.messages.find(dm)?.body)
            // The receipt for the edit is a frame of its own, after the words landed: waited on, never read at once.
            assertTrue(
                "alice never saw the edit acked",
                lab.tryAwait(1) { if (alice.messages.find(dm)?.editAcked == true) 1 else 0 },
            )
        }

    /** A free identity squatting an honest edit's id writes nothing anywhere; the honest words stand on every phone. */
    @Test
    fun aSybilSquattingAnEditsIdLeavesItAlone() =
        runBlocking {
            val alice = lab.node("alice").apply { setDisplayName("Alice") }
            val bob = lab.node("bob").apply { setDisplayName("Bob") }
            val mallory = lab.node("mallory").apply { setDisplayName("Mallory") }
            lab.linkAll(alice to bob, bob to mallory)
            lab.awaitAcquainted(alice, bob, mallory)
            assertTrue(alice.sendDm(bob, "mine"))
            val dm = alice.ownMessageId(alice.dmWith(bob), "mine")
            assertEquals(EditOutcome.Sent, alice.edit(dm, "mine, edited"))
            lab.assertConverged(listOf(alice, bob), atLeast = 1, carriers = listOf(mallory)) {
                it.dmWith(if (it === alice) bob else alice)
            }
            val editId = checkNotNull(alice.messages.find(dm)?.editId)

            // Past every router's dedup window, so the squatted copy reaches the pipeline rather than the seen set.
            lab.clock.advance(SeenSet.DEFAULT_TTL_MS + 1)
            val sybil = LabSybil(seed = 9_901, name = "sybil")
            val held = bob.drops(DropReason.ROW_HELD_BY_OTHER_SENDER)
            mallory.flood(sybil.profile(lab.clock.now()))
            // Pinned everywhere first: a frame from a sender not pinned yet is parked for its key, a path this scenario is not
            // about (chaos seed 1291863 held the squatted copy at alice ahead of the profile).
            lab.await(1) { if (listOf(alice, bob).all { it.peers.find(sybil.nodeId) != null }) 1 else 0 }
            mallory.flood(sybil.dm(bob.nodeId, lab.clock.now(), id = editId))
            assertTrue(lab.tryAwait(1) { (bob.drops(DropReason.ROW_HELD_BY_OTHER_SENDER) - held).toInt() })

            // Mallory flooded the sybil's profile without custodying it, as a fork's radio would: the custody leg is the pair's.
            lab.assertConverged(listOf(alice, bob), atLeast = 1, carriers = listOf(mallory), custodyAcross = listOf(alice, bob)) {
                it.dmWith(if (it === alice) bob else alice)
            }
            assertEquals("mine, edited", bob.messages.find(dm)?.body)
        }

    /** A group edit that overtakes its post is held and folds in on both readers when the post lands. */
    @Test
    fun aGroupEditThatOvertakesItsPostFoldsIn() =
        runBlocking {
            val alice = lab.node("alice").apply { setDisplayName("Alice") }
            val bob = lab.node("bob").apply { setDisplayName("Bob") }
            val carol = lab.node("carol").apply { setDisplayName("Carol") }
            lab.linkAll(alice to bob, bob to carol, alice to carol)
            lab.awaitAcquainted(alice, bob, carol)
            val groupId = alice.createGroup(bob, carol)
            assertTrue(alice.sendGroup(groupId, "first"))
            lab.assertConverged(listOf(alice, bob, carol), atLeast = 1) { groupId }

            alice.transport.hold(bob.transport)
            alice.transport.hold(carol.transport)
            // Bob's relay (and his custody) must not hand carol the post ahead of alice's reversed batch: carol takes the
            // held-edit path too, not only bob.
            bob.transport.hold(carol.transport)
            assertTrue(alice.sendGroup(groupId, "meet at teh park"))
            val post = alice.ownMessageId(groupId, "meet at teh park")
            assertEquals(EditOutcome.Sent, alice.edit(post, "meet at the park"))
            alice.transport.release(bob.transport) { it.reversed() }
            alice.transport.release(carol.transport) { it.reversed() }
            bob.transport.release(carol.transport)

            lab.assertConverged(listOf(alice, bob, carol), atLeast = 2) { groupId }
            listOf(bob, carol).forEach { assertEquals(it.name, "meet at the park", it.messages.find(post)?.body) }
        }

    /**
     * A member leaves, and the group rekeys, between an edit and its delivery: the edit was sealed on the chain before the
     * leave and still opens on the reader once it lands, after the leave.
     */
    @Test
    fun aGroupEditThatLandsAfterALeaveStillApplies() =
        runBlocking {
            val alice = lab.node("alice").apply { setDisplayName("Alice") }
            val bob = lab.node("bob").apply { setDisplayName("Bob") }
            val carol = lab.node("carol").apply { setDisplayName("Carol") }
            lab.linkAll(alice to bob, bob to carol, alice to carol)
            lab.awaitAcquainted(alice, bob, carol)
            val groupId = alice.createGroup(bob, carol)
            assertTrue(alice.sendGroup(groupId, "plan a"))
            val post = alice.ownMessageId(groupId, "plan a")
            lab.assertConverged(listOf(alice, bob, carol), atLeast = 1) { groupId }

            alice.transport.hold(bob.transport)
            alice.transport.hold(carol.transport)
            assertEquals(EditOutcome.Sent, alice.edit(post, "plan b"))
            carol.leaveGroup(groupId)
            lab.await(1) { if (alice.group(groupId)?.departed?.contains(carol.nodeId) == true) 1 else 0 }
            lab.await(1) { if (bob.group(groupId)?.departed?.contains(carol.nodeId) == true) 1 else 0 }
            assertTrue(alice.sendGroup(groupId, "after carol left"))
            alice.transport.release(bob.transport)
            alice.transport.release(carol.transport)

            lab.assertConverged(listOf(alice, bob), atLeast = 2, carriers = listOf(carol)) { groupId }
            assertEquals("plan b", bob.messages.find(post)?.body)
        }

    /**
     * Over the board (ADR 2026-10.x9fa): the edit's compact copy applies it on the reader, and the signed copy that comes
     * by a link later runs the ratchet alone; neither step is a missed one.
     */
    @Test
    fun aCompactEditThenItsSignedCopyMissesNoRatchetStep() =
        runBlocking {
            val air = MeshLab.quickAir()
            val quick = LabLimits(dmAckHoldMs = 1_000L, loraLingerSweepMs = 200L)
            val alice = lab.node("alice", quick, air = air).apply { setDisplayName("Alice") }
            val bob = lab.node("bob", quick, air = air).apply { setDisplayName("Bob") }
            lab.link(alice, bob)
            lab.awaitAcquainted(alice, bob)
            lab.await(1) { alice.knowsBoardOf(bob) }
            lab.await(1) { alice.boardReadyFor(bob) }
            lab.await(1) { bob.knowsBoardOf(alice) }
            lab.await(1) { bob.boardReadyFor(alice) }
            lab.awaitCustodyParity(alice, bob)
            lab.unlink(alice, bob)
            bob.accept(bob.dmWith(alice))

            assertTrue(alice.sendDm(bob, "over the board"))
            val dm = alice.ownMessageId(alice.dmWith(bob), "over the board")
            lab.await(1) { if (bob.messages.find(dm) != null) 1 else 0 }
            assertEquals(EditOutcome.Sent, alice.edit(dm, "over the board, fixed"))
            lab.await(1) { if (bob.messages.find(dm)?.body == "over the board, fixed") 1 else 0 }

            lab.link(alice, bob)
            val editId = checkNotNull(alice.messages.find(dm)?.editId)
            // Custody stores a signed copy before it dispatches it, and bob's body already reads the edit from the compact
            // copy: wait for the ratchet-only step itself on both ids (or a counted miss), as LoraDirectLabTest does.
            lab.await(1) {
                val stepped = listOf(dm, editId).all { bob.loraSeen(it)?.ratchetDone == true }
                if (stepped || bob.drops(DropReason.LORA_DIRECT_RATCHET_MISSED) > 0) 1 else 0
            }
            lab.assertConverged(listOf(alice, bob), atLeast = 1) { it.dmWith(if (it === alice) bob else alice) }
            assertEquals(0L, bob.drops(DropReason.LORA_DIRECT_RATCHET_MISSED))
            assertEquals("over the board, fixed", bob.messages.find(dm)?.body)
        }

    /**
     * A stranger floods edits a build would never send: targets 4 KB long (refused), and edits of messages nobody holds,
     * each with a flood of mentions (held, bounded, its own bucket capped). An honest edit that lands before its message
     * still folds in.
     */
    @Test
    fun aStrangersFloodOfEditsLeavesAnHonestHeldEditToFold() =
        runBlocking {
            val alice = lab.node("alice").apply { setDisplayName("Alice") }
            val bob = lab.node("bob").apply { setDisplayName("Bob") }
            val mallory = lab.node("mallory").apply { setDisplayName("Mallory") }
            lab.linkAll(alice to bob, bob to mallory)
            lab.awaitAcquainted(alice, bob, mallory)
            assertTrue(alice.sendDm(bob, "first"))
            lab.assertConverged(listOf(alice, bob), atLeast = 1, carriers = listOf(mallory)) {
                it.dmWith(if (it === alice) bob else alice)
            }

            val mentions = (1..FLOOD_MENTIONS).map { Mention(nodeId = "node-$it", name = "m".repeat(FLOOD_NAME)) }
            val refusedBefore = bob.drops(DropReason.EDIT_REFUSED)
            repeat(LONG_TARGETS) {
                val edit = MessageContent(body = "x", replyTo = ReplyRef("t".repeat(4096), mallory.nodeId, "", ""), ed = 1L)
                checkNotNull(mallory.floodSealedCtl(bob, edit))
            }
            repeat(HELD_FLOOD) {
                val target = ReplyRef(FrameId.new(), mallory.nodeId, "", "")
                val edit = MessageContent(body = "x", mentions = mentions, replyTo = target, ed = 1L)
                checkNotNull(mallory.floodSealedCtl(bob, edit))
            }
            lab.await(LONG_TARGETS) { (bob.drops(DropReason.EDIT_REFUSED) - refusedBefore).toInt() }
            lab.await(HELD_FLOOD - PendingEditRepository.PER_SENDER_CAP) { bob.drops(DropReason.EDIT_EVICTED).toInt() }

            alice.transport.hold(bob.transport)
            assertTrue(alice.sendDm(bob, "teh honest one"))
            val dm = alice.ownMessageId(alice.dmWith(bob), "teh honest one")
            assertEquals(EditOutcome.Sent, alice.edit(dm, "the honest one"))
            alice.transport.release(bob.transport) { it.reversed() }

            val pair = listOf(alice, bob)
            lab.assertConverged(pair, atLeast = 2, carriers = listOf(mallory), custodyAcross = pair) {
                it.dmWith(if (it === alice) bob else alice)
            }
            assertEquals("the honest one", bob.messages.find(dm)?.body)
        }

    private companion object {
        const val STEP_MS = 4 * 60_000L
        const val LONG_TARGETS = 3
        const val HELD_FLOOD = PendingEditRepository.PER_SENDER_CAP + 4
        const val FLOOD_MENTIONS = 100
        const val FLOOD_NAME = 200
    }
}
