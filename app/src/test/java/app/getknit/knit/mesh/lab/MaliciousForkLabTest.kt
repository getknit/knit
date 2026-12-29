package app.getknit.knit.mesh.lab

import app.getknit.knit.data.AttachmentIdentities
import app.getknit.knit.data.AttachmentStore
import app.getknit.knit.data.forward.ForwardRepository
import app.getknit.knit.data.group.GroupEntity
import app.getknit.knit.data.group.toGroupInfo
import app.getknit.knit.data.message.Conversations
import app.getknit.knit.data.message.MessageEntity
import app.getknit.knit.data.ratchet.GroupRatchetRepository
import app.getknit.knit.data.ratchet.RatchetRepository
import app.getknit.knit.mesh.BlobExchange
import app.getknit.knit.mesh.CarrierPullPolicy
import app.getknit.knit.mesh.DropReason
import app.getknit.knit.mesh.HeldReceipts
import app.getknit.knit.mesh.Peer
import app.getknit.knit.mesh.ResetReseal
import app.getknit.knit.mesh.SeenSet
import app.getknit.knit.mesh.crypto.MessageContent
import app.getknit.knit.mesh.crypto.ratchet.RatchetSessions
import app.getknit.knit.mesh.crypto.ratchet.frameKey
import app.getknit.knit.mesh.crypto.ratchet.set.Kind
import app.getknit.knit.mesh.crypto.ratchet.set.LossCause
import app.getknit.knit.mesh.crypto.ratchet.set.SessionState
import app.getknit.knit.mesh.link.LinkFraming
import app.getknit.knit.mesh.link.LinkHandshake
import app.getknit.knit.mesh.protocol.BlobReqContent
import app.getknit.knit.mesh.protocol.ChatContent
import app.getknit.knit.mesh.protocol.DEFAULT_TTL
import app.getknit.knit.mesh.protocol.FrameId
import app.getknit.knit.mesh.protocol.FrameType
import app.getknit.knit.mesh.protocol.GroupInfo
import app.getknit.knit.mesh.protocol.GroupKeyPayload
import app.getknit.knit.mesh.protocol.Protocol
import app.getknit.knit.mesh.protocol.RatchetHeader
import app.getknit.knit.mesh.protocol.ReactionContent
import app.getknit.knit.mesh.protocol.ReceiptContent
import app.getknit.knit.mesh.protocol.RelayEnvelope
import app.getknit.knit.mesh.protocol.TestThumbs
import app.getknit.knit.mesh.protocol.WireCodec
import app.getknit.knit.mesh.protocol.WireEnvelope
import app.getknit.knit.mesh.sha256Hex
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.shadows.ShadowLog
import java.util.concurrent.ConcurrentHashMap
import kotlin.random.Random

/**
 * What a modified client that ignores the send-side rules can make honest phones do (the malicious-fork review): each
 * case is one frame no build sends, and what the mesh must not do with it. Every case ends in `assertConverged`.
 */
@RunWith(RobolectricTestRunner::class)
@Suppress("LargeClass") // one scenario per frame no build sends, and they share the fixtures below
class MaliciousForkLabTest : StrandedLabBase() {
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
     * A DM's receipt belongs to its author and id together (#300). Alice holds Bob's DM, ticked; a compact DM from
     * Mallory under the same id draws no tick (#301), and when Bob's copy is served again Alice's one receipt still
     * answers it: she seals exactly one, for Bob. This case proves the end-to-end property;
     * `DmReAckLedgerTest.twoAuthorsOfOneIdShareNeitherAClaimNorAnEntry` guards the author-and-id key.
     */
    @Test
    fun aCompactDmUnderAnotherAuthorsIdLeavesThatAuthorsReceiptAlone() =
        runBlocking {
            val held = LabLimits(dmAckHoldMs = TICK_HOLD_MS, loraLingerSweepMs = 200L)
            val air = MeshLab.quickAir()
            val alice = lab.node("alice", held, air = air).apply { setDisplayName("Alice") }
            val mallory = lab.node("mallory", held, air = air).apply { setDisplayName("Mallory") }
            val bob = lab.node("bob", held, board = false).apply { setDisplayName("Bob") }
            lab.linkAll(alice to bob, alice to mallory, bob to mallory)
            lab.awaitAcquainted(alice, bob, mallory)
            lab.await(1) { alice.boardReadyFor(mallory) }
            lab.await(1) { mallory.boardReadyFor(alice) }
            assertTrue(alice.sendDm(mallory, "hello"))
            lab.await(1) { if (mallory.session(alice)?.confirmed == true) 1 else 0 }
            assertTrue(mallory.sendDm(alice, "hi"))
            lab.await(1) { if (alice.session(mallory)?.confirmed == true) 1 else 0 }

            fun sealed() = alice.metrics.receipts().receiptsSealed
            val thread = { n: LabNode -> if (n === alice) n.dmWith(bob) else n.dmWith(alice) }
            lab.await(1) { sealed().toInt() }
            val before = sealed()
            assertTrue(bob.sendDm(alice, "for alice"))
            val dm = bob.ownMessageId(bob.dmWith(alice), "for alice")
            lab.assertConverged(listOf(alice, bob), atLeast = 1, carriers = listOf(mallory), conversation = thread)
            lab.await(1) { (sealed() - before).toInt() }

            lab.unlink(alice, mallory)
            lab.unlink(bob, mallory)
            val deferred = alice.metrics.lora().loraTickDeferred
            mallory.airCompactDm(alice, dm, "mine")
            lab.await(1) { alice.drops(DropReason.ROW_HELD_BY_OTHER_SENDER).toInt() }
            lab.clock.advance(TICK_HOLD_MS + 1)
            alice.heal()
            assertEquals("mallory's copy is held for no tick", deferred, alice.metrics.lora().loraTickDeferred)
            assertEquals("and draws none", before + 1, sealed())

            lab.clock.advance(SeenSet.DEFAULT_TTL_MS + 1)
            val skipped = alice.metrics.receipts().receiptsReAckSkipped
            bob.reServe(dm)
            lab.await(1) { (alice.metrics.receipts().receiptsReAckSkipped - skipped).toInt() }
            // Counted as seals, not custody rows: alice's sealed profile to bob at the heal is a chat frame too.
            assertEquals("bob's receipt still answers his copy\n${lab.report(listOf(alice, bob, mallory))}", before + 1, sealed())

            lab.link(alice, mallory)
            lab.link(bob, mallory)
            lab.assertConverged(listOf(alice, bob), atLeast = 1, carriers = listOf(mallory), conversation = thread)
        }

    /**
     * Bob holds a row from Mallory under the id of Alice's DM when Alice's copy arrives (#301): Alice's DM shows no ✓✓,
     * and the pair's session stays one. Mallory advertises `CAP_RATCHET`.
     */
    @Test
    fun aDmUnderAnIdAnotherSenderAlreadyHoldsIsNotTickedForItsAuthor() =
        runBlocking {
            val air = MeshLab.quickAir()
            val alice = lab.node("alice", board = false).apply { setDisplayName("Alice") }
            val mallory = lab.node("mallory", air = air).apply { setDisplayName("Mallory") }
            val bob = lab.node("bob", air = air).apply { setDisplayName("Bob") }
            lab.linkAll(alice to mallory, mallory to bob)
            lab.awaitAcquainted(alice, mallory, bob)
            lab.await(1) { mallory.boardReadyFor(bob) }
            lab.await(1) { bob.boardReadyFor(mallory) }
            for ((a, b) in listOf(alice to bob, mallory to bob)) {
                assertTrue(a.sendDm(b, "hello"))
                lab.await(1) { if (b.session(a)?.confirmed == true) 1 else 0 }
                assertTrue(b.sendDm(a, "hi"))
                lab.await(1) { if (a.session(b)?.confirmed == true) 1 else 0 }
            }

            lab.unlink(mallory, bob)
            assertTrue(alice.sendDm(bob, "for bob"))
            val dm = alice.ownMessageId(alice.dmWith(bob), "for bob")
            lab.await(1) { if (dm in mallory.custodyIds()) 1 else 0 }
            mallory.airCompactDm(bob, dm, "mine")
            lab.await(1) { if (bob.row(dm)?.senderId == mallory.nodeId) 1 else 0 }

            lab.link(mallory, bob)
            lab.await(1) { (bob.drops(DropReason.ROW_HELD_BY_OTHER_SENDER) + alice.receiptPlanes(dm).size).toInt() }
            // A later DM's tick is the barrier: Bob answered it after he handled the signed copy, over the same line.
            assertTrue(alice.sendDm(bob, "later"))
            val later = alice.ownMessageId(alice.dmWith(bob), "later")
            lab.await(1) { if (bob.nodeId in alice.receiptPlanes(later)) 1 else 0 }
            assertFalse(
                "alice's DM shows bob's ✓✓ though bob never opened it\n${lab.report(listOf(alice, bob, mallory))}",
                bob.nodeId in alice.receiptPlanes(dm),
            )
            assertEquals("the row stays mallory's", mallory.nodeId, bob.row(dm)?.senderId)
            assertEquals(1L, bob.drops(DropReason.ROW_HELD_BY_OTHER_SENDER))
            lab.assertConverged(listOf(alice, bob), atLeast = 0, carriers = listOf(mallory)) { Conversations.NEARBY }
        }

    /**
     * A picture's placeholder belongs to its author and id together (ADR 2026-11.sv25): Alice's photo DM lands at Bob
     * with her ThumbHash while its bytes are still held back, then Mallory seals Bob a photo DM of her own under the same
     * id, with a different thumb. Bob's entry for Alice's DM stays hers, nothing is kept under Mallory for that id, and
     * once the bytes land the pair converges with Alice's row intact.
     */
    @Test
    fun aSybilsPhotoDmUnderAliceIdLeavesHerThumbAlone() =
        runBlocking {
            val alice = lab.node("alice").apply { setDisplayName("Alice") }
            val mallory = lab.node("mallory").apply { setDisplayName("Mallory") }
            val bob = lab.node("bob").apply { setDisplayName("Bob") }
            lab.linkAll(alice to bob, mallory to bob)
            lab.awaitAcquainted(alice, mallory, bob)
            for (a in listOf(alice, mallory)) {
                assertTrue(a.sendDm(bob, "hello"))
                lab.await(1) { if (bob.session(a)?.confirmed == true) 1 else 0 }
                assertTrue(bob.sendDm(a, "hi"))
                lab.await(1) { if (a.session(bob)?.confirmed == true) 1 else 0 }
            }

            alice.transport.holdFiles(bob.transport)
            val hers = TestThumbs.LANDSCAPE
            assertTrue(alice.sendPicked(alice.pickImage(Random(347).nextBytes(2_048)).copy(thumb = hers), "", to = bob))
            val dm = alice.decrypted(alice.dmWith(bob)).first { it.second.isEmpty() }.first
            lab.await(1) { if (bob.row(dm)?.senderId == alice.nodeId) 1 else 0 }
            // Kept just after the row's commit, so awaited rather than read beside it.
            lab.await(1) { if (bob.manager.previewThumbs.get(alice.nodeId, dm) == hers) 1 else 0 }
            assertFalse("her bytes are still held back", bob.attachmentHeld(bob.dmWith(alice), dm))

            // Past every seen window, so the fork's frame reaches Bob's pipeline rather than his router's dedup. Then
            // Mallory's client seals an honest-looking photo DM under the id it saw on the air.
            lab.clock.advance(SeenSet.DEFAULT_TTL_MS + 1)
            assertTrue(
                mallory.manager.sendChat(
                    text = "",
                    attachment = mallory.pickImage(Random(301).nextBytes(2_048)).copy(thumb = TestThumbs.LARGEST),
                    recipientId = bob.nodeId,
                    frameId = dm,
                ),
            )
            lab.await(1) { bob.drops(DropReason.ROW_HELD_BY_OTHER_SENDER).toInt() }
            // A later DM from mallory is the barrier: bob handled the forked copy before it, over the same line.
            assertTrue(mallory.sendDm(bob, "later"))
            lab.await(1) { bob.decrypted(bob.dmWith(mallory)).count { it.second == "later" } }

            assertEquals("the row stays alice's", alice.nodeId, bob.row(dm)?.senderId)
            assertEquals("bob's entry for alice's DM is hers", hers, bob.manager.previewThumbs.get(alice.nodeId, dm))
            assertNull("nothing kept under mallory for that id", bob.manager.previewThumbs.get(mallory.nodeId, dm))

            alice.transport.releaseFiles(bob.transport)
            lab.await(1) { if (bob.attachmentHeld(bob.dmWith(alice), dm)) 1 else 0 }
            assertEquals(hers, bob.manager.previewThumbs.get(alice.nodeId, dm))
            val thread = { n: LabNode -> if (n === alice) n.dmWith(bob) else n.dmWith(alice) }
            lab.assertConverged(listOf(alice, bob), atLeast = 2, carriers = listOf(mallory), conversation = thread)
        }

    /**
     * A group post under the id of a DM Bob holds (#301): the DM row stays Alice's, and Bob ticks the post for nobody.
     * Bob's tick for Mallory's next post is the barrier that shows his ticks still reach her.
     */
    @Test
    fun aDmRowStaysItsAuthorsWhenAGroupPostArrivesUnderItsId() =
        runBlocking {
            val alice = lab.node("alice").apply { setDisplayName("Alice") }
            val bob = lab.node("bob").apply { setDisplayName("Bob") }
            val mallory = lab.node("mallory").apply { setDisplayName("Mallory") }
            lab.linkAll(alice to bob, bob to mallory)
            lab.awaitAcquainted(alice, bob, mallory)
            val groupId = mallory.createGroup(bob)
            assertTrue(mallory.sendGroup(groupId, "founded"))
            lab.await(1) { bob.rowsIn(groupId).size }
            val thread = { n: LabNode -> if (n === alice) n.dmWith(bob) else n.dmWith(alice) }
            assertTrue(alice.sendDm(bob, "for bob"))
            val dm = alice.ownMessageId(alice.dmWith(bob), "for bob")
            lab.assertConverged(listOf(alice, bob), atLeast = 1, carriers = listOf(mallory), conversation = thread)

            lab.clock.advance(SeenSet.DEFAULT_TTL_MS + 1)
            val roster = checkNotNull(mallory.group(groupId)).toGroupInfo()
            // Mallory keeps the post as her client would, so a tick for it would show on her side.
            mallory.messages.saveIfAbsent(
                MessageEntity(id = dm, senderId = mallory.nodeId, conversationId = groupId, body = "mine", sentAt = lab.clock.now()),
            )
            mallory.floodSigned(
                RelayEnvelope(
                    type = FrameType.CHAT,
                    id = dm,
                    senderId = mallory.nodeId,
                    sentAt = lab.clock.now(),
                    group = roster,
                    payload = WireCodec.encodePayload(ChatContent(enc = LabSybil.sealedNoise(Random(301)))),
                ),
            )
            lab.await(1) {
                val ticked = if (bob.nodeId in mallory.receiptPlanes(dm)) 1 else 0
                bob.drops(DropReason.ROW_HELD_BY_OTHER_SENDER).toInt() + ticked
            }
            assertTrue(mallory.sendGroup(groupId, "after"))
            val after = mallory.ownMessageId(groupId, "after")
            lab.await(1) { if (bob.nodeId in mallory.receiptPlanes(after)) 1 else 0 }
            assertFalse(
                "bob ticked the post under alice's id\n${lab.report(listOf(alice, bob, mallory))}",
                bob.nodeId in mallory.receiptPlanes(dm),
            )
            assertEquals(alice.nodeId, bob.row(dm)?.senderId)
            assertEquals("for bob", bob.row(dm)?.body)
            // Bob never shows the post, so Mallory's copy of it leaves the group's oracle.
            mallory.messages.delete(dm)
            lab.assertConverged(listOf(alice, bob), atLeast = 1, carriers = listOf(mallory), conversation = thread)
            lab.assertConverged(listOf(mallory, bob), atLeast = 2, carriers = listOf(alice)) { groupId }
        }

    /**
     * Another sender holds a row under the id of Alice's seed for her group with Bob when the seed reaches him (#301). A
     * control frame writes no row, so the row does not decide it: Bob adopts the seed and reads the group's next post
     * without asking Alice for her key again.
     */
    @Test
    fun aSeedWhoseIdAnotherSenderHoldsIsStillAdopted() =
        runBlocking {
            val (alice, mallory, bob) = line()
            mallory.transport.hold(bob.transport)
            val custodied = alice.custodyIdsFrom(alice)
            val groupId = alice.createGroup(bob)
            assertTrue(alice.sendGroup(groupId, "post"))
            val post = alice.ownMessageId(groupId, "post")
            // The seed leaves on its own path beside the post. Alice custodies it, and no presence key, as she sends it.
            val ctls = suspend { (alice.custodyIdsFrom(alice) - custodied).filter { id -> alice.row(id) == null } }
            lab.await(1) { ctls().size }
            val seeds = ctls()
            lab.await(seeds.size + 1) { heldIds(mallory, bob).count { id -> id in seeds || id == post } }

            takeIds(mallory, bob, seeds)
            val adopted = bob.metrics.groups().groupSeedsAdopted
            serveOnly(mallory, bob, seeds)
            lab.await(1) { (bob.metrics.groups().groupSeedsAdopted - adopted).toInt() }
            serveOnly(mallory, bob, listOf(post))
            lab.await(1) { if (bob.decrypted(groupId).any { (_, body) -> body == "post" }) 1 else 0 }
            assertEquals("bob never had to ask for the key again", 0L, bob.metrics.groups().groupKeyRequestsSent)

            mallory.transport.release(bob.transport)
            relink(mallory, bob)
            lab.assertConverged(listOf(alice, bob), atLeast = 1, carriers = listOf(mallory)) { groupId }
        }

    /**
     * Another sender holds a row under the id of every frame of Alice's session reset when they reach Bob (#301). A reset
     * writes no row, so the row does not decide it: Bob takes the reset, the pair holds one root, and his seeds reach her,
     * so she reads his group's next post.
     */
    @Test
    fun aResetWhoseIdAnotherSenderHoldsIsStillTaken() =
        runBlocking {
            val (alice, mallory, bob) = line()
            val groupId = bob.createGroup(alice)
            assertTrue(bob.sendGroup(groupId, "founded"))
            lab.assertConverged(listOf(alice, bob), atLeast = 1, carriers = listOf(mallory)) { groupId }

            mallory.transport.hold(bob.transport)
            val before = checkNotNull(bob.session(alice)).rootHash
            assertNull(alice.resetSession(bob))
            lab.await(1) { if (heldResetsTo(mallory, alice, bob).isNotEmpty()) 1 else 0 }
            val reset = heldResetsTo(mallory, alice, bob)
            takeIds(mallory, bob, reset)
            serveOnly(mallory, bob, reset)
            lab.await(1) {
                val bobs = bob.session(alice)?.rootHash
                if (bobs != null && bobs != before && bobs == alice.session(bob)?.rootHash) 1 else 0
            }

            mallory.transport.release(bob.transport)
            assertTrue(bob.sendGroup(groupId, "after the reset"))
            relink(mallory, bob)
            lab.assertConverged(listOf(alice, bob), atLeast = 1, carriers = listOf(mallory)) { n ->
                if (n === alice) n.dmWith(bob) else n.dmWith(alice)
            }
            lab.assertConverged(listOf(alice, bob), atLeast = 2, carriers = listOf(mallory)) { groupId }
            assertEquals("a reset is no row's to refuse", 0L, bob.drops(DropReason.ROW_HELD_BY_OTHER_SENDER))
        }

    /**
     * A room post under the id of Alice's DM to Bob reaches Bob first (#301): no answer Bob makes to it ticks Alice's DM,
     * and his own ✓✓ ticks it once her DM lands.
     */
    @Test
    fun aTickForAPostUnderTheIdOfAliceDmLeavesTheDmUnticked() =
        runBlocking {
            val (alice, mallory, bob) = line()
            // Before Bob's pipe to Mallory parks, or his ✓✓ for the line's first DM waits behind it.
            bothTicked(alice, bob)
            bob.answerWithCleartextReceipts(mallory)
            bob.transport.hold(mallory.transport)
            val dm = postFirstUnder(alice, mallory, bob)
            lab.await(1) { if (ticksFor(bob, mallory, dm).isNotEmpty()) 1 else 0 }
            val tick = ticksFor(bob, mallory, dm).first()
            assertFalse("bob's tick for a post goes to its author alone", tick.relay)

            mallory.flood(WireEnvelope(ttl = DEFAULT_TTL, relay = true, sig = tick.sig, signed = tick.signed))
            awaitHandled(alice) { bob.nodeId in alice.receiptPlanes(dm) }
            assertFalse(
                "alice's DM shows bob's ✓✓ for mallory's post\n${lab.report(listOf(alice, bob, mallory))}",
                bob.nodeId in alice.receiptPlanes(dm),
            )
            assertEquals(1L, alice.drops(DropReason.CLEARTEXT_ANSWER_FROM_SEALING_PEER))
            // Mallory still holds Alice's DM in custody; Alice's own copy is gone.
            bobTakesTheDm(alice, mallory, bob, dm, server = mallory)
        }

    /**
     * A DM to Bob under the id of Alice's DM to him reaches Bob first (#301): no answer Bob makes to it ticks Alice's DM,
     * and a later DM's ✓✓ shows his answers still reach her.
     */
    @Test
    fun aCleartextReceiptForADmUnderTheIdOfAliceDmLeavesItUnticked() =
        runBlocking {
            val (alice, mallory, bob) = line()
            bothTicked(alice, bob)
            bob.answerWithCleartextReceipts(mallory)
            mallory.transport.hold(bob.transport)
            assertTrue(alice.sendDm(bob, "for bob"))
            val dm = alice.ownMessageId(alice.dmWith(bob), "for bob")
            lab.await(1) { if (dm in heldIds(mallory, bob)) 1 else 0 }
            assertTrue("sealed inside the confirmed session", alice.row(dm)?.sealedConfirmed == true)

            mallory.floodDmUnder(bob, dm, "mine")
            // lab-lint: allow filtered-release-then-oracle — what it leaves out is Alice's copy, which must not reach Bob
            // first; `relink` below heals the rest before the oracle.
            mallory.transport.release(bob.transport, keepHolding = true) { held ->
                held.filter { frame -> WireCodec.decodeEnvelope(frame.signed)?.senderId == mallory.nodeId }
            }
            lab.await(1) { if (bob.row(dm)?.senderId == mallory.nodeId) 1 else 0 }
            awaitHandled(alice) { bob.nodeId in alice.receiptPlanes(dm) }
            assertFalse(
                "alice's DM shows bob's ✓✓ for mallory's DM\n${lab.report(listOf(alice, bob, mallory))}",
                bob.nodeId in alice.receiptPlanes(dm),
            )
            assertEquals(1L, alice.drops(DropReason.CLEARTEXT_ANSWER_FROM_SEALING_PEER))

            mallory.transport.release(bob.transport)
            bob.answerWithCleartextReceipts(mallory, cleartext = false)
            assertTrue(alice.sendDm(bob, "later"))
            val later = alice.ownMessageId(alice.dmWith(bob), "later")
            lab.awaitReceipt(alice, later, bob)
            assertFalse(bob.nodeId in alice.receiptPlanes(dm))
            relink(mallory, bob)
            lab.assertConverged(listOf(alice, bob), atLeast = 0, carriers = listOf(mallory)) { Conversations.NEARBY }
        }

    /**
     * A room post under the id of Alice's DM to Bob reaches Bob first, and he reacts to it (#301): Alice's DM shows no
     * reaction and she is not told of one. His own ✓✓ ticks her DM once it lands.
     */
    @Test
    fun aReactionToAPostUnderTheIdOfAliceDmLeavesTheDmAlone() =
        runBlocking {
            val (alice, mallory, bob) = line()
            val dm = postFirstUnder(alice, mallory, bob)
            bob.react(Conversations.NEARBY, dm, "👍")
            awaitHandled(alice) { alice.reactions(dm).isNotEmpty() }
            assertTrue("alice's DM shows bob's reaction to mallory's post: ${alice.reactions(dm)}", alice.reactions(dm).isEmpty())
            assertFalse("alice was told of it", alice.reactionNotified(dm, bob))
            assertEquals(1L, alice.drops(DropReason.CLEARTEXT_ANSWER_FROM_SEALING_PEER))
            bobTakesTheDm(alice, mallory, bob, dm, server = alice)
        }

    /**
     * A reaction from Mallory names Alice's DM to Bob (#301): neither shows it. Her reaction to Alice's room post, behind
     * it on the same line, lands, so both were handled.
     */
    @Test
    fun aReactionFromOutsideADmShowsOnNeitherSide() =
        runBlocking {
            val (alice, mallory, bob) = line()
            assertTrue(alice.sendDm(bob, "for bob"))
            val dm = alice.ownMessageId(alice.dmWith(bob), "for bob")
            val thread = { n: LabNode -> if (n === alice) n.dmWith(bob) else n.dmWith(alice) }
            lab.assertConverged(listOf(alice, bob), atLeast = 3, carriers = listOf(mallory), conversation = thread)
            assertTrue(alice.sendRoom("in the room"))
            val post = alice.ownMessageId(Conversations.NEARBY, "in the room")
            lab.await(1) { if (mallory.row(post) != null) 1 else 0 }

            mallory.floodSigned(
                RelayEnvelope(
                    type = FrameType.REACTION,
                    id = FrameId.new(),
                    senderId = mallory.nodeId,
                    sentAt = lab.clock.now(),
                    payload = WireCodec.encodePayload(ReactionContent(messageId = dm, emoji = "👍")),
                ),
            )
            mallory.react(Conversations.NEARBY, post, "👍")
            lab.await(2) { listOf(alice, bob).count { n -> mallory.nodeId in n.reactions(post).map { (who, _) -> who } } }
            assertTrue("alice's DM shows mallory's reaction: ${alice.reactions(dm)}", alice.reactions(dm).isEmpty())
            assertTrue("bob's copy shows it: ${bob.reactions(dm)}", bob.reactions(dm).isEmpty())
            assertFalse(alice.reactionNotified(dm, mallory))
            // Mallory keeps none of her own frames here; the link-ups' digests hand them back to her.
            relink(alice, mallory)
            relink(mallory, bob)
            lab.assertConverged(listOf(alice, bob), atLeast = 3, carriers = listOf(mallory), conversation = thread)
        }

    /**
     * Identities Mallory mints for free react in the clear to a group's posts, naming ids anyone hears on the air. On a
     * post a member holds, each member refuses them: nothing is stored, drawn, notified or put on the chat list. One that
     * reaches Bob before the post it names is stored unchecked, as every early reaction is. Once the post lands Bob draws
     * only Carol's honest reaction, and the startup sweep reclaims the rest after its grace, keeping hers.
     */
    @Suppress("LongMethod") // one scenario: the held post, then the early one, the sweep and the oracle
    @Test
    fun reactionsFromIdentitiesOutsideAGroupShowNowhereAndTheEarlyOnesAreReclaimed() =
        runBlocking {
            val alice = lab.node("alice").apply { setDisplayName("Alice") }
            val bob = lab.node("bob").apply { setDisplayName("Bob") }
            val carol = lab.node("carol").apply { setDisplayName("Carol") }
            val mallory = lab.node("mallory").apply { setDisplayName("Mallory") }
            lab.linkAll(alice to bob, alice to carol, mallory to bob)
            lab.awaitAcquainted(alice, bob, carol, mallory)
            val groupId = alice.createGroup(bob, carol)
            assertTrue(alice.sendGroup(groupId, "held"))
            val held = alice.ownMessageId(groupId, "held")
            lab.assertConverged(listOf(alice, bob, carol), atLeast = 1) { groupId }
            val sybils = (1..SYBIL_REACTORS).map { LabSybil(seed = 9_300 + it, name = "sybil $it") }
            sybils.forEach { mallory.flood(it.profile(lab.clock.now())) }
            lab.await(SYBIL_REACTORS * 3) { listOf(alice, bob, carol).sumOf { n -> sybils.count { s -> n.pinned(s.nodeId) != null } } }

            sybils.forEach { mallory.flood(it.reaction(held, "👎", lab.clock.now())) }
            lab.await(SYBIL_REACTORS * 3) { listOf(alice, bob, carol).sumOf { it.drops(DropReason.REACTION_OUTSIDE_THREAD) }.toInt() }
            listOf(alice, bob, carol).forEach { n -> assertEquals(n.name, emptySet<Pair<String, String>>(), n.reactions(held)) }
            assertTrue(sybils.none { alice.reactionNotified(held, it.nodeId) })
            assertNull("the chat list's reaction line", alice.reactionStore.observeNewestOnOwn(alice.nodeId, emptyList()).first()[groupId])

            // Before its post: Bob hears the reactions while Alice's pipe to him is parked, and no one else has the post.
            alice.transport.hold(bob.transport)
            assertTrue(alice.sendGroup(groupId, "early"))
            val early = alice.ownMessageId(groupId, "early")
            lab.await(1) { if (carol.row(early) != null) 1 else 0 }
            carol.react(groupId, early, "🎉")
            sybils.forEach { mallory.flood(it.reaction(early, "👎", lab.clock.now())) }
            lab.await(SYBIL_REACTORS) { bob.reactions(early).size }
            assertNull("bob has no copy of the post yet", bob.row(early))
            alice.transport.release(bob.transport)
            lab.await(1) { if (bob.shownReactions(groupId, early) == setOf(carol.nodeId to "🎉")) 1 else 0 }
            assertEquals("stored, not drawn", SYBIL_REACTORS + 1, bob.reactions(early).size)

            bob.reactionStore.deleteOrphans(lab.clock.now() + DAY_MS + MINUTE_MS, bob.nodeId)
            assertEquals(setOf(carol.nodeId to "🎉"), bob.reactions(early))
            lab.assertConverged(listOf(alice, bob, carol), atLeast = 2) { groupId }
            listOf(alice, bob, carol).forEach { n -> assertEquals(n.name, setOf(carol.nodeId to "🎉"), n.shownReactions(groupId, early)) }
        }

    /**
     * Alice's DM to Bob, parked on Mallory's pipe to him, while a room post of Mallory's under its id reaches him first, so
     * the row Bob holds under the id is Mallory's. The pipe stays parked; the clock is past the seen window. Returns the id.
     */
    private suspend fun postFirstUnder(
        alice: LabNode,
        mallory: LabNode,
        bob: LabNode,
    ): String {
        bothTicked(alice, bob)
        mallory.transport.hold(bob.transport)
        assertTrue(alice.sendDm(bob, "for bob"))
        val dm = alice.ownMessageId(alice.dmWith(bob), "for bob")
        lab.await(1) { if (dm in heldIds(mallory, bob)) 1 else 0 }
        assertTrue("sealed inside the confirmed session", alice.row(dm)?.sealedConfirmed == true)
        takeIds(mallory, bob, listOf(dm))
        return dm
    }

    /**
     * Waits for [line]'s two DMs to show each other's ✓✓, so nothing of theirs is still crossing Mallory when a scenario
     * parks her pipe to Bob and lets only some of it through.
     */
    private suspend fun bothTicked(
        alice: LabNode,
        bob: LabNode,
    ) {
        lab.awaitReceipt(alice, alice.ownMessageId(alice.dmWith(bob), "hello"), bob)
        lab.awaitReceipt(bob, bob.ownMessageId(bob.dmWith(alice), "hi"), alice)
    }

    /** The receipt frames parked on [from]'s pipe to [to] that name [id]. */
    private fun ticksFor(
        from: LabNode,
        to: LabNode,
        id: String,
    ): List<WireEnvelope> =
        from.transport.held(to.transport).filter { frame ->
            val env = WireCodec.decodeEnvelope(frame.signed)
            env?.type == FrameType.RECEIPT && WireCodec.decodePayload<ReceiptContent>(env.payload)?.ackId == id
        }

    /** Waits until [node] either did what [took] reads or refused it, so a check of the first is not a race. */
    private suspend fun awaitHandled(
        node: LabNode,
        took: suspend () -> Boolean,
    ) {
        lab.await(1) { if (took() || node.drops(DropReason.CLEARTEXT_ANSWER_FROM_SEALING_PEER) > 0) 1 else 0 }
    }

    /**
     * Bob deletes the post he holds under [dm], the parked pipes open, [server] serves Alice's DM from its custody, and it
     * lands on Bob and draws his sealed ✓✓. Every store then holds a different frame under the id, or none, until
     * custody's day is up, so the clock goes past it and each sweeps before the oracle.
     */
    private suspend fun bobTakesTheDm(
        alice: LabNode,
        mallory: LabNode,
        bob: LabNode,
        dm: String,
        server: LabNode,
    ) {
        bob.deleteLocally(dm)
        mallory.transport.release(bob.transport)
        bob.transport.release(mallory.transport)
        server.reServe(dm)
        lab.awaitReceipt(alice, dm, bob)
        assertEquals("the DM bob opened", "for bob", bob.row(dm)?.body)
        lab.clock.advance(ForwardRepository.DEFAULT_TTL_MS + MINUTE_MS)
        listOf(alice, mallory, bob).forEach { n -> n.sweepExpired() }
        relink(mallory, bob)
        relink(alice, mallory)
        val thread = { n: LabNode -> if (n === alice) n.dmWith(bob) else n.dmWith(alice) }
        lab.assertConverged(listOf(alice, bob), atLeast = 3, carriers = listOf(mallory), conversation = thread)
        assertEquals(1L, alice.drops(DropReason.CLEARTEXT_ANSWER_FROM_SEALING_PEER))
    }

    /**
     * Alice, Mallory and Bob on a line, acquainted, with a confirmed DM session between Alice and Bob. Board-less in a
     * boards sweep (`KNIT_LAB_BOARDS=1`): each scenario on the line parks Mallory's pipe as Bob's only way in, and the
     * sweep's one air is a second one around it. Alice's DM rides it as a compact copy straight to Bob, so Mallory's post
     * under its id never lands first; and Mallory's own posts fan out over it in real time, so a copy can land after
     * [takeIds] has moved the clock past the seen window.
     */
    private suspend fun line(): Triple<LabNode, LabNode, LabNode> {
        val alice = lab.node("alice", board = false).apply { setDisplayName("Alice") }
        val mallory = lab.node("mallory", board = false).apply { setDisplayName("Mallory") }
        val bob = lab.node("bob", board = false).apply { setDisplayName("Bob") }
        lab.linkAll(alice to mallory, mallory to bob)
        lab.awaitAcquainted(alice, mallory, bob)
        assertTrue(alice.sendDm(bob, "hello"))
        lab.await(1) { if (bob.session(alice)?.confirmed == true) 1 else 0 }
        assertTrue(bob.sendDm(alice, "hi"))
        lab.await(1) { if (alice.session(bob)?.confirmed == true) 1 else 0 }
        return Triple(alice, mallory, bob)
    }

    /** The ids parked on [from]'s pipe to [to], in send order. */
    private fun heldIds(
        from: LabNode,
        to: LabNode,
    ): List<String> {
        val held = from.transport.held(to.transport)
        return held.mapNotNull { frame -> WireCodec.decodeEnvelope(frame.signed)?.id }
    }

    /** [author]'s parked DM-form frames to [to] whose ratchet header carries a session reset. */
    private fun heldResetsTo(
        from: LabNode,
        author: LabNode,
        to: LabNode,
    ): List<String> {
        val held = from.transport.held(to.transport).mapNotNull { frame -> WireCodec.decodeEnvelope(frame.signed) }
        val resets =
            held.filter { env ->
                val r = WireCodec.decodePayload<ChatContent>(env.payload)?.enc?.r
                env.senderId == author.nodeId && env.recipientId == to.nodeId && r != null && r.flags and RatchetHeader.FLAG_RESET != 0
            }
        return resets.map { env -> env.id }
    }

    /**
     * Has [from] post to the room under each of [ids] and lets only those posts through its parked pipe to [to], which
     * stays parked, so [to] holds a row from [from] under each while the frames first sent under them stay in [from]'s
     * custody. Then moves the clock past `SeenSet.DEFAULT_TTL_MS`.
     */
    private suspend fun takeIds(
        from: LabNode,
        to: LabNode,
        ids: List<String>,
    ) {
        ids.forEachIndexed { i, id -> from.floodRoomPostUnder(id, "post $i") }
        from.transport.release(to.transport, keepHolding = true) { held ->
            held.filter { frame -> WireCodec.decodeEnvelope(frame.signed)?.senderId == from.nodeId }
        }
        lab.await(ids.size) { ids.count { id -> to.row(id)?.senderId == from.nodeId } }
        lab.clock.advance(SeenSet.DEFAULT_TTL_MS + 1)
    }

    /** Re-serves [ids] from [from]'s custody and lets exactly those through its parked pipe to [to], which stays parked. */
    private suspend fun serveOnly(
        from: LabNode,
        to: LabNode,
        ids: List<String>,
    ) {
        ids.forEach { id -> from.reServe(id) }
        from.transport.release(to.transport, keepHolding = true) { held ->
            held.filter { frame ->
                val env = WireCodec.decodeEnvelope(frame.signed)
                env != null && env.id in ids && env.senderId != from.nodeId
            }
        }
    }

    /** Drops and restores the link between [a] and [b], so the link-up's digest exchange heals what a scenario dropped. */
    private suspend fun relink(
        a: LabNode,
        b: LabNode,
    ) {
        lab.unlink(a, b)
        lab.link(a, b)
    }

    /**
     * A blob request marked for relay, with the whole pull budget: honoured, it would have Bob pull Carol's picture
     * through for Mallory, and every node it was flooded to serve or pull it for the neighbour that handed it on. Bob
     * refuses it at the door, so nobody serves, wants, asks or queries for it. The same ask point-to-point is pulled
     * through and served, so the line could have carried the flood. That the router never floods it is pinned by
     * `MeshRouterTest.neverFloodsTheUnsignedBlobTrafficWhateverItsWrapperSays`: a relay waits out the router's real-time
     * jitter, which the lab cannot pin, so the reads of Bob's `sent` here back that test up and do not prove it.
     */
    @Test
    fun aBlobRequestMarkedForRelayIsNeitherHonouredNorFlooded() =
        runBlocking {
            val mallory = lab.node("mallory", querying).apply { setDisplayName("Mallory") }
            val bob = lab.node("bob", querying).apply { setDisplayName("Bob") }
            val carol = lab.node("carol", querying).apply { setDisplayName("Carol") }
            val dave = lab.node("dave", querying).apply { setDisplayName("Dave") }
            lab.linkAll(mallory to bob, bob to carol, carol to dave)
            lab.awaitAcquainted(mallory, bob)
            lab.awaitAcquainted(bob, carol)
            lab.awaitAcquainted(carol, dave)
            awaitLinkUpHooks(mallory to bob, bob to mallory, bob to carol, carol to bob, carol to dave, dave to carol)
            val picture = Random(1_001).nextBytes(4_096)
            val hash = sha256Hex(picture)
            carol.blobs.insert(hash, "image/jpeg", picture)
            val four = listOf(mallory, bob, carol, dave)

            val flood = ask(mallory, hash, relay = true)
            val floodId = checkNotNull(WireCodec.decodeEnvelope(flood.signed)).id
            mallory.transport.send(flood, Peer(bob.nodeId))
            lab.await(1) { bob.drops(DropReason.POINT_TO_POINT_FLOODED).toInt() }
            quiesce(four)
            assertTrue("Bob has not relayed it: ${bob.transport.sent}", bob.transport.sent.none { floodId in it })
            assertTrue("nobody wants it", four.none { it.wants(hash) })
            assertTrue("nobody asked for it but Mallory", (four - mallory).none { it.asksOf(hash) > 0 })
            assertTrue("nobody queried for it", four.none { n -> n.transport.blobQueries.any { hash in it.hashes } })
            assertTrue("nobody sent it", four.none { n -> n.transport.files.any { hash in it } })

            mallory.transport.send(ask(mallory, hash, relay = false), Peer(bob.nodeId))
            lab.await(1) { if (bob.holdsBlob(hash)) 1 else 0 }
            mallory.transport.send(ask(mallory, hash, relay = false), Peer(bob.nodeId))
            lab.await(1) { bob.transport.files.count { it == "${mallory.nodeId} ATTACHMENT $hash" } }
            quiesce(four)
            assertTrue("and never later: ${bob.transport.sent}", bob.transport.sent.none { floodId in it })
            assertFalse("Dave, past the hop that took it, never wanted it", dave.wants(hash))
            assertEquals("only Bob counted it", 0L, (four - bob).sumOf { it.drops(DropReason.POINT_TO_POINT_FLOODED) })
            lab.assertConverged(four, atLeast = 0) { Conversations.NEARBY }
        }

    /**
     * The custody wipe (C2, ADR 2026-10.7mqm): ten free identities flood eight DMs each, stamped just inside the five-minute
     * future window, into stores whose cap is sixty. Under the old global rule — the globally oldest frame goes — every
     * honest frame was older than the flood and went, on every node alike, Alice's DM to an absent Dave among them. Now
     * the cap takes from the largest sender bucket, which is always a Sybil's: the DM stays on Bob, and Dave reads it when
     * he comes back. The numbers are the field's shape scaled down (a cap five buckets deep, ten Sybils).
     *
     * Which row of a Sybil's bucket a store takes reads its own carry ledger (ADR 2026-11.bmks), so the full stores need
     * not agree on the flood's rows: the oracle reads delivery and every store at or under its cap, and every honest
     * frame Alice and Bob held before the flood is still held after it.
     */
    @Test
    fun aSybilFloodLeavesAliceDmToAnAbsentDaveInCustody() =
        runBlocking {
            val limits = LabLimits(custodyMaxRows = 60, custodyMaxPerSender = 8)
            val alice = lab.node("alice", limits).apply { setDisplayName("Alice") }
            val bob = lab.node("bob", limits).apply { setDisplayName("Bob") }
            val dave = lab.node("dave", limits).apply { setDisplayName("Dave") }
            val mallory = lab.node("mallory", limits).apply { setDisplayName("Mallory") }
            lab.linkAll(alice to bob, bob to dave, mallory to bob)
            lab.awaitAcquainted(alice, bob, dave, mallory)
            lab.unlink(bob, dave)
            assertTrue(alice.sendDm(dave, "while you were out"))
            val dm = alice.ownMessageId(alice.dmWith(dave), "while you were out")
            lab.await(1) { if (dm in bob.custodyIds()) 1 else 0 }
            val honest = listOf(alice, bob).associateWith { it.custodyIds() }

            val sybils = (1..SYBILS).map { LabSybil(seed = 7_000 + it, name = "sybil $it") }
            sybils.forEach { mallory.flood(it.profile(lab.clock.now())) }
            val edge = lab.clock.now() + Protocol.MAX_FUTURE_SKEW_MS - 60_000L
            // Oldest first, so the last one flooded is the newest of its bucket and is never the one evicted.
            val frames =
                sybils.flatMapIndexed { n, sybil ->
                    (FLOOD_PER_SYBIL downTo 1).map { i -> sybil.dm(to = sybils[(n + 1) % SYBILS].nodeId, sentAt = edge - i) }
                }
            frames.forEach { mallory.flood(it) }
            val last = checkNotNull(WireCodec.decodeEnvelope(frames.last().signed)).id
            lab.await(1) { if (listOf(alice, bob).all { last in it.custodyIds() && it.custodyIds().size == 60 }) 1 else 0 }
            lab.unlink(mallory, bob)

            val held = bob.custodyIds()
            assertTrue("bob still carries alice's DM under the flood: holds ${held.size}", dm in held)
            val perSybil = sybils.map { s -> bob.custodiedFrom(s.nodeId) }
            assertTrue("the flood paid for the cap from its own buckets: $perSybil", perSybil.all { it < FLOOD_PER_SYBIL })
            for ((n, before) in honest) {
                val gone = before - n.custodyIds()
                assertTrue("${n.name} lost honest frames to the flood: $gone", gone.isEmpty())
            }

            bob.transport.connect(dave.transport, lossy = { it.hops > 0 })
            lab.await(1) { dave.decrypted(dave.dmWith(alice)).count { it.second == "while you were out" } }
            lab.assertConverged(listOf(alice, dave), atLeast = 1, carriers = listOf(bob), custody = false) {
                it.dmWith(if (it === alice) dave else alice)
            }
        }

    /**
     * The ✓✓ held for a set peer's consent is bounded against a fork's free identities (the security review of the
     * session-set contract's revision 174): twice the author budget of identities each send Alice one sealed DM, and she
     * accepts none of them. A DM that opens under none of her sessions draws no ✓✓, so nothing is held for them; and across
     * two heal cycles Alice
     * holds a ✓✓ for at most the cap of authors, sends no cleartext receipt, and her contact Bob's ✓✓ and her reaction to
     * his DM still go within the heal.
     */
    @Test
    fun aFlockOfIdentitiesWithheldNothingAndSentNoCleartextReceipt() =
        runBlocking {
            val alice = lab.pqNode("alice").apply { setDisplayName("Alice") }
            val bob = lab.pqNode("bob").apply { setDisplayName("Bob") }
            val mallory = lab.node("mallory").apply { setDisplayName("Mallory") }
            lab.linkAll(alice to bob, mallory to alice)
            lab.awaitAcquainted(alice, bob)
            lab.befriend(alice, bob)
            lab.awaitPinned(alice, bob, bob.publishedVersion())
            lab.awaitPinned(bob, alice, alice.publishedVersion())

            val sybils = (1..FLOCK).map { LabSybil(seed = 11_000 + it, name = "sybil $it") }
            val now = lab.clock.now()
            sybils.forEach { mallory.flood(it.profile(now)) }
            sybils.forEach { mallory.flood(it.dm(to = alice.nodeId, sentAt = now)) }
            // Mallory stays linked: an unlink waits for Alice's router to finish the flood, which under chaos outlasts it.

            assertTrue(bob.sendDm(alice, "bob writes"))
            // Behind the flood on both routers: a thousand frames to authenticate and relay before Bob's DM, under chaos.
            lab.await(1, FLOOD_DRAIN_MS) { alice.count(bob, "bob writes") }
            val id = bob.ownMessageId(bob.dmWith(alice), "bob writes")
            alice.react(alice.dmWith(bob), id, "\uD83D\uDC4D")
            repeat(2) { alice.heal() }

            val withheld = alice.manager.withheldAuthors()
            assertTrue("withheld authors past the cap: ${withheld.size}", withheld.size <= HeldReceipts.MAX_OUTSIDE_AUTHORS)
            assertTrue("a ✓✓ held for an identity: $withheld", sybils.none { it.nodeId in withheld })
            assertEquals("a cleartext receipt from alice", 0, alice.custodySignedBytes(FrameType.RECEIPT).size)
            lab.await(1, FLOOD_DRAIN_MS) { if ("bob writes" in bob.missingAcks(bob.dmWith(alice), listOf(alice, bob))) 0 else 1 }
            lab.await(1, FLOOD_DRAIN_MS) { if (bob.reactions(id) == setOf(alice.nodeId to "\uD83D\uDC4D")) 1 else 0 }
            assertTrue(alice.sendDm(bob, "alice answers"))
            // The thread converges; custody is left out, as in the custody-flood case above: the flock's frames fill each
            // store's per-sender quotas in the order each heard them, which this case doesn't judge.
            lab.assertConverged(listOf(alice, bob), atLeast = 2, timeoutMs = FLOOD_DRAIN_MS, custody = false) {
                it.dmWith(if (it === alice) bob else alice)
            }
        }

    /**
     * Revision 177's bounds over a flock of strangers, each with a first delivery's ✓✓ held, beside a contact with held
     * answers. A stranger's sealed DM opens under none of Alice's sessions and draws no ✓✓ (above), so the strangers' holds
     * are placed on the manager directly; the contact's are its real DMs. The total stays within 4,096, the contact loses
     * nothing, and what Alice holds is what her store holds while she is down. The first acceptance pass after the boot
     * sends the contact's answers sealed over his live session.
     *
     * lab-lint: allow missing-oracle — the subject is Alice's held store, its bounds and its rows at rest, which the oracle
     * cannot see; the strangers are no nodes to converge with
     */
    @Test
    fun aFlockOfHeldStrangersLeavesAContactsHeldTicksAndTheTotal() =
        runBlocking {
            // No 60 s pass of Alice's runs inside the scenario: its flush over Bob's live session drops the contact's holds
            // as answered (they are DMs her own path already acked), which is right, and not what this case weighs.
            val alice = lab.pqNode("alice", limits = PQ_LIMITS.copy(reofferIntervalMs = PQ_DAY_MS)).apply { setDisplayName("Alice") }
            val bob = lab.pqNode("bob").apply { setDisplayName("Bob") }
            lab.link(alice, bob)
            lab.awaitAcquainted(alice, bob)
            lab.befriend(alice, bob)
            lab.awaitPinned(alice, bob, bob.publishedVersion())
            repeat(CONTACT_DMS) { assertTrue(bob.sendDm(alice, "bob $it")) }
            lab.await(CONTACT_DMS) { alice.decrypted(alice.dmWith(bob)).size }
            val contact = (0 until CONTACT_DMS).map { bob.ownMessageId(bob.dmWith(alice), "bob $it") }
            lab.unlink(alice, bob)
            awaitConsentPassOf(alice, bob.nodeId)
            alice.manager.holdDeclinedTicks(bob.nodeId, contact)
            val towardBob = alice.custodyIdsTo(bob)

            val strangers = (1..STRANGERS).map { LabSybil(seed = 13_000 + it, name = "stranger $it").nodeId }
            strangers.forEach { stranger ->
                repeat(HeldReceipts.MAX_PER_AUTHOR) { alice.manager.holdWithheldTick(stranger, "$stranger-$it") }
            }
            assertTrue(
                "the total past its bound: ${alice.manager.heldTickCount()}",
                lab.tryAwait(1) { if (alice.manager.heldTickCount() <= HeldReceipts.MAX_TOTAL) 1 else 0 },
            )
            assertTrue(
                "strangers past the outside budget",
                strangers.count { alice.manager.withheldTicksFor(it).isNotEmpty() } <= HeldReceipts.MAX_OUTSIDE_AUTHORS,
            )
            if (alice.manager.heldTicksFor(bob.nodeId) != contact.toSet()) {
                fail(
                    "the contact lost nothing: held ${alice.manager.heldTicksFor(bob.nodeId)} of $contact, over bound " +
                        "${alice.manager.heldOverBound()}, held in all ${alice.manager.heldTickCount()}, custody toward bob since the " +
                        "hold ${alice.custodyIdsTo(bob) - towardBob}, bob lacks ${bob.missingAcks(bob.dmWith(alice), listOf(alice, bob))}" +
                        "\n${lab.report(listOf(alice, bob))}",
                )
            }

            // Only an id whose DM row stands is written, so the store holds the contact's alone.
            val snapshot = mapOf(bob.nodeId to alice.manager.heldTicksFor(bob.nodeId) + alice.manager.withheldTicksFor(bob.nodeId))
            assertTrue(
                "the contact's holds never written",
                lab.tryAwait(1) { if (alice.storedHolds() == snapshot) 1 else 0 },
            )
            alice.restart(whileDown = { assertEquals("what is held is what is stored", snapshot, storedHolds()) })
            // The start's first acceptance pass sends what waits toward a kept peer: read after it.
            lab.await(1) { if (alice.metrics.keys().acceptancePasses > 0) 1 else 0 }
            // Bob's chat frames never reach Alice from here: a re-served DM re-acked on the re-link can't stand in for the
            // answers her store gave back.
            lab.link(alice, bob) {
                bob.transport.lossy(alice.transport) { wire ->
                    WireCodec.decodeEnvelope(wire.signed)?.let { it.senderId == bob.nodeId && it.type == FrameType.CHAT } == true
                }
            }
            assertTrue(
                "the contact's answers never went\n${lab.report(listOf(alice, bob))}",
                lab.tryAwait(1) {
                    alice.tick()
                    bob.tick()
                    val missing = bob.missingAcks(bob.dmWith(alice), listOf(alice, bob))
                    if ((0 until CONTACT_DMS).none { "bob $it" in missing }) 1 else 0
                },
            )
            assertEquals("nothing held toward bob", emptySet<String>(), alice.manager.heldTicksFor(bob.nodeId))
            assertEquals("sealed, no cleartext receipt", 0, alice.custodySignedBytes(FrameType.RECEIPT).size)
        }

    /**
     * Waits until the pass that brought [peer] into [node]'s keep set has ended. That pass sends what waited on the peer's
     * consent and can land late: the round-15 trace showed it as the one path that took the contact's holds
     * (`sendWhatWaitedOnConsent`, sealed to him over his live session). It names the peer as it starts ([entered]); a
     * marker accept of a group no node holds then queues a later pass, which ends after it.
     */
    private suspend fun awaitConsentPassOf(
        node: LabNode,
        peer: String,
    ) {
        lab.await(1) { if (entered(peer)) 1 else 0 }
        val passes = node.metrics.keys().acceptancePasses
        node.accept(Conversations.groupIdFor(listOf("marker-c", "marker-d")))
        lab.await(1) { if (node.metrics.keys().acceptancePasses > passes) 1 else 0 }
        // The pass also emits a root change for the peer, whose held flush runs on the reads collector, unordered by the
        // pass's end: a marker emission of our own is handled after it, so its flush's end orders both.
        val rootPasses = node.metrics.keys().heldRootPasses
        node.markRootChange(peer)
        lab.await(1) { if (node.metrics.keys().heldRootPasses > rootPasses) 1 else 0 }
    }

    /** Whether a pass of this JVM's acceptance watchers named [nodeId] as entering the keep set (`sendWhatWaitedOnConsent`). */
    private fun entered(nodeId: String): Boolean =
        ShadowLog.getLogs().any {
            it.msg?.startsWith("session set: $nodeId entered the keep set") ==
                true
        }

    /** The failure line when the leaver's holds never went: the bound, the counts, the roster and the report's warnings. */
    private suspend fun leaverStillHeld(
        alice: LabNode,
        bob: LabNode,
        leaver: String,
        stayer: String,
        strangers: List<String>,
        groupId: String,
    ): String {
        val strangersHeld = strangers.count { alice.manager.withheldTicksFor(it).isNotEmpty() }
        return "the leaver's holds never went: over bound ${alice.manager.heldOverBound()}, held in all " +
            "${alice.manager.heldTickCount()}, strangers held $strangersHeld, the stayer's ${alice.manager.heldTicksFor(stayer)}, " +
            "leaver in the roster ${alice.groupShape(groupId)?.members?.contains(leaver)}, roster passes " +
            "${alice.metrics.keys().rosterPasses}, ${alice.heldBoundState(leaver)}\n${lab.report(listOf(alice, bob))}"
    }

    /** The held ✓✓ rows this node's store reads back, by author. */
    private suspend fun LabNode.storedHolds(): Map<String, Set<String>> =
        db
            .heldReceiptDao()
            .readable()
            .groupBy({ it.peerId }, { it.messageId })
            .mapValues { it.value.toSet() }

    /**
     * Revision 177's author budget binds, one hold per stranger: the contact's held answers count as kept at a trim, then
     * leave (sealed), and the strangers that follow still meet the budget of 128. Held again, the contact's survive.
     *
     * lab-lint: allow missing-oracle — the subject is Alice's held store and its author bound, which the oracle cannot see;
     * the strangers are no nodes to converge with
     */
    @Test
    fun theAuthorBudgetHoldsOneHoldPerStranger() =
        runBlocking {
            val alice = lab.pqNode("alice").apply { setDisplayName("Alice") }
            val bob = lab.pqNode("bob").apply { setDisplayName("Bob") }
            lab.link(alice, bob)
            lab.awaitAcquainted(alice, bob)
            lab.befriend(alice, bob)
            lab.awaitPinned(alice, bob, bob.publishedVersion())
            repeat(CONTACT_DMS) { assertTrue(bob.sendDm(alice, "bob $it")) }
            lab.await(CONTACT_DMS) { alice.decrypted(alice.dmWith(bob)).size }
            val contact = (0 until CONTACT_DMS).map { bob.ownMessageId(bob.dmWith(alice), "bob $it") }
            lab.unlink(alice, bob)
            alice.manager.holdDeclinedTicks(bob.nodeId, contact)
            val strangers = (1..ONE_HOLD_STRANGERS).map { LabSybil(seed = 15_000 + it, name = "stranger $it").nodeId }
            val outsideHeld = { strangers.count { alice.manager.withheldTicksFor(it).isNotEmpty() } }

            strangers.take(HeldReceipts.MAX_OUTSIDE_AUTHORS + 1).forEach { alice.manager.holdWithheldTick(it, "$it-1") }
            alice.manager.releaseHeldTicks(bob.nodeId, contact)
            strangers.drop(HeldReceipts.MAX_OUTSIDE_AUTHORS + 1).forEach { alice.manager.holdWithheldTick(it, "$it-1") }
            assertTrue("strangers past the budget: ${outsideHeld()}", outsideHeld() <= HeldReceipts.MAX_OUTSIDE_AUTHORS)

            alice.manager.holdDeclinedTicks(bob.nodeId, contact)
            alice.manager.holdWithheldTick("one more", "one-more-1")
            assertTrue(
                "the contact's held answers survive",
                lab.tryAwait(1) { if (alice.manager.heldTicksFor(bob.nodeId) == contact.toSet()) 1 else 0 },
            )
        }

    /**
     * Revision 177's author budget over a roster route out of the keep set: two co-members of Alice's group, one leaving
     * by its own signed leave, hold one answer each beside 128 strangers that hold through the trim. The leaver's holds go
     * at once, the member who stays loses nothing, and the budget holds with no further hold. The co-members are identities
     * with no stack, so no session of Alice's flushes their holds first.
     * Oracle: Alice and Bob read each other's DMs, and the pair converges.
     */
    @Test
    fun aCoMemberWhoLeavesTheRosterCountsAgainstTheAuthorBudget() =
        runBlocking {
            val alice = lab.node("alice").apply { setDisplayName("Alice") }
            val bob = lab.node("bob").apply { setDisplayName("Bob") }
            lab.link(alice, bob)
            lab.awaitAcquainted(alice, bob)
            val leaver = LabSybil(seed = 16_001, name = "leaver")
            val stayer = LabSybil(seed = 16_002, name = "stayer")
            listOf(leaver, stayer).forEach { bob.flood(it.profile(lab.clock.now())) }
            lab.await(2) { listOf(leaver, stayer).count { alice.pinned(it.nodeId) != null } }
            val groupId = alice.createGroupWith(listOf(leaver.nodeId, stayer.nodeId))
            val passes = {
                alice.metrics
                    .keys()
                    .acceptancePasses
                    .toInt()
            }
            alice.accept(groupId)
            // The pass that brings the co-members into the keep set sends what waited on their consent, and its trigger can
            // land late (the group's row, its notice and the accept are separate inputs): nothing is held until it has run.
            // It names each co-member as it starts; a marker accept of a group no node holds then queues a later pass,
            // which ends after it.
            lab.await(2) { listOf(leaver, stayer).count { entered(it.nodeId) } }
            val before = passes()
            alice.accept(Conversations.groupIdFor(listOf("marker-a", "marker-b")))
            lab.await(before + 1) { passes() }

            alice.manager.holdDeclinedTicks(leaver.nodeId, listOf(FrameId.new()))
            alice.manager.holdDeclinedTicks(stayer.nodeId, listOf(FrameId.new()))
            // The strangers' holds are stamped after the co-members': the bound evicts by stamp, and ties go by id.
            val stamped = lab.clock.now()
            lab.await(1) { if (lab.clock.now() > stamped) 1 else 0 }
            val strangers = (1..HeldReceipts.MAX_OUTSIDE_AUTHORS).map { LabSybil(seed = 16_100 + it, name = "stranger $it").nodeId }
            strangers.forEach { alice.manager.holdWithheldTick(it, "$it-1") }
            assertTrue(
                "the strangers' trim kept both co-members",
                lab.tryAwait(1) { if (alice.manager.heldOverBound()) 0 else 1 },
            )
            assertEquals("both co-members held", 2, listOf(leaver, stayer).count { alice.manager.heldTicksFor(it.nodeId).isNotEmpty() })

            val leave = leaver.groupLeave(groupId, lab.clock.now())
            // One flood can be lost to a stalled collector: the same signed leave goes again until Alice records it.
            assertTrue(
                "alice never recorded the leave",
                lab.tryAwait(1) {
                    bob.flood(leave)
                    if (alice.groupShape(groupId)?.members?.contains(leaver.nodeId) == false) 1 else 0
                },
            )
            if (!lab.tryAwait(1) { if (alice.manager.heldTicksFor(leaver.nodeId).isEmpty()) 1 else 0 }) {
                fail(leaverStillHeld(alice, bob, leaver.nodeId, stayer.nodeId, strangers, groupId))
            }
            assertFalse("past the budget", alice.manager.heldOverBound())
            assertEquals(
                "every stranger held",
                HeldReceipts.MAX_OUTSIDE_AUTHORS,
                strangers.count { alice.manager.withheldTicksFor(it).isNotEmpty() },
            )
            assertEquals("the member who stays", 1, alice.manager.heldTicksFor(stayer.nodeId).size)

            assertTrue(alice.sendDm(bob, "alice after"))
            assertTrue(bob.sendDm(alice, "bob after"))
            // The thread converges; custody is left out, as in the flock case above: the identities' profiles and the leave
            // reached Alice over Bob's flood, which Bob's own store never took in.
            lab.assertConverged(listOf(alice, bob), atLeast = 2, custody = false, conversation = dmThreadOf(alice, bob))
        }

    /**
     * Custody's byte cap (#227): two free identities flood DMs, half just under the cap and half over it, and one posts an
     * over-cap message in the room. Every store refuses each over-cap frame alike and counts it, keeps every frame under
     * the cap, and still keeps Alice's DM to an absent Dave. A refusal is custody's alone: Bob relays the over-cap frames
     * on to Alice, who counts them too, and both read the room post. The cap is scaled down with the frames, and the
     * honest frames here are far below it, as in the field.
     */
    @Suppress("LongMethod") // one scenario: the flood, the refusals on each store, then Dave's return and the oracle
    @Test
    fun anOverCapFloodIsRefusedByEveryStoreAndStillDeliveredAndRelayed() =
        runBlocking {
            val limits = LabLimits(custodyMaxSignedBytes = BYTE_CAP)
            val alice = lab.node("alice", limits).apply { setDisplayName("Alice") }
            val bob = lab.node("bob", limits).apply { setDisplayName("Bob") }
            val dave = lab.node("dave", limits).apply { setDisplayName("Dave") }
            val mallory = lab.node("mallory", limits).apply { setDisplayName("Mallory") }
            lab.linkAll(alice to bob, bob to dave, mallory to bob)
            lab.awaitAcquainted(alice, bob, dave, mallory)
            lab.unlink(bob, dave)
            assertTrue(alice.sendDm(dave, "while you were out"))
            val dm = alice.ownMessageId(alice.dmWith(dave), "while you were out")
            lab.await(1) { if (dm in bob.custodyIds()) 1 else 0 }

            val sybils = (1..2).map { LabSybil(seed = 8_000 + it, name = "sybil $it") }
            sybils.forEach { mallory.flood(it.profile(lab.clock.now())) }
            val start = lab.clock.now() - 60_000L
            val near =
                sybils.flatMapIndexed { n, sybil ->
                    (1..PER_SIZE).map { i ->
                        sybil.dm(
                            to = sybils[1 - n].nodeId,
                            sentAt = start + n * 100 + i,
                            signedBytes =
                                BYTE_CAP - i + 1,
                        )
                    }
                }
            val over =
                sybils.flatMapIndexed { n, sybil ->
                    (1..PER_SIZE).map { i ->
                        sybil.dm(
                            to = sybils[1 - n].nodeId,
                            sentAt = start + n * 100 + 50 + i,
                            signedBytes =
                                BYTE_CAP + i,
                        )
                    }
                }
            val post = "漢".repeat(BYTE_CAP / 3)
            val roomPost = sybils.first().room(post, lab.clock.now())
            (near + over + roomPost).forEach { mallory.flood(it) }
            val nearIds = near.map { checkNotNull(WireCodec.decodeEnvelope(it.signed)).id }.toSet()
            val overIds = (over + roomPost).map { checkNotNull(WireCodec.decodeEnvelope(it.signed)).id }.toSet()
            assertTrue("the room post is over the cap", roomPost.signed.size > BYTE_CAP)

            lab.await(overIds.size) {
                bob.metrics
                    .frames()
                    .custodyOversizeRefused
                    .toInt()
            }
            lab.await(overIds.size) {
                alice.metrics
                    .frames()
                    .custodyOversizeRefused
                    .toInt()
            }
            lab.await(nearIds.size) { nearIds.count { it in bob.custodyIds() && it in alice.custodyIds() } }
            lab.await(2) { listOf(alice, bob).count { post in it.roomPosts()[sybils.first().nodeId].orEmpty() } }
            lab.unlink(mallory, bob)

            for (node in listOf(alice, bob)) {
                val sizes = node.custodySignedBytes()
                assertTrue(
                    "${node.name} holds no over-cap frame: ${sizes.filterValues { it > BYTE_CAP }}",
                    sizes.values.all {
                        it <=
                            BYTE_CAP
                    },
                )
                assertTrue("${node.name} holds none of the over-cap ids", overIds.none { it in sizes })
                assertEquals("${node.name} refused no group frame for it", 0L, node.metrics.groups().groupCustodyRefused)
            }
            assertTrue("bob still carries alice's DM", dm in bob.custodyIds())

            bob.transport.connect(dave.transport, lossy = { it.hops > 0 })
            lab.await(1) { dave.decrypted(dave.dmWith(alice)).count { it.second == "while you were out" } }
            lab.await(nearIds.size) { nearIds.count { it in dave.custodyIds() } }
            assertTrue("dave took no over-cap frame from bob", dave.custodySignedBytes().values.all { it <= BYTE_CAP })
            lab.assertConverged(listOf(alice, dave), atLeast = 1, carriers = listOf(bob)) { it.dmWith(if (it === alice) dave else alice) }
        }

    /**
     * The profile cap (#234): four free identities publish profiles, two exactly at the cap and two one and two bytes over
     * it, while Bob sends Alice a picture. Every node pins the at-cap identities and keeps their proofs; none pins an
     * over-cap one, keeps a proof or a custody row for it, or counts it a missing key. Bob still relays the over-cap
     * profiles to Alice, whose own door counts them, and the picture lands. The cap is scaled down through [LabLimits],
     * which the door reads through custody's own value; the honest profiles here are far below it.
     */
    @Suppress("LongMethod") // one scenario: the profiles and the picture, the refusals on each node, then the oracle
    @Test
    fun anOverCapProfileIsPinnedByNobodyAndStillRelayedWhileAPictureCrosses() =
        runBlocking {
            val limits = LabLimits(custodyMaxProfileSignedBytes = PROFILE_CAP)
            val alice = lab.node("alice", limits).apply { setDisplayName("Alice") }
            val bob = lab.node("bob", limits).apply { setDisplayName("Bob") }
            val mallory = lab.node("mallory", limits).apply { setDisplayName("Mallory") }
            lab.linkAll(alice to bob, mallory to bob)
            lab.awaitAcquainted(alice, bob, mallory)
            lab.befriend(alice, bob)

            val sybils = (1..4).map { LabSybil(seed = 9_100 + it, name = "sybil $it") }
            val sizes = listOf(PROFILE_CAP, PROFILE_CAP, PROFILE_CAP + 1, PROFILE_CAP + 2)
            val atCap = sybils.take(2)
            val overCap = sybils.drop(2)
            val profiles = sybils.zip(sizes) { sybil, size -> sybil.profile(lab.clock.now(), signedBytes = size) }
            val picture = Random(234).nextBytes(4_096)
            profiles.forEach { mallory.flood(it) }
            assertTrue(bob.sendImage(picture, "a picture", to = alice))
            val id = bob.ownMessageId(bob.dmWith(alice), "a picture")
            val hash = checkNotNull(bob.attachmentHash(bob.dmWith(alice), id))
            val overIds = profiles.drop(2).map { checkNotNull(WireCodec.decodeEnvelope(it.signed)).id }.toSet()

            // Alice's count can only come from Bob's relay: she has no other link to Mallory.
            for (node in listOf(bob, alice)) {
                lab.await(overCap.size) {
                    node.metrics
                        .frames()
                        .profileOversizeRefused
                        .toInt()
                }
                // The proof is written after the pin, so the wait is on both.
                lab.await(atCap.size) { atCap.count { node.pinned(it.nodeId) != null && node.storedProof(it.nodeId) != null } }
            }
            lab.await(1) { if (alice.blobs.exists(hash)) 1 else 0 }
            lab.unlink(mallory, bob)

            for (node in listOf(alice, bob)) {
                for (sybil in overCap) {
                    assertNull("${node.name} pinned an over-cap identity", node.pinned(sybil.nodeId))
                    assertNull("${node.name} keeps an over-cap proof", node.storedProof(sybil.nodeId))
                }
                assertTrue("${node.name} holds no over-cap profile", overIds.none { it in node.custodyIds() })
                assertEquals("${node.name} counted each once", overCap.size.toLong(), node.metrics.frames().profileOversizeRefused)
                assertEquals("${node.name} counted no missing key", 0L, node.metrics.frames().dropsByReason[DropReason.NO_SENDER_KEY] ?: 0L)
            }
            assertTrue(picture.contentEquals(alice.attachmentPlain(alice.dmWith(bob), id)))
            lab.assertConverged(listOf(alice, bob), atLeast = 1) { it.dmWith(if (it === alice) bob else alice) }
        }

    /**
     * A row over the byte cap that a build before it kept (#227): Bob holds it and Dave, who never did, cannot, so their
     * stores differ for as long as Bob keeps it. Bob's sweep deletes it, a function of the row alone, and the stores
     * converge.
     */
    @Test
    fun anOverCapRowFromBeforeTheCapIsSweptAndTheStoresConverge() =
        runBlocking {
            val limits = LabLimits(custodyMaxSignedBytes = BYTE_CAP)
            val alice = lab.node("alice", limits).apply { setDisplayName("Alice") }
            val bob = lab.node("bob", limits).apply { setDisplayName("Bob") }
            val dave = lab.node("dave", limits).apply { setDisplayName("Dave") }
            lab.linkAll(alice to bob, bob to dave)
            lab.awaitAcquainted(alice, bob, dave)
            val sybil = LabSybil(seed = 9_001, name = "sybil")
            val old = sybil.dm(to = alice.nodeId, sentAt = lab.clock.now(), signedBytes = BYTE_CAP + 1)
            val oldId = checkNotNull(WireCodec.decodeEnvelope(old.signed)).id
            // A link-up digest Bob handles between the plant and the sweep is answered from the table, so it would serve
            // the row to a peer that never pinned the Sybil, who parks it for a key that never comes. Only that serve
            // carries a Sybil frame, so Bob's pipes drop the Sybil's frames through the oracle.
            val sybilsOwn = { wire: WireEnvelope -> WireCodec.decodeEnvelope(wire.signed)?.senderId == sybil.nodeId }
            bob.transport.lossy(alice.transport, sybilsOwn)
            bob.transport.lossy(dave.transport, sybilsOwn)
            bob.plantCustodyRow(old)
            assertTrue("bob holds the old row", oldId in bob.custodyIds())
            assertTrue("dave never held it", oldId !in dave.custodyIds())

            bob.sweepExpired()
            assertTrue("the sweep took it out", oldId !in bob.custodyIds())
            assertTrue(alice.sendDm(dave, "after the sweep"))
            lab.assertConverged(listOf(alice, dave), atLeast = 1, carriers = listOf(bob)) { it.dmWith(if (it === alice) dave else alice) }
        }

    /**
     * The group form of the wipe, from outside the group: Mallory knows a group's id and roster (both ride every group
     * frame in the clear) and floods five frames naming it, stamped at the window's edge, into stores that keep three of
     * a group. Every node used to carry them, and they were the group's newest, so Carol, away, came back to Mallory's
     * three and never saw Alice's two. The roster derives to the id but does not name Mallory, so custody refuses them
     * on every node alike (`groupCustodyRefused`), delivery refuses them as it always did, and Carol reads both.
     */
    @Test
    fun aNonMembersFloodNamingAGroupIsRefusedAndTheMembersConverge() =
        runBlocking {
            val limits = LabLimits(custodyMaxPerGroup = 3)
            val alice = lab.node("alice", limits).apply { setDisplayName("Alice") }
            val bob = lab.node("bob", limits).apply { setDisplayName("Bob") }
            val carol = lab.node("carol", limits).apply { setDisplayName("Carol") }
            val mallory = lab.node("mallory", limits).apply { setDisplayName("Mallory") }
            lab.linkAll(alice to bob, bob to carol, mallory to bob)
            lab.awaitAcquainted(alice, bob, carol, mallory)
            val groupId = alice.createGroup(bob, carol)
            // The members have accepted the group (ADR 2026-12.ajfq): a member quiet toward a poster ticks it in the clear, point
            // to point, so a tick across a hop has no carrier. That cost is OneSidedAddLabTest's; this walk is about something else.
            listOf(bob, carol).forEach { it.accept(groupId) }
            assertTrue(alice.sendGroup(groupId, "founded"))
            lab.assertConverged(listOf(alice, bob, carol), atLeast = 1, carriers = listOf(mallory)) { groupId }

            lab.unlink(bob, carol)
            (1..2).forEach { assertTrue(alice.sendGroup(groupId, "apart $it")) }
            val apart = (1..2).map { alice.ownMessageId(groupId, "apart $it") }
            lab.await(1) { if (bob.custodyIds().containsAll(apart)) 1 else 0 }

            val roster = checkNotNull(alice.group(groupId)).toGroupInfo()
            val edge = lab.clock.now() + Protocol.MAX_FUTURE_SKEW_MS - 60_000L
            val flood =
                (1..5).map { i ->
                    RelayEnvelope(
                        type = FrameType.CHAT,
                        id = FrameId.new(),
                        senderId = mallory.nodeId,
                        sentAt = edge - i,
                        group = roster,
                        payload = WireCodec.encodePayload(ChatContent(enc = LabSybil.sealedNoise(Random(i)))),
                    )
                }
            flood.forEach { mallory.floodSigned(it) }
            lab.await(5) {
                bob.metrics
                    .groups()
                    .groupCustodyRefused
                    .toInt()
            }
            lab.await(5) {
                alice.metrics
                    .groups()
                    .groupCustodyRefused
                    .toInt()
            }
            val floodIds = flood.map { it.id }.toSet()
            assertTrue("no store carries the flood", listOf(alice, bob, mallory).none { n -> n.custodyIds().any { it in floodIds } })
            assertTrue("bob still carries alice's two", bob.custodyIds().containsAll(apart))

            bob.transport.connect(carol.transport, lossy = { it.hops > 0 })
            lab.assertConverged(listOf(alice, bob, carol), atLeast = 3, carriers = listOf(mallory)) { groupId }
            assertEquals(setOf("founded", "apart 1", "apart 2"), carol.decrypted(groupId).map { it.second }.toSet())
        }

    /**
     * The gate against the honest shapes it must never refuse (ADR 2026-10.7mqm): a frame sent after a departure names the
     * leaver as departed, the leaver's rejoin is a frame of their own listing them as a member again (ADR 2026-09.v6fu),
     * and Dave, outside the group, carries every one of them. No node refuses a frame, and the stores converge.
     */
    @Test
    fun aLeaveAndARejoinAreCarriedByEveryNodeUnderTheGroupGate() =
        runBlocking {
            val alice = lab.node("alice").apply { setDisplayName("Alice") }
            val bob = lab.node("bob").apply { setDisplayName("Bob") }
            val carol = lab.node("carol").apply { setDisplayName("Carol") }
            val dave = lab.node("dave").apply { setDisplayName("Dave") }
            // Dave is linked to all three: hung off one of them, he would wait out that node's relays, which overhearing the
            // other two suppresses, until the 60 s re-offer.
            lab.linkAll(alice to bob, bob to carol, alice to carol, dave to alice, dave to bob, dave to carol)
            lab.awaitAcquainted(alice, bob, carol, dave)
            val groupId = alice.createGroup(bob, carol)
            assertTrue(alice.sendGroup(groupId, "founded"))
            lab.assertConverged(listOf(alice, bob, carol), atLeast = 1, carriers = listOf(dave)) { groupId }

            alice.leaveGroup(groupId)
            lab.await(1) { if (listOf(bob, carol).all { it.groupShape(groupId)?.departed == setOf(alice.nodeId) }) 1 else 0 }
            assertTrue(bob.sendGroup(groupId, "while alice was out"))
            val out = bob.ownMessageId(groupId, "while alice was out")
            lab.await(1) { if (out in dave.custodyIds()) 1 else 0 }

            assertEquals("the same people are the same group", groupId, alice.createGroup(bob, carol))
            assertTrue(alice.sendGroup(groupId, "i am back"))
            val back = alice.ownMessageId(groupId, "i am back")
            lab.awaitReceipt(alice, back, bob)
            lab.awaitReceipt(alice, back, carol)
            lab.await(1) { if (back in dave.custodyIds()) 1 else 0 }

            lab.assertConverged(listOf(bob, carol), atLeast = 3, carriers = listOf(alice, dave)) { groupId }
            val four = listOf(alice, bob, carol, dave)
            assertEquals(
                "no node refused a frame: ${four.map { it.metrics.groups().groupCustodyRefused }}",
                0L,
                four.sumOf {
                    it.metrics.groups().groupCustodyRefused
                },
            )
        }

    /**
     * #282's B2: Mallory founds a group that lists Alice only as departed, and posts a picture into it. The frame still
     * addresses Alice, so its picture is a request's: held, unwanted and unfetched, until she accepts the group — then her
     * re-arm wants it at once.
     */
    @Test
    fun aGroupListingUsOnlyAsDepartedIsStillARequestsAndHeld() =
        runBlocking {
            val alice = lab.node("alice").apply { setDisplayName("Alice") }
            val mallory = lab.node("mallory").apply { setDisplayName("Mallory") }
            lab.link(alice, mallory)
            lab.awaitAcquainted(alice, mallory)
            val picture = Random(2_821).nextBytes(4_096)
            val hash = sha256Hex(picture)
            mallory.blobs.insert(hash, "image/jpeg", picture)
            val group =
                GroupInfo(
                    id = Conversations.groupIdFor(listOf(mallory.nodeId, alice.nodeId)),
                    members = listOf(mallory.nodeId),
                    createdBy = mallory.nodeId,
                    departed = listOf(alice.nodeId),
                )
            val holds = alice.metrics.files().requestHolds
            val frame =
                RelayEnvelope(
                    type = FrameType.CHAT,
                    id = FrameId.new(),
                    senderId = mallory.nodeId,
                    sentAt = lab.clock.now(),
                    group = group,
                    payload = WireCodec.encodePayload(ChatContent(enc = LabSybil.sealedNoise(Random(2_822)), attachmentHash = hash)),
                )
            mallory.floodSigned(frame)
            lab.await(1) { if (frame.id in alice.custodyIds()) 1 else 0 }
            lab.await(1) { if (alice.metrics.files().requestHolds > holds) 1 else 0 }
            alice.reoffer() // her tick re-reads custody: still held
            assertFalse("alice fetched it", alice.holdsBlob(hash))
            assertFalse("alice wants it", alice.wants(hash))
            assertEquals("nobody fed alice", 0, mallory.transport.files.count { hash in it })

            // Accepted, the hold lets go: her re-arm wants it. Unopened (she cannot read a frame sealed to nobody), it is wanted
            // fast-only under her Bluetooth limit when her group row counts it as ours (ADR 2026-10.js2p) — a want that stays
            // a want with no Wi-Fi Aware holder here — and plain otherwise, when it lands: either way it is released. Past a
            // carrier's deferral too, in case her pull is read as one (ADR 2026-10.g24x).
            alice.accept(group.id)
            lab.clock.advance(CarrierPullPolicy.DEFER_MS)
            alice.reoffer()
            lab.await(1) { if (alice.wants(hash) || alice.holdsBlob(hash)) 1 else 0 }
            // Mallory's own floods never enter her custody (a fork floods what it signs and keeps nothing), so custody is
            // compared on Alice's side alone.
            lab.assertConverged(listOf(alice, mallory), atLeast = 0, custodyAcross = listOf(alice)) { Conversations.NEARBY }
        }

    /**
     * #282's round 3: Mallory sends Alice a request DM naming the hash of Alice's own photo, which she advertises to anyone.
     * Mallory's row is then the only message row naming it, and no peers row is Alice's own. Once the DM's custody has
     * expired and Alice has restarted (so no mark of this process protects it), her sweep of request-only bytes must still
     * leave her photo: it is her avatar, as every other deleter knows. Bob, meeting her after, fetches her face.
     */
    @Test
    fun aRequestNamingOurOwnPhotoNeverDropsIt() =
        runBlocking {
            val alice = lab.node("alice").apply { setDisplayName("Alice") }
            val bob = lab.node("bob").apply { setDisplayName("Bob") }
            val mallory = lab.node("mallory").apply { setDisplayName("Mallory") }
            lab.link(alice, mallory)
            lab.awaitAcquainted(alice, mallory)
            val photo = Random(2_825).nextBytes(2_048)
            val hash = sha256Hex(photo)
            alice.setAvatar(photo)
            // The hash is public in Alice's profile; a fork pairs it with the bytes it pulled as her face.
            mallory.blobs.insert(hash, "image/jpeg", photo)
            val named = AttachmentIdentities.Held(hash, key = "a2V5", mime = "image/jpeg", animated = false, plainHash = hash)
            val request = AttachmentStore.Ingested(hash = hash, mime = "image/jpeg", sizeBytes = photo.size, reuse = named)
            assertTrue(mallory.sendPicked(request, "your own face", to = alice))
            val id = mallory.ownMessageId(mallory.dmWith(alice), "your own face")
            // Alice holds the bytes already, so nothing is held or fetched: the row naming them is what lands.
            lab.await(1) { if (alice.attachmentHash(alice.dmWith(mallory), id) == hash) 1 else 0 }

            lab.unlink(alice, mallory)
            // lab-lint: allow clock-jump-over-48h — 24 h and a minute, under 48 h before the restart's sweep
            lab.clock.advance(ForwardRepository.DEFAULT_TTL_MS + MINUTE_MS)
            alice.sweepExpired() // the DM's custody goes: no frame pins the bytes any more
            alice.restart() // a new process: nothing stored "this process" shields the photo
            lab.await(1) { if (alice.manager.startSweepsDone) 1 else 0 }
            alice.sweepLocalStorage()
            assertTrue("alice's own photo was dropped as a request's bytes", alice.holdsBlob(hash))

            lab.link(alice, bob)
            lab.awaitAcquainted(alice, bob)
            lab.await(1) { if (bob.peer(alice)?.avatarHash == hash) 1 else 0 }
            lab.assertConverged(listOf(alice, bob), atLeast = 0) { Conversations.NEARBY }
        }

    /**
     * #282's B1: Mallory sends Alice request DMs naming pictures, and floods DMs to a Sybil naming the same ones. Alice
     * carries those for the Sybil and pulls their pictures as a carrier — and a picture only a request's rows name is a
     * carrier's bytes, so the budget stops her: what she holds of Mallory's stays within one picture of it.
     */
    @Test
    fun aRequestsRowsDoNotLiftTheCarrierBudget() =
        runBlocking {
            val limits = LabLimits(carrierBlobBudgetBytes = BUDGET_BYTES)
            val alice = lab.node("alice", limits).apply { setDisplayName("Alice") }
            val mallory = lab.node("mallory", limits).apply { setDisplayName("Mallory") }
            lab.link(alice, mallory)
            lab.awaitAcquainted(alice, mallory)
            val sybil = LabSybil(seed = 2_823, name = "sybil")
            mallory.flood(sybil.profile(lab.clock.now()))

            val hashes = mutableListOf<String>()
            var pulled = 0
            repeat(PICTURES) { i ->
                val picture = Random(2_830 + i).nextBytes(PICTURE_BYTES)
                val hash = sha256Hex(picture).also { hashes += it }
                mallory.blobs.insert(hash, "image/jpeg", picture)
                val held = AttachmentIdentities.Held(hash, key = "a2V5", mime = "image/jpeg", animated = false, plainHash = hash)
                val request = AttachmentStore.Ingested(hash = hash, mime = "image/jpeg", sizeBytes = PICTURE_BYTES, reuse = held)
                val holds = alice.metrics.files().requestHolds
                assertTrue(mallory.sendPicked(request, "request $i", to = alice))
                lab.await(1) { if (alice.metrics.files().requestHolds > holds) 1 else 0 }
                val carried =
                    RelayEnvelope(
                        type = FrameType.CHAT,
                        id = FrameId.new(),
                        senderId = mallory.nodeId,
                        sentAt = lab.clock.now(),
                        recipientId = sybil.nodeId,
                        payload = WireCodec.encodePayload(ChatContent(enc = LabSybil.sealedNoise(Random(i)), attachmentHash = hash)),
                    )
                val refused = alice.metrics.files().carrierPullsOverBudget
                mallory.floodSigned(carried)
                lab.await(1) { if (carried.id in alice.custodyIds()) 1 else 0 }
                // A pull the budget let through lands; one it refused is counted. Either way the next picture waits for it.
                lab.await(1) { if (alice.holdsBlob(hash) || alice.metrics.files().carrierPullsOverBudget > refused) 1 else 0 }
                if (alice.holdsBlob(hash)) pulled++
            }
            val heldBytes = hashes.count { alice.holdsBlob(it) } * PICTURE_BYTES.toLong()
            assertTrue("alice held $heldBytes B of Mallory's, over the budget's last pull", heldBytes <= BUDGET_BYTES + PICTURE_BYTES)
            assertTrue("the budget refused some: pulled $pulled of $PICTURES", pulled < PICTURES)
            // Mallory's own floods never enter her custody (a fork floods what it signs and keeps nothing), so custody is
            // compared on Alice's side alone.
            lab.assertConverged(listOf(alice, mallory), atLeast = 0, custodyAcross = listOf(alice)) { Conversations.NEARBY }
        }

    /**
     * #282's B5: Mallory founds a group with Alice and sets its photo, then asks Alice for it point-to-point, the pull
     * budget open. The group is a request's, so Alice makes no echo want of its photo; accepted, she fetches it herself.
     */
    @Test
    fun anAskForARequestGroupsPhotoMakesNoWantUntilTheGroupIsAccepted() =
        runBlocking {
            val alice = lab.node("alice").apply { setDisplayName("Alice") }
            val mallory = lab.node("mallory").apply { setDisplayName("Mallory") }
            lab.link(alice, mallory)
            lab.awaitAcquainted(alice, mallory)
            val groupId = mallory.createGroup(alice)
            assertTrue(mallory.sendGroup(groupId, "a group"))
            lab.await(1) { alice.rowsIn(groupId).size }
            val photo = Random(2_824).nextBytes(4_096)
            val hash = sha256Hex(photo)
            mallory.setGroupPhoto(groupId, photo)
            lab.await(1) { if (alice.group(groupId)?.photoHash == hash) 1 else 0 }

            val declined = alice.metrics.files().blobEchoesDeclined
            mallory.transport.send(ask(mallory, hash, relay = false, pull = 1), Peer(alice.nodeId))
            lab.await(1) { if (alice.metrics.files().blobEchoesDeclined > declined) 1 else 0 }
            assertFalse("alice wants the photo", alice.wants(hash))
            assertFalse("alice holds the photo", alice.holdsBlob(hash))

            alice.accept(groupId)
            lab.await(1) { if (alice.holdsBlob(hash)) 1 else 0 }
            lab.assertConverged(listOf(alice, mallory), atLeast = 1) { groupId }
        }

    /**
     * The link door's refusals (#313, ADR 2026-11.8mhs): a plain opening between two sealing builds (§7), a key share of
     * the wrong length and the all-zero point each register nothing and count once on the side that refused, and the
     * honest pair then links sealed and proven, and converges.
     */
    @Test
    fun aDowngradedOrForgedOpeningRegistersNothingAndTheHonestPairLinksSealed() =
        runBlocking {
            val alice = lab.node("alice").apply { setDisplayName("Alice") }
            val bob = lab.node("bob").apply { setDisplayName("Bob") }
            val mallory = lab.node("mallory").apply { setDisplayName("Mallory") }

            fun refused(n: LabNode) = n.metrics.frames().linkSealRefused

            fun failed(n: LabNode) = n.metrics.frames().linkSealFailed

            // A relay stripped the seal flag from Bob's advert: Alice dials plain, her HELLO carries the bit, Bob's build
            // seals too, so he refuses with no reply (§7) and Alice reads the silence as no reply, counting nothing.
            val stripped = lab.doorLink(alice, bob, advertSeals = false)
            assertFalse("a plain link between two sealing builds registers: $stripped", stripped.linked)
            assertEquals("bob counts the plain opening once", 1L, refused(bob))
            assertEquals("alice's side is a dial with no reply", 0L, refused(alice) + failed(alice))

            // Mallory writes a plain HELLO with the seal bit herself: refused the same way, before any admission.
            val plain =
                lab.dialRaw(bob) {
                    val hello = Protocol.hello(mallory.nodeId, LinkHandshake.freshNonce()).encodeToByteArray()
                    LinkFraming.write(it.output, LinkFraming.Type.HELLO, hello)
                    it.output.flush()
                }
            assertTrue("bob answers a forged plain opening: $plain", plain is LabDoor.Half.Refused)
            assertEquals(2L, refused(bob))

            // A key share one byte short, then the all-zero point: bytes that arrived and were wrong, a failed seal each.
            val shares = listOf("31 bytes" to ByteArray(SHORT_KEY_SHARE), "the zero point" to ByteArray(LinkFraming.KEY_SHARE_BYTES))
            for ((what, share) in shares) {
                val before = failed(bob)
                val half =
                    lab.dialRaw(bob) {
                        it.output.write(LinkFraming.encode(LinkFraming.Type.KEY_SHARE, share))
                        it.output.flush()
                    }
                assertTrue("bob seals over $what: $half", half is LabDoor.Half.Refused)
                assertEquals("a key share of $what counts one failed seal", before + 1, failed(bob))
            }
            val failedBefore = failed(bob)

            val honest = lab.doorLink(alice, bob)
            assertTrue("the honest pair links sealed and proven: $honest", honest.sealed && honest.proven)
            assertEquals(1L, alice.metrics.frames().linksSealed)
            assertEquals(1L, bob.metrics.frames().linksSealed)
            lab.awaitAcquainted(alice, bob)
            assertTrue(alice.sendDm(bob, "sealed"))
            assertTrue(bob.sendDm(alice, "both ways"))
            lab.assertConverged(listOf(alice, bob), atLeast = 2) { n -> if (n === alice) n.dmWith(bob) else n.dmWith(alice) }
            assertEquals("the live link failed no seal", failedBefore, failed(bob))
            assertEquals(0L, failed(alice))
        }

    /**
     * A flipped bit in a `SEALED` frame on a live link (#313): the frame does not open, the receiver counts one failed seal
     * and the link goes down, so nothing the radio changed is read. The pair links sealed again and custody re-serves what
     * the cut lost: the scenario ends converged.
     */
    @Test
    fun aFlippedBitInASealedFrameClosesTheLinkAndThePairHealsSealed() =
        runBlocking {
            val alice = lab.node("alice").apply { setDisplayName("Alice") }
            val bob = lab.node("bob").apply { setDisplayName("Bob") }
            assertTrue(lab.doorLink(alice, bob).sealed)
            lab.awaitAcquainted(alice, bob)
            val thread = { n: LabNode -> if (n === alice) n.dmWith(bob) else n.dmWith(alice) }
            assertTrue(alice.sendDm(bob, "before"))
            lab.assertConverged(listOf(alice, bob), atLeast = 1, conversation = thread)

            // The radio between them flips the last bit of Alice's next frame: the GCM tag no longer holds.
            alice.transport.tamperNext(bob.transport) { frame ->
                frame.copyOf().also { it[it.lastIndex] = (it[it.lastIndex].toInt() xor 1).toByte() }
            }
            assertTrue(alice.sendDm(bob, "tampered"))
            lab.await(1) {
                bob.metrics
                    .frames()
                    .linkSealFailed
                    .toInt()
            }
            lab.await(1) {
                if (bob.transport.neighbors.value
                        .none { it.nodeId == alice.nodeId }
                ) {
                    1
                } else {
                    0
                }
            }
            assertEquals("only the receiver counts it", 0L, alice.metrics.frames().linkSealFailed)
            lab.unlink(alice, bob)

            assertTrue("the pair links sealed again", lab.doorLink(alice, bob).sealed)
            lab.assertConverged(listOf(alice, bob), atLeast = 2, conversation = thread)
            assertEquals("one failed seal, the flipped frame's", 1L, bob.metrics.frames().linkSealFailed)
        }

    /** A `blobreq` for [hash] with the whole pull budget, as a current build's root sends it, but for [relay]. */
    private fun ask(
        from: LabNode,
        hash: String,
        relay: Boolean,
        pull: Int = BlobExchange.PULL_BUDGET,
    ): WireEnvelope {
        val content = BlobReqContent(hash, pull = pull)
        val env =
            RelayEnvelope(type = FrameType.BLOB_REQ, id = FrameId.new(), senderId = from.nodeId, payload = WireCodec.encodePayload(content))
        return WireEnvelope(ttl = DEFAULT_TTL, relay = relay, sig = ByteArray(0), signed = WireCodec.encodeEnvelope(env))
    }

    /**
     * #347: a reopened DM keeps its guard when one pinned identity makes the same phone reopen more ids than its guard
     * table holds. Bob restores behind Carol and fails Alice's DM; her first pass is dropped at Carol, as in
     * `RestoreLabTest`. A pinned identity then has Bob reopen [FLOOD_REOPENS] ids of its own, past his [GUARD_TABLE], and
     * a frame under the DM's id in Alice's name, not signed by her, follows. Pass: the DM opens on Alice's second pass, and
     * that frame is counted as `REOPENED_UNVERIFIED`.
     */
    @Test
    fun aFloodOfReopensFromOnePinnedIdentityNeverCostsAnotherSendersDmItsSecondPass() =
        runBlocking {
            val alice = lab.node("alice", board = false).apply { setDisplayName("Alice") }
            // A small guard table, so a flood of tens fills it: the eviction rule is the same at any size.
            val bob = lab.node("bob", LabLimits(reopenedMax = GUARD_TABLE), board = false).apply { setDisplayName("Bob") }
            val carol = lab.node("carol", board = false).apply { setDisplayName("Carol") }
            val mallory = lab.node("mallory", board = false).apply { setDisplayName("Mallory") }
            val thread = { node: LabNode -> node.dmWith(if (node === alice) bob else alice) }
            lab.linkAll(alice to carol, carol to bob)
            lab.awaitAcquainted(alice, bob, carol)
            assertTrue(alice.sendDm(bob, "before"))
            lab.await(1) { if (bob.session(alice)?.confirmed == true) 1 else 0 }
            assertTrue(bob.sendDm(alice, "before too"))
            lab.assertConverged(listOf(alice, bob), atLeast = 2, carriers = listOf(carol), conversation = thread)

            lab.unlink(carol, bob)
            bob.restoreFromBackup()
            assertTrue(alice.sendDm(bob, "while you were away"))
            val dm = alice.ownMessageId(alice.dmWith(bob), "while you were away")
            lab.await(1) { if (dm in carol.custodyIds()) 1 else 0 }
            lab.link(carol, bob)
            // Bob's reset reaches Alice through Carol, whose router drops Alice's first re-seal as an id seen inside its
            // window; Bob fails the original Carol served him, which reopens it.
            lab.await(1) { if (alice.writesOf(carol, dm) >= 2) 1 else 0 }
            val firstPass = lab.clock.now()
            carol.transport.awaitInboundDrained()
            lab.await(1) { if (carol.writesOf(bob, dm) >= 1) 1 else 0 }
            bob.transport.awaitInboundDrained()
            assertNull("the original did not open", bob.row(dm))
            lab.clock.advance(MINUTE_MS * 3)

            val sybil = LabSybil(seed = 3_470, name = "sybil")
            lab.link(mallory, bob)
            mallory.flood(sybil.profile(lab.clock.now()))
            lab.await(1) { if (bob.pinned(sybil.nodeId) != null) 1 else 0 }
            val noSession = bob.drops(DropReason.RATCHET_NO_SESSION)
            // One burst, as a link's queue would take it: the lab's chaos draws one lag for the lot, not two per frame.
            val flood = (1..FLOOD_REOPENS).map { i -> sybil.ratchetDm(to = bob.nodeId, sentAt = lab.clock.now() - i, relay = false) }
            mallory.transport.sendBurst(bob.transport, flood)
            lab.await(FLOOD_REOPENS) { (bob.drops(DropReason.RATCHET_NO_SESSION) - noSession).toInt() }
            val unverified = bob.drops(DropReason.REOPENED_UNVERIFIED)
            mallory.floodSigned(
                RelayEnvelope(
                    type = FrameType.CHAT,
                    id = dm,
                    senderId = alice.nodeId,
                    sentAt = lab.clock.now(),
                    recipientId = bob.nodeId,
                    payload = WireCodec.encodePayload(ChatContent(enc = LabSybil.sealedNoise(Random(3_471)))),
                ),
            )
            lab.await(1) { (bob.drops(DropReason.REOPENED_UNVERIFIED) + bob.drops(DropReason.SIG_INVALID) - unverified).toInt() }
            bob.transport.awaitInboundDrained()

            lab.clock.advance(firstPass + ResetReseal.SECOND_PASS_MS - lab.clock.now())
            alice.reoffer()
            lab.assertConverged(listOf(alice, bob), atLeast = 3, carriers = listOf(carol), conversation = thread)
            assertEquals("the frame in Alice's name met the guard", 1L, bob.drops(DropReason.REOPENED_UNVERIFIED) - unverified)
        }

    /**
     * #363 (ADR 2026-11.zpdc): Alice leaves a group of three. A departed member's `groupupdate` naming a new name and
     * photo changes neither on Bob's or Carol's phone, nobody wants the photo, and the two converge on a message sent
     * after it.
     */
    @Test
    fun aMemberWhoLeftChangesNeitherTheGroupsPhotoNorItsName() =
        runBlocking {
            val alice = lab.node("alice").apply { setDisplayName("Alice") }
            val bob = lab.node("bob").apply { setDisplayName("Bob") }
            val carol = lab.node("carol").apply { setDisplayName("Carol") }
            lab.linkAll(alice to bob, bob to carol, alice to carol)
            lab.awaitAcquainted(alice, bob, carol)
            // Contacts, so a photo any of them decided on would be pulled at once (#282): the oracle below can see one.
            lab.befriend(alice, bob, carol)
            val groupId = bob.createGroup(alice, carol)
            assertTrue(bob.sendGroup(groupId, "founded"))
            lab.assertConverged(listOf(alice, bob, carol), atLeast = 1) { groupId }
            val kept = Random(3_630).nextBytes(4_096)
            val keptHash = sha256Hex(kept)
            bob.setGroupPhoto(groupId, kept)
            bob.renameGroup(groupId, "Book Club")
            for (n in listOf(alice, carol)) {
                lab.await(1) { n.group(groupId).let { if (it?.photoShownHash == keptHash && it.name == "Book Club") 1 else 0 } }
            }
            alice.leaveGroup(groupId)
            for (n in listOf(bob, carol)) lab.await(1) { if (n.groupShape(groupId)?.departed == setOf(alice.nodeId)) 1 else 0 }

            val theirs = Random(3_631).nextBytes(4_096)
            val theirsHash = sha256Hex(theirs)
            alice.blobs.insert(theirsHash, "image/jpeg", theirs)
            val frame = leaverUpdate(alice, checkNotNull(bob.group(groupId)), theirsHash)
            val lines = listOf(bob, carol).associateWith { it.editLines(groupId) }
            alice.floodSigned(frame)
            for (n in listOf(bob, carol)) {
                // Custody's group gate keeps the frame out of every store (ADR 2026-10.7mqm), so it is awaited at the
                // crossing, then the drain: the router has handled it, its reconcile included. Whoever wrote it to this
                // node counts, not Alice alone: a flood's pipes are served one after the other with nothing between
                // them, so on a loaded runner the first node's relay can reach the second — and bounce back to Alice —
                // before her own write to it, and the link's memo then skips that write as a repeat, either way
                // (`LinkCrossings`, GitLab job 16630).
                lab.await(1) { listOf(alice, bob, carol).filter { it !== n }.sumOf { it.writesOf(n, frame.id) } }
                n.transport.awaitInboundDrained()
                val row = checkNotNull(n.group(groupId))
                assertEquals("${n.name} took the leaver's name", "Book Club", row.name)
                assertEquals("${n.name} took the leaver's photo", keptHash, row.photoHash)
                assertEquals(keptHash, row.photoShownHash)
                assertFalse("${n.name} wants the leaver's photo", n.wants(theirsHash))
                assertFalse("${n.name} holds the leaver's photo", n.holdsBlob(theirsHash))
                assertEquals("${n.name} wrote a rename or photo line", lines[n], n.editLines(groupId))
            }

            assertTrue(carol.sendGroup(groupId, "after the update"))
            lab.assertConverged(listOf(bob, carol), atLeast = 2, carriers = listOf(alice)) { groupId }
            for (n in listOf(bob, carol)) assertEquals("Book Club" to keptHash, n.group(groupId)?.let { it.name to it.photoHash })
        }

    /** A `groupupdate` from [leaver], on [held]'s roster, naming the photo [photoHash] and the name "Renamed". */
    private fun leaverUpdate(
        leaver: LabNode,
        held: GroupEntity,
        photoHash: String,
    ): RelayEnvelope {
        val group = held.toGroupInfo().copy(name = "Renamed", photoHash = photoHash, photoUpdatedAt = held.photoUpdatedAt + 1)
        assertEquals(setOf(leaver.nodeId), group.departed?.toSet())
        return RelayEnvelope(
            type = FrameType.GROUP_UPDATE,
            id = FrameId.new(),
            senderId = leaver.nodeId,
            sentAt = lab.clock.now(),
            group = group,
            payload = ByteArray(0),
        )
    }

    /** How many rename and photo lines [this] holds in [groupId]. */
    private suspend fun LabNode.editLines(groupId: String): Int =
        notices(groupId).count { it == MessageEntity.KIND_GROUP_RENAMED || it == MessageEntity.KIND_GROUP_PHOTO }

    /** Frames [this] wrote to [to] under [id], each a distinct write. */
    private fun LabNode.writesOf(
        to: LabNode,
        id: String,
    ): Int =
        transport.sent.count { line ->
            // Each line reads "#seq <receiver> <type> <id> …".
            val cols = line.split(' ')
            cols.getOrNull(3) == id && to.nodeId.startsWith(cols[1])
        }

    /**
     * The seed floor against a member fork that spams key requests (ADR 2026-12.ajfq, contract revisions 4-5, review
     * rounds 1-2). Alice founds a group with Mallory, a fork that sends a `CTL_GROUP_KEY_REQ` every five minutes, past any
     * requester's own hour-long floor, and Quinn, who never accepts the group, so he is quiet toward Alice and holds his
     * acks. The key request drops the floor back to 15 min but never under it, so Mallory draws at most one seed copy a
     * quarter hour; Quinn's copies back off 15, 30, 60 min. Alice's custody stays hers: a DM of hers still reaches Quinn
     * with the fork as its carrier. The clock moves in five-minute jumps and Alice's real-time re-offer is pushed out of
     * the run, so each step is the scenario's own re-offer and every gap is read off the outbox's send stamps.
     */
    @Test
    fun aForkThatSpamsKeyRequestsDrawsOneSeedAQuarterHour() =
        runBlocking {
            val alice = lab.node("alice", LabLimits(reofferIntervalMs = DAY_MS), board = false).apply { setDisplayName("Alice") }
            val mallory = lab.node("mallory", board = false).apply { setDisplayName("Mallory") }
            val quinn = lab.node("quinn", board = false).apply { setDisplayName("Quinn") }
            lab.linkAll(alice to mallory, alice to quinn)
            lab.awaitAcquainted(alice, mallory, quinn)
            val groupId = alice.createGroup(mallory, quinn)
            assertTrue(alice.sendGroup(groupId, "founded"))
            lab.await(2) { listOf(mallory, quinn).count { it.metrics.groups().groupSeedsAdopted >= 1 } }
            // Only the mint's own fan-out has gone, one seed to each: the first stamp each gap list starts from is its.
            assertEquals(2L, alice.metrics.groups().groupSeedsSent)

            val outbox = GroupRatchetRepository(alice.db.groupRatchetDao())
            val sentAt = mapOf(mallory to mutableListOf<Long>(), quinn to mutableListOf<Long>())

            suspend fun record() {
                for ((member, stamps) in sentAt) {
                    val at = outbox.keySend(groupId, member.nodeId)?.sentAt ?: continue
                    if (stamps.lastOrNull() != at) stamps += at
                }
            }
            record()
            repeat(FORK_STEPS) {
                lab.clock.advance(FORK_STEP_MS)
                assertNotNull(
                    mallory.floodSealedCtl(
                        alice,
                        MessageContent(body = "", ctl = MessageContent.CTL_GROUP_KEY_REQ, gk = GroupKeyPayload(groupId)),
                    ),
                )
                alice.transport.awaitInboundDrained()
                alice.reoffer()
                record()
            }

            // The first gap is the mint's own unfloored fan-out and the first flush behind it (contract revision 5, out of
            // scope); every later one is the floor's.
            val forkGaps = sentAt.getValue(mallory).zipWithNext { a, b -> b - a }.drop(1)
            assertTrue("the fork drew copies: ${sentAt.getValue(mallory)}", forkGaps.isNotEmpty())
            assertTrue("the fork drew a copy inside 15 min: $forkGaps", forkGaps.all { it >= 15 * MINUTE_MS })
            assertBacksOff("quinn", sentAt.getValue(quinn))
            assertTrue("quinn held every copy's ack", quinn.metrics.groups().groupSeedAcksHeld >= 3)

            assertTrue(alice.sendDm(quinn, "still carried"))
            val dm = alice.ownMessageId(alice.dmWith(quinn), "still carried")
            // The fork floods its forged ctls without custodying them itself (`floodSealedCtl`), so custody parity is read
            // across the honest pair, and the fork's custody is asked for Alice's DM alone.
            lab.assertConverged(listOf(alice, quinn), atLeast = 1, custodyAcross = listOf(alice, quinn)) {
                it.dmWith(if (it === alice) quinn else alice)
            }
            lab.await(1) { if (dm in mallory.custodyIds()) 1 else 0 }
        }

    /**
     * A stale ack moves nothing (ADR 2026-12.ajfq, contract revision 5, review round 2). Mallory, a member fork, sends Alice
     * only a `CTL_GROUP_KEY_ACK` naming epoch 0 every five minutes and nothing else; her honest acks of Alice's seed are
     * held on the pipe (the forged ack is itself a seal, so she is no longer quiet and her pipeline would ack), and only
     * the forged frames are let through. Alice's outbox never counts the seed acked, and her copies to Mallory back off
     * 15, 30, 60 min exactly as to a quiet member: an ack below the stamped seed's epoch never drops the floor back.
     */
    @Test
    fun aForkThatAcksOnlyStaleEpochsStillBacksOffItsSeedCopies() =
        runBlocking {
            val alice = lab.node("alice", LabLimits(reofferIntervalMs = DAY_MS), board = false).apply { setDisplayName("Alice") }
            val mallory = lab.node("mallory", board = false).apply { setDisplayName("Mallory") }
            lab.linkAll(alice to mallory)
            lab.awaitAcquainted(alice, mallory)
            val groupId = alice.createGroup(mallory)
            assertTrue(alice.sendGroup(groupId, "founded"))
            lab.await(1) {
                mallory.metrics
                    .groups()
                    .groupSeedsAdopted
                    .toInt()
            }
            assertEquals(1L, alice.metrics.groups().groupSeedsSent)

            // Everything of Mallory's to Alice parks, her honest acks among them; only the forged frames go through.
            mallory.transport.hold(alice.transport)
            val outbox = GroupRatchetRepository(alice.db.groupRatchetDao())
            val stamps = mutableListOf<Long>()

            suspend fun record() {
                val at = outbox.keySend(groupId, mallory.nodeId)?.sentAt ?: return
                if (stamps.lastOrNull() != at) stamps += at
            }
            record()
            repeat(FORK_STEPS) {
                lab.clock.advance(FORK_STEP_MS)
                val stale = MessageContent(body = "", ctl = MessageContent.CTL_GROUP_KEY_ACK, gk = GroupKeyPayload(groupId, ackEpoch = 0))
                val forged = checkNotNull(mallory.floodSealedCtl(alice, stale))
                lab.await(1) { mallory.transport.held(alice.transport).count { frame -> frame.idIs(forged) } }
                mallory.transport.releaseWhere(alice.transport) { frame -> frame.idIs(forged) }
                alice.transport.awaitInboundDrained()
                alice.reoffer()
                record()
            }

            assertEquals("a stale ack counted the seed acked", 0, outbox.keySend(groupId, mallory.nodeId)?.ackedEpoch)
            assertBacksOff("the stale-acking fork", stamps)

            mallory.transport.release(alice.transport)
            assertTrue(alice.sendDm(mallory, "after the stale acks"))
            lab.assertConverged(listOf(alice, mallory), atLeast = 1, custodyAcross = listOf(alice)) {
                it.dmWith(if (it === alice) mallory else alice)
            }
        }

    /**
     * The pqxdh contract §8, revision 16, in the session set (contract §1, revision 57; §6, revision 30): a contact who
     * turned hostile fills a group with identities it minted, each pinned and post-quantum locked to us through the roster
     * alone, and each refuses — a signed classical v1 DM to us. Each enters Alice's set at that frame and owes the lock's
     * declaration; its mint toward a peer kept only through a group draws on one budget of [GROUP_ONLY_RESETS] declarations
     * an hour, shared by all of them, and past it the declaration stays owed (the session-set contract's revisions 189 and
     * 190: drawn at the mint, not at the step). Carol, the accepted contact, is in Alice's set too, so her refusal past the spent
     * budget is the set's lock: one counted refusal, keyed by its frame id, declares, draws nothing on the group-only
     * budget, and is minted at once in a frame of its own — our flagged post-quantum session, standing, with no debt left.
     * A second refusal of hers is covered by the standing (or the 6 h floor, once Carol's answer confirmed the declaration)
     * and mints nothing more. Each Sybil then refuses twice more, and none past the budget declares within the hour.
     *
     * Oracle: the budget; every Sybil in the set; Alice's declaration toward Carol stamped and minted at her first refusal
     * (a flagged post-quantum session of ours, standing or already confirmed by Carol's answer, counted once in
     * `dmLossesDeclared`, the refusal recorded by frame id), and nothing more minted for the second; still the budget's
     * Sybils alone declared at the end; the honest nodes converge.
     */
    @Test
    fun aSetContactsRefusalPastTheSpentBudgetDeclaresAtOnce() =
        runBlocking {
            val (alice, carol, mallory) = pqGroupCast()
            val (groupId, sybils) = sybilGroup(alice, carol, mallory, others = emptyList(), count = PQ_SYBILS)
            val refused = alice.metrics.keys().pqDowngradeRefused

            sybils.forEach { mallory.flood(it.dm(to = alice.nodeId, sentAt = lab.clock.now())) }
            awaitRefusals(alice, refused + PQ_SYBILS)
            assertEquals("the hour's budget, and no more", GROUP_ONLY_RESETS, resetSybils(alice, sybils))
            // Revision 57: every Sybil entered the set at its refused frame; past the budget its declaration stays owed (190).
            assertTrue(
                "every sybil entered alice's set",
                sybils.all { RatchetRepository(alice.db.ratchetDao()).loadSet(it.nodeId) != null },
            )
            assertNotNull("carol is in alice's session set", alice.sessionSetWith(carol))

            // Every Sybil's declaration counts on the same counter: Carol's is the one past this.
            val declaredBefore = alice.metrics.keys().dmLossesDeclared
            val first = v1DmTo(alice, from = carol)
            carol.floodSigned(first)
            awaitRefusals(alice, refused + PQ_SYBILS + 1)
            withContext(Dispatchers.Default) { alice.transport.awaitInboundDrained() }
            assertTrue(
                "carol's refusal was never minted as a declaration: ${alice.sessionSetWith(carol)?.set?.owedDeclaration}",
                lab.tryAwait(1) { if (alice.metrics.keys().dmLossesDeclared > declaredBefore) 1 else 0 },
            )
            val owed = checkNotNull(alice.sessionSetWith(carol)).set
            assertNull("minted at once: no debt left", owed.owedDeclaration)
            assertNotNull("the declaration is stamped", owed.lossDeclaredAt)
            // Standing, or already confirmed by Carol's answer over the link: either way our own flagged v4 session.
            val declared = checkNotNull(owed.sessions.singleOrNull { it.ours && it.flagged }) { "no flagged session of ours" }
            assertEquals("post-quantum", Kind.POST_QUANTUM, declared.kind)
            assertTrue("standing, or confirmed", owed.declared == declared.id || declared.state == SessionState.LIVE)
            assertEquals("declared once", declaredBefore + 1, alice.metrics.keys().dmLossesDeclared)
            assertEquals("the refusal is keyed by its frame id", listOf(frameKey(first.id)), owed.lockRefusals.map { it.frameId })
            assertEquals("carol drew nothing on the budget", GROUP_ONLY_RESETS, resetSybils(alice, sybils))

            val second = v1DmTo(alice, from = carol)
            carol.floodSigned(second)
            awaitRefusals(alice, refused + PQ_SYBILS + 2)
            withContext(Dispatchers.Default) { alice.transport.awaitInboundDrained() }
            val covered = checkNotNull(alice.sessionSetWith(carol)).set
            // Covered by the standing, or held by the 6 h floor once Carol's answer ended it (unrecorded then, revision 26).
            assertEquals("her second refusal declares nothing more", owed.lossDeclaredAt, covered.lossDeclaredAt)
            assertEquals("and mints nothing more", declaredBefore + 1, alice.metrics.keys().dmLossesDeclared)
            assertEquals("the first refusal recorded once", 1, covered.lockRefusals.count { it.frameId == frameKey(first.id) })

            sybils.forEach { s -> (1..2).forEach { mallory.flood(s.dm(to = alice.nodeId, sentAt = lab.clock.now() + it)) } }
            awaitRefusals(alice, refused + PQ_SYBILS + 2 + 2L * PQ_SYBILS)
            // The set's lock past the spent budget waits on the budget, never on FSR §7's 3-frame heuristic (§9, revision 57).
            assertEquals("past the budget, nothing more declared within the hour", GROUP_ONLY_RESETS, resetSybils(alice, sybils))
            assertEquals(
                "carol's declaration minted once",
                1,
                checkNotNull(alice.sessionSetWith(carol)).set.sessions.count { it.ours && it.flagged },
            )

            // No custody leg, as in the case above.
            lab.assertConverged(listOf(alice, carol), atLeast = 1, carriers = listOf(mallory), custody = false) { groupId }
        }

    /**
     * The session-set contract's revision 189: pqxdh revision 16's group-only budget is drawn when a declaration is minted,
     * not when the lock steps. Forks kept by Alice only through a group's roster, pinned but whose `pqkeys` she no longer
     * holds (evicted, never sent again), each refuse — a signed v1 DM. Each refusal owes the lock's declaration, and none
     * can be minted while Alice isn't ready toward its fork, so none takes a token. A legitimate group-only peer, whose
     * `pqkeys` she holds, then refuses too: its declaration goes at once, well inside the hour.
     *
     * Oracle: every fork owes its declaration and nothing is minted toward any; the legitimate peer's declaration minted
     * (one `dmLossesDeclared`, its debt cleared); the honest nodes converge.
     */
    @Test
    fun forksAliceIsNotReadyTowardLeaveTheGroupOnlyBudgetWhole() =
        runBlocking {
            val (alice, carol, mallory) = pqGroupCast()
            val (groupId, members) = sybilGroup(alice, carol, mallory, others = emptyList(), count = PQ_SYBILS)
            val legit = members.last()
            val forks = members.dropLast(1)
            forks.forEach { alice.evictPqKeysOf(it.nodeId) }
            val refused = alice.metrics.keys().pqDowngradeRefused
            val declared = alice.metrics.keys().dmLossesDeclared
            val sets = RatchetRepository(alice.db.ratchetDao())

            forks.forEach { mallory.flood(it.dm(to = alice.nodeId, sentAt = lab.clock.now())) }
            awaitRefusals(alice, refused + forks.size)
            assertEquals("nothing minted toward a fork alice isn't ready toward", declared, alice.metrics.keys().dmLossesDeclared)

            mallory.flood(legit.dm(to = alice.nodeId, sentAt = lab.clock.now()))
            awaitRefusals(alice, refused + forks.size + 1)
            assertTrue(
                "the legitimate group-only peer's declaration never went: ${sets.loadSet(legit.nodeId)?.set}",
                lab.tryAwait(1) { if (alice.metrics.keys().dmLossesDeclared > declared) 1 else 0 },
            )
            assertEquals("its debt is cleared", null, sets.loadSet(legit.nodeId)?.set?.owedDeclaration)
            assertEquals("one declaration", declared + 1, alice.metrics.keys().dmLossesDeclared)
            assertTrue("every fork still owes its declaration", forks.all { sets.loadSet(it.nodeId)?.set?.owedDeclaration != null })

            // No custody leg, as in the cases above.
            lab.assertConverged(listOf(alice, carol), atLeast = 1, carriers = listOf(mallory), custody = false) { groupId }
        }

    /**
     * The session-set contract's revisions 189 and 190, with the held lock debts walked oldest first. Forks kept by Alice
     * only through a group's roster, each of whose ids sorts before a legitimate group-only peer's, and toward each of
     * which she is ready, refuse first and use up the hour's [GROUP_ONLY_RESETS] declarations. The legitimate peer then
     * refuses, and its declaration is held by the spent budget; more forks refuse after it, and theirs are held too. Once
     * the first tokens' hour has passed, the 60 s pass walks the held debts by when each became owed, so the legitimate
     * peer's goes first, within one budget window of its debt; the newer forks' debts queue behind it. Walked by peer
     * id, the newer forks would take the window's tokens and the legitimate peer would wait another hour.
     *
     * Oracle: the hour's budget and no more while it lasts; the legitimate peer's debt cleared at the first pass past the
     * hour, less than an hour after it was recorded; a window's budget and no more at that pass; the honest nodes converge.
     */
    @Test
    fun aLegitimatePeersHeldDeclarationGoesAheadOfNewerForkDebts() =
        runBlocking {
            val (alice, carol, mallory) = pqGroupCast()
            // Nine group-only peers, past one group's roster cap: two groups of Carol's.
            val (groupId, first) = sybilGroup(alice, carol, mallory, others = emptyList(), count = PQ_SYBILS)
            val (otherGroupId, second) =
                sybilGroup(alice, carol, mallory, others = emptyList(), count = 2 * GROUP_ONLY_RESETS + 1 - PQ_SYBILS, seedBase = 9_700)
            val members = first + second
            val ordered = members.sortedBy { it.nodeId }
            val legit = ordered.last()
            val early = ordered.take(GROUP_ONLY_RESETS)
            val late = ordered.drop(GROUP_ONLY_RESETS).dropLast(1)
            val refused = alice.metrics.keys().pqDowngradeRefused
            val declared = alice.metrics.keys().dmLossesDeclared
            val sets = RatchetRepository(alice.db.ratchetDao())

            early.forEach { mallory.flood(it.dm(to = alice.nodeId, sentAt = lab.clock.now())) }
            awaitRefusals(alice, refused + early.size)
            assertTrue(
                "the early forks' declarations never went: ${alice.metrics.keys().dmLossesDeclared - declared}",
                lab.tryAwait(GROUP_ONLY_RESETS) { (alice.metrics.keys().dmLossesDeclared - declared).toInt() },
            )
            val spentAt = lab.clock.now()

            lab.clock.advance(MINUTE_MS)
            mallory.flood(legit.dm(to = alice.nodeId, sentAt = lab.clock.now()))
            awaitRefusals(alice, refused + early.size + 1)
            val held = checkNotNull(sets.loadSet(legit.nodeId)) { "the legitimate peer never entered alice's set" }.set
            assertEquals("its declaration is held by the spent budget", LossCause.LOCK, held.owedDeclaration)
            val owedAt = checkNotNull(held.lossDeclaredAt) { "its debt has no floor stamp" }

            lab.clock.advance(MINUTE_MS)
            late.forEach { mallory.flood(it.dm(to = alice.nodeId, sentAt = lab.clock.now())) }
            awaitRefusals(alice, refused + members.size)
            assertTrue(
                "every newer fork owes its declaration",
                late.all { sets.loadSet(it.nodeId)?.set?.owedDeclaration == LossCause.LOCK },
            )
            assertEquals("the hour's budget, and no more", declared + GROUP_ONLY_RESETS, alice.metrics.keys().dmLossesDeclared)

            // Just past the first tokens' hour: one 60 s pass walks the held debts.
            lab.clock.advance(spentAt + HOUR_MS + PQ_SLACK_MS - lab.clock.now())
            alice.tick()
            withContext(Dispatchers.Default) { alice.transport.awaitInboundDrained() }
            assertTrue(
                "the legitimate peer's declaration waited behind newer debts: ${sets.loadSet(legit.nodeId)?.set?.owedDeclaration}",
                lab.tryAwait(1) { if (sets.loadSet(legit.nodeId)?.set?.owedDeclaration == null) 1 else 0 },
            )
            assertTrue("within one budget window of its debt", lab.clock.now() - owedAt < HOUR_MS)
            assertEquals("a window's budget, and no more", declared + 2 * GROUP_ONLY_RESETS, alice.metrics.keys().dmLossesDeclared)
            assertEquals(
                "one newer fork still waits",
                1,
                late.count { sets.loadSet(it.nodeId)?.set?.owedDeclaration == LossCause.LOCK },
            )

            // No custody leg, as in the cases above.
            lab.assertConverged(listOf(alice, carol), atLeast = 1, carriers = listOf(mallory), custody = false) { groupId }
            lab.assertConverged(listOf(alice, carol), atLeast = 1, carriers = listOf(mallory), custody = false) { otherGroupId }
        }

    /**
     * Alice and Carol, post-quantum contacts holding each other's `pqkeys`, and Mallory, the forks' plain radio, hung off
     * Alice alone: one path from the forks to her, so each of their frames reaches her once. Alice is [node] when given (a
     * node the scenario booted to hold a chosen id), else booted here.
     */
    private suspend fun pqGroupCast(node: LabNode? = null): Triple<LabNode, LabNode, LabNode> {
        val alice = node ?: lab.pqNode("alice")
        val carol = lab.pqNode("carol")
        val mallory = lab.node("mallory", board = false)
        lab.linkAll(mallory to alice, alice to carol)
        lab.awaitAcquainted(alice, carol, mallory)
        lab.befriend(alice, carol)
        lab.awaitPinned(alice, carol, carol.publishedVersion())
        lab.awaitPinned(carol, alice, alice.publishedVersion())
        return Triple(alice, carol, mallory)
    }

    /**
     * [count] forks with ratchet profiles and `pqkeys` flooded by Mallory, then Carol's group of Alice, [others] and every
     * fork, and Carol's post in it: Alice holds the roster and accepts the group through Carol, so each fork is kept by her
     * through it alone, and locked. Returns the group and the forks.
     */
    private suspend fun sybilGroup(
        alice: LabNode,
        carol: LabNode,
        mallory: LabNode,
        others: List<LabNode>,
        count: Int,
        // A second group's forks take another seed range, so they are other identities.
        seedBase: Int = 9_600,
    ): Pair<String, List<LabSybil>> {
        val sybils = (1..count).map { LabSybil(seed = seedBase + it, name = "sybil ${seedBase - 9_600 + it}") }
        val at = lab.clock.now()
        sybils.forEach { mallory.flood(it.ratchetProfile(at, pqv = at)) }
        lab.await(count) { sybils.count { s -> listOf(alice, carol).all { it.pinned(s.nodeId) != null } } }
        sybils.forEach { mallory.flood(it.pqKeys(version = at)) }
        lab.await(count) { sybils.count { s -> listOf(alice, carol).all { it.pqKeysOf(s.nodeId) != null } } }
        val groupId = carol.createGroupWith(listOf(alice.nodeId) + others.map { it.nodeId } + sybils.map { it.nodeId })
        assertTrue(carol.sendGroup(groupId, "carol posts"))
        assertTrue(
            "alice never took carol's post in the forks' group: ${alice.metricsLine()}",
            lab.tryAwait(1) { alice.decrypted(groupId).count { it.second == "carol posts" } },
        )
        val keeps = alice.manager.pqKeepSet()
        for (s in sybils) {
            assertTrue("${s.nodeId.take(6)} is kept through the group and locked", keeps.keeps(s.nodeId) && alice.pqPinned(s.nodeId))
        }
        assertFalse("and not a contact", sybils.any { it.nodeId in alice.settings.acceptedConversations.first() })
        return groupId to sybils
    }

    /** How many of [sybils] Alice has sealed a reset to: each holds our own init, stamped. */
    private suspend fun resetSybils(
        alice: LabNode,
        sybils: List<LabSybil>,
    ): Int {
        withContext(Dispatchers.Default) { alice.transport.awaitInboundDrained() }
        return sybils.count { (alice.ratchetRowWith(it.nodeId)?.lastResetSentAt ?: 0L) > 0L }
    }

    /** Waits for Alice's refusal count to reach [count], and for her to finish every frame she was handed. */
    private suspend fun awaitRefusals(
        alice: LabNode,
        count: Long,
    ) {
        lab.await(count.toInt()) {
            alice.metrics
                .keys()
                .pqDowngradeRefused
                .toInt()
        }
        withContext(Dispatchers.Default) { alice.transport.awaitInboundDrained() }
    }

    /** A classical v1 DM to [to] that [from] signs itself, noise inside: the downgrade a fork sends and no build would. */
    private fun v1DmTo(
        to: LabNode,
        from: LabNode,
    ): RelayEnvelope =
        RelayEnvelope(
            type = FrameType.CHAT,
            id = FrameId.new(),
            senderId = from.nodeId,
            sentAt = from.now(),
            recipientId = to.nodeId,
            payload = WireCodec.encodePayload(ChatContent(enc = LabSybil.sealedNoise(Random(from.now())))),
        )

    /**
     * A blocked peer's owed reset never goes (the pqxdh contract §8; the stage 3 crypto review). Alice holds Fred locked (his
     * ML-DSA key pinned, he a contact), but his `pqkeys` frame is gone from her (evicted), so she is not ready toward him:
     * she refuses his signed classical v1 DM, and the v4 reset she owes him waits. Then she blocks him, he re-publishes his
     * keys (a rotation, flooded), the lab clock passes the minute and the seen window (or the 6 h floor), Fred re-serves
     * the refused frame (the same signed bytes), and one re-offer tick runs. Three ways back to the owed reset — the
     * re-pin, the re-served copy, the tick — and none may send it: the block clears what she owed him (`onBlocked`), a
     * retry reads the lock again, and the block list drops his copy before the downgrade gates. The retry's own deadline
     * reads the wall clock, which a lab jump does not move, so the tick's leg is the cleared entry, not a deadline the
     * jump brought due.
     *
     * Oracle: Alice seals Fred no reset (no `FLAG_RESET` frame on his pipe, her `lastResetSentAt` toward him 0) and her
     * custody takes no new frame of hers addressed to him; Alice and Carol, the honest pair, converge.
     */
    @Test
    fun aBlockedPeersOwedResetNeverGoesPastTheMinute() = runBlocking { blockedPeersOwedReset(pastTheFloor = false) }

    /** [aBlockedPeersOwedResetNeverGoesPastTheMinute], with the clock past the 6 h undecryptable floor too. */
    @Test
    fun aBlockedPeersOwedResetNeverGoesPastTheFloor() = runBlocking { blockedPeersOwedReset(pastTheFloor = true) }

    private suspend fun blockedPeersOwedReset(pastTheFloor: Boolean) {
        val alice = lab.pqNode("alice")
        val carol = lab.pqNode("carol")
        val fred = lab.pqNode("fred")
        // Every frame Alice hands Fred's pipe with the reset flag, by id.
        val resets = ConcurrentHashMap.newKeySet<String>()
        val toFred = { w: WireEnvelope ->
            val reset = w.isDm() && (w.header()?.flags ?: 0) and RatchetHeader.FLAG_RESET != 0
            if (reset) WireCodec.decodeEnvelope(w.signed)?.id?.let(resets::add)
            false
        }
        lab.link(fred, alice) { alice.transport.lossy(fred.transport, toFred) }
        lab.link(alice, carol)
        lab.awaitAcquainted(alice, carol, fred)
        lab.befriend(alice, fred)
        lab.befriend(alice, carol)
        lab.awaitPinned(alice, fred, fred.publishedVersion())
        alice.evictPqKeysOf(fred)
        assertTrue("alice holds fred locked", alice.pqPinned(fred.nodeId) && alice.manager.pqKeepSet().keeps(fred.nodeId))

        val refused = alice.metrics.keys().pqDowngradeRefused
        val downgrade = v1DmTo(alice, from = fred)
        fred.floodSigned(downgrade)
        awaitRefusals(alice, refused + 1)
        val custodied = alice.custodyIdsTo(fred)

        alice.block(fred)
        lab.await(1) { if (alice.manager.pqKeepSet().keeps(fred.nodeId)) 0 else 1 }
        fred.rotatePrekeysNow()
        withContext(Dispatchers.Default) { listOf(alice, fred).forEach { it.transport.awaitInboundDrained() } }
        // Past the minute (or the floor) and past Alice's seen window, so a re-served copy of the refused frame is no repeat.
        lab.clock.advance(if (pastTheFloor) RatchetSessions.RESET_MIN_INTERVAL_MS + PQ_SLACK_MS else SeenSet.DEFAULT_TTL_MS + PQ_SLACK_MS)
        fred.floodSigned(downgrade) // the re-served copy: the same signed bytes under the same id
        withContext(Dispatchers.Default) { alice.transport.awaitInboundDrained() }
        alice.reoffer() // the tick that retries what has come due
        withContext(Dispatchers.Default) { listOf(alice, fred).forEach { it.transport.awaitInboundDrained() } }

        assertEquals("no reset frame to a blocked peer", emptySet<String>(), resets.toSet())
        assertEquals("no reset stamped toward him", 0L, alice.ratchetRow(fred)?.lastResetSentAt ?: 0L)
        assertEquals("no new frame of hers to him in custody", custodied, alice.custodyIdsTo(fred))
        lab.assertConverged(listOf(alice, carol), atLeast = 0) { Conversations.NEARBY }
    }

    /** [stamps], a member's seed send stamps from the fan-out on: past the fan-out's gap, each within a step of 15, 30, 60. */
    private fun assertBacksOff(
        who: String,
        stamps: List<Long>,
    ) {
        val gaps = stamps.zipWithNext { a, b -> b - a }.drop(1)
        val curve = listOf(15, 30, 60).map { it * MINUTE_MS }
        assertTrue("$who's copies did not back off: $gaps", gaps.size >= curve.size)
        curve.zip(gaps).forEach { (wait, gap) ->
            assertTrue("$who's copies did not back off: $gaps", gap >= wait && gap < wait + FORK_STEP_MS)
        }
    }

    private fun WireEnvelope.idIs(id: String): Boolean = WireCodec.decodeEnvelope(signed)?.id == id

    private companion object {
        // #282's budget case: four pictures of 4 KiB fill a 10 KiB budget on the third.
        const val MINUTE_MS = 60_000L

        // Two, so this hold and the seen window together stay inside the re-ack ledger's 15 min floor.
        const val TICK_HOLD_MS = 2 * MINUTE_MS
        const val BUDGET_BYTES = 10_240L
        const val PICTURE_BYTES = 4_096
        const val PICTURES = 5
        const val SYBILS = 10

        // The security review's flock, cut by the lab review: twice the withheld ✓✓'s author budget.
        const val FLOCK = 2 * HeldReceipts.MAX_OUTSIDE_AUTHORS

        /** Strangers with ✓✓ held: past the outside budget, and past the total at 64 each. */
        const val STRANGERS = HeldReceipts.MAX_OUTSIDE_AUTHORS + 2

        /** Strangers with one hold each: past the author budget, under the total. */
        const val ONE_HOLD_STRANGERS = 200

        /** The contact's DMs whose ✓✓ are held. */
        const val CONTACT_DMS = 3

        // How long a frame may wait behind the flock's thousand frames on a chaos seed's slowest routers.
        const val FLOOD_DRAIN_MS = 180_000L
        const val FLOOD_PER_SYBIL = 8
        const val BYTE_CAP = 4_096
        const val PER_SIZE = 3

        // The profile cap, scaled down like BYTE_CAP: an honest lab profile is a few hundred bytes.
        const val PROFILE_CAP = 2_048
        const val SYBIL_REACTORS = 3

        // The reaction sweep's grace (`ReactionRepository.ORPHAN_GRACE_MILLIS`).
        const val DAY_MS = 24 * 60 * MINUTE_MS
        const val HOUR_MS = 60 * MINUTE_MS

        // #313: a key share one byte short of `LinkFraming.KEY_SHARE_BYTES`.
        const val SHORT_KEY_SHARE = 31

        // #347: Bob's reopen guard table (`LabLimits.reopenedMax`), and a flood past it, so the flood must evict to fit.
        const val GUARD_TABLE = 32
        const val FLOOD_REOPENS = 40

        // The seed back-off case: five-minute steps for 150 min, past the quiet member's 15 + 30 + 60.
        const val FORK_STEP_MS = 5 * MINUTE_MS
        const val FORK_STEPS = 30

        // The pqxdh contract §8, revision 16: the shared hourly budget of at-once resets toward group-only peers, and forks past it.
        const val GROUP_ONLY_RESETS = RatchetSessions.GROUP_ONLY_RESETS_PER_HOUR
        const val PQ_SYBILS = 6
    }
}
